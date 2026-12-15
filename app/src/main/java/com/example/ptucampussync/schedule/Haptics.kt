package com.example.ptucampussync.schedule

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.util.Locale
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener

/** 알림이 올 때 손목에 주는 진동 */
object Haptics {
    // 짧게 두 번 톡톡, 마지막에 조금 길게 (부드러운 느낌)
    private val timings = longArrayOf(0, 70, 90, 70, 90, 180)
    private val amplitudes = intArrayOf(0, 110, 0, 110, 0, 190)

    fun play(context: Context) {
        val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        if (vibrator?.hasVibrator() != true) return
        try {
            vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
        } catch (_: Exception) {
            vibrator.vibrate(VibrationEffect.createWaveform(timings, -1))
        }
    }
}

/** 방해 금지 모드에서는 진동과 음성을 쓰지 않는다 */
fun isQuietMode(context: Context): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java)
    return manager.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
}

/** 음성 브리핑 켜기/끄기 설정 */
object VoiceSettings {
    private const val KEY = "voice_briefing"
    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun isOn(context: Context) = prefs(context).getBoolean(KEY, true)
    fun toggle(context: Context): Boolean {
        val now = !isOn(context)
        prefs(context).edit().putBoolean(KEY, now).apply()
        return now
    }
}

/** 문장을 소리 내어 읽어 주는 음성 브리핑 (TTS) */
object Briefing {
    private const val TIMEOUT_MS = 15_000L

    /** 지금 음성 브리핑을 읽는 중인지 (읽는 동안에는 대답 듣기를 시작하지 않음) */
    @Volatile var speaking = false

    /** 읽기가 끝나거나 실패/시간 초과가 되면 onFinished를 한 번 호출 */
    fun speak(context: Context, text: String, onFinished: () -> Unit) {
        speaking = true
        val handler = Handler(Looper.getMainLooper())
        var engine: TextToSpeech? = null
        var finished = false
        fun finish() {
            if (finished) return
            finished = true
            speaking = false
            try { engine?.shutdown() } catch (_: Exception) {}
            onFinished()
        }
        engine = TextToSpeech(context.applicationContext) { status ->
            val tts = engine
            if (status != TextToSpeech.SUCCESS || tts == null) {
                handler.post { finish() }
                return@TextToSpeech
            }
            tts.language = Locale.KOREAN
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { handler.post { finish() } }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { handler.post { finish() } }
            })
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "briefing")
        }
        handler.postDelayed({ finish() }, TIMEOUT_MS)
    }
}
