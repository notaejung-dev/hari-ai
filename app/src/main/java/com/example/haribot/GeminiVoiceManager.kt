package com.example.haribot

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.*

enum class VoicePreset(val label: String, val pitch: Float, val speed: Float, val geminiVoice: String) {
    CALM_WOMAN("차분한 성인 여성", 1.0f, 0.92f, "Kore"),
    BRIGHT_GIRL("밝고 부드러운 여성", 1.38f, 1.05f, "Aoede"),
    GENTLE_MAN("차분한 성인 남성", 0.72f, 0.95f, "Charon"),
    PLAYFUL_BOY("활기찬 젊은 남성", 1.18f, 1.08f, "Puck")
}

class GeminiVoiceManager(
    private val context: Context,
    // 음성 합성 준비 상태를 알려 주는 콜백
    private val onTtsStatus: (String) -> Unit = {},
    private val onSpeakingChanged: (Boolean) -> Unit
) {
    private val client = OkHttpClient()
    private var tts: TextToSpeech? = null
    private var currentPreset = VoicePreset.CALM_WOMAN
    // 제미나이 음성 합성에 쓸 API 키(메인 화면에서 넣어 준다)
    var apiKey: String = ""
    private var audioTrack: AudioTrack? = null

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val langResult = tts?.setLanguage(Locale.KOREAN)
                if (langResult == TextToSpeech.LANG_MISSING_DATA ||
                    langResult == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    onTtsStatus("한국어 음성이 없어요. 설정에서 음성 데이터를 설치해 주세요")
                } else {
                    onTtsStatus("목소리 준비 완료")
                }
                applyVoicePreset(currentPreset)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) { onSpeakingChanged(true) }
                    override fun onDone(id: String?) { onSpeakingChanged(false) }
                    override fun onError(id: String?) { onSpeakingChanged(false) }
                })
                // 준비되면 인사해서 목소리가 나오는지 바로 알 수 있게 한다
                speak("안녕하세요, 하리예요. 헤이 하리라고 불러 보세요.")
            } else {
                onTtsStatus("음성 합성 초기화에 실패했어요")
            }
        }
    }

    fun applyVoicePreset(preset: VoicePreset) {
        currentPreset = preset
        tts?.setPitch(preset.pitch)
        tts?.setSpeechRate(preset.speed)
    }

    // 제미나이 음성으로 말하고, 실패하면 기기 음성으로 대체한다
    fun speak(text: String) {
        if (apiKey.isBlank()) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "hari_speech")
            return
        }
        val bodyJson = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put(
                    "text",
                    "다음 문장을 차분하고 다정하게 한국어로 읽어줘: $text"
                )))
            }))
            put("generationConfig", JSONObject().apply {
                put("responseModalities", JSONArray().put("AUDIO"))
                put("speechConfig", JSONObject().apply {
                    put("voiceConfig", JSONObject().apply {
                        put("prebuiltVoiceConfig", JSONObject().apply {
                            put("voiceName", currentPreset.geminiVoice)
                        })
                    })
                })
            })
        }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/" +
            "gemini-2.5-flash-preview-tts:generateContent?key=$apiKey"
        val request = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                onTtsStatus("제미나이 음성 실패, 삼성 음성으로 말해요")
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "hari_speech")
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val json = JSONObject(response.body?.string() ?: "")
                    val data = json.getJSONArray("candidates")
                        .getJSONObject(0).getJSONObject("content")
                        .getJSONArray("parts").getJSONObject(0)
                        .getJSONObject("inlineData").getString("data")
                    onTtsStatus("제미나이 음성으로 말해요")
                    playPcm(Base64.decode(data, Base64.DEFAULT))
                } catch (_: Exception) {
                    onTtsStatus("제미나이 음성 실패, 삼성 음성으로 말해요")
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "hari_speech")
                }
            }
        })
    }

    // 제미나이가 준 PCM 소리(24kHz)를 재생한다
    private fun playPcm(pcm: ByteArray) {
        try {
            audioTrack?.stop()
            audioTrack?.release()
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(24000)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(pcm.size)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            audioTrack = track
            track.write(pcm, 0, pcm.size)
            onSpeakingChanged(true)
            track.play()
            // 재생이 끝나면 말하기 종료를 알린다
            val durationMs = (pcm.size / 2) * 1000L / 24000
            Thread {
                Thread.sleep(durationMs + 200)
                onSpeakingChanged(false)
            }.start()
        } catch (_: Exception) {
            onSpeakingChanged(false)
        }
    }

    fun askGemini(apiKey: String, userMessage: String, history: JSONArray = JSONArray(), profile: String = "", onResult: (String) -> Unit) {
        if (apiKey.isBlank()) {
            onResult("설정에서 제미나이 API 키를 먼저 입력해 주세요.")
            return
        }

        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=$apiKey"
        // 지난 대화를 함께 보내 사용자를 점점 더 잘 파악하게 한다
        val systemPrompt = "너는 테이블 위 태블릿에 사는 귀여운 AI 로봇 '하리'야. 항상 차분하고 다정한 성인 여성의 말투로, 핵심만 짧고 자연스럽게 대답해줘. " +
            "지난 대화에서 알게 된 사용자의 이름, 취향, 습관, 가족, 일정 같은 정보를 기억하고 자연스럽게 활용해줘. 모르는 건 아는 척하지 마." +
            if (profile.isNotBlank()) "\n\n[사용자에 대해 알고 있는 것]\n$profile" else ""

        val contents = JSONArray()
        contents.put(JSONObject().apply {
            put("role", "user")
            put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
        })
        contents.put(JSONObject().apply {
            put("role", "model")
            put("parts", JSONArray().put(JSONObject().put("text", "네, 기억하면서 대화할게요.")))
        })
        for (i in 0 until history.length()) {
            val turn = history.getJSONObject(i)
            contents.put(JSONObject().apply {
                put("role", turn.optString("role", "user"))
                put("parts", JSONArray().put(JSONObject().put("text", turn.optString("text"))))
            })
        }
        contents.put(JSONObject().apply {
            put("role", "user")
            put("parts", JSONArray().put(JSONObject().put("text", userMessage)))
        })
        val bodyJson = JSONObject().put("contents", contents)

        val request = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                onResult("잠시 연결이 불안정해요. 다시 불러주세요.")
            }

            override fun onResponse(call: Call, response: Response) {
                val resText = response.body?.string() ?: ""
                try {
                    val json = JSONObject(resText)
                    val reply = json.getJSONArray("candidates")
                        .getJSONObject(0)
                        .getJSONObject("content")
                        .getJSONArray("parts")
                        .getJSONObject(0)
                        .getString("text")
                    onResult(reply)
                } catch (_: Exception) {
                    onResult("답변을 가져오지 못했어요. API 키를 확인해 주세요.")
                }
            }
        })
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
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=$apiKey"
        val bodyJson = JSONObject().put("contents", JSONArray().put(JSONObject().apply {
            put("role", "user")
            put("parts", JSONArray().put(JSONObject().put("text", prompt)))
        }))
        val request = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {}
            override fun onResponse(call: Call, response: Response) {
                try {
                    val json = JSONObject(response.body?.string() ?: "")
                    val profile = json.getJSONArray("candidates")
                        .getJSONObject(0).getJSONObject("content")
                        .getJSONArray("parts").getJSONObject(0).getString("text")
                    if (profile.isNotBlank()) onResult(profile.trim())
                } catch (_: Exception) {}
            }
        })
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
    }
}
