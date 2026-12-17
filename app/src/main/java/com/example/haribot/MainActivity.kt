package com.example.haribot

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.WindowManager
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : ComponentActivity() {

    private lateinit var voiceManager: GeminiVoiceManager
    private lateinit var faceTracker: FaceTracker
    private lateinit var motionSensor: MotionSensorManager
    private lateinit var memory: ConversationMemory
    // 태블릿 위치를 지역 이름으로 바꿔 하리에게 알려 준다
    private lateinit var locationHelper: LocationHelper
    private var sonioxStt: SonioxSttManager? = null
    private var sonioxApiKey: String = ""
    // 호출 뒤 명령을 기다리는 중인지 표시
    private var awaitingCommand = false
    private val tiltDegrees = mutableStateOf(0f)
    // 화면 아래에 보여 주는 상태 문구(들은 말·오류 확인용)
    private val statusText = mutableStateOf("헤이 하리라고 불러 보세요")
    private var toneGenerator: ToneGenerator? = null
    private var speechRecognizer: SpeechRecognizer? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var isCommandMode = false
    // 호출어에 응답한 뒤 다음 말을 명령으로 듣기 위한 표시
    private var pendingCommandAfterSpeak = false
    // 명령을 못 들었을 때 다시 듣는 횟수
    private var commandRetryCount = 0
    private var isActivityActive = false
    private var currentApiKey: String = ""
    private lateinit var robotState: MutableState<RobotState>
    // 말할 때 입 크기(0~1, -1이면 일정하게 움직임)
    private val mouthLevel = mutableStateOf(0f)
    // 리액션·재연결 타이머 전용(듣기용 mainHandler를 비울 때 같이 지워지지 않게 따로 둔다)
    private val reactionHandler = Handler(Looper.getMainLooper())
    // 제미나이에 보낸 요청 번호: 새 요청이 오면 이전 대답은 버린다
    private var requestSeq = 0
    // 말을 마친 뒤 잠깐 보여 줄 표정(대답 뒤엔 웃고, 오류 뒤엔 시무룩)
    private var afterSpeakFace = RobotState.HAPPY
    // 명령을 기다리는 시간이 끝나는 시각(말하는 중이면 조금 늘려 주기 위해 기억)
    private var awaitingUntil = 0L
    // 마지막으로 얼굴을 본 시각과 마지막으로 무언가 반응한 시각(잠들기 판단용)
    private var lastFaceSeenAt = 0L
    private var lastActivityAt = System.currentTimeMillis()
    // 호출만 하고 명령을 안 하면 8초 뒤 듣기를 끝낸다
    private val commandTimeout = Runnable {
        if (awaitingCommand) {
            awaitingCommand = false
            if (robotState.value == RobotState.LISTENING) robotState.value = RobotState.IDLE
            statusText.value = "헤이 하리라고 불러 보세요"
        }
    }
    // 음성 인식 다시 연결(여러 번 겹쳐 예약되지 않게 하나의 작업으로 둔다)
    private val reconnectSoniox = Runnable { startSoniox() }
    // 화면 탭으로 켜고 끄는 듣기 상태(켜져 있을 때만 Soniox에 연결해 요금이 나간다)
    private val listeningOn = mutableStateOf(false)
    // 켜 둔 채 1분 동안 아무 말이 없으면 듣기를 자동으로 끈다(요금 절약)
    private val autoOff = object : Runnable {
        override fun run() {
            if (!listeningOn.value) return
            val busy = robotState.value == RobotState.SPEAKING || robotState.value == RobotState.THINKING
            if (busy) {
                reactionHandler.postDelayed(this, AUTO_OFF_MS)
            } else {
                setListening(false, "1분 동안 말이 없어서 듣기를 껐어요. 화면을 누르면 다시 들어요")
            }
        }
    }
    // 3분 동안 얼굴도 말도 없으면 잠든다
    private val sleepCheck = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            if (robotState.value == RobotState.IDLE &&
                now - lastActivityAt > SLEEP_AFTER_MS && now - lastFaceSeenAt > SLEEP_AFTER_MS
            ) {
                robotState.value = RobotState.SLEEPING
                statusText.value = "쿨쿨… 화면을 누르면 깨요"
            }
            reactionHandler.postDelayed(this, 15_000)
        }
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateKeepScreenOn()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        robotState = mutableStateOf(RobotState.IDLE)
        hideSystemBars()
        val eyeX = mutableStateOf(0f)
        val eyeY = mutableStateOf(0f)
        val prefs = getSharedPreferences("hari_prefs", Context.MODE_PRIVATE)
        currentApiKey = prefs.getString("gemini_key", "") ?: ""
        sonioxApiKey = prefs.getString("soniox_key", "") ?: ""
        memory = ConversationMemory(this)
        locationHelper = LocationHelper(this)

        val permissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { perms ->
            if (perms[Manifest.permission.CAMERA] == true) faceTracker.start()
            if (perms[Manifest.permission.RECORD_AUDIO] == true) startWakeWordListening()
            // 위치 권한을 받으면 바로 지금 있는 곳을 읽는다
            if (perms[Manifest.permission.ACCESS_COARSE_LOCATION] == true) refreshLocation()
        }

        voiceManager = GeminiVoiceManager(this, onTtsStatus = { message ->
            runOnUiThread { statusText.value = message }
        }) { isSpeaking ->
            runOnUiThread {
                if (isSpeaking) {
                    robotState.value = RobotState.SPEAKING
                    stopListeningSafe()
                    // 연결은 끊지 않고 마이크만 잠시 막는다(하리 목소리를 다시 듣지 않게)
                    sonioxStt?.muted = true
                } else if (sonioxApiKey.isNotBlank()) {
                    // 말이 끝나면 잠깐 표정을 보여 주고, 듣기가 켜져 있으면 바로 다시 듣는다
                    val face = afterSpeakFace
                    robotState.value = face
                    reactionHandler.postDelayed({
                        if (robotState.value == face) {
                            robotState.value = if (listeningOn.value) RobotState.LISTENING else RobotState.IDLE
                        }
                    }, 900)
                    if (listeningOn.value) {
                        // 검색 결과 문구는 다음 말을 할 때까지 남겨 둔다(태정님이 확인할 수 있게)
                        statusText.value = "듣는 중이에요. 이어서 말씀하세요" +
                            if (searchNoteToShow.isNotBlank()) "\n$searchNoteToShow" else ""
                        searchNoteToShow = ""
                        restartAutoOff()
                    }
                    afterSpeakFace = RobotState.HAPPY
                    markActivity()
                    reactionHandler.postDelayed({ sonioxStt?.muted = false }, 250)
                    if (sonioxStt == null) startSoniox()
                } else if (pendingCommandAfterSpeak) {
                    // "네, 부르셨나요?" 뒤에는 명령을 듣는다
                    pendingCommandAfterSpeak = false
                    mainHandler.postDelayed({ startCommandListening() }, 400)
                } else {
                    robotState.value = RobotState.IDLE
                    mainHandler.postDelayed({ startWakeWordListening() }, 600)
                }
            }
        }

        voiceManager.apiKey = currentApiKey
        // 사는 지역을 알려 주어 "여기 어디야?" 같은 질문에 답할 수 있게 한다
        voiceManager.userRegion = prefs.getString("region", DEFAULT_REGION) ?: DEFAULT_REGION
        // 말하기는 Soniox 한 목소리로만 한다(음성 인식과 같은 키)
        voiceManager.sonioxKey = sonioxApiKey
        voiceManager.sonioxVoice = prefs.getString("soniox_voice", SonioxVoices.DEFAULT) ?: SonioxVoices.DEFAULT
        // 음성 합성 소리 크기를 입 모양에 넘긴다
        voiceManager.onMouthLevel = { level -> runOnUiThread { mouthLevel.value = level } }
        // 음성 합성이 안 되면 다른 목소리로 바꾸지 않고 시무룩한 표정으로만 알린다(이유는 상태 문구에 나온다)
        voiceManager.onSpeakFailed = {
            runOnUiThread {
                afterSpeakFace = RobotState.SAD
                showBriefFace(RobotState.SAD, 1800)
                // Soniox 키가 없는 기본 음성 인식 모드에서는 말없이 바로 명령을 듣는다
                if (pendingCommandAfterSpeak) {
                    pendingCommandAfterSpeak = false
                    mainHandler.postDelayed({ startCommandListening() }, 400)
                }
            }
        }
        // 준비되면 인사해서 목소리가 나오는지 바로 알 수 있게 한다
        if (sonioxApiKey.isNotBlank()) voiceManager.speak("안녕하세요, 하리예요. 화면을 누르면 들을게요.")

        faceTracker = FaceTracker(this, this, onFacePosition = { x, y ->
            runOnUiThread {
                eyeX.value = x
                eyeY.value = y
                onFaceSeen()
            }
        })

        // 기울기·흔들림·회전 반응을 연결한다
        toneGenerator = ToneGenerator(AudioManager.STREAM_MUSIC, 60)
        motionSensor = MotionSensorManager(
            context = this,
            onTilt = { x, _ ->
                runOnUiThread { tiltDegrees.value = x * 14f }
            },
            onShake = { runOnUiThread { reactToShake() } },
            onFastSpin = { runOnUiThread { reactToSpin() } }
        )

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        registerReceiver(powerReceiver, filter)
        updateKeepScreenOn()
        initSpeechRecognizer()

        // 위치 권한은 대략적인 위치(시·구 정도)만 받는다
        val needed = arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (needed.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) {
            faceTracker.start()
            startWakeWordListening()
            refreshLocation()
        } else {
            permissionLauncher.launch(needed)
        }

        setContent {
            var showSettings by remember { mutableStateOf(false) }
            var apiKeyInput by remember { mutableStateOf(currentApiKey) }
            var sonioxKeyInput by remember { mutableStateOf(sonioxApiKey) }
            // 사는 지역(하리가 위치를 알 수 있게)
            var regionInput by remember { mutableStateOf(prefs.getString("region", DEFAULT_REGION) ?: DEFAULT_REGION) }
            // 연결 확인 결과(설정 창에 표시)
            var testResult by remember { mutableStateOf("") }
            // Soniox 목소리 선택
            var selectedVoice by remember { mutableStateOf(voiceManager.sonioxVoice) }
            var voiceMenuOpen by remember { mutableStateOf(false) }

            Box(modifier = Modifier.fillMaxSize()) {
                // 듣기가 꺼져 있으면 달력 시계를, 켜져 있으면 하리 얼굴을 보여 준다(Soniox 키가 있을 때)
                val showClock = sonioxApiKey.isNotBlank() && !listeningOn.value
                if (showClock) {
                    ClockScreen(onTap = { onFaceTapped() })
                } else {
                    RobotFaceScreen(
                        state = robotState.value,
                        eyeTargetX = eyeX.value,
                        eyeTargetY = eyeY.value,
                        tiltDegrees = tiltDegrees.value,
                        mouthLevel = mouthLevel.value,
                        onFaceTap = { onFaceTapped() }
                    )
                }

                Text(
                    text = statusText.value,
                    color = if (showClock) Color(0x993A4652) else Color(0x99FFFFFF),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp)
                )

                // 듣는 중일 때 왼쪽 위에 표시한다(꺼져 있을 땐 시계 화면이 그 표시)
                if (sonioxApiKey.isNotBlank() && listeningOn.value) {
                    Text(
                        text = if (listeningOn.value) "● 듣는 중 (누르면 꺼져요)" else "○ 듣기 꺼짐 (누르면 들어요)",
                        color = if (listeningOn.value) Color(0xCC66E08A) else Color(0x66FFFFFF),
                        modifier = Modifier.align(Alignment.TopStart).padding(16.dp)
                    )
                }

                TextButton(
                    onClick = { showSettings = true },
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
                ) {
                    Text("설정", color = if (showClock) Color(0x663A4652) else Color(0x66FFFFFF))
                }

                if (showSettings) {
                    AlertDialog(
                        onDismissRequest = { showSettings = false },
                        title = { Text("하리 설정") },
                        text = {
                            // 화면이 작아도 아래 항목까지 보이게 스크롤한다
                            Column(
                                modifier = Modifier.verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                OutlinedTextField(
                                    value = apiKeyInput,
                                    onValueChange = { apiKeyInput = it },
                                    label = { Text("Gemini API 키") },
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = sonioxKeyInput,
                                    onValueChange = { sonioxKeyInput = it },
                                    label = { Text("Soniox API 키 (음성 인식·말하기)") },
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = regionInput,
                                    onValueChange = { regionInput = it },
                                    label = { Text("사는 지역 (태블릿 위치를 못 읽을 때 사용)") },
                                    singleLine = true
                                )
                                // Soniox 목소리 고르기(고르면 바로 그 목소리로 들어 볼 수 있다)
                                Text("목소리 (Soniox)", style = MaterialTheme.typography.labelLarge)
                                Box {
                                    OutlinedButton(onClick = { voiceMenuOpen = true }) {
                                        Text(SonioxVoices.labelOf(selectedVoice))
                                    }
                                    DropdownMenu(
                                        expanded = voiceMenuOpen,
                                        onDismissRequest = { voiceMenuOpen = false }
                                    ) {
                                        SonioxVoices.all.forEach { voice ->
                                            DropdownMenuItem(
                                                text = { Text(voice.label) },
                                                onClick = {
                                                    selectedVoice = voice.id
                                                    voiceMenuOpen = false
                                                }
                                            )
                                        }
                                    }
                                }
                                TextButton(onClick = {
                                    // 저장 전에도 고른 목소리와 입력한 키로 들어 본다
                                    voiceManager.sonioxKey = sonioxKeyInput.trim()
                                    voiceManager.sonioxVoice = selectedVoice
                                    voiceManager.speak("안녕하세요, 하리예요. 제 목소리가 들리시나요?")
                                }) {
                                    Text("목소리 들어 보기")
                                }
                                // 제미나이 대화·음성이 실제로 되는지 확인한다(입력한 키로 바로 시험)
                                TextButton(onClick = {
                                    testResult = "확인 중…"
                                    voiceManager.apiKey = apiKeyInput.trim()
                                    voiceManager.sonioxKey = sonioxKeyInput.trim()
                                    voiceManager.sonioxVoice = selectedVoice
                                    voiceManager.testConnection { result ->
                                        runOnUiThread {
                                            testResult = result
                                            statusText.value = result
                                            val ok = result.contains("대화 정상")
                                            voiceManager.speak(if (ok) "제미나이 연결이 잘 돼요." else "제미나이 연결에 문제가 있어요. 화면의 오류를 확인해 주세요.")
                                        }
                                    }
                                }) {
                                    Text("연결 확인 (제미나이·Soniox)")
                                }
                                if (testResult.isNotBlank()) {
                                    Text(testResult, style = MaterialTheme.typography.bodySmall)
                                }
                                TextButton(onClick = { memory.clear() }) {
                                    Text("대화 기억 지우기")
                                }
                            }
                        },
                        confirmButton = {
                            Button(onClick = {
                                currentApiKey = apiKeyInput.trim()
                                voiceManager.apiKey = currentApiKey
                                sonioxApiKey = sonioxKeyInput.trim()
                                prefs.edit().putString("soniox_key", sonioxApiKey).apply()
                                voiceManager.sonioxKey = sonioxApiKey
                                if (sonioxApiKey.isNotBlank()) startSoniox()
                                // 사는 지역을 저장하고 바로 대답에 쓰게 한다
                                voiceManager.userRegion = regionInput.trim()
                                prefs.edit()
                                    .putString("region", regionInput.trim())
                                    .putString("gemini_key", currentApiKey)
                                    .putString("soniox_voice", selectedVoice)
                                    .apply()
                                voiceManager.sonioxVoice = selectedVoice
                                showSettings = false
                            }) { Text("저장") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showSettings = false }) { Text("닫기") }
                        }
                    )
                }
            }
        }
    }

    private fun initSpeechRecognizer() {
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val heard = matches?.firstOrNull()?.trim() ?: ""
                if (heard.isNotBlank()) statusText.value = "들은 말: $heard"

                if (isCommandMode) {
                    isCommandMode = false
                    if (heard.isNotBlank()) processUserCommand(heard)
                    else {
                        robotState.value = RobotState.IDLE
                        restartWakeWordWithDelay(400)
                    }
                } else {
                    // 쉼표·마침표가 섞여도 호출어를 찾는다
                    val wake = WakeWord.match(heard)

                    if (wake != null) {
                        val afterWake = wake.command

                        if (afterWake.length >= 2) processUserCommand(afterWake)
                        else {
                            // 효과음으로 응답하고 바로 명령을 길게 듣는다
                            toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
                            statusText.value = "네, 말씀하세요"
                            commandRetryCount = 0
                            mainHandler.postDelayed({ startCommandListening() }, 350)
                        }
                    } else {
                        restartWakeWordWithDelay(300)
                    }
                }
            }

            override fun onError(error: Int) {
                if (isCommandMode && commandRetryCount < 2) {
                    // 못 들었으면 바로 다시 듣는다
                    commandRetryCount++
                    statusText.value = "다시 듣고 있어요"
                    mainHandler.postDelayed({ startCommandListening() }, 400)
                    return
                }
                statusText.value = "음성 인식 오류 코드: $error"
                if (isCommandMode) {
                    isCommandMode = false
                    robotState.value = RobotState.IDLE
                }
                restartWakeWordWithDelay(500)
            }

            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (!partial.isNullOrBlank()) statusText.value = "듣는 중: $partial"
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
    }

    // 세게 흔들리면 어지러운 표정과 소리로 반응한다
    private fun reactToShake() {
        if (robotState.value == RobotState.SPEAKING || robotState.value == RobotState.THINKING) return
        markActivity()
        robotState.value = RobotState.DIZZY
        toneGenerator?.startTone(ToneGenerator.TONE_PROP_NACK, 350)
        val phrases = listOf("어지러워요, 살살 흔들어 주세요.", "우와, 빙글빙글 돌아요.", "깜짝이야, 어지러워요.")
        mainHandler.postDelayed({ voiceManager.speak(phrases.random()) }, 380)
    }

    // 갑자기 빠르게 돌리면 놀란 표정과 소리로 반응한다
    private fun reactToSpin() {
        if (robotState.value == RobotState.SPEAKING || robotState.value == RobotState.THINKING) return
        markActivity()
        robotState.value = RobotState.SURPRISED
        toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 200)
        mainHandler.postDelayed({ voiceManager.speak("우와, 세상이 빙글 돌아요.") }, 230)
    }

    // 대화가 4번 쌓일 때마다 사용자 프로필을 새로 요약해 저장한다
    private fun maybeUpdateProfile() {
        val prefs = getSharedPreferences("hari_prefs", Context.MODE_PRIVATE)
        val count = prefs.getInt("turn_count", 0) + 1
        prefs.edit().putInt("turn_count", count).apply()
        if (count % 4 != 0) return
        voiceManager.updateProfile(currentApiKey, memory.loadProfile(), memory.loadTurns()) { profile ->
            memory.saveProfile(profile)
        }
    }

    // Soniox 음성 인식을 시작한다(키가 있을 때만)
    private fun startSoniox() {
        if (sonioxApiKey.isBlank() || !isActivityActive || !listeningOn.value) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) return
        sonioxStt?.stop()
        sonioxStt = SonioxSttManager(
            apiKey = sonioxApiKey,
            onPartial = { partial ->
                runOnUiThread {
                    statusText.value = "듣는 중: $partial"
                    markActivity()
                    restartAutoOff()
                    // 기다리는 시간이 거의 끝났는데 말하는 중이면, 말이 끝날 때까지 조금 더 기다린다
                    if (awaitingCommand && awaitingUntil - System.currentTimeMillis() < 6000) {
                        scheduleCommandTimeout(6000)
                    }
                }
            },
            onUtterance = { utterance ->
                runOnUiThread { handleUtterance(utterance) }
            },
            onStatus = { message ->
                runOnUiThread { statusText.value = message }
            },
            // 연결이 끊기면 3초 뒤 다시 연결한다
            onDisconnected = {
                runOnUiThread {
                    statusText.value = "음성 인식 연결이 끊겨 다시 연결해요"
                    reactionHandler.removeCallbacks(reconnectSoniox)
                    reactionHandler.postDelayed(reconnectSoniox, 3000)
                }
            }
        )
        // 하리가 말하는 중에 다시 연결되면 마이크를 막은 채로 시작한다
        sonioxStt?.muted = robotState.value == RobotState.SPEAKING
        sonioxStt?.start()
    }

    // Soniox가 인식한 한 문장을 처리한다
    // 말을 마친 뒤에도 화면에 남길 검색 결과 문구
    private var searchNoteToShow = ""
    // 바로 전에 물은 말과 그 시각(끊긴 말을 이어 붙일 때 쓴다)
    private var lastAsk = ""
    private var lastAskAt = 0L

    private fun handleUtterance(utterance: String) {
        markActivity()
        if (listeningOn.value) {
            // 듣기가 켜져 있으면 호출어 없이 한 말도 모두 질문으로 받는다
            restartAutoOff()
            var ask = WakeWord.match(utterance)?.command?.ifBlank { null } ?: utterance
            // 하리가 아직 생각만 하는 중에 이어서 한 말이 오면, 말이 중간에 끊긴 것으로 보고 앞말과 합쳐 다시 묻는다
            val now = System.currentTimeMillis()
            if (robotState.value == RobotState.THINKING && now - lastAskAt < MERGE_WINDOW_MS && lastAsk.isNotBlank()) {
                ask = "$lastAsk $ask"
            }
            lastAsk = ask
            lastAskAt = now
            statusText.value = "들은 말: $ask"
            processUserCommand(ask)
            return
        }
        if (awaitingCommand) {
            // 호출 뒤에 한 말은 호출어 없이도 명령으로 받는다
            awaitingCommand = false
            reactionHandler.removeCallbacks(commandTimeout)
            statusText.value = "들은 말: $utterance"
            processUserCommand(WakeWord.match(utterance)?.command?.ifBlank { null } ?: utterance)
            return
        }
        val wake = WakeWord.match(utterance)
        if (wake == null) {
            // 호출어가 없으면 넘기되, 넘겼다는 걸 화면에 보여 준다
            statusText.value = "들은 말: $utterance (호출어가 없어 넘겼어요)"
            return
        }
        statusText.value = "들은 말: $utterance"
        if (wake.command.length >= 2) {
            processUserCommand(wake.command)
        } else {
            startAwaitingCommand()
        }
    }

    // 호출어만 들었을 때: 효과음 + 귀 기울이는 표정으로 명령을 기다린다
    private fun startAwaitingCommand() {
        toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
        robotState.value = RobotState.LISTENING
        statusText.value = "네, 말씀하세요"
        awaitingCommand = true
        scheduleCommandTimeout(8000)
    }

    // 듣기 켜기·끄기: 켜면 Soniox에 연결하고, 끄면 연결을 완전히 닫아 요금이 나가지 않게 한다
    private fun setListening(on: Boolean, message: String? = null) {
        listeningOn.value = on
        reactionHandler.removeCallbacks(autoOff)
        reactionHandler.removeCallbacks(reconnectSoniox)
        if (on) {
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
            if (robotState.value != RobotState.SPEAKING && robotState.value != RobotState.THINKING) {
                robotState.value = RobotState.LISTENING
            }
            statusText.value = message ?: "듣는 중이에요. 그냥 말씀하세요 (다시 누르면 꺼져요)"
            startSoniox()
            restartAutoOff()
        } else {
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_ACK, 120)
            sonioxStt?.stop()
            sonioxStt = null
            awaitingCommand = false
            // 끌 때는 하던 말과 생각도 멈춘다
            requestSeq++
            voiceManager.stop()
            robotState.value = RobotState.IDLE
            statusText.value = message ?: "듣기를 껐어요. 화면을 누르면 다시 들어요"
        }
    }

    // 자동 끄기 시간을 처음부터 다시 잰다
    private fun restartAutoOff() {
        if (!listeningOn.value) return
        reactionHandler.removeCallbacks(autoOff)
        reactionHandler.postDelayed(autoOff, AUTO_OFF_MS)
    }

    // 명령 기다리기를 끝낼 시각을 다시 정한다
    private fun scheduleCommandTimeout(delayMs: Long) {
        awaitingUntil = System.currentTimeMillis() + delayMs
        reactionHandler.removeCallbacks(commandTimeout)
        reactionHandler.postDelayed(commandTimeout, delayMs)
    }

    // 태블릿 위치를 (30분에 한 번까지) 새로 읽어 하리에게 알려 준다
    private fun refreshLocation() {
        if (!::locationHelper.isInitialized) return
        locationHelper.refreshIfStale { place -> voiceManager.deviceLocation = place }
    }

    // 오늘(한국 날짜) 검색한 횟수
    private fun searchCountToday(): Int {
        val prefs = getSharedPreferences("hari_prefs", Context.MODE_PRIVATE)
        return if (prefs.getString("search_day", "") == todayKey()) prefs.getInt("search_count", 0) else 0
    }

    // 검색 한 번을 쓴다. 하루 한도를 넘으면 false(검색하지 않는다)
    private fun takeSearchQuota(): Boolean {
        val used = searchCountToday()
        if (used >= DAILY_SEARCH_LIMIT) return false
        getSharedPreferences("hari_prefs", Context.MODE_PRIVATE).edit()
            .putString("search_day", todayKey())
            .putInt("search_count", used + 1)
            .apply()
        return true
    }

    // 한국 날짜 문자열(예: 2026-12-17). 날짜가 바뀌면 검색 횟수가 0부터 다시 센다
    private fun todayKey(): String {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.KOREA)
        fmt.timeZone = java.util.TimeZone.getTimeZone("Asia/Seoul")
        return fmt.format(java.util.Date())
    }

    private fun processUserCommand(userSpeech: String) {
        val id = ++requestSeq
        if (MediaCommandHandler.handleCommand(this, userSpeech)) {
            voiceManager.speak("네, 바로 재생할게요.")
            return
        }
        // 지금 시각·날짜·요일 질문은 태블릿 시계로 바로 답한다(정확하고 빠르다)
        HariText.timeAnswer(userSpeech)?.let { answer ->
            statusText.value = "하리: $answer"
            voiceManager.speak(answer)
            return
        }
        refreshLocation()
        // 날씨·뉴스처럼 실시간 정보가 필요하면 하루 무료 한도 안에서만 구글 검색을 붙인다
        var useSearch = false
        if (HariText.needsSearch(userSpeech)) {
            if (takeSearchQuota()) {
                useSearch = true
            } else {
                statusText.value = "오늘 검색은 다 썼어요(하루 ${DAILY_SEARCH_LIMIT}번). 검색 없이 대답해요"
            }
        }
        robotState.value = RobotState.THINKING
        if (useSearch) statusText.value = "검색하는 중… (오늘 ${searchCountToday()}/${DAILY_SEARCH_LIMIT}번째)"
        else if (!statusText.value.startsWith("오늘 검색은")) statusText.value = "생각 중… (${voiceManager.chatModel})"
        val startedAt = System.currentTimeMillis()
        var spokeAny = false
        val history = memory.loadTurns()
        // 대답을 문장 단위로 받아 오는 대로 바로 읽는다(전체를 기다리지 않아 빠르다)
        voiceManager.beginStream()
        voiceManager.askGeminiStreaming(
            userSpeech, history, memory.loadProfile(),
            useSearch = useSearch,
            onSentence = { sentence ->
                runOnUiThread {
                    if (id != requestSeq) return@runOnUiThread
                    if (!spokeAny) {
                        spokeAny = true
                        val sec = (System.currentTimeMillis() - startedAt) / 100 / 10.0
                        statusText.value = "하리: $sentence (첫 대답 ${sec}초)"
                    } else {
                        statusText.value = "하리: $sentence"
                    }
                    voiceManager.enqueueSentence(sentence)
                }
            },
            onDone = { reply, error ->
                runOnUiThread {
                    if (id != requestSeq) return@runOnUiThread
                    if (error != null) {
                        // 오류 코드와 내용을 화면에 그대로 보여 주고 짧게 알린다
                        statusText.value = error
                        afterSpeakFace = RobotState.SAD
                        robotState.value = RobotState.SAD
                        if (!spokeAny) voiceManager.enqueueSentence("제미나이 연결에 문제가 있어요. 화면의 오류를 확인해 주세요.")
                    } else if (!reply.isNullOrBlank()) {
                        // 대화 차례를 저장해 다음에도 이어지게 한다
                        memory.addTurn("user", userSpeech)
                        memory.addTurn("model", reply)
                        maybeUpdateProfile()
                    }
                    voiceManager.endStream()
                    // 검색을 했으면 성공·실패와 오류 코드를 화면 아래에 남긴다
                    val note = voiceManager.lastSearchNote
                    if (useSearch && note.isNotBlank() && !statusText.value.contains(note)) {
                        statusText.value = "${statusText.value}\n$note"
                        searchNoteToShow = note
                    }
                    // 읽을 문장이 하나도 없었으면 생각하는 표정에서 빠져나온다
                    if (!spokeAny && error == null) {
                        statusText.value = "제미나이가 빈 대답을 보냈어요 (${voiceManager.chatModel})"
                        showBriefFace(RobotState.SAD, 1200)
                    }
                }
            }
        )
    }

    // 화면을 누르면: Soniox가 있으면 듣기를 켜고 끈다. 없으면 예전처럼 바로 명령을 듣는다
    private fun onFaceTapped() {
        val wasSleeping = robotState.value == RobotState.SLEEPING
        markActivity()
        if (sonioxApiKey.isNotBlank()) {
            setListening(wasSleeping || !listeningOn.value)
            return
        }
        if (wasSleeping) return
        if (robotState.value == RobotState.SPEAKING) {
            // 말하는 중에 누르면 말을 멈춘다
            voiceManager.stop()
            return
        }
        if (sonioxApiKey.isNotBlank()) startAwaitingCommand() else startCommandListening()
    }

    // 얼굴이 보일 때마다 호출: 한동안 없다가 나타나면 반가워한다
    private fun onFaceSeen() {
        val now = System.currentTimeMillis()
        val awayLong = lastFaceSeenAt == 0L || now - lastFaceSeenAt > 10_000
        lastFaceSeenAt = now
        if (awayLong && (robotState.value == RobotState.IDLE || robotState.value == RobotState.SLEEPING)) {
            lastActivityAt = now
            showBriefFace(RobotState.HAPPY, 1500)
        }
    }

    // 무언가 반응이 있었다고 기록하고, 자고 있었으면 깨운다
    private fun markActivity() {
        lastActivityAt = System.currentTimeMillis()
        if (robotState.value == RobotState.SLEEPING) {
            showBriefFace(RobotState.SURPRISED, 700)
            statusText.value = if (sonioxApiKey.isNotBlank()) "깼어요! 화면을 누르면 들어요" else "깼어요! 헤이 하리라고 불러 보세요"
        }
    }

    // 잠깐 어떤 표정을 보여 주고 평소 표정으로 돌아간다(그 사이 다른 상태가 되면 그대로 둔다)
    private fun showBriefFace(face: RobotState, durationMs: Long) {
        robotState.value = face
        reactionHandler.postDelayed({
            // 듣기가 켜져 있으면 듣는 표정으로, 아니면 평소 표정으로 돌아간다
            if (robotState.value == face) robotState.value = if (listeningOn.value) RobotState.LISTENING else RobotState.IDLE
        }, durationMs)
    }

    private fun startWakeWordListening() {
        if (!isActivityActive) return
        if (robotState.value == RobotState.SPEAKING || robotState.value == RobotState.THINKING) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) return

        isCommandMode = false
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            restartWakeWordWithDelay(1000)
        }
    }

    private fun startCommandListening() {
        isCommandMode = true
        robotState.value = RobotState.LISTENING
        statusText.value = "듣고 있어요, 말씀하세요"
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // 말을 시작하기까지와 문장 사이 침묵을 길게 허용한다
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 8000)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3000)
        }
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            isCommandMode = false
            robotState.value = RobotState.IDLE
        }
    }

    private fun stopListeningSafe() {
        mainHandler.removeCallbacksAndMessages(null)
        try { speechRecognizer?.cancel() } catch (_: Exception) {}
    }

    private fun restartWakeWordWithDelay(delayMs: Long) {
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed({ startWakeWordListening() }, delayMs)
    }

    private fun updateKeepScreenOn() {
        val status = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = status?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1
        val isCharging = plugged == BatteryManager.BATTERY_PLUGGED_AC ||
                         plugged == BatteryManager.BATTERY_PLUGGED_USB ||
                         plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS

        if (isCharging) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // 상태 표시줄과 작업표시줄을 숨겨 얼굴만 보이게 한다
    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        isActivityActive = true
        hideSystemBars()
        if (::motionSensor.isInitialized) motionSensor.start()
        if (sonioxApiKey.isNotBlank()) startSoniox() else startWakeWordListening()
        refreshLocation()
        lastActivityAt = System.currentTimeMillis()
        reactionHandler.removeCallbacks(sleepCheck)
        reactionHandler.postDelayed(sleepCheck, 15_000)
    }

    override fun onPause() {
        super.onPause()
        isActivityActive = false
        if (::motionSensor.isInitialized) motionSensor.stop()
        // 앱을 벗어나면 듣기도 꺼서 Soniox 요금이 나가지 않게 한다
        listeningOn.value = false
        sonioxStt?.stop()
        sonioxStt = null
        reactionHandler.removeCallbacksAndMessages(null)
        stopListeningSafe()
    }

    override fun onDestroy() {
        super.onDestroy()
        isActivityActive = false
        stopListeningSafe()
        unregisterReceiver(powerReceiver)
        toneGenerator?.release()
        voiceManager.shutdown()
        speechRecognizer?.destroy()
    }

    companion object {
        // 듣기를 켜 둔 채 말이 없으면 자동으로 끄는 시간
        private const val AUTO_OFF_MS = 60_000L
        // 하리가 생각하는 동안 이 시간 안에 이어서 한 말은 앞말과 합친다
        private const val MERGE_WINDOW_MS = 8_000L
        // 하루 검색 한도: 구글 무료 한도(2.5 모델 하루 500회, 3.x 모델 한 달 5,000회)보다 낮게 잡아 검색 요금이 나가지 않게 한다
        private const val DAILY_SEARCH_LIMIT = 100
        // 처음 설치했을 때 기본 지역(설정에서 바꿀 수 있다)
        private const val DEFAULT_REGION = "경상북도 구미시"
        // 이 시간 동안 아무 반응이 없으면 잠든다
        private const val SLEEP_AFTER_MS = 3 * 60 * 1000L
    }
}
