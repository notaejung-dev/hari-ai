package com.example.haribot

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject

// Soniox 실시간 음성 인식으로 말을 텍스트로 바꾸는 관리자
class SonioxSttManager(
    private val apiKey: String,
    // 인식 중인 부분 문장
    private val onPartial: (String) -> Unit,
    // 한 문장이 끝났을 때 완성된 문장
    private val onUtterance: (String) -> Unit,
    private val onStatus: (String) -> Unit,
    // 연결이 예기치 않게 끊겼을 때(다시 연결하라고 알림)
    private val onDisconnected: () -> Unit = {}
) {
    private val client = OkHttpClient()
    private var webSocket: WebSocket? = null
    private var audioRecord: AudioRecord? = null
    @Volatile private var running = false
    private val finalText = StringBuilder()
    // 하리가 말하는 동안 true: 연결은 유지하고 마이크 소리 대신 무음을 보낸다(다시 연결하는 시간 절약)
    @Volatile var muted = false
        set(value) {
            if (field != value) synchronized(finalText) { finalText.setLength(0) }
            field = value
        }

    // 웹소켓 연결과 마이크 녹음을 시작한다
    @SuppressLint("MissingPermission")
    fun start() {
        if (running || apiKey.isBlank()) return
        running = true
        val request = Request.Builder()
            .url("wss://stt-rt.soniox.com/transcribe-websocket")
            .build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                // 첫 메시지로 인식 설정을 보낸다
                val config = JSONObject().apply {
                    put("api_key", apiKey)
                    put("model", "stt-rt-v4")
                    put("audio_format", "pcm_s16le")
                    put("sample_rate", 16000)
                    put("num_channels", 1)
                    put("language_hints", JSONArray().put("ko"))
                    // 한국어로만 받아 적게 한다("헤이 하리"가 "HEY, HARRY"로 바뀌지 않게)
                    put("language_hints_strict", true)
                    // 하리 이름과 호출어를 미리 알려 주어 한글로 정확히 적게 한다
                    put("context", JSONObject().apply {
                        put("general", JSONArray().put(JSONObject().put("key", "assistant name").put("value", "하리")))
                        put("terms", JSONArray().put("하리").put("헤이 하리").put("하리야"))
                    })
                    put("enable_endpoint_detection", true)
                    // 말 끝을 판단할 때 최대 2초까지 기다린다(말 중간에 잠깐 쉬어도 끊지 않게. 허용 500~3000ms)
                    put("max_endpoint_delay_ms", 2000)
                }
                webSocket.send(config.toString())
                startRecording(webSocket)
                onStatus("Soniox 듣는 중")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!running) return
                onStatus("Soniox 연결 실패: ${t.message}")
                running = false
                onDisconnected()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                // 우리가 끊은 게 아니면 다시 연결하도록 알린다
                if (!running) return
                running = false
                onStatus("Soniox 연결이 끊겼어요 ($code)")
                onDisconnected()
            }
        })
    }

    // 마이크 소리를 계속 웹소켓으로 보낸다
    @SuppressLint("MissingPermission")
    private fun startRecording(webSocket: WebSocket) {
        val bufferSize = AudioRecord.getMinBufferSize(
            16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            16000, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, bufferSize * 2
        )
        audioRecord = record
        record.startRecording()
        Thread {
            val buffer = ByteArray(3200)
            val silence = ByteArray(3200)
            while (running) {
                val read = record.read(buffer, 0, buffer.size)
                if (read > 0) {
                    // 말하는 중에는 하리 자신의 목소리를 듣지 않도록 무음을 보낸다
                    webSocket.send((if (muted) silence else buffer).toByteString(0, read))
                }
            }
        }.start()
    }

    // Soniox가 보낸 토큰을 모아 문장이 끝나면 전달한다
    private fun handleMessage(text: String) {
        try {
            val json = JSONObject(text)
            if (json.has("error_code")) {
                onStatus("Soniox 오류: ${json.optString("error_message")}")
                return
            }
            val tokens = json.optJSONArray("tokens") ?: return
            // 말하는 중에 들어온 글자는 버린다
            if (muted) return
            val partial = StringBuilder()
            var endpoint = false
            for (i in 0 until tokens.length()) {
                val token = tokens.getJSONObject(i)
                val tokenText = token.optString("text")
                if (tokenText == "<end>") {
                    endpoint = true
                } else if (token.optBoolean("is_final")) {
                    finalText.append(tokenText)
                } else {
                    partial.append(tokenText)
                }
            }
            val current = (finalText.toString() + partial.toString()).trim()
            if (current.isNotBlank()) onPartial(current)
            if (endpoint && finalText.isNotBlank()) {
                val utterance = finalText.toString().trim()
                finalText.setLength(0)
                if (utterance.isNotBlank()) onUtterance(utterance)
            }
        } catch (_: Exception) {
        }
    }

    // 녹음과 연결을 멈춘다
    fun stop() {
        running = false
        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null
        webSocket?.close(1000, null)
        webSocket = null
    }
}
