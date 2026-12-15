package com.example.ptucampussync.schedule

import android.content.Context
import com.google.gson.Gson

/** 저장되는 일정. 캘린더 목록과 할 일 목록이 같은 데이터를 사용한다. */
data class SavedSchedule(
    val id: Long,
    val title: String,
    val start: String,          // 예: 2026-12-01T15:00
    val reminderMinutes: Int,
    val done: Boolean = false,
    val eventId: Long? = null,  // 워치 캘린더에 저장된 일정 번호 (없으면 앱 안에만 저장)
    val place: String? = null,  // 예: "IT관 302호"
    val kind: String = KIND_OTHER // class / exam / assignment / other
)

/** 워치 내부 저장소(SharedPreferences)에 일정을 보관 */
class ScheduleStore(context: Context) {
    private val prefs = context.getSharedPreferences("schedules", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun load(): List<SavedSchedule> {
        val json = prefs.getString("items", null) ?: return emptyList()
        return runCatching { gson.fromJson(json, Array<SavedSchedule>::class.java).toList() }
            .getOrDefault(emptyList())
            // 예전 버전에서 저장한 일정에는 종류가 없으므로 기본값을 채움
            .map { if ((it.kind as String?) == null) it.copy(kind = KIND_OTHER) else it }
    }

    fun save(items: List<SavedSchedule>) {
        prefs.edit().putString("items", gson.toJson(items.sortedBy { it.start })).apply()
    }
}
