package com.example.ptucampussync.schedule

import android.Manifest
import android.content.ContentUris
import android.accounts.Account
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat
import java.time.LocalDateTime
import java.time.ZoneId

private const val CALENDAR_ACCOUNT = "PTU Campus Sync"
private const val CALENDAR_NAME = "PTU 캠퍼스 일정"
private const val DEFAULT_DURATION_MINUTES = 60L

data class CalendarResult(val eventId: Long?, val note: String)

/**
 * 워치 시스템 캘린더(CalendarContract)에 일정을 저장한다.
 * 워치에 Google 계정 캘린더가 있으면 거기에 저장하고(워치 캘린더 앱에 보임), 없으면 앱 전용 로컬 캘린더를 쓴다.
 */
object CalendarSaver {
    val PERMISSIONS = arrayOf(
        Manifest.permission.READ_CALENDAR,
        Manifest.permission.WRITE_CALENDAR
    )

    fun hasPermission(context: Context): Boolean = PERMISSIONS.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    fun save(
        context: Context, title: String, start: LocalDateTime, reminderMinutes: Int, place: String? = null
    ): CalendarResult {
        return try {
            // 1순위: 워치에 동기화되는 계정 캘린더 (Google, 삼성 등: 워치 캘린더 앱에 보임)
            val synced = findSyncedCalendar(context)
            // 2순위: 이 앱 전용 로컬 캘린더 (워치 캘린더 앱에는 안 보일 수 있음)
            val calendarId = synced?.id ?: ensureCalendar(context)
                ?: return CalendarResult(null, "워치 캘린더를 쓸 수 없어 앱 안에만 저장")
            val zone = ZoneId.systemDefault()
            val startMs = start.atZone(zone).toInstant().toEpochMilli()

            val event = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calendarId)
                put(CalendarContract.Events.TITLE, title)
                if (place != null) put(CalendarContract.Events.EVENT_LOCATION, place)
                put(CalendarContract.Events.DTSTART, startMs)
                put(CalendarContract.Events.DTEND, startMs + DEFAULT_DURATION_MINUTES * 60_000L)
                put(CalendarContract.Events.EVENT_TIMEZONE, zone.id)
                put(CalendarContract.Events.HAS_ALARM, 1)
            }
            val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, event)
                ?: return CalendarResult(null, "캘린더 저장 실패 (앱 안에만 저장)")
            val eventId = ContentUris.parseId(uri)

            val reminder = ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, eventId)
                put(CalendarContract.Reminders.MINUTES, reminderMinutes)
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            }
            context.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, reminder)

            Log.d("CampusSync", "캘린더 저장 완료 eventId=$eventId calendarId=$calendarId")

            // 실제로 들어갔는지 다시 읽어서 확인
            val exists = context.contentResolver.query(
                ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId),
                arrayOf(CalendarContract.Events.TITLE), null, null, null
            )?.use { it.moveToFirst() } ?: false

            // 계정 캘린더면 서버와 동기화를 바로 요청
            if (synced != null) {
                try {
                    ContentResolver.requestSync(
                        Account(synced.accountName, synced.accountType),
                        CalendarContract.AUTHORITY,
                        Bundle().apply {
                            putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
                            putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
                        }
                    )
                } catch (e: Exception) {
                    Log.w("CampusSync", "동기화 요청 실패: ${e.message}")
                }
            }

            val where = if (synced != null) "${synced.accountType} 계정 캘린더" else "앱 전용 캘린더"
            CalendarResult(
                eventId,
                if (!exists) "캘린더에 쓴 뒤 확인 실패 ($where)"
                else if (synced != null) "$where 에 저장됨 (동기화 요청)"
                else "앱 전용 캘린더에 저장 (워치 캘린더 앱에는 안 보일 수 있음)"
            )
        } catch (e: Exception) {
            Log.e("CampusSync", "캘린더 저장 실패", e)
            CalendarResult(null, "캘린더 저장 실패 (앱 안에만 저장)")
        }
    }

    fun delete(context: Context, eventId: Long) {
        try {
            if (!hasPermission(context)) return
            context.contentResolver.delete(
                ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId), null, null
            )
        } catch (e: Exception) {
            Log.e("CampusSync", "캘린더 삭제 실패", e)
        }
    }

    data class CalChoice(val id: Long, val accountName: String, val accountType: String)

    /**
     * 쓰기 가능하고 동기화되는(로컬이 아닌) 계정 캘린더. Google 계정 기본 캘린더를 가장 먼저 고른다.
     * 고른 캘린더는 보이게(VISIBLE)·동기화(SYNC_EVENTS) 켜 둔다.
     */
    private fun findSyncedCalendar(context: Context): CalChoice? {
        return try {
            val cursor = context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(
                    CalendarContract.Calendars._ID,
                    CalendarContract.Calendars.ACCOUNT_NAME,
                    CalendarContract.Calendars.ACCOUNT_TYPE,
                    CalendarContract.Calendars.OWNER_ACCOUNT
                ),
                "${CalendarContract.Calendars.ACCOUNT_TYPE}!=? AND ${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL}>=?",
                arrayOf(CalendarContract.ACCOUNT_TYPE_LOCAL, CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString()),
                null
            ) ?: return null
            var best: CalChoice? = null
            var bestScore = -1
            cursor.use {
                while (it.moveToNext()) {
                    val choice = CalChoice(it.getLong(0), it.getString(1) ?: "", it.getString(2) ?: "")
                    var score = 0
                    if (choice.accountType == "com.google") score += 2
                    if (choice.accountName.isNotEmpty() && choice.accountName == it.getString(3)) score += 1
                    if (score > bestScore) { best = choice; bestScore = score }
                }
            }
            best?.also { ensureVisible(context, it.id) }
        } catch (e: Exception) {
            Log.w("CampusSync", "계정 캘린더 찾기 실패: ${e.message}")
            null
        }
    }

    private fun ensureVisible(context: Context, calendarId: Long) {
        try {
            val values = ContentValues().apply {
                put(CalendarContract.Calendars.VISIBLE, 1)
                put(CalendarContract.Calendars.SYNC_EVENTS, 1)
            }
            context.contentResolver.update(
                ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, calendarId), values, null, null
            )
        } catch (e: Exception) {
            Log.w("CampusSync", "캘린더 표시 설정 실패: ${e.message}")
        }
    }

    /** 진단용: 워치에 있는 캘린더 목록 (번호 | 종류 | 계정 | 쓰기 | 표시 | 동기화) */
    fun diagnose(context: Context): String {
        if (!hasPermission(context)) return "캘린더 권한이 없어요"
        return try {
            val cursor = context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(
                    CalendarContract.Calendars._ID,
                    CalendarContract.Calendars.ACCOUNT_TYPE,
                    CalendarContract.Calendars.ACCOUNT_NAME,
                    CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                    CalendarContract.Calendars.VISIBLE,
                    CalendarContract.Calendars.SYNC_EVENTS
                ), null, null, null
            ) ?: return "캘린더 목록을 읽을 수 없어요"
            val lines = ArrayList<String>()
            cursor.use {
                while (it.moveToNext()) {
                    val writable = it.getInt(3) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR
                    lines += "${it.getLong(0)} | ${it.getString(1)} | ${it.getString(2)} | " +
                        (if (writable) "쓰기O" else "쓰기X") + " | " +
                        (if (it.getInt(4) == 1) "보임" else "숨김") + " | " +
                        (if (it.getInt(5) == 1) "동기화" else "동기화X")
                }
            }
            if (lines.isEmpty()) "워치에 캘린더가 하나도 없어요" else "캘린더 ${lines.size}개\n" + lines.joinToString("\n")
        } catch (e: Exception) {
            "진단 실패: ${e.message}"
        }
    }

    /** 이 앱 전용 로컬 캘린더를 찾고, 없으면 만든다 */
    private fun ensureCalendar(context: Context): Long? {
        val resolver = context.contentResolver
        var existingId: Long? = null
        val cursor = resolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID),
            "${CalendarContract.Calendars.ACCOUNT_NAME}=? AND ${CalendarContract.Calendars.ACCOUNT_TYPE}=?",
            arrayOf(CALENDAR_ACCOUNT, CalendarContract.ACCOUNT_TYPE_LOCAL),
            null
        )
        if (cursor != null) {
            if (cursor.moveToFirst()) existingId = cursor.getLong(0)
            cursor.close()
        }
        if (existingId != null) return existingId

        val values = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, CALENDAR_ACCOUNT)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(CalendarContract.Calendars.NAME, CALENDAR_NAME)
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CALENDAR_NAME)
            put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF2563EB.toInt())
            put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
            put(CalendarContract.Calendars.OWNER_ACCOUNT, CALENDAR_ACCOUNT)
            put(CalendarContract.Calendars.VISIBLE, 1)
            put(CalendarContract.Calendars.SYNC_EVENTS, 1)
            put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, ZoneId.systemDefault().id)
        }
        val uri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, CALENDAR_ACCOUNT)
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            .build()
        val created = resolver.insert(uri, values) ?: return null
        return ContentUris.parseId(created)
    }
}
