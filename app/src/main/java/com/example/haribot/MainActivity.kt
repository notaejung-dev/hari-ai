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
    private lateinit var calendarManager: GoogleCalendarManager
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
        calendarManager = GoogleCalendarManager(this)

        val permissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { perms ->
            if (perms[Manifest.permission.CAMERA] == true) faceTracker.start()
            if (perms[Manifest.permission.RECORD_AUDIO] == true) startWakeWordListening()
        }

        voiceManager = GeminiVoiceManager(this, onTtsStatus = { message ->
            runOnUiThread { statusText.value = message }
        }) { isSpeaking ->
            runOnUiThread {
                if (isSpeaking) {
                    robotState.value = RobotState.SPEAKING
                    stopListeningSafe()
                    sonioxStt?.stop()
                } else if (sonioxApiKey.isNotBlank()) {
                    robotState.value = RobotState.IDLE
                    mainHandler.postDelayed({ startSoniox() }, 300)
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

        faceTracker = FaceTracker(this, this) { x, y ->
            runOnUiThread {
                eyeX.value = x
                eyeY.value = y
            }
        }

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

        val needed = arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        if (needed.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) {
            faceTracker.start()
            startWakeWordListening()
        } else {
            permissionLauncher.launch(needed)
        }

        setContent {
            var showSettings by remember { mutableStateOf(false) }
            var apiKeyInput by remember { mutableStateOf(currentApiKey) }
            var sonioxKeyInput by remember { mutableStateOf(sonioxApiKey) }
            var selectedVoice by remember {
                mutableStateOf(runCatching { VoicePreset.valueOf(prefs.getString("voice", VoicePreset.CALM_WOMAN.name)!!) }.getOrDefault(VoicePreset.CALM_WOMAN))
            }

            Box(modifier = Modifier.fillMaxSize()) {
                RobotFaceScreen(
                    state = robotState.value,
                    eyeTargetX = eyeX.value,
                    eyeTargetY = eyeY.value,
                    tiltDegrees = tiltDegrees.value,
                    onFaceTap = { startCommandListening() }
                )

                Text(
                    text = statusText.value,
                    color = Color(0x99FFFFFF),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp)
                )

                TextButton(
                    onClick = { showSettings = true },
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
                ) {
                    Text("설정", color = Color(0x66FFFFFF))
                }

                if (showSettings) {
                    AlertDialog(
                        onDismissRequest = { showSettings = false },
                        title = { Text("하리 설정") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                OutlinedTextField(
                                    value = apiKeyInput,
                                    onValueChange = { apiKeyInput = it },
                                    label = { Text("Gemini API 키") },
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = sonioxKeyInput,
                                    onValueChange = { sonioxKeyInput = it },
                                    label = { Text("Soniox API 키 (음성 인식)") },
                                    singleLine = true
                                )
                                TextButton(onClick = {
                                    voiceManager.speak("안녕하세요, 하리예요. 제 목소리가 들리시나요?")
                                }) {
                                    Text("목소리 테스트")
                                }
                                TextButton(onClick = {
                                    calendarManager.connect { _, message ->
                                        runOnUiThread { voiceManager.speak(message) }
                                    }
                                }) {
                                    Text("구글 캘린더 연결")
                                }
                                TextButton(onClick = { memory.clear() }) {
                                    Text("대화 기억 지우기")
                                }
                                Text("목소리 선택", style = MaterialTheme.typography.labelLarge)
                                VoicePreset.values().forEach { preset ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        RadioButton(
                                            selected = selectedVoice == preset,
                                            onClick = { selectedVoice = preset }
                                        )
                                        Text(preset.label)
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            Button(onClick = {
                                currentApiKey = apiKeyInput.trim()
                                voiceManager.apiKey = currentApiKey
                                sonioxApiKey = sonioxKeyInput.trim()
                                prefs.edit().putString("soniox_key", sonioxApiKey).apply()
                                if (sonioxApiKey.isNotBlank()) startSoniox()
                                prefs.edit()
                                    .putString("gemini_key", currentApiKey)
                                    .putString("voice", selectedVoice.name)
                                    .apply()
                                voiceManager.applyVoicePreset(selectedVoice)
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
                    val normalized = heard.replace(" ", "")
                    val wakeWords = listOf("헤이하리", "해이하리", "에이하리", "하리야")
                    val matchedWake = wakeWords.firstOrNull { normalized.contains(it) }

                    if (matchedWake != null) {
                        val afterWake = heard
                            .replace("헤이 하리", "")
                            .replace("헤이하리", "")
                            .replace("하리야", "")
                            .trim()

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
        robotState.value = RobotState.DIZZY
        toneGenerator?.startTone(ToneGenerator.TONE_PROP_NACK, 350)
        val phrases = listOf("어지러워요, 살살 흔들어 주세요.", "우와, 빙글빙글 돌아요.", "깜짝이야, 어지러워요.")
        mainHandler.postDelayed({ voiceManager.speak(phrases.random()) }, 380)
    }

    // 갑자기 빠르게 돌리면 놀란 소리로 반응한다
    private fun reactToSpin() {
        if (robotState.value == RobotState.SPEAKING || robotState.value == RobotState.THINKING) return
        robotState.value = RobotState.DIZZY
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

    // "12월 24일 오후 2시에 백화점 가기 등록해줘" 같은 말을 해석해 캘린더에 넣는다
    private fun tryRegisterCalendarEvent(speech: String): Boolean {
        if (!speech.contains("등록") && !speech.contains("일정")) return false
        val pattern = Regex("""(\d{1,2})월\s*(\d{1,2})일\s*(오전|오후)?\s*(\d{1,2})시(?:\s*(\d{1,2})분)?(?:에|로)?\s*(.+?)\s*(등록|일정)""")
        val match = pattern.find(speech) ?: return false
        val month = match.groupValues[1].toInt()
        val day = match.groupValues[2].toInt()
        var hour = match.groupValues[4].toInt()
        if (match.groupValues[3] == "오후" && hour < 12) hour += 12
        if (match.groupValues[3] == "오전" && hour == 12) hour = 0
        val minute = match.groupValues[5].toIntOrNull() ?: 0
        val title = match.groupValues[6].trim().removeSuffix("해줘").trim()
        if (title.isBlank()) return false

        val calendar = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Seoul"))
        calendar.set(java.util.Calendar.MONTH, month - 1)
        calendar.set(java.util.Calendar.DAY_OF_MONTH, day)
        calendar.set(java.util.Calendar.HOUR_OF_DAY, hour)
        calendar.set(java.util.Calendar.MINUTE, minute)
        calendar.set(java.util.Calendar.SECOND, 0)
        // 이미 지난 날짜면 내년으로 잡는다
        if (calendar.timeInMillis < System.currentTimeMillis()) {
            calendar.add(java.util.Calendar.YEAR, 1)
        }
        robotState.value = RobotState.THINKING
        calendarManager.insertEvent(title, calendar.timeInMillis) { _, message ->
            runOnUiThread { voiceManager.speak(message) }
        }
        return true
    }

    // 구글 권한 화면에서 돌아온 결과를 캘린더 관리자에게 넘긴다
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (::calendarManager.isInitialized) {
            calendarManager.onActivityResult(requestCode, resultCode, data)
        }
    }

    // Soniox 음성 인식을 시작한다(키가 있을 때만)
    private fun startSoniox() {
        if (sonioxApiKey.isBlank() || !isActivityActive) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) return
        sonioxStt?.stop()
        sonioxStt = SonioxSttManager(
            apiKey = sonioxApiKey,
            onPartial = { partial ->
                runOnUiThread { statusText.value = "듣는 중: $partial" }
            },
            onUtterance = { utterance ->
                runOnUiThread { handleUtterance(utterance) }
            },
            onStatus = { message ->
                runOnUiThread { statusText.value = message }
            }
        )
        sonioxStt?.start()
    }

    // Soniox가 인식한 한 문장을 처리한다
    private fun handleUtterance(utterance: String) {
        statusText.value = "들은 말: $utterance"
        if (awaitingCommand) {
            awaitingCommand = false
            processUserCommand(utterance)
            return
        }
        val normalized = utterance.replace(" ", "")
        val wakeWords = listOf("헤이하리", "해이하리", "에이하리", "하리야")
        val matched = wakeWords.firstOrNull { normalized.contains(it) }
        if (matched != null) {
            val afterWake = utterance
                .replace("헤이 하리", "").replace("헤이하리", "")
                .replace("하리야", "").trim()
            if (afterWake.length >= 2) {
                processUserCommand(afterWake)
            } else {
                toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
                robotState.value = RobotState.LISTENING
                statusText.value = "네, 말씀하세요"
                awaitingCommand = true
            }
        }
    }

    private fun processUserCommand(userSpeech: String) {
        if (MediaCommandHandler.handleCommand(this, userSpeech)) {
            voiceManager.speak("네, 바로 재생할게요.")
        } else {
            robotState.value = RobotState.THINKING
            val history = memory.loadTurns()
            voiceManager.askGemini(currentApiKey, userSpeech, history, memory.loadProfile()) { reply ->
                // 대화 차례를 저장해 다음에도 이어지게 한다
                memory.addTurn("user", userSpeech)
                memory.addTurn("model", reply)
                maybeUpdateProfile()
                runOnUiThread { voiceManager.speak(reply) }
            }
        }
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
    }

    override fun onPause() {
        super.onPause()
        isActivityActive = false
        if (::motionSensor.isInitialized) motionSensor.stop()
        sonioxStt?.stop()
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
}
