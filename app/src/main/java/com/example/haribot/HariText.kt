package com.example.haribot

// 안드로이드 기능을 쓰지 않는 순수 로직 모음 (PC에서도 시험할 수 있게 따로 둠)

// 호출어("헤이 하리", "하리야" 등)를 찾아 뒤에 붙은 명령을 떼어 내는 도구
object WakeWord {
    // 띄어쓰기·문장부호를 뺀 소문자 기준으로 비교할 호출어 표기들
    private val wakeForms = listOf(
        "헤이하리", "해이하리", "에이하리", "헤이해리", "해이해리", "헤이하이리",
        "hey하리", "헤이hari", "heyhari", "heyharry", "hey해리",
        "하리야", "해리야", "하리아", "하리여"
    )
    // 문장 맨 앞에 올 때만 호출어로 보는 짧은 표기 ("하리, 오늘 날씨 어때?")
    private val leadingForms = listOf("하리", "해리", "hari", "harry")

    // 결과: 호출어를 찾았는지와 그 뒤의 명령 (명령이 없으면 빈 문자열)
    data class Match(val command: String)

    // 글자·숫자만 남기고 원래 문장에서의 위치를 함께 기억한다
    private fun normalize(text: String): Pair<String, IntArray> {
        val sb = StringBuilder()
        val positions = ArrayList<Int>()
        text.forEachIndexed { i, c ->
            if (c.isLetterOrDigit()) {
                sb.append(c.lowercaseChar())
                positions.add(i)
            }
        }
        return sb.toString() to positions.toIntArray()
    }

    // 호출어가 있으면 Match를, 없으면 null을 돌려준다
    fun match(text: String): Match? {
        val (norm, pos) = normalize(text)
        if (norm.isEmpty()) return null
        var startNorm = -1
        var endNorm = -1
        for (form in wakeForms) {
            val idx = norm.indexOf(form)
            // 호출어는 문장 앞뒤 어디에 와도 인정한다 ("불 꺼줘, 하리야"도 처리)
            if (idx >= 0) {
                startNorm = idx
                endNorm = idx + form.length
                break
            }
        }
        if (endNorm < 0) {
            val lead = leadingForms.firstOrNull { norm.startsWith(it) } ?: return null
            startNorm = 0
            endNorm = lead.length
        }
        // 호출어 앞뒤에 남은 말을 합쳐 명령으로 본다
        val before = text.substring(0, pos[startNorm])
        val after = if (endNorm >= pos.size) "" else text.substring(pos[endNorm])
        val command = (before.trim().trimEnd(',', ' ') + " " + after).trim()
        return Match(command.trim().trimStart(',', '.', '!', '?', '~', ' ').trim())
    }
}

// 제미나이가 조금씩 보내 주는 글을 문장 단위로 끊어 바로 읽을 수 있게 하는 도구
class SentenceSplitter(private val onSentence: (String) -> Unit) {
    private val buffer = StringBuilder()
    private val enders = setOf('.', '!', '?', '…', '。', '\n', '~')

    // 새로 받은 글 조각을 넣는다
    fun add(chunk: String) {
        buffer.append(chunk)
        emitComplete()
    }

    // 끝까지 받았으면 남은 글을 마지막 문장으로 보낸다
    fun flush() {
        val rest = clean(buffer.toString())
        buffer.setLength(0)
        if (rest.isNotEmpty()) onSentence(rest)
    }

    // 문장 끝 표시가 나오면 거기까지를 한 문장으로 보낸다
    private fun emitComplete() {
        var i = 0
        while (i < buffer.length) {
            val c = buffer[i]
            if (c in enders) {
                // 마지막 글자가 문장부호면 다음 글자를 보고 판단한다 (예: 3.5 같은 숫자)
                if (i == buffer.length - 1 && c == '.') return
                val next = if (i + 1 < buffer.length) buffer[i + 1] else ' '
                val isDecimal = c == '.' && next.isDigit() && i > 0 && buffer[i - 1].isDigit()
                if (!isDecimal) {
                    // 연달아 붙은 문장부호(?! ...)까지 한 문장에 넣는다
                    var end = i + 1
                    while (end < buffer.length && buffer[end] in enders) end++
                    if (end == buffer.length && buffer[end - 1] == '.') return
                    val sentence = clean(buffer.substring(0, end))
                    if (sentence.length >= 2) {
                        buffer.delete(0, end)
                        onSentence(sentence)
                        i = 0
                        continue
                    }
                }
            }
            i++
        }
    }

    // 읽을 때 방해되는 마크다운 기호를 지운다
    private fun clean(s: String): String =
        s.replace(Regex("[*#`_>]"), "").replace(Regex("\\s+"), " ").trim()
}

// 쓸 수 있는 제미나이 모델 목록에서 대화용·음성용 모델을 고르는 도구
object ModelPicker {
    // 대화 모델을 못 고를 때 쓰는 기본값 (2026-12 기준 종료 예고가 없는 모델)
    const val DEFAULT_CHAT = "gemini-2.5-flash-lite"
    const val DEFAULT_TTS = "gemini-3.8-flash-lite-tts"

    // 이름에서 버전 숫자(예: 3.8)를 읽는다
    private fun version(name: String): Double =
        Regex("""gemini-(\d+)(?:\.(\d+))?""").find(name)?.let {
            "${it.groupValues[1]}.${it.groupValues[2].ifEmpty { "0" }}".toDouble()
        } ?: 0.0

    private fun isStable(name: String) =
        !name.contains("preview") && !name.contains("exp")

    // 안정판 → 가벼운(lite) 모델 → 높은 버전 → 짧은 이름 순으로 고른다
    private fun best(list: List<String>): String? = list.sortedWith(
        compareByDescending<String> { isStable(it) }
            .thenByDescending { it.contains("lite") }
            .thenByDescending { version(it) }
            .thenBy { it.length }
    ).firstOrNull()

    // 대화용: 빠른 flash 계열 중 음성·이미지 전용이 아닌 것
    fun pickChat(names: List<String>): String? = best(names.filter { n ->
        n.startsWith("gemini-") && n.contains("flash") &&
            listOf("tts", "image", "audio", "live", "embedding", "native", "computer", "robotics")
                .none { n.contains(it) }
    })

    // 음성 합성용: 이름에 tts가 들어간 것
    fun pickTts(names: List<String>): String? =
        best(names.filter { it.startsWith("gemini-") && it.contains("tts") })
}

// 받은 소리 데이터(WAV 또는 헤더 없는 PCM)를 재생할 수 있는 PCM으로 바꾸는 도구
object PcmDecoder {
    // 재생할 소리: 초당 샘플 수와 16비트 모노 PCM 바이트
    class Pcm(val sampleRate: Int, val data: ByteArray)

    fun decode(bytes: ByteArray, mimeType: String): Pcm {
        // WAV 파일이면 헤더에서 샘플 수를 읽고 data 부분만 꺼낸다
        if (bytes.size > 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE"
        ) {
            var rate = 24000
            var p = 12
            while (p + 8 <= bytes.size) {
                val id = String(bytes, p, 4, Charsets.US_ASCII)
                val len = le32(bytes, p + 4)
                if (id == "fmt " && p + 16 <= bytes.size) rate = le32(bytes, p + 12)
                if (id == "data") {
                    val start = p + 8
                    val end = minOf(bytes.size, start + len.coerceAtLeast(0))
                    return Pcm(rate, bytes.copyOfRange(start, end))
                }
                p += 8 + len + (len and 1)
            }
            return Pcm(rate, bytes.copyOfRange(minOf(44, bytes.size), bytes.size))
        }
        // 헤더 없는 PCM: "audio/L16;codec=pcm;rate=24000"에서 샘플 수를 읽는다
        val rate = Regex("""rate=(\d+)""").find(mimeType)?.groupValues?.get(1)?.toInt() ?: 24000
        return Pcm(rate, bytes)
    }

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or
            ((b[o + 2].toInt() and 0xff) shl 16) or ((b[o + 3].toInt() and 0xff) shl 24)
}
