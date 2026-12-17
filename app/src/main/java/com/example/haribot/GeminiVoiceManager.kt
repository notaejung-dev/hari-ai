package com.example.haribot

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

enum class VoicePreset(val label: String, val pitch: Float, val speed: Float, val geminiVoice: String) {
    CALM_WOMAN("차분한 성인 여성", 1.0f, 0.92f, "Kore"),
    BRIGHT_GIRL("밝고 부드러운 여성", 1.38f, 1.05f, "Aoede"),
    GENTLE_MAN("차분한 성인 남성", 0.72f, 0.95f, "Charon"),
    PLAYFUL_BOY("활기찬 젊은 남성", 1.18f, 1.08f, "Puck")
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
    private var tts: TextToSpeech? = null
    private var currentPreset = VoicePreset.CALM_WOMAN
    // 제미나이 API 키(메인 화면에서 넣어 준다)
    @Volatile var apiKey: String = ""
    // 입 모양용 소리 크기(0~1). -1이면 크기를 모르는 기기 음성이라 입을 일정하게 움직인다
    @Volatile var onMouthLevel: (Float) -> Unit = {}

    // ---------- 모델 자동 선택 ----------
    @Volatile private var modelsForKey: String = ""
    @Volatile var chatModel: String = ModelPicker.DEFAULT_CHAT
        private set
    @Volatile var ttsModel: String = ModelPicker.DEFAULT_TTS
        private set

    // ---------- 말하기 대기열 ----------
    private class SpeechItem(val text: String, val audio: Future<PcmDecoder.Pcm?>, val gen: Int)
    private val queue = LinkedBlockingQueue<SpeechItem>()
    private val fetchPool = Executors.newFixedThreadPool(2)
    private val chatPool = Executors.newSingleThreadExecutor()
    private val generation = AtomicInteger(0)
    @Volatile private var streamOpen = false
    @Volatile private var workerBusy = false
    @Volatile private var speaking = false
    @Volatile private var audioTrack: AudioTrack? = null
    @Volatile private var deviceLatch: CountDownLatch? = null
    @Volatile private var ttsReady = false
    // 제미나이 음성이 실패하면 1분 동안은 기기 음성만 써서 기다리는 시간을 줄인다
    @Volatile private var geminiTtsFailUntil = 0L

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val langResult = tts?.setLanguage(Locale.KOREAN)
                if (langResult == TextToSpeech.LANG_MISSING_DATA ||
                    langResult == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    onTtsStatus("한국어 음성이 없어요. 설정에서 음성 데이터를 설치해 주세요")
                }
                applyVoicePreset(currentPreset)
                // 기기 음성이 끝나면 기다리던 일꾼 스레드를 깨운다
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { deviceLatch?.countDown() }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { deviceLatch?.countDown() }
                })
                ttsReady = true
                // 준비되면 인사해서 목소리가 나오는지 바로 알 수 있게 한다
                speak("안녕하세요, 하리예요. 헤이 하리라고 불러 보세요.")
            } else {
                onTtsStatus("기기 음성 합성 초기화에 실패했어요")
            }
        }
        // 대기열에서 문장을 하나씩 꺼내 읽는 일꾼 스레드
        Thread({ workerLoop() }, "hari-speech").apply { isDaemon = true }.start()
    }

    fun applyVoicePreset(preset: VoicePreset) {
        currentPreset = preset
        tts?.setPitch(preset.pitch)
        tts?.setSpeechRate(preset.speed)
    }

    // ================= 말하기 =================

    // 글 전체를 말한다(지금 말하던 것은 멈춘다)
    fun speak(text: String) {
        interrupt()
        val gen = generation.get()
        SentenceSplitter { enqueue(it, gen) }.apply { add(text); flush() }
        finishIfIdle()
    }

    // 스트리밍 대답을 받기 시작한다: 문장이 올 때마다 enqueueSentence로 넣는다
    fun beginStream() {
        interrupt()
        streamOpen = true
    }

    fun enqueueSentence(sentence: String) = enqueue(sentence, generation.get())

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

    // 문장을 대기열에 넣으면서 제미나이 음성을 미리 만들어 둔다(앞 문장을 읽는 동안 다음 문장 준비)
    private fun enqueue(sentence: String, gen: Int) {
        if (sentence.isBlank() || gen != generation.get()) return
        val future = fetchPool.submit<PcmDecoder.Pcm?> { fetchGeminiAudio(sentence) }
        queue.put(SpeechItem(sentence, future, gen))
    }

    // 지금까지 쌓인 말을 버리고 소리를 멈춘다
    private fun interrupt() {
        generation.incrementAndGet()
        streamOpen = false
        queue.clear()
        try { audioTrack?.pause(); audioTrack?.flush() } catch (_: Exception) {}
        try { tts?.stop() } catch (_: Exception) {}
        deviceLatch?.countDown()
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
            if (item.gen != generation.get()) { finishIfIdle(); continue }
            workerBusy = true
            setSpeaking(true)
            val pcm = try { item.audio.get(15, TimeUnit.SECONDS) } catch (_: Exception) { null }
            if (item.gen == generation.get()) {
                val played = pcm != null && pcm.data.isNotEmpty() && playPcm(pcm, item.gen)
                if (!played) speakWithDevice(item.text, item.gen)
            }
            workerBusy = false
            finishIfIdle()
        }
    }

    // 제미나이 음성 합성으로 문장 하나의 소리를 받아 온다(실패하면 null → 기기 음성)
    private fun fetchGeminiAudio(text: String): PcmDecoder.Pcm? {
        val key = apiKey
        if (key.isBlank() || System.currentTimeMillis() < geminiTtsFailUntil) return null
        ensureModels(key)
        for (attempt in 0..1) {
            val body = JSONObject().apply {
                // 3.8 TTS는 받은 글을 그대로 읽으므로 지시문 없이 문장만 보낸다
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", text)))
                }))
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
                    put("speechConfig", JSONObject().put("voiceConfig", JSONObject().put(
                        "prebuiltVoiceConfig", JSONObject().put("voiceName", currentPreset.geminiVoice)
                    )))
                })
            }
            try {
                client.newCall(post("$ttsModel:generateContent", key, body)).execute().use { res ->
                    val raw = res.body?.string() ?: ""
                    if (!res.isSuccessful) {
                        // 모델이 없어졌으면 목록을 새로 받아 한 번 더 시도한다
                        if (res.code == 404 && attempt == 0) {
                            modelsForKey = ""
                            ensureModels(key)
                        } else {
                            onTtsStatus("제미나이 음성 실패 (${res.code} ${errorMessage(raw)}), 기기 음성으로 말해요")
                            geminiTtsFailUntil = System.currentTimeMillis() + 60_000
                            return null
                        }
                    } else {
                        val parts = JSONObject(raw).getJSONArray("candidates").getJSONObject(0)
                            .getJSONObject("content").getJSONArray("parts")
                        for (i in 0 until parts.length()) {
                            val inline = parts.getJSONObject(i).optJSONObject("inlineData") ?: continue
                            val bytes = Base64.decode(inline.getString("data"), Base64.DEFAULT)
                            return PcmDecoder.decode(bytes, inline.optString("mimeType"))
                        }
                        onTtsStatus("제미나이 음성 응답에 소리가 없어요, 기기 음성으로 말해요")
                        return null
                    }
                }
            } catch (e: Exception) {
                onTtsStatus("제미나이 음성 연결 실패 (${e.javaClass.simpleName}), 기기 음성으로 말해요")
                return null
            }
        }
        return null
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

    // 기기(삼성) 음성으로 말하고 끝날 때까지 기다린다
    private fun speakWithDevice(text: String, gen: Int) {
        if (text.isBlank() || !ttsReady || gen != generation.get()) return
        val latch = CountDownLatch(1)
        deviceLatch = latch
        onMouthLevel(-1f)
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "hari_${gen}_${System.nanoTime()}")
        // 글자 수에 맞춰 넉넉히 기다린다
        latch.await(4000L + text.length * 250L, TimeUnit.MILLISECONDS)
        onMouthLevel(0f)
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
                ModelPicker.pickTts(names)?.let { ttsModel = it }
                modelsForKey = key
            }
        } catch (e: Exception) {
            onTtsStatus("제미나이 연결 실패 (${e.javaClass.simpleName})")
        }
    }

    private fun systemPrompt(profile: String) =
        "너는 테이블 위 태블릿에 사는 귀여운 AI 로봇 '하리'야. 차분하고 다정한 성인 여성의 말투로 대답해. " +
            "소리 내어 읽을 대답이니 보통 한두 문장으로 짧게, 첫 문장에 핵심을 말해. 목록·기호·이모지는 쓰지 마. " +
            "지난 대화에서 알게 된 사용자의 이름, 취향, 습관, 가족, 일정 같은 정보를 기억하고 자연스럽게 활용해줘. 모르는 건 아는 척하지 마." +
            if (profile.isNotBlank()) "\n\n[사용자에 대해 알고 있는 것]\n$profile" else ""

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
            val body = JSONObject().apply {
                put("systemInstruction", JSONObject().put(
                    "parts", JSONArray().put(JSONObject().put("text", systemPrompt(profile)))
                ))
                put("contents", buildContents(history, userMessage))
            }
            for (attempt in 0..1) {
                val full = StringBuilder()
                val splitter = SentenceSplitter { onSentence(it) }
                try {
                    client.newCall(post("$chatModel:streamGenerateContent?alt=sse", key, body)).execute().use { res ->
                        if (!res.isSuccessful) {
                            val raw = res.body?.string() ?: ""
                            if (res.code == 404 && attempt == 0) {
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
                            val text = extractText(line.removePrefix("data:").trim())
                            if (text.isNotEmpty()) {
                                full.append(text)
                                splitter.add(text)
                            }
                        }
                        splitter.flush()
                        if (full.isBlank()) onDone(null, "제미나이가 빈 대답을 보냈어요 (모델 $chatModel)")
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

    // 설정의 "제미나이 연결 확인": 대화와 음성 합성을 각각 시험해 결과를 알려 준다
    fun testConnection(onResult: (String) -> Unit) {
        val key = apiKey
        if (key.isBlank()) {
            onResult("제미나이 API 키가 비어 있어요")
            return
        }
        chatPool.execute {
            modelsForKey = ""
            geminiTtsFailUntil = 0L
            val start = System.currentTimeMillis()
            val (reply, err) = generateOnce(key, "'네'라고만 대답해.")
            val chatMs = System.currentTimeMillis() - start
            val chatLine = if (reply != null) "대화 정상($chatModel, ${chatMs}ms)" else "대화 실패($chatModel: $err)"
            val ttsStart = System.currentTimeMillis()
            val pcm = fetchGeminiAudio("연결 확인이에요.")
            val ttsMs = System.currentTimeMillis() - ttsStart
            val ttsLine = if (pcm != null) "음성 정상($ttsModel, ${ttsMs}ms)" else "음성 실패($ttsModel)"
            onResult("$chatLine / $ttsLine")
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
        tts?.stop()
        tts?.shutdown()
        fetchPool.shutdownNow()
        chatPool.shutdownNow()
    }

    companion object {
        private const val BASE = "https://generativelanguage.googleapis.com/v1beta"
    }
}
