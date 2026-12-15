package com.example.ptucampussync.schedule

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.speech.RecognizerIntent
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material.Text
import com.example.ptucampussync.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val dateFormat = DateTimeFormatter.ofPattern("M월 d일 (E) HH:mm", Locale.KOREAN)

/** AI 호출이 실패한 이유를 짧게 표시 */
private fun failReason(e: Throwable): String = when {
    e is java.net.SocketTimeoutException -> "시간 초과"
    e is java.net.UnknownHostException -> "인터넷 연결 안 됨"
    else -> (e.message ?: e.javaClass.simpleName).take(30)
}

private fun format(start: String) = LocalDateTime.parse(start).format(dateFormat)

/**
 * 음성 일정 화면.
 * autoSpeak = true 이면 화면이 열리자마자 음성 인식을 시작한다.
 */
@Composable
fun ScheduleScreen(autoSpeak: Boolean, onClose: () -> Unit, onNavigate: (String) -> Unit = {}) {
    val context = LocalContext.current
    val store = remember { ScheduleStore(context) }
    val scope = rememberCoroutineScope()

    var saved by remember { mutableStateOf(store.load()) }
    var showTasks by remember { mutableStateOf(false) }   // false: 캘린더, true: 할 일
    var message by remember { mutableStateOf("일정을 말씀하세요") }
    var busy by remember { mutableStateOf(false) }
    var lastAdded by remember { mutableStateOf<SavedSchedule?>(null) }
    var pendingSentence by remember { mutableStateOf<String?>(null) }
    var voiceOn by remember { mutableStateOf(VoiceSettings.isOn(context)) }

    fun update(newItems: List<SavedSchedule>) {
        store.save(newItems)
        saved = store.load()
    }

    fun remove(item: SavedSchedule) {
        Reminder.cancel(context, item)
        item.eventId?.let { CalendarSaver.delete(context, it) }
        update(saved.filterNot { it.id == item.id })
        if (lastAdded?.id == item.id) lastAdded = null
    }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (!granted) message = "$message\n(알림 권한이 없어 알림은 오지 않아요)" }

    // 문장 분석 -> 워치 캘린더 저장 -> 앱 목록 저장 -> 알림 예약
    fun register(sentence: String) {
        if (busy) return
        busy = true
        lastAdded = null
        message = "\"$sentence\"\n분석 중..."
        scope.launch {
            val now = LocalDateTime.now()
            var method = "AI 분석"
            val parsed: ParsedSchedule? = if (BuildConfig.GEMINI_API_KEY.isEmpty()) {
                method = "규칙 분석(AI 키 없음)"
                RuleParser.parse(sentence, now)
            } else {
                try {
                    GeminiParser.parse(
                        sentence, now, BuildConfig.GEMINI_API_KEY, BuildConfig.GEMINI_MODEL
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("CampusSync", "AI 분석 실패", e)
                    method = "규칙 분석(AI 연결 실패: ${failReason(e)})"
                    RuleParser.parse(sentence, now)
                }
            }

            if (parsed == null) {
                message = "\"$sentence\"\n앞으로의 날짜와 시각을 넣어 다시 말해 주세요"
            } else {
                // 워치 시스템 캘린더에 저장
                val calendar: CalendarResult = if (CalendarSaver.hasPermission(context)) {
                    withContext(Dispatchers.IO) {
                        CalendarSaver.save(
                            context, parsed.title, parsed.start, parsed.reminderMinutes, parsed.place
                        )
                    }
                } else {
                    CalendarResult(null, "캘린더 권한이 없어 앱 안에만 저장")
                }

                val item = SavedSchedule(
                    id = System.currentTimeMillis(),
                    title = parsed.title,
                    start = parsed.start.toString(),
                    reminderMinutes = parsed.reminderMinutes,
                    eventId = calendar.eventId,
                    place = parsed.place,
                    kind = parsed.kind
                )
                update(saved + item)
                val stages = Reminder.schedule(context, item)
                lastAdded = item
                message = "등록 완료 · $method\n${item.title}\n${format(item.start)}\n" +
                    (item.place?.let { "$it\n" } ?: "") +
                    "${ReminderPlan.describe(stages)}\n${calendar.note}"

                // 알림 권한은 첫 등록 후에 요청 (음성 인식 화면과 겹치지 않게)
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            busy = false
        }
    }

    val calendarPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // 허용하지 않아도 앱 안 목록에는 저장
        val sentence = pendingSentence
        pendingSentence = null
        if (sentence != null) register(sentence)
    }

    fun registerWithPermission(sentence: String) {
        if (CalendarSaver.hasPermission(context)) {
            register(sentence)
        } else {
            pendingSentence = sentence
            calendarPermission.launch(CalendarSaver.PERMISSIONS)
        }
    }

    val speech = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val sentence = result.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (result.resultCode == Activity.RESULT_OK && !sentence.isNullOrBlank()) {
            registerWithPermission(sentence)
        } else {
            message = "음성을 인식하지 못했어요\n다시 말하려면 아래 버튼을 누르세요"
        }
    }

    fun startSpeech() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
        try {
            speech.launch(intent)
        } catch (e: ActivityNotFoundException) {
            message = "이 기기에서는 음성 인식을 쓸 수 없어요"
        }
    }

    // 아래(뒤로) 버튼으로 열렸으면 바로 말하기 시작
    LaunchedEffect(Unit) { if (autoSpeak) startSpeech() }

    ScalingLazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0D1117))
            // 뒤에 있는 지도가 눌리지 않도록 터치를 가로챔
            .clickable(remember { MutableInteractionSource() }, indication = null) {},
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item {
            Text(
                text = message,
                color = Color.White,
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
            )
        }
        item { Pill("다시 말하기", Color(0xFF2563EB)) { startSpeech() } }
        lastAdded?.let { added ->
            item { Pill("방금 등록 취소", Color(0xFF7F1D1D)) { remove(added) } }
        }
        item {
            Pill(
                if (voiceOn) "음성 브리핑 켜짐" else "음성 브리핑 꺼짐",
                if (voiceOn) Color(0xFF0F766E) else Color(0xFF475569)
            ) { voiceOn = VoiceSettings.toggle(context) }
        }
        item { Pill("캘린더 진단", Color(0xFF334155)) { message = CalendarSaver.diagnose(context) } }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill("캘린더", if (!showTasks) Color(0xFF0F766E) else Color(0xFF1E293B)) {
                    showTasks = false
                }
                Pill("할 일", if (showTasks) Color(0xFF0F766E) else Color(0xFF1E293B)) {
                    showTasks = true
                }
            }
        }
        if (saved.isEmpty()) {
            item { Text("등록된 일정이 없어요", color = Color.Gray, fontSize = 11.sp) }
        }
        items(saved.size) { index ->
            val item = saved[index]
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF1E293B))
                    .clickable(enabled = showTasks) {
                        val changed = item.copy(done = !item.done)
                        if (changed.done) Reminder.cancel(context, item)
                        else Reminder.schedule(context, changed)
                        update(saved.map { if (it.id == item.id) changed else it })
                    }
                    .padding(8.dp)
            ) {
                val mark = if (showTasks) (if (item.done) "☑ " else "☐ ") else ""
                Text(
                    text = mark + item.title,
                    color = if (item.done) Color.Gray else Color.White,
                    fontSize = 12.sp,
                    textDecoration = if (item.done) TextDecoration.LineThrough else null
                )
                Text(format(item.start), color = Color(0xFFFACC15), fontSize = 10.sp)
                item.place?.let { place ->
                    Text(place, color = Color(0xFF93C5FD), fontSize = 10.sp)
                }
                if (item.eventId != null) {
                    Text("캘린더에 저장됨", color = Color(0xFF4ADE80), fontSize = 9.sp)
                }
                Row {
                    item.place?.let { place ->
                        Text(
                            text = "길 안내",
                            color = Color(0xFF60A5FA),
                            fontSize = 10.sp,
                            modifier = Modifier.clickable { onNavigate(place) }.padding(top = 4.dp, end = 12.dp)
                        )
                    }
                    Text(
                        text = "삭제",
                        color = Color(0xFFF87171),
                        fontSize = 10.sp,
                        modifier = Modifier.clickable { remove(item) }.padding(top = 4.dp, end = 12.dp)
                    )
                }
            }
        }
        item { Pill("지도로 돌아가기", Color(0xFF334155), onClose) }
    }
}

@Composable
private fun Pill(label: String, color: Color, onClick: () -> Unit) {
    Text(
        text = label,
        color = Color.White,
        fontSize = 12.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp)
    )
}
