package com.example.ptucampussync.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.example.ptucampussync.MainActivity
import java.time.LocalDateTime
import java.time.ZoneId

private const val CHANNEL_ID = "schedule_reminder_v2"
private const val EXTRA_ID = "id"
private const val EXTRA_MINUTES = "minutes"
private const val EXTRA_NIGHT = "night"

object Reminder {
    private fun pendingIntent(context: Context, item: SavedSchedule, index: Int, stage: Stage?): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setAction("reminder_${item.id}_$index")
            .putExtra(EXTRA_ID, item.id)
        if (stage != null) {
            intent.putExtra(EXTRA_MINUTES, stage.minutesBefore).putExtra(EXTRA_NIGHT, stage.nightBefore)
        }
        return PendingIntent.getBroadcast(
            context, (item.id % 1_000_000).toInt() * ReminderPlan.MAX_STAGES + index, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun millis(time: LocalDateTime) =
        time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** 일정 종류에 맞는 알림들을 예약하고, 예약한 알림 목록을 돌려줌 */
    fun schedule(context: Context, item: SavedSchedule): List<Stage> {
        val start = LocalDateTime.parse(item.start)
        if (item.done || start.isBefore(LocalDateTime.now())) return emptyList()
        val stages = ReminderPlan.stages(item.kind, start, item.reminderMinutes, LocalDateTime.now())
        val alarm = context.getSystemService(AlarmManager::class.java)
        val exact = Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()
        stages.forEachIndexed { index, stage ->
            val pending = pendingIntent(context, item, index, stage)
            val at = millis(stage.at)
            // 정확한 알람 권한이 없으면 몇 분 늦을 수 있는 알람으로 예약
            if (exact) alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        }
        return stages
    }

    fun cancel(context: Context, item: SavedSchedule) {
        val alarm = context.getSystemService(AlarmManager::class.java)
        for (index in 0 until ReminderPlan.MAX_STAGES) {
            alarm.cancel(pendingIntent(context, item, index, null))
        }
    }

    /**
     * 다음 일정의 음성 브리핑을 지금 바로 들려 줌 (확인용). 읽어 준 문장을 돌려줌.
     * 읽기가 끝나면 onSpoken 호출: 장소가 있는 수업이면 그 장소, 아니면 null
     */
    fun preview(context: Context, onSpoken: (String?) -> Unit = {}): String {
        val now = LocalDateTime.now()
        val next = ScheduleStore(context).load()
            .filter { !it.done }
            .map { it to LocalDateTime.parse(it.start) }
            .filter { it.second.isAfter(now) }
            .minByOrNull { it.second }
        val text = if (next == null) {
            "등록된 다음 일정이 없습니다."
        } else {
            val minutes = java.time.Duration.between(now, next.second).toMinutes().toInt().coerceAtLeast(1)
            ReminderPlan.briefing(next.first.title, next.first.kind, next.first.place, next.second, minutes, false)
        }
        val askPlace = next?.first?.takeIf { it.kind == KIND_CLASS }?.place
        Haptics.play(context)
        Briefing.speak(context, text) { onSpoken(askPlace) }
        return text
    }

    /** 앱이 화면에 떠 있으면 바로 "안내할까요?" 대답 듣기를 시작시킴 (수업 + 장소일 때만) */
    fun askIfVisible(context: Context, item: SavedSchedule) {
        if (item.kind != KIND_CLASS || item.place == null || !MainActivity.visible) return
        try {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_ASK_NAV, item.place)
            )
        } catch (_: Exception) {
        }
    }

    /** 알림을 띄우고, 읽어 줄 브리핑 문장을 돌려줌 (알림 권한이 없으면 알림만 생략) */
    fun show(context: Context, item: SavedSchedule, minutesBefore: Int, nightBefore: Boolean): String {
        val text = ReminderPlan.briefing(
            item.title, item.kind, item.place, LocalDateTime.parse(item.start), minutesBefore, nightBefore
        )
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return text

        val manager = context.getSystemService(NotificationManager::class.java)
        // 진동은 Haptics에서 직접 주므로 채널의 기본 진동은 끔
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "일정 알림", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(false)
            }
        )

        val navigate = item.kind == KIND_CLASS && item.place != null
        val openIntent = Intent(context, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (navigate) openIntent.putExtra(MainActivity.EXTRA_NAV_PLACE, item.place)
        val open = PendingIntent.getActivity(
            context, item.id.hashCode(), openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 수업 + 장소: 화면이 꺼져 있어도 앱을 띄워서 "안내할까요?"에 대답할 수 있게 함
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(item.title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
        if (navigate) {
            val askIntent = Intent(context, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_ASK_NAV, item.place)
            val ask = PendingIntent.getActivity(
                context, item.id.hashCode() + 1, askIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.setFullScreenIntent(ask, true)
            builder.addAction(
                Notification.Action.Builder(null, "안내 시작", open).build()
            )
        }
        manager.notify(item.id.hashCode(), builder.build())
        return text
    }
}

/** 알람이 울리면 알림 + 진동 + 음성 브리핑, 재부팅 후에는 알람 다시 예약 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val items = ScheduleStore(context).load()
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            items.forEach { Reminder.schedule(context, it) }
            return
        }
        val id = intent.getLongExtra(EXTRA_ID, -1L)
        val item = items.firstOrNull { it.id == id && !it.done } ?: return
        val minutes = intent.getIntExtra(EXTRA_MINUTES, item.reminderMinutes)
        val night = intent.getBooleanExtra(EXTRA_NIGHT, false)

        val text = Reminder.show(context, item, minutes, night)
        if (isQuietMode(context)) return          // 방해 금지 중에는 조용히 알림만
        Haptics.play(context)
        val pending = goAsync()
        val done = { Reminder.askIfVisible(context, item); pending.finish() }
        if (VoiceSettings.isOn(context)) Briefing.speak(context, text) { done() } else done()
    }
}
