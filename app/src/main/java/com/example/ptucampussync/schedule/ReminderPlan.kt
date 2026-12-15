package com.example.ptucampussync.schedule

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * 알림 한 번. minutesBefore = 일정 시작 몇 분 전인지, nightBefore = "시험 전날 밤" 알림인지.
 */
data class Stage(val at: LocalDateTime, val minutesBefore: Int, val nightBefore: Boolean)

/** 일정 종류에 따라 알림 시점과 음성 브리핑 문장을 정하는 규칙 (안드로이드 코드 없음) */
object ReminderPlan {
    const val CLASS_LEAD_MINUTES = 15
    const val ASSIGNMENT_LEAD_MINUTES = 120
    private const val NIGHT_HOUR = 21

    /** 지난 시각은 빼고, 시각 순서로 알림 목록을 만든다. */
    fun stages(
        kind: String, start: LocalDateTime, reminderMinutes: Int, now: LocalDateTime
    ): List<Stage> {
        val minutes = mutableListOf<Int>()
        var night = false
        when (kind) {
            KIND_ASSIGNMENT -> { minutes += ASSIGNMENT_LEAD_MINUTES; minutes += reminderMinutes }
            KIND_EXAM -> { night = true; minutes += reminderMinutes }
            KIND_CLASS -> {
                minutes += CLASS_LEAD_MINUTES
                if (reminderMinutes != DEFAULT_REMINDER_MINUTES) minutes += reminderMinutes
            }
            else -> minutes += reminderMinutes
        }
        val result = mutableListOf<Stage>()
        if (night) {
            val eve = start.toLocalDate().minusDays(1).atTime(NIGHT_HOUR, 0)
            // 시험이 아침 일찍이면 전날 밤 알림이 의미 있고, 이미 지났으면 건너뜀
            if (eve.isBefore(start)) {
                result += Stage(eve, java.time.Duration.between(eve, start).toMinutes().toInt(), true)
            }
        }
        for (m in minutes.distinct()) result += Stage(start.minusMinutes(m.toLong()), m, false)
        val upcoming = result
            .filter { it.at.isAfter(now.plusSeconds(5)) }
            .distinctBy { it.at }
            .sortedBy { it.at }
            .take(MAX_STAGES)
        // 알림 시점이 모두 지났지만 일정은 아직 남았으면(예: 10분 뒤 수업) 바로 한 번 알림
        if (upcoming.isEmpty() && start.isAfter(now.plusMinutes(1))) {
            val left = java.time.Duration.between(now, start).toMinutes().toInt().coerceAtLeast(1)
            return listOf(Stage(now.plusSeconds(10), left, false))
        }
        return upcoming
    }

    const val MAX_STAGES = 4

    fun duration(minutes: Int): String = when {
        minutes < 60 -> "${minutes}분"
        minutes % 60 == 0 -> "${minutes / 60}시간"
        else -> "${minutes / 60}시간 ${minutes % 60}분"
    }

    /** 알림 목록을 한 줄로 요약 (등록 완료 화면용) */
    fun describe(stages: List<Stage>): String = when {
        stages.isEmpty() -> "알림 시각이 이미 지났어요"
        else -> stages.joinToString(", ") {
            if (it.nightBefore) "전날 밤 9시" else duration(it.minutesBefore) + " 전"
        } + " 알림"
    }

    /** 손목에서 읽어 줄 짧은 브리핑 */
    fun briefing(
        title: String, kind: String, place: String?, start: LocalDateTime,
        minutesBefore: Int, nightBefore: Boolean
    ): String {
        val clock = start.format(DateTimeFormatter.ofPattern("a h시 m분", java.util.Locale.KOREAN))
            .replace(" 0분", "").replace("0분", "")
        return when {
            nightBefore ->
                "내일 $clock $title 일정이 있습니다. 오늘 밤 마무리하고 일찍 쉬세요."
            kind == KIND_CLASS && place != null ->
                "다음 수업이 ${duration(minutesBefore)} 뒤 ${place}에 있습니다. 미니맵 안내를 시작할까요?"
            kind == KIND_CLASS ->
                "다음 수업이 ${duration(minutesBefore)} 뒤에 있습니다. $title"
            kind == KIND_ASSIGNMENT ->
                "$title 마감이 ${duration(minutesBefore)} 남았습니다."
            kind == KIND_EXAM ->
                "$title 시작 ${duration(minutesBefore)} 전입니다. 침착하게 준비하세요."
            else ->
                "$title 일정이 ${duration(minutesBefore)} 뒤에 있습니다."
        }
    }
}
