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
    // 모델 목록을 못 받았을 때 쓰는 대화 모델(2.5는 새 사용자에게 막혀 3.x로)
    const val DEFAULT_CHAT = "gemini-3.1-flash-lite"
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
    // 2.x 모델은 목록에 남아 있어도 새 사용자에게는 막혀 있어(404) 고르지 않는다
    fun pickChat(names: List<String>): String? = best(names.filter { n ->
        n.startsWith("gemini-") && !n.startsWith("gemini-2.") && n.contains("flash") &&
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

// 위치와 시간에 관한 글자 처리(화면·기기 없이도 확인할 수 있게 따로 둔다)
object HariText {
    // 주소 조각을 "경상북도 구미시 OO동"처럼 이어 붙인다(빈 칸·중복은 뺀다)
    fun placeName(admin: String?, locality: String?, subLocality: String?, thoroughfare: String?): String =
        listOf(admin, locality, subLocality, thoroughfare)
            .mapNotNull { it?.trim()?.ifBlank { null } }
            .distinct()
            .take(3)
            .joinToString(" ")

    // 달력 한 달치 칸: 일요일부터 시작하는 7칸씩, 빈 칸은 null (예: 2026년 12월은 화요일 1일)
    fun monthCells(year: Int, month: Int): List<Int?> {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Seoul"))
        cal.clear()
        cal.set(year, month - 1, 1)
        val firstDow = cal.get(java.util.Calendar.DAY_OF_WEEK) - 1 // 0=일요일
        val days = cal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
        val cells = MutableList<Int?>(firstDow) { null }
        for (d in 1..days) cells.add(d)
        while (cells.size % 7 != 0) cells.add(null)
        return cells
    }

    // 양력으로 날짜가 정해진 공휴일(설날·추석·부처님오신날 같은 음력 공휴일과 대체공휴일은 빠짐)
    fun isFixedHoliday(month: Int, day: Int): Boolean =
        (month to day) in setOf(1 to 1, 3 to 1, 5 to 5, 6 to 6, 8 to 15, 10 to 3, 10 to 9, 12 to 25)

    // 실시간 정보가 필요한 질문인지(이럴 때만 구글 검색을 붙여 무료 한도를 아낀다)
    fun needsSearch(speech: String): Boolean {
        val s = speech.replace(" ", "")
        return Regex(
            "검색|찾아봐|찾아줘|알아봐|날씨|기온|미세먼지|비와|비오|눈와|눈오|우산|뉴스|소식|요즘|최근|최신|" +
                "주가|주식|환율|코스피|비트코인|경기결과|몇대몇|이겼|졌어|순위|개봉|상영|영업시간|문열|휴무|" +
                "교통|막혀|도로|기름값|유가|로또|당첨번호"
        ).containsMatchIn(s)
    }

    // "지금 몇 시야", "오늘 며칠이야", "무슨 요일이야" 같은 질문이면 태블릿 시계로 바로 답한다.
    // 제미나이를 거치지 않으니 빠르고, 예전 대화에 나온 시각과 헷갈릴 일이 없다. 해당 없으면 null
    fun timeAnswer(speech: String, nowMillis: Long = System.currentTimeMillis()): String? {
        val s = speech.replace(" ", "")
        val askTime = Regex("몇시|몇분|지금시간|현재시간|시간알려|시간이몇|시간좀").containsMatchIn(s)
        val askDate = Regex("며칠|몇일|몇월|날짜|오늘이몇").containsMatchIn(s)
        val askDay = Regex("무슨요일|몇요일|요일이").containsMatchIn(s)
        // "몇 시에 만나" 같은 문장이 아니라 지금 시각을 묻는 경우만
        val aboutNow = Regex("지금|현재|오늘|몇시야|몇시예요|몇시에요|몇시지|몇시니|며칠이|몇일이|요일이야|요일이지|날짜").containsMatchIn(s)
        if (!aboutNow || (!askTime && !askDate && !askDay)) return null
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Seoul"), java.util.Locale.KOREAN)
        cal.timeInMillis = nowMillis
        val month = cal.get(java.util.Calendar.MONTH) + 1
        val day = cal.get(java.util.Calendar.DAY_OF_MONTH)
        val dow = arrayOf("일", "월", "화", "수", "목", "금", "토")[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1]
        val h24 = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val min = cal.get(java.util.Calendar.MINUTE)
        val ampm = if (h24 < 12) "오전" else "오후"
        val h12 = if (h24 % 12 == 0) 12 else h24 % 12
        val time = if (min == 0) "$ampm ${h12}시" else "$ampm ${h12}시 ${min}분"
        val date = "${month}월 ${day}일 ${dow}요일"
        return when {
            askTime && (askDate || askDay) -> "오늘은 $date, 지금은 ${time}이에요."
            askTime -> "지금은 ${time}이에요."
            else -> "오늘은 ${date}이에요."
        }
    }
}
