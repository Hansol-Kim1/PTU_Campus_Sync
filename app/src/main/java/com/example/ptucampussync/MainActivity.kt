package com.example.ptucampussync

import android.location.Location
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Text
import com.example.ptucampussync.location.rememberGpsState
import com.example.ptucampussync.schedule.Briefing
import com.example.ptucampussync.schedule.Reminder
import com.example.ptucampussync.schedule.ScheduleScreen
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.CameraMoveStartedReason
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.MarkerState
import com.google.maps.android.compose.Polyline
import com.google.maps.android.compose.rememberCameraPositionState
import com.example.ptucampussync.nav.BuildingLocator
import com.example.ptucampussync.nav.BuildingNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val FOLLOW_ZOOM = 18f        // 내 위치를 따라갈 때의 확대 수준
private const val DOUBLE_PRESS_MS = 450L   // 아래 버튼 두 번 누르기로 보는 간격
private const val ARRIVE_RADIUS_M = 15     // 도착으로 보는 거리(m)
private const val MAX_ARRIVE_ACCURACY_M = 25f  // 도착 판정에 필요한 GPS 정확도(m)

class MainActivity : ComponentActivity() {
    private var showSchedule by mutableStateOf(false)
    private var autoSpeak by mutableStateOf(false)
    /** 안내할 장소 (알림의 "안내 시작"이나 일정 목록의 "안내"에서 전달됨) */
    private var navPlace by mutableStateOf<String?>(null)

    companion object {
        const val EXTRA_NAV_PLACE = "nav_place"
        /** 알람 브리핑 뒤 "안내할까요?" 대답을 듣기 위해 앱을 띄울 때 쓰는 값 (장소) */
        const val EXTRA_ASK_NAV = "ask_nav"
        @Volatile var visible = false
    }

    private var lastAskAt = 0L

    override fun onStart() {
        super.onStart()
        visible = true
    }

    override fun onStop() {
        visible = false
        super.onStop()
    }

    private fun askWhenQuiet(place: String, tries: Int = 0) {
        // 브리핑을 읽는 동안에는 기다렸다가, 끝나면 대답 듣기 시작
        if (Briefing.speaking && tries < 60) {
            handler.postDelayed({ askWhenQuiet(place, tries + 1) }, 300)
        } else {
            askNavigation(place)
        }
    }

    private fun handleIntent(intent: android.content.Intent?) {
        val ask = intent?.getStringExtra(EXTRA_ASK_NAV)
        if (ask != null) {
            intent?.removeExtra(EXTRA_ASK_NAV)
            val now = System.currentTimeMillis()
            if (now - lastAskAt > 20_000L) {          // 같은 알림으로 두 번 묻지 않도록
                lastAskAt = now
                setShowWhenLocked(true)
                setTurnScreenOn(true)                 // 꺼진 화면 켜기
                closeVoice()
                Toast.makeText(this, "안내할까요? (네 / 아니요)", Toast.LENGTH_LONG).show()
                askWhenQuiet(ask)
            }
            return
        }
        val place = intent?.getStringExtra(EXTRA_NAV_PLACE) ?: return
        navPlace = place
        closeVoice()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** 브리핑 뒤에 "안내할까요?"에 대한 대답을 듣고, 긍정이면 길 안내 시작 */
    private var askPlace: String? = null
    private val answerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val place = askPlace
        askPlace = null
        val heard = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS).orEmpty()
        if (place != null && result.resultCode == RESULT_OK && heard.any { isYes(it) }) {
            Toast.makeText(this, "안내를 시작합니다", Toast.LENGTH_SHORT).show()
            navPlace = place
        } else if (place != null && result.resultCode == RESULT_OK) {
            Toast.makeText(this, "안내하지 않을게요", Toast.LENGTH_SHORT).show()
        }
    }

    private fun isYes(sentence: String): Boolean {
        val t = sentence.replace(" ", "")
        val no = listOf("아니", "싫", "안해", "괜찮", "됐")
        val yes = listOf("응", "네", "예", "그래", "좋아", "시작", "안내", "해줘", "해주세요", "오케이", "ok", "OK")
        return no.none { t.contains(it) } && yes.any { t.contains(it) }
    }

    private fun askNavigation(place: String) {
        askPlace = place
        try {
            answerLauncher.launch(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "안내할까요? (네 / 아니요)")
            )
        } catch (e: Exception) {
            askPlace = null
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var openPending: Runnable? = null

    /**
     * 지도 화면에서 아래 버튼:
     * 한 번 -> 음성 일정 화면(말하기), 짧은 간격으로 두 번 -> 다음 일정의 음성 브리핑 바로 듣기
     */
    private fun onBackOnMap() {
        val pending = openPending
        if (pending != null) {
            handler.removeCallbacks(pending)
            openPending = null
            val text = Reminder.preview(this) { place -> if (place != null) askNavigation(place) }
            Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        } else {
            val open = Runnable { openPending = null; openVoice() }
            openPending = open
            handler.postDelayed(open, DOUBLE_PRESS_MS)
        }
    }

    /** 지도 화면에서 음성 일정 화면을 열고 바로 말하기 시작 */
    private fun openVoice() {
        autoSpeak = true
        showSchedule = true
    }

    /** 지도 화면에서 일정 목록 화면을 열기 (말하기는 시작하지 않음) */
    private fun openList() {
        autoSpeak = false
        showSchedule = true
    }

    private fun closeVoice() {
        showSchedule = false
        autoSpeak = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            Box(Modifier.fillMaxSize()) {
                // 지도는 계속 유지하고 일정 화면을 위에 덮음 (목적지가 사라지지 않음)
                if (BuildConfig.HAS_MAPS_KEY) {
                    CampusMapApp(
                        navPlace = navPlace,
                        onNavConsumed = { navPlace = null },
                        onOpenList = { openList() }
                    )
                } else {
                    MissingKeyScreen()
                }
                if (showSchedule) {
                    ScheduleScreen(
                        autoSpeak = autoSpeak,
                        onClose = { closeVoice() },
                        onNavigate = { place -> navPlace = place; closeVoice() }
                    )
                }
                // 아래(뒤로) 버튼: 지도에서는 한 번=음성 일정, 두 번=음성 브리핑 듣기
                // 일정 화면에서는 지도로 복귀
                // 앱을 나갈 때는 위쪽(홈) 버튼을 사용
                BackHandler(enabled = true) {
                    if (showSchedule) closeVoice() else onBackOnMap()
                }
            }
        }
    }

    // 추가 물리 버튼이 있는 워치용 (갤럭시 워치는 해당 없음)
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val stem = keyCode == KeyEvent.KEYCODE_STEM_1 ||
            keyCode == KeyEvent.KEYCODE_STEM_2 ||
            keyCode == KeyEvent.KEYCODE_STEM_3
        if (stem) {
            if (!showSchedule) openVoice()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

@Composable
fun MissingKeyScreen() {
    Box(Modifier.fillMaxSize().background(Color(0xFF0D1117)), contentAlignment = Alignment.Center) {
        Text(
            text = "지도 API 키 필요\nlocal.properties에\nMAPS_API_KEY 입력",
            color = Color.White,
            fontSize = 12.sp,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun CampusMapApp(
    navPlace: String? = null,
    onNavConsumed: () -> Unit = {},
    onOpenList: () -> Unit = {}
) {
    val gps = rememberGpsState()
    val location = gps.location
    val myPosition = location?.let { LatLng(it.latitude, it.longitude) }
    val context = LocalContext.current

    // 위치를 받기 전에는 한국 전체를 보여줌
    val camera = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(LatLng(36.5, 127.8), 7f)
    }
    val scope = rememberCoroutineScope()
    var mapReady by remember { mutableStateOf(false) }
    var following by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var destination by remember { mutableStateOf<LatLng?>(null) }

    // 손으로 지도를 움직이면 따라가기 해제
    LaunchedEffect(camera.isMoving) {
        if (camera.isMoving && camera.cameraMoveStartedReason == CameraMoveStartedReason.GESTURE) {
            following = false
        }
    }

    // 따라가기 상태에서는 GPS가 바뀔 때마다 지도 중심 이동
    LaunchedEffect(mapReady, following, myPosition) {
        if (mapReady && following && myPosition != null) {
            val update = if (zoomed) CameraUpdateFactory.newLatLng(myPosition)
            else CameraUpdateFactory.newLatLngZoom(myPosition, FOLLOW_ZOOM)
            camera.move(update)
            zoomed = true
        }
    }

    // 안내할 장소가 오면 건물 위치를 찾아 목적지로 지정
    var navLabel by remember { mutableStateOf<String?>(null) }
    var navMessage by remember { mutableStateOf<String?>(null) }
    // 건물 위치를 못 찾았을 때: 다음에 길게 누른 곳을 그 건물의 위치로 저장
    var pendingBuilding by remember { mutableStateOf<String?>(null) }
    val locationNow by rememberUpdatedState(location)
    LaunchedEffect(navPlace) {
        val place = navPlace ?: return@LaunchedEffect
        val parsed = BuildingNames.parse(place)
        navMessage = "${parsed.building} 찾는 중"
        val found = withContext(Dispatchers.IO) {
            try {
                BuildingLocator.resolve(context, parsed.building, locationNow)
            } catch (e: Exception) {
                Log.w("CampusSync", "건물 위치 찾기 실패: ${e.message}", e)
                null
            }
        }
        if (found != null) {
            destination = found
            navLabel = parsed.building + (parsed.room?.let { " ${it}호" } ?: "")
            navMessage = null
        } else {
            navLabel = null
            pendingBuilding = parsed.building
            navMessage = "${parsed.building} 위치 모름: 지도를 길게 눌러 알려 주세요"
        }
        onNavConsumed()
    }

    // 목적지까지의 직선 거리(m)
    val distance: Int? = if (location != null && destination != null) {
        val result = FloatArray(1)
        Location.distanceBetween(
            location.latitude, location.longitude,
            destination!!.latitude, destination!!.longitude, result
        )
        result[0].roundToInt()
    } else null

    // 도착하면 목적지 핀과 선을 지움 (정확도가 나쁠 때는 도착으로 보지 않음)
    var arrived by remember { mutableStateOf(false) }
    LaunchedEffect(distance) {
        val accurate = location?.let { !it.hasAccuracy() || it.accuracy <= MAX_ARRIVE_ACCURACY_M } ?: false
        if (distance != null && distance <= ARRIVE_RADIUS_M && accurate) {
            destination = null
            navLabel = null
            arrived = true
        }
    }
    // "도착" 표시는 3초 뒤에 사라짐
    LaunchedEffect(arrived) {
        if (arrived) {
            delay(3000)
            arrived = false
        }
    }

    Box(Modifier.fillMaxSize()) {
        GoogleMap(
            modifier = Modifier.fillMaxSize(),
            cameraPositionState = camera,
            properties = MapProperties(isMyLocationEnabled = gps.hasPermission),
            // 확대/축소는 오른쪽 +/- 버튼, 두 번 탭, 핀치로 사용
            uiSettings = MapUiSettings(
                compassEnabled = false,
                mapToolbarEnabled = false,
                myLocationButtonEnabled = false,
                rotationGesturesEnabled = false,
                tiltGesturesEnabled = false,
                zoomControlsEnabled = false
            ),
            // 원형 화면에서 구글 로고가 잘리지 않도록 여백
            contentPadding = PaddingValues(horizontal = 40.dp, vertical = 24.dp),
            onMapLoaded = { mapReady = true },
            // 길게 눌러 목적지 지정
            onMapLongClick = {
                destination = it
                val building = pendingBuilding
                if (building != null) {
                    // 못 찾은 건물의 위치를 사용자가 알려 줌 -> 저장해 두고 다음부터 사용
                    BuildingLocator.remember(context, building, it)
                    navLabel = building
                    navMessage = null
                    pendingBuilding = null
                } else {
                    navLabel = null
                }
                Log.d("CampusSync", "목적지 \"lat\": ${it.latitude}, \"lon\": ${it.longitude}")
            }
        ) {
            destination?.let { target ->
                val markerState = remember(target) { MarkerState(position = target) }
                Marker(state = markerState, title = "목적지")
                if (myPosition != null) {
                    Polyline(points = listOf(myPosition, target), color = Color(0xFF2563EB), width = 6f)
                }
            }
        }

        // 오른쪽 가운데: 확대(+) / 축소(-) 버튼
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ZoomButton("+") { scope.launch { camera.animate(CameraUpdateFactory.zoomIn()) } }
            ZoomButton("−") { scope.launch { camera.animate(CameraUpdateFactory.zoomOut()) } }
        }

        // 왼쪽 가운데: 일정 목록 열기
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 6.dp)
        ) {
            ZoomButton("일정", fontSize = 11.sp, onClick = onOpenList)
        }

        // 하단: 필요할 때만 작게 표시 (평소에는 지도만 보임)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val note: String? = when {
                !gps.hasPermission -> "위치 권한 허용 (탭)"
                gps.error != null -> gps.error
                location == null -> "GPS 찾는 중"
                arrived -> "도착"
                navMessage != null -> navMessage
                distance != null -> (navLabel?.let { "$it · " } ?: "") + "${distance}m"
                else -> null
            }
            if (note != null) {
                Text(
                    text = note,
                    color = Color.White,
                    fontSize = 9.sp,
                    modifier = Modifier
                        .background(Color(0x990D1117))
                        .clickable { if (!gps.hasPermission) gps.requestPermission() }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            val target = destination
            if (following && target != null) {
                // 내 위치를 보고 있을 때: 도착지점 보기 (누르면 이 버튼이 "내 위치"로 바뀜)
                Text(
                    text = "도착지점",
                    color = Color.White,
                    fontSize = 9.sp,
                    modifier = Modifier
                        .background(Color(0xCCDC2626))
                        .clickable {
                            following = false
                            scope.launch {
                                camera.animate(CameraUpdateFactory.newLatLngZoom(target, FOLLOW_ZOOM))
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            if (!following) {
                Text(
                    text = "내 위치",
                    color = Color.White,
                    fontSize = 9.sp,
                    modifier = Modifier
                        .background(Color(0xCC2563EB))
                        .clickable { following = true; zoomed = false }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun ZoomButton(label: String, fontSize: androidx.compose.ui.unit.TextUnit = 18.sp, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(Color(0xCC0D1117))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(text = label, color = Color.White, fontSize = fontSize)
    }
}
