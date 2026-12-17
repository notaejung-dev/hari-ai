package com.example.haribot

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

// Soniox 음성 합성의 목소리 목록(Soniox 문서의 기본 목소리). 모든 목소리가 한국어를 읽을 수 있다고 문서에 적혀 있다
object SonioxVoices {
    class Voice(val id: String, val label: String)

    // 처음 설치했을 때 쓰는 목소리: 부드럽고 따뜻한 여성
    const val DEFAULT = "Mina"

    val all = listOf(
        Voice("Mina", "Mina · 여성, 부드럽고 따뜻함"),
        Voice("Maya", "Maya · 여성, 차분하고 또렷함"),
        Voice("Grace", "Grace · 여성, 잔잔하고 편안함"),
        Voice("Nina", "Nina · 여성, 밝고 친근함"),
        Voice("Emma", "Emma · 여성, 부드럽고 자연스러움"),
        Voice("Claire", "Claire · 여성, 단정하고 세련됨"),
        Voice("Lucia", "Lucia · 여성, 또렷하고 성숙함 (스페인 억양)"),
        Voice("Sofia", "Sofia · 여성, 밝고 친근함 (스페인 억양)"),
        Voice("Isla", "Isla · 여성, 활기차고 밝음 (영국 억양)"),
        Voice("Victoria", "Victoria · 여성, 우아함 (영국 억양)"),
        Voice("Ruby", "Ruby · 여성, 자신감 있고 활기참 (호주 억양)"),
        Voice("Elise", "Elise · 여성, 따뜻하고 다정함 (호주 억양)"),
        Voice("Priya", "Priya · 여성, 또렷하고 따뜻함 (인도 억양)"),
        Voice("Meera", "Meera · 여성, 단정하고 또렷함 (인도 억양)"),
        Voice("Daniel", "Daniel · 남성, 깊고 믿음직함"),
        Voice("Kenji", "Kenji · 남성, 차분하고 정확함"),
        Voice("Noah", "Noah · 남성, 젊고 경쾌함"),
        Voice("Jack", "Jack · 남성, 친근하고 자신감 있음"),
        Voice("Adrian", "Adrian · 남성, 낮고 전문적임"),
        Voice("Owen", "Owen · 남성, 담담하고 안정적임"),
        Voice("Rafael", "Rafael · 남성, 또렷하고 차분함 (스페인 억양)"),
        Voice("Mateo", "Mateo · 남성, 따뜻하고 젊음 (스페인 억양)"),
        Voice("Oliver", "Oliver · 남성, 차분하고 세련됨 (영국 억양)"),
        Voice("Arthur", "Arthur · 남성, 낮고 성숙함 (영국 억양)"),
        Voice("Cooper", "Cooper · 남성, 대담하고 편함 (호주 억양)"),
        Voice("Mason", "Mason · 남성, 느긋하고 자연스러움 (호주 억양)"),
        Voice("Arjun", "Arjun · 남성, 낮고 따뜻함 (인도 억양)"),
        Voice("Rohan", "Rohan · 남성, 활기차고 표현이 풍부함 (인도 억양)")
    )

    fun labelOf(id: String): String = all.firstOrNull { it.id == id }?.label ?: id
}

class GeminiVoiceManager(
    context: Context,
    // 화면 아래 상태 문구로 보낼 진단 메시지
    private val onTtsStatus: (String) -> Unit = {},
    // 말하기 시작(true)과 끝(false)을 알린다
    private val onSpeakingChanged: (Boolean) -> Unit
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    // 제미나이 API 키(대화용, 메인 화면에서 넣어 준다)
    @Volatile var apiKey: String = ""
    // Soniox API 키(음성 인식과 같은 키로 음성 합성도 한다)
    @Volatile var sonioxKey: String = ""
    // Soniox 목소리 이름(설정에서 고른다). 한 목소리로만 말한다
    @Volatile var sonioxVoice: String = SonioxVoices.DEFAULT
    // 입 모양용 소리 크기(0~1)
    @Volatile var onMouthLevel: (Float) -> Unit = {}
    // 음성 합성이 실패해서 말을 못 했을 때 알린다(시무룩한 표정 등)
    @Volatile var onSpeakFailed: () -> Unit = {}
    // 사용자가 사는 지역(설정에서 입력). 대답할 때 "여기"가 어디인지 알려 준다
    @Volatile var userRegion: String = ""
    // 태블릿 위치로 알아낸 지금 있는 곳(못 알아내면 빈 값 → 사는 지역을 쓴다)
    @Volatile var deviceLocation: String = ""

    // ---------- 모델 자동 선택 ----------
    @Volatile private var modelsForKey: String = ""
    @Volatile var chatModel: String = ModelPicker.DEFAULT_CHAT
        private set
    // 이 키로 쓸 수 있는 모델 이름들(검색 모델을 고를 때 쓴다)
    @Volatile private var availableModels: List<String> = emptyList()
    // 목록에는 있지만 이 키로는 404가 나 검색에 못 쓰는 모델(앱이 켜져 있는 동안 기억)
    private val blockedSearchModels = java.util.Collections.synchronizedSet(HashSet<String>())
    // 마지막 검색이 어떻게 됐는지 화면에 보여 줄 문구(검색 안 한 요청이면 빈 값)
    @Volatile var lastSearchNote: String = ""
        private set
    // Soniox 음성 합성 모델(키로 목록을 받아 가장 새 모델을 고른다)
    @Volatile private var sonioxModelForKey: String = ""
    @Volatile var sonioxTtsModel: String = DEFAULT_SONIOX_TTS
        private set

    // ---------- 말하기 대기열 ----------
    private class SpeechItem(val text: String, val audio: Future<PcmDecoder.Pcm?>, val gen: Int)
    private val queue = LinkedBlockingQueue<SpeechItem>()
    private val fetchPool = Executors.newFixedThreadPool(2)
    private val chatPool = Executors.newSingleThreadExecutor()
    private val generation = AtomicInteger(0)
    // 이 번호의 대답은 음성 합성이 실패해서 남은 문장도 건너뛴다
    @Volatile private var failedGen = -1
    @Volatile private var streamOpen = false
    @Volatile private var workerBusy = false
    @Volatile private var speaking = false
    @Volatile private var audioTrack: AudioTrack? = null

    init {
        // 대기열에서 문장을 하나씩 꺼내 읽는 일꾼 스레드
        Thread({ workerLoop() }, "hari-speech").apply { isDaemon = true }.start()
    }

    // ================= 말하기 =================

    // 글 전체를 말한다(지금 말하던 것은 멈춘다)
    fun speak(text: String) {
        beginStream()
        SentenceSplitter { enqueueSentence(it) }.apply { add(text); flush() }
        endStream()
    }

    // 스트리밍 대답을 받기 시작한다: 문장이 올 때마다 enqueueSentence로 넣는다
    fun beginStream() {
        interrupt()
        streamOpen = true
    }

    // 문장이 오는 대로 대기열에 넣는다(앞 문장을 읽는 동안 다음 문장 소리를 미리 만든다)
    fun enqueueSentence(sentence: String) {
        enqueue(sentence, generation.get())
    }

    // 스트리밍 대답이 끝났다
    fun endStream() {
        streamOpen = false
        finishIfIdle()
    }

    // 하던 말을 멈춘다
    fun stop() {
        interrupt()
        finishIfIdle()
    }

    // 문장을 대기열에 넣으면서 Soniox 음성을 미리 만들어 둔다
    private fun enqueue(sentence: String, gen: Int) {
        if (sentence.isBlank() || gen != generation.get()) return
        val future = fetchPool.submit<PcmDecoder.Pcm?> { fetchSonioxAudio(sentence) }
        queue.put(SpeechItem(sentence, future, gen))
    }

    // 지금까지 쌓인 말을 버리고 소리를 멈춘다
    private fun interrupt() {
        generation.incrementAndGet()
        streamOpen = false
        queue.clear()
        try { audioTrack?.pause(); audioTrack?.flush() } catch (_: Exception) {}
    }

    private fun setSpeaking(value: Boolean) {
        if (speaking == value) return
        speaking = value
        if (!value) onMouthLevel(0f)
        onSpeakingChanged(value)
    }

    // 읽을 것이 더 없으면 말하기 끝을 알린다
    @Synchronized private fun finishIfIdle() {
        if (!workerBusy && queue.isEmpty() && !streamOpen) setSpeaking(false)
    }

    private fun workerLoop() {
        while (true) {
            val item = try { queue.take() } catch (_: InterruptedException) { return }
            if (item.gen != generation.get() || item.gen == failedGen) {
                item.audio.cancel(true)
                finishIfIdle()
                continue
            }
            workerBusy = true
            var pcm = try { item.audio.get(20, TimeUnit.SECONDS) } catch (_: Exception) { null }
            // 한 번 실패하면 바로 한 번 더 받아 본다(잠깐의 네트워크 끊김 대비)
            if ((pcm == null || pcm.data.isEmpty()) && item.gen == generation.get()) {
                pcm = fetchSonioxAudio(item.text)
            }
            if (item.gen == generation.get()) {
                if (pcm != null && pcm.data.isNotEmpty()) {
                    setSpeaking(true)
                    playPcm(pcm, item.gen)
                } else {
                    // 다른 목소리로 바꾸지 않는다: 이 대답은 여기서 멈추고 화면으로만 알린다
                    failedGen = item.gen
                    queue.clear()
                    onSpeakFailed()
                }
            }
            workerBusy = false
            finishIfIdle()
        }
    }

    // Soniox가 쓸 수 있는 음성 합성 모델을 받아 가장 새 것을 고른다
    @Synchronized private fun ensureSonioxModel(key: String) {
        if (sonioxModelForKey == key) return
        try {
            val req = Request.Builder()
                .url("https://api.soniox.com/v1/tts-models")
                .header("Authorization", "Bearer $key")
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return
                val models = JSONObject(res.body?.string() ?: "").optJSONArray("models") ?: return
                val ids = ArrayList<String>()
                for (i in 0 until models.length()) {
                    val id = models.getJSONObject(i).optString("id")
                    if (id.startsWith("tts-rt-v")) ids.add(id)
                }
                // 이름 끝의 숫자가 가장 큰 모델(가장 새 모델)을 쓴다
                ids.maxByOrNull { it.removePrefix("tts-rt-v").toIntOrNull() ?: 0 }?.let { sonioxTtsModel = it }
                sonioxModelForKey = key
            }
        } catch (_: Exception) {
            // 목록을 못 받으면 기본 모델로 시도한다
        }
    }

    // Soniox 음성 합성으로 문장 하나의 소리를 받아 온다(실패하면 null, 화면에 이유를 표시)
    private fun fetchSonioxAudio(text: String): PcmDecoder.Pcm? {
        val key = sonioxKey
        if (key.isBlank()) {
            onTtsStatus("Soniox API 키가 없어서 말을 못 해요. 설정에서 넣어 주세요")
            return null
        }
        ensureSonioxModel(key)
        val body = JSONObject().apply {
            put("model", sonioxTtsModel)
            put("voice", sonioxVoice)
            put("language", "ko")
            put("audio_format", "pcm_s16le")
            put("sample_rate", SONIOX_SAMPLE_RATE)
            put("text", text)
        }
        val req = Request.Builder()
            .url("https://tts-rt.soniox.com/tts")
            .header("Authorization", "Bearer $key")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return try {
            client.newCall(req).execute().use { res ->
                val bytes = res.body?.bytes() ?: ByteArray(0)
                if (!res.isSuccessful) {
                    // 모델 이름이 바뀌었을 수 있으니 다음엔 목록을 새로 받는다
                    sonioxModelForKey = ""
                    onTtsStatus("Soniox 음성 실패 (${res.code} ${sonioxError(String(bytes))})")
                    null
                } else if (bytes.size < 2) {
                    onTtsStatus("Soniox 음성 응답에 소리가 없어요")
                    null
                } else {
                    // 16비트 PCM이라 바이트 수를 짝수로 맞춘다
                    PcmDecoder.Pcm(SONIOX_SAMPLE_RATE, if (bytes.size % 2 == 0) bytes else bytes.copyOf(bytes.size - 1))
                }
            }
        } catch (e: Exception) {
            onTtsStatus("Soniox 음성 연결 실패 (${e.javaClass.simpleName})")
            null
        }
    }

    // Soniox 오류 응답에서 사람이 읽을 메시지만 꺼낸다
    private fun sonioxError(raw: String): String = try {
        JSONObject(raw).optString("error_message").ifBlank { raw.take(90) }.take(90)
    } catch (_: Exception) {
        raw.take(90)
    }

    // PCM 소리를 조금씩 재생하면서 입 모양용 소리 크기를 알린다. 재생 못 하면 false
    private fun playPcm(pcm: PcmDecoder.Pcm, gen: Int): Boolean {
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(pcm.sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(
                    AudioTrack.getMinBufferSize(
                        pcm.sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
                    ) * 2
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            return false
        }
        audioTrack = track
        try {
            track.play()
            // 40ms 단위로 나눠 쓰면서 그 조각의 소리 크기를 입 모양에 전달한다
            val chunk = (pcm.sampleRate * 2 * 40 / 1000) and 0x7ffffffe
            var offset = 0
            while (offset < pcm.data.size && gen == generation.get()) {
                val len = minOf(chunk, pcm.data.size - offset)
                onMouthLevel(rmsLevel(pcm.data, offset, len))
                track.write(pcm.data, offset, len)
                offset += len
            }
            // 버퍼에 남은 소리가 다 나올 때까지 기다린다
            val totalFrames = pcm.data.size / 2
            val deadline = System.currentTimeMillis() + 3000
            while (gen == generation.get() && track.playbackHeadPosition < totalFrames &&
                System.currentTimeMillis() < deadline
            ) Thread.sleep(20)
        } catch (_: Exception) {
        } finally {
            onMouthLevel(0f)
            try { track.stop() } catch (_: Exception) {}
            track.release()
            if (audioTrack === track) audioTrack = null
        }
        return true
    }

    // 소리 조각의 크기를 0~1로 바꾼다
    private fun rmsLevel(data: ByteArray, offset: Int, len: Int): Float {
        var sum = 0.0
        var n = 0
        var i = offset
        while (i + 1 < offset + len) {
            val s = ((data[i + 1].toInt() shl 8) or (data[i].toInt() and 0xff)).toShort().toDouble()
            sum += s * s
            n++
            i += 2
        }
        if (n == 0) return 0f
        return (sqrt(sum / n) / 6000.0).toFloat().coerceIn(0f, 1f)
    }

    // ================= 제미나이 대화 =================

    // 이 API 키로 쓸 수 있는 모델 목록을 받아 대화용·음성용 모델을 고른다
    @Synchronized private fun ensureModels(key: String) {
        if (modelsForKey == key) return
        try {
            val req = Request.Builder()
                .url("$BASE/models?pageSize=1000")
                .header("x-goog-api-key", key)
                .build()
            client.newCall(req).execute().use { res ->
                val raw = res.body?.string() ?: ""
                if (!res.isSuccessful) {
                    onTtsStatus("제미나이 모델 목록 실패 (${res.code} ${errorMessage(raw)})")
                    return
                }
                val models = JSONObject(raw).optJSONArray("models") ?: JSONArray()
                val names = ArrayList<String>()
                for (i in 0 until models.length()) {
                    val m = models.getJSONObject(i)
                    val methods = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                    if (methods.contains("generateContent")) names.add(m.optString("name").removePrefix("models/"))
                }
                ModelPicker.pickChat(names)?.let { chatModel = it }
                availableModels = names
                modelsForKey = key
            }
        } catch (e: Exception) {
            onTtsStatus("제미나이 연결 실패 (${e.javaClass.simpleName})")
        }
    }

    private fun systemPrompt(profile: String, searching: Boolean = false) =
        "너는 테이블 위 태블릿에 사는 귀여운 AI 로봇 '하리'야. 차분하고 다정한 성인 여성의 말투로 대답해. " +
            "소리 내어 읽을 대답이니 보통 한두 문장으로 짧게, 첫 문장에 핵심을 말해. 목록·기호·이모지는 쓰지 마. " +
            "지난 대화에서 알게 된 사용자의 이름, 취향, 습관, 가족, 일정 같은 정보를 기억하고 자연스럽게 활용해줘. 모르는 건 아는 척하지 마." +
            // 날짜·시간·지역을 매번 알려 준다(제미나이는 스스로 지금 시각이나 위치를 모른다)
            "\n\n[지금] ${nowInKorea()} (한국 시간, 태블릿 시계 기준)" +
            // 예전 대화에 나온 시각을 지금 시각으로 착각하지 않게 한다
            "\n지난 대화에 나온 시각·날짜는 그때 기준이야. 지금 시각·날짜·요일은 반드시 위 [지금]만 보고 말해." +
            placeLine() +
            (if (searching) "\n구글 검색 결과를 바탕으로, 꼭 필요한 내용만 한두 문장으로 말해. 숫자는 출처의 값 그대로 말해."
            else "\n날씨·뉴스·교통처럼 실시간 정보는 직접 확인할 수 없으니, 지어내지 말고 확인할 수 없다고 짧게 말해.") +
            if (profile.isNotBlank()) "\n\n[사용자에 대해 알고 있는 것]\n$profile" else ""

    // 지금 있는 곳: 태블릿 위치를 먼저, 못 알아냈으면 설정의 사는 지역을 쓴다
    private fun placeLine(): String {
        val here = deviceLocation.ifBlank { userRegion }
        if (here.isBlank()) return ""
        val src = if (deviceLocation.isNotBlank()) "태블릿 위치 기준" else "사용자가 정한 사는 지역"
        return "\n[지금 있는 곳] $here ($src). '여기', '우리 동네'는 이 지역을 말해."
    }

    // 한국 시간 기준 지금 날짜·요일·시각(예: 2026년 12월 17일 목요일 오후 8시 28분)
    private fun nowInKorea(): String {
        val fmt = java.text.SimpleDateFormat("yyyy년 M월 d일 EEEE a h시 m분", java.util.Locale.KOREAN)
        fmt.timeZone = java.util.TimeZone.getTimeZone("Asia/Seoul")
        return fmt.format(java.util.Date())
    }

    // 지난 대화와 이번 질문을 제미나이 형식으로 묶는다
    private fun buildContents(history: JSONArray, userMessage: String): JSONArray {
        val contents = JSONArray()
        for (i in 0 until history.length()) {
            val turn = history.getJSONObject(i)
            contents.put(JSONObject().apply {
                put("role", if (turn.optString("role") == "model") "model" else "user")
                put("parts", JSONArray().put(JSONObject().put("text", turn.optString("text"))))
            })
        }
        contents.put(JSONObject().apply {
            put("role", "user")
            put("parts", JSONArray().put(JSONObject().put("text", userMessage)))
        })
        return contents
    }

    /**
     * 제미나이에 질문하고 대답을 조금씩(스트리밍) 받는다.
     * onSentence: 문장이 완성될 때마다 호출(바로 읽기 시작할 수 있게)
     * onDone: 끝나면 전체 대답, 실패하면 오류 문구를 준다
     */
    fun askGeminiStreaming(
        userMessage: String,
        history: JSONArray,
        profile: String,
        // true면 구글 검색 연동(무료 한도가 있는 모델로)으로 실시간 정보를 찾아 답한다
        useSearch: Boolean = false,
        onSentence: (String) -> Unit,
        onDone: (reply: String?, error: String?) -> Unit
    ) {
        val key = apiKey
        if (key.isBlank()) {
            onDone(null, "제미나이 API 키가 없어요. 설정에서 넣어 주세요")
            return
        }
        chatPool.execute {
            ensureModels(key)
            var searching = useSearch
            lastSearchNote = ""
            // 검색이 실제로 몇 번 일어났고 출처가 몇 개였는지 센다
            var searchQueries = 0
            var searchSources = 0
            // 검색할 때는 검색을 붙이고, 실패하면 검색 없이 다시 만든다
            fun makeBody() = JSONObject().apply {
                put("systemInstruction", JSONObject().put(
                    "parts", JSONArray().put(JSONObject().put("text", systemPrompt(profile, searching)))
                ))
                put("contents", buildContents(history, userMessage))
                if (searching) put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
            }
            for (attempt in 0..2) {
                val full = StringBuilder()
                val splitter = SentenceSplitter { onSentence(it) }
                val model = if (searching) searchModel() else chatModel
                try {
                    client.newCall(post("$model:streamGenerateContent?alt=sse", key, makeBody())).execute().use { res ->
                        if (!res.isSuccessful) {
                            val raw = res.body?.string() ?: ""
                            if (searching) {
                                if (res.code == 404 && model != chatModel) {
                                    // 2.5 모델이 목록에는 있어도 이 키로는 못 쓰는 경우: 대화 모델로 다시 검색한다
                                    blockedSearchModels.add(model)
                                    onTtsStatus("검색 모델 $model 못 씀(404) → $chatModel 로 다시 검색")
                                    return@use
                                }
                                // 검색이 안 되면(한도·등급 제한 등) 검색 없이 평소처럼 답한다. 오류 내용을 그대로 남긴다
                                lastSearchNote = "검색 실패 ${res.code} ($model): ${errorMessage(raw).take(120)} → 검색 없이 대답"
                                onTtsStatus(lastSearchNote)
                                searching = false
                                return@use
                            }
                            if (res.code == 404 && attempt < 2) {
                                // 모델이 바뀌었을 수 있으니 목록을 새로 받아 한 번 더 시도한다
                                modelsForKey = ""
                                ensureModels(key)
                                return@use
                            }
                            onDone(null, "제미나이 오류 ${res.code}: ${errorMessage(raw)} (모델 $chatModel)")
                            return@execute
                        }
                        // "data: {...}" 줄마다 대답 조각이 온다
                        val source = res.body!!.source()
                        while (!source.exhausted()) {
                            val line = source.readUtf8Line() ?: break
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (searching) {
                                val (q, src) = extractGrounding(data)
                                searchQueries = maxOf(searchQueries, q)
                                searchSources = maxOf(searchSources, src)
                            }
                            val text = extractText(data)
                            if (text.isNotEmpty()) {
                                full.append(text)
                                splitter.add(text)
                            }
                        }
                        splitter.flush()
                        if (searching) {
                            // 제미나이가 검색을 했는지(검색어·출처 수) 화면에 남긴다
                            lastSearchNote = if (searchQueries > 0 || searchSources > 0)
                                "검색 성공 (검색어 ${searchQueries}개, 출처 ${searchSources}개, $model)"
                            else "검색 요청은 했지만 제미나이가 검색하지 않고 답했어요 ($model)"
                        }
                        if (full.isBlank()) onDone(null, "제미나이가 빈 대답을 보냈어요 (모델 $model)")
                        else onDone(full.toString().trim(), null)
                        return@execute
                    }
                } catch (e: Exception) {
                    if (full.isNotBlank()) {
                        splitter.flush()
                        onDone(full.toString().trim(), null)
                    } else {
                        onDone(null, "제미나이 연결 실패 (${e.javaClass.simpleName})")
                    }
                    return@execute
                }
            }
            onDone(null, "제미나이 오류: 쓸 수 있는 대화 모델을 찾지 못했어요 (모델 $chatModel)")
        }
    }

    // 검색에 쓸 모델: 무료 등급에서 검색이 무료인 2.5 계열을 이 키가 쓸 수 있으면 그것을 쓴다.
    // 구글이 2.5 모델을 예전 사용자에게만 열어 두어(새 키는 404), 못 쓰면 대화 모델로 검색한다.
    // 대화 모델(3.x)은 무료 등급에서는 검색이 안 되어 오류가 나고, 결제 연결된 키에서는 한 달 5,000번까지 검색이 무료다.
    private fun searchModel(): String =
        listOf(SEARCH_MODEL, "gemini-2.5-flash")
            .firstOrNull { it in availableModels && it !in blockedSearchModels } ?: chatModel

    // 응답 JSON에서 검색 흔적(검색어 수, 출처 수)을 꺼낸다
    private fun extractGrounding(json: String): Pair<Int, Int> = try {
        val meta = JSONObject(json).optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("groundingMetadata")
        if (meta == null) 0 to 0
        else (meta.optJSONArray("webSearchQueries")?.length() ?: 0) to
            (meta.optJSONArray("groundingChunks")?.length() ?: 0)
    } catch (_: Exception) {
        0 to 0
    }

    // 설정의 "연결 확인"에서 검색이 되는지 한 번 시험한다(구글 무료 검색 한도를 1회 쓴다)
    private fun searchTestLine(key: String): String {
        val model = searchModel()
        val (code, line) = trySearch(key, model)
        // 2.5 모델이 404면 막아 두고 대화 모델로 한 번 더 시험한다
        if (code == 404 && model != chatModel) {
            blockedSearchModels.add(model)
            return line + " / " + trySearch(key, chatModel).second
        }
        return line
    }

    // 모델 하나로 검색을 시험한다. (응답 코드, 화면에 보일 문구)
    private fun trySearch(key: String, model: String): Pair<Int, String> {
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", "오늘 서울 날씨를 한 문장으로 알려줘.")))
            }))
            put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        }
        return try {
            client.newCall(post("$model:generateContent", key, body)).execute().use { res ->
                val raw = res.body?.string() ?: ""
                if (!res.isSuccessful) res.code to "검색 실패($model: ${res.code} ${errorMessage(raw).take(120)})"
                else {
                    val (q, src) = extractGrounding(raw)
                    res.code to (if (q > 0 || src > 0) "검색 정상($model, 출처 ${src}개)"
                    else "검색 응답은 왔지만 검색 흔적이 없어요($model)")
                }
            }
        } catch (e: Exception) {
            -1 to "검색 연결 실패($model, ${e.javaClass.simpleName})"
        }
    }

    // 연결 확인에 보일 모델 목록: 이 키로 쓸 수 있는 gemini 대화 모델 이름(소리·그림 전용 제외)
    private fun modelListLine(): String {
        val names = availableModels.filter { n ->
            n.startsWith("gemini-") && listOf("tts", "image", "audio", "live", "embedding", "native")
                .none { n.contains(it) }
        }
        if (names.isEmpty()) return "모델 목록 없음"
        val shown = names.take(12).joinToString(", ")
        return "모델 ${names.size}개: $shown" + if (names.size > 12) " 외" else ""
    }

    // 응답 JSON에서 글(생각 과정 제외)만 꺼낸다
    private fun extractText(json: String): String {
        return try {
            val parts = JSONObject(json).optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (!p.optBoolean("thought")) sb.append(p.optString("text"))
            }
            sb.toString()
        } catch (_: Exception) {
            ""
        }
    }

    // 짧은 질문을 한 번에 받는 요청(연결 확인·프로필 요약용). 결과 글 또는 오류 문구
    private fun generateOnce(key: String, prompt: String): Pair<String?, String?> {
        ensureModels(key)
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().apply {
            put("role", "user")
            put("parts", JSONArray().put(JSONObject().put("text", prompt)))
        }))
        return try {
            client.newCall(post("$chatModel:generateContent", key, body)).execute().use { res ->
                val raw = res.body?.string() ?: ""
                if (!res.isSuccessful) {
                    null to "${res.code} ${errorMessage(raw)}"
                } else {
                    val text = extractText(raw).trim()
                    if (text.isEmpty()) null to "빈 대답" else text to null
                }
            }
        } catch (e: Exception) {
            null to "연결 실패 (${e.javaClass.simpleName})"
        }
    }

    // 설정의 "연결 확인": 제미나이 대화와 Soniox 음성 합성을 각각 시험해 결과를 알려 준다
    fun testConnection(onResult: (String) -> Unit) {
        val key = apiKey
        chatPool.execute {
            modelsForKey = ""
            sonioxModelForKey = ""
            val chatLine = if (key.isBlank()) {
                "대화 실패(제미나이 API 키가 비어 있어요)"
            } else {
                val start = System.currentTimeMillis()
                val (reply, err) = generateOnce(key, "'네'라고만 대답해.")
                val chatMs = System.currentTimeMillis() - start
                if (reply != null) "대화 정상($chatModel, ${chatMs}ms)" else "대화 실패($chatModel: $err)"
            }
            val ttsStart = System.currentTimeMillis()
            val pcm = fetchSonioxAudio("연결 확인이에요.")
            val ttsMs = System.currentTimeMillis() - ttsStart
            val ttsLine = if (pcm != null) "음성 정상(Soniox $sonioxTtsModel · $sonioxVoice, ${ttsMs}ms)" else "음성 실패(Soniox $sonioxTtsModel)"
            // 검색도 되는지 함께 시험한다
            val searchLine = if (key.isBlank()) "" else " / " + searchTestLine(key) + " / " + modelListLine()
            onResult("$chatLine / $ttsLine$searchLine")
        }
    }

    // 최근 대화에서 중요한 사실만 뽑아 사용자 프로필을 새로 요약한다
    fun updateProfile(apiKey: String, currentProfile: String, history: JSONArray, onResult: (String) -> Unit) {
        if (apiKey.isBlank()) return
        val transcript = StringBuilder()
        for (i in 0 until history.length()) {
            val turn = history.getJSONObject(i)
            val who = if (turn.optString("role") == "user") "사용자" else "하리"
            transcript.append("$who: ${turn.optString("text")}\n")
        }
        val prompt = "아래는 사용자와 AI 로봇 하리의 대화야. 사용자를 이해하는 데 중요한 사실만 골라 짧은 항목 목록으로 요약해줘. " +
            "이름, 가족, 직업, 취향, 습관, 자주 하는 일, 중요한 일정처럼 오래 기억할 가치가 있는 것만 적고, 일회성 잡담은 빼줘. " +
            "기존 프로필이 있으면 합쳐서 중복 없이 정리해줘. 설명 없이 항목 목록만 출력해줘.\n\n" +
            "[기존 프로필]\n$currentProfile\n\n[최근 대화]\n$transcript"
        chatPool.execute {
            val (profile, _) = generateOnce(apiKey, prompt)
            if (!profile.isNullOrBlank()) onResult(profile.trim())
        }
    }

    // ================= 공통 =================

    // API 키는 주소에 넣지 않고 헤더로 보낸다
    private fun post(path: String, key: String, body: JSONObject): Request =
        Request.Builder()
            .url("$BASE/models/$path")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

    // 오류 응답에서 사람이 읽을 메시지만 꺼낸다
    private fun errorMessage(raw: String): String = try {
        JSONObject(raw).optJSONObject("error")?.optString("message")?.take(90) ?: raw.take(90)
    } catch (_: Exception) {
        raw.take(90)
    }

    fun shutdown() {
        interrupt()
        fetchPool.shutdownNow()
        chatPool.shutdownNow()
    }

    companion object {
        private const val BASE = "https://generativelanguage.googleapis.com/v1beta"
        // 구글 검색 연동에 쓰는 모델: 무료 등급에서 검색이 하루 500회까지 무료인 모델(2026-12 요금표)
        const val SEARCH_MODEL = "gemini-2.5-flash-lite"
        // Soniox 음성 합성 기본 모델(키로 받은 목록이 있으면 그중 가장 새 모델을 쓴다)
        private const val DEFAULT_SONIOX_TTS = "tts-rt-v2"
        // 받아 올 소리의 표본 빈도(Hz)
        private const val SONIOX_SAMPLE_RATE = 24000
    }
}
