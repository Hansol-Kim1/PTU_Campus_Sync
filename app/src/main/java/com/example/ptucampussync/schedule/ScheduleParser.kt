package com.example.ptucampussync.schedule

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.TemporalAdjusters

/** 문장에서 뽑아낸 일정 */
data class ParsedSchedule(
    val title: String,
    val start: LocalDateTime,
    val reminderMinutes: Int,
    val place: String? = null,   // 예: "IT관 302호"
    val kind: String = KIND_OTHER
)

const val KIND_CLASS = "class"
const val KIND_EXAM = "exam"
const val KIND_ASSIGNMENT = "assignment"
const val KIND_OTHER = "other"

const val DEFAULT_REMINDER_MINUTES = 60

/**
 * AI를 쓸 수 없을 때(키 없음, 네트워크 오류)의 간단한 한국어 규칙 분석기.
 * 날짜나 시각을 알 수 없으면 null을 돌려준다.
 */
object RuleParser {
    private val reminderRegex =
        Regex("""(\d{1,3})\s*(시간|분)\s*전(에)?(\s*(알림|알려\s*줘|알려\s*주세요))?""")
    private val relativeRegex = Regex("""(오늘|내일|모레)""")
    // "10분 뒤", "1시간 후", "1시간 30분 뒤", "2시간 반 뒤"
    private val afterRegex = Regex(
        """(?:(\d{1,2})\s*시간(?:\s*(\d{1,2})\s*분|\s*(반))?|(\d{1,3})\s*분)\s*(?:뒤|후)(?:에)?"""
    )
    private val hourWords = mapOf("한" to 1, "두" to 2, "세" to 3, "네" to 4, "다섯" to 5, "여섯" to 6)
    private val hourWordRegex = Regex("""(한|두|세|네|다섯|여섯)\s*시간""")
    private val tensWords = mapOf("십" to 10, "이십" to 20, "삼십" to 30, "사십" to 40, "오십" to 50)
    private val onesWords = mapOf("일" to 1, "이" to 2, "삼" to 3, "사" to 4, "오" to 5, "육" to 6, "칠" to 7, "팔" to 8, "구" to 9)
    private val minuteWordRegex = Regex("""(이십|삼십|사십|오십|십)?(일|이|삼|사|오|육|칠|팔|구)?\s*분\s*(?=뒤|후)""")

    // "세시", "열두 시" (시간은 제외, "네 시험" 같은 단어도 제외)
    private val clockWords = mapOf(
        "한" to 1, "두" to 2, "세" to 3, "네" to 4, "다섯" to 5, "여섯" to 6,
        "일곱" to 7, "여덟" to 8, "아홉" to 9, "열" to 10, "열한" to 11, "열두" to 12
    )
    private val clockWordRegex = Regex("""(열두|열한|열|한|두|세|네|다섯|여섯|일곱|여덟|아홉)\s*시(?!간|험|작|장|청|스|설)""")
    private val tensMinuteRegex = Regex("""(이십|삼십|사십|오십|십)(일|이|삼|사|오|육|칠|팔|구)?\s*분""")
    // 호실을 말로 말한 경우: "이백일호"(201), "이공일호"(201)
    private val roomWordRegex =
        Regex("""([일이삼사오육칠팔구])백\s*(?:([일이삼사오육칠팔구])?십)?\s*([일이삼사오육칠팔구])?\s*호""")
    private val roomDigitsRegex = Regex("""([영공일이삼사오육칠팔구]{3})\s*호""")
    private val digitWords = mapOf(
        "영" to 0, "공" to 0, "일" to 1, "이" to 2, "삼" to 3, "사" to 4,
        "오" to 5, "육" to 6, "칠" to 7, "팔" to 8, "구" to 9
    )
    // "201호 이공관" 처럼 호실이 먼저 나오는 경우
    private val roomFirstRegex = Regex("""(\d{2,4})\s*호\s*([가-힣A-Za-z0-9]{1,10}(?:관|동|홀|센터))""")

    /** "한 시간 뒤", "삼십분 뒤", "세시", "이백일호" 처럼 말로 쓴 숫자를 숫자로 바꿈 */
    private fun normalizeSpokenNumbers(text: String): String {
        var t = clockWordRegex.replace(text) { "${clockWords[it.groupValues[1]]}시" }
        t = roomWordRegex.replace(t) {
            val hundreds = digitWords[it.groupValues[1]] ?: 0
            val tensPresent = it.value.contains("십")
            val tens = if (tensPresent) (digitWords[it.groupValues[2]] ?: 1) else 0
            val ones = digitWords[it.groupValues[3]] ?: 0
            "${hundreds * 100 + tens * 10 + ones}호"
        }
        t = roomDigitsRegex.replace(t) { m -> m.groupValues[1].map { c -> digitWords[c.toString()] }.joinToString("") + "호" }
        t = tensMinuteRegex.replace(t) {
            "${(tensWords[it.groupValues[1]] ?: 0) + (onesWords[it.groupValues[2]] ?: 0)}분"
        }
        t = hourWordRegex.replace(t) { "${hourWords[it.groupValues[1]]}시간" }
        t = minuteWordRegex.replace(t) {
            val tens = tensWords[it.groupValues[1]] ?: 0
            val ones = onesWords[it.groupValues[2]] ?: 0
            if (tens + ones == 0) it.value else "${tens + ones}분"
        }
        return t
    }
    private val monthDayRegex = Regex("""(\d{1,2})\s*월\s*(\d{1,2})\s*일""")
    private val weekdayRegex = Regex("""(이번\s*주|다음\s*주)?\s*([월화수목금토일])요일""")
    private val timeRegex =
        Regex("""(오전|오후|아침|낮|저녁|밤)?\s*(\d{1,2})\s*시(?!간)(\s*(\d{1,2})\s*분|\s*반)?""")
    // "IT관 302호", "정보과학관 301" 처럼 건물 + 호수
    private val placeRegex = Regex("""((?:대학\s*)?[가-힣A-Za-z0-9]{1,10}(?:관|동|홀|센터))\s*(\d{2,4})\s*호?(에서|에)?""")
    private val examWords = Regex("시험|중간고사|기말고사|퀴즈")
    private val assignmentWords = Regex("과제|제출|레포트|리포트|보고서|마감")
    private val classWords = Regex("수업|강의|수강|실습|세미나")

    fun detectKind(text: String, hasPlace: Boolean): String = when {
        examWords.containsMatchIn(text) -> KIND_EXAM
        assignmentWords.containsMatchIn(text) -> KIND_ASSIGNMENT
        classWords.containsMatchIn(text) || hasPlace -> KIND_CLASS
        else -> KIND_OTHER
    }

    private val commandRegex =
        Regex("""\s*(일정)?\s*(으로)?\s*(등록|추가|저장|기록)\s*(해\s*줘|해\s*주세요|해)\s*$""")

    fun parse(text: String, now: LocalDateTime): ParsedSchedule? {
        var rest = normalizeSpokenNumbers(text.trim())

        // 0. 장소 ("IT관 302호에서") - 제목에서는 뺌
        var place: String? = null
        placeRegex.find(rest)?.let {
            place = it.groupValues[1].replace(" ", "") + " " + it.groupValues[2] + "호"
            rest = rest.removeRange(it.range)
        } ?: roomFirstRegex.find(rest)?.let {
            place = it.groupValues[2].replace(" ", "") + " " + it.groupValues[1] + "호"
            rest = rest.removeRange(it.range)
        }

        // 1. 알림 시점 ("30분 전에 알려줘")
        var reminder = DEFAULT_REMINDER_MINUTES
        reminderRegex.find(rest)?.let {
            val n = it.groupValues[1].toInt()
            reminder = if (it.groupValues[2] == "시간") n * 60 else n
            rest = rest.removeRange(it.range)
        }

        // 1-2. 상대 시각 ("오늘 10분 뒤", "1시간 후"): 지금 시각에 더함
        afterRegex.find(rest)?.let { m ->
            val minutes = when {
                m.groupValues[4].isNotEmpty() -> m.groupValues[4].toInt()
                else -> m.groupValues[1].toInt() * 60 +
                    (if (m.groupValues[3] == "반") 30 else m.groupValues[2].ifEmpty { "0" }.toInt())
            }
            if (minutes <= 0) return null
            val target = now.withSecond(0).withNano(0).plusMinutes(minutes.toLong())
            rest = rest.removeRange(m.range)
            relativeRegex.find(rest)?.let { rest = rest.removeRange(it.range) }   // "오늘"
            val title = rest.replace(commandRegex, "")
                .replace(Regex("""\s+"""), " ").trim()
                .removePrefix("에 ").removePrefix("까지 ").trim()
            return ParsedSchedule(
                title.ifEmpty { "일정" }, target, reminder, place, detectKind(text, place != null)
            )
        }

        // 2. 시각 (없으면 등록하지 않음)
        val time = timeRegex.find(rest) ?: return null
        val period = time.groupValues[1]
        var hour = time.groupValues[2].toInt()
        val minute = when {
            time.groupValues[3].trim() == "반" -> 30
            time.groupValues[4].isNotEmpty() -> time.groupValues[4].toInt()
            else -> 0
        }
        if (hour > 23 || minute > 59) return null
        var extraDay = 0L
        when (period) {
            "오전", "아침" -> if (hour == 12) hour = 0
            "오후", "저녁" -> if (hour < 12) hour += 12
            "낮" -> if (hour < 6) hour += 12
            "밤" -> if (hour == 12) { hour = 0; extraDay = 1 } else if (hour in 6..11) hour += 12
            else -> if (hour in 1..7) hour += 12   // "3시"는 오후로 해석
        }
        rest = rest.removeRange(time.range)

        // 3. 날짜
        val today = now.toLocalDate()
        var date: LocalDate = today
        var dateGiven = false
        val relative = relativeRegex.find(rest)
        val monthDay = monthDayRegex.find(rest)
        val weekday = weekdayRegex.find(rest)
        if (monthDay != null) {
            val month = monthDay.groupValues[1].toInt()
            val day = monthDay.groupValues[2].toInt()
            date = runCatching { LocalDate.of(today.year, month, day) }.getOrNull() ?: return null
            if (date.isBefore(today)) date = date.plusYears(1)
            dateGiven = true
            rest = rest.removeRange(monthDay.range)
        } else if (weekday != null) {
            val dow = DayOfWeek.of("월화수목금토일".indexOf(weekday.groupValues[2]) + 1)
            val week = weekday.groupValues[1]
            date = if (week.startsWith("다음")) {
                today.with(TemporalAdjusters.next(DayOfWeek.MONDAY))
                    .with(TemporalAdjusters.nextOrSame(dow))
            } else {
                var d = today.with(TemporalAdjusters.nextOrSame(dow))
                if (d.atTime(hour, minute).isBefore(now)) d = d.plusWeeks(1)
                d
            }
            dateGiven = true
            rest = rest.removeRange(weekday.range)
        } else if (relative != null) {
            date = today.plusDays(
                when (relative.value) { "내일" -> 1L; "모레" -> 2L; else -> 0L }
            )
            dateGiven = true
            rest = rest.removeRange(relative.range)
        }

        var start = date.plusDays(extraDay).atTime(hour, minute)
        if (!dateGiven && start.isBefore(now)) start = start.plusDays(1)
        if (start.isBefore(now)) return null

        // 4. 남은 말이 제목
        val title = rest.replace(commandRegex, "")
            .replace(Regex("""\s+"""), " ").trim()
            .removePrefix("에 ").removePrefix("까지 ").trim()
        val kind = detectKind(text, place != null)
        return ParsedSchedule(title.ifEmpty { "일정" }, start, reminder, place, kind)
    }
}
