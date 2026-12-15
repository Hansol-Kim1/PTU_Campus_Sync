package com.example.ptucampussync.nav

import android.content.Context
import android.location.Location
import com.example.ptucampussync.R
import com.example.ptucampussync.net.Net
import com.google.android.gms.maps.model.LatLng
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 건물 이름 → 좌표.
 * 1) res/raw/building_coords.json 에 직접 적어 둔 좌표
 * 2) 사용자가 지도에서 길게 눌러 알려 준 좌표 (저장됨)
 * 3) OpenStreetMap에서 평택시 안의 같은 이름 건물 검색
 * 4) 캠퍼스맵 그림 속 위치(campus_layout.json)와, 좌표를 아는 건물 2곳 이상으로 계산
 * 순서로 찾는다. 못 찾으면 null.
 */
object BuildingLocator {
    private const val CACHE = "building_cache"

    /** 네트워크를 쓰므로 백그라운드 스레드에서 호출 */
    fun resolve(context: Context, building: String, near: Location?): LatLng? {
        val key = BuildingNames.canonical(building)
        knownPositions(context)[key]?.let { return it }

        searchOsm(context, building, near)?.let { found ->
            remember(context, key, found)
            return found
        }
        return fromLayout(context, key)
    }

    /** 사용자가 지도에서 직접 알려 준 건물 위치를 저장 (다음부터는 바로 사용) */
    fun remember(context: Context, building: String, position: LatLng) {
        context.getSharedPreferences(CACHE, Context.MODE_PRIVATE).edit()
            .putString(BuildingNames.canonical(building), "${position.latitude},${position.longitude}").apply()
    }

    private fun readRaw(context: Context, resId: Int): JSONObject? = try {
        JSONObject(context.resources.openRawResource(resId).bufferedReader().use { it.readText() })
    } catch (e: Exception) {
        null
    }

    /** 실제 좌표를 아는 건물들: building_coords.json 에 적은 것 + 저장해 둔 것 (대표 이름 → 좌표) */
    private fun knownPositions(context: Context): Map<String, LatLng> {
        val result = HashMap<String, LatLng>()
        val prefs = context.getSharedPreferences(CACHE, Context.MODE_PRIVATE)
        for ((name, value) in prefs.all) {
            val p = (value as? String)?.split(",") ?: continue
            if (p.size == 2) result[BuildingNames.canonical(name)] =
                LatLng(p[0].toDouble(), p[1].toDouble())
        }
        // 직접 적어 둔 값이 가장 우선
        val arr = readRaw(context, R.raw.building_coords)?.optJSONArray("buildings")
        if (arr != null) for (i in 0 until arr.length()) {
            val b = arr.getJSONObject(i)
            if (b.isNull("lat") || b.isNull("lon")) continue
            val names = b.getJSONArray("names")
            result[BuildingNames.canonical(names.getString(0))] =
                LatLng(b.getDouble("lat"), b.getDouble("lon"))
        }
        return result
    }

    /** 캠퍼스맵 그림 속 위치로 계산 (좌표를 아는 건물이 2곳 이상 필요) */
    private fun fromLayout(context: Context, key: String): LatLng? {
        val arr = readRaw(context, R.raw.campus_layout)?.optJSONArray("buildings") ?: return null
        val layout = HashMap<String, Pair<Double, Double>>()
        for (i in 0 until arr.length()) {
            val b = arr.getJSONObject(i)
            layout[BuildingNames.canonical(b.getJSONArray("names").getString(0))] =
                b.getDouble("px") to b.getDouble("py")
        }
        val target = layout[key] ?: return null
        val anchors = knownPositions(context).mapNotNull { (name, pos) ->
            layout[name]?.let { Anchor(it.first, it.second, pos.latitude, pos.longitude) }
        }
        val estimate = LayoutEstimator.estimate(anchors, target.first, target.second) ?: return null
        return LatLng(estimate.first, estimate.second)
    }

    private fun searchOsm(context: Context, building: String, near: Location?): LatLng? = Net.use<LatLng?>(context) { open ->
        val names = BuildingNames.searchNames(building).joinToString("|")
        // 이름뿐 아니라 별칭/공식 이름 항목도 함께 검색
        val keys = "[~\"^(name|alt_name|official_name|name:ko)\$\"~\"$names\"]"
        // 1순위: 평택시 안, 2순위: 내 위치 주변 5km
        val area = "area[\"name\"=\"평택시\"][\"boundary\"=\"administrative\"]->.a;"
        val inCity = "nwr$keys(area.a);"
        val nearby = near?.let { "nwr$keys(around:5000,${it.latitude},${it.longitude});" } ?: ""
        val q = "[out:json][timeout:25];$area($inCity$nearby);out center 20;"
        for (endpoint in listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter"
        )) {
            try {
                val conn = open(URL(endpoint))
                conn.requestMethod = "POST"
                conn.connectTimeout = 15_000
                conn.readTimeout = 40_000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                conn.setRequestProperty("User-Agent", "PTUCampusSync/1.0 (student project)")
                conn.outputStream.use { it.write(("data=" + URLEncoder.encode(q, "UTF-8")).toByteArray()) }
                if (conn.responseCode != 200) continue
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val elements = JSONObject(body).getJSONArray("elements")
                val points = ArrayList<LatLng>()
                for (i in 0 until elements.length()) {
                    val e = elements.getJSONObject(i)
                    val src = e.optJSONObject("center") ?: e
                    if (src.has("lat") && src.has("lon")) {
                        points.add(LatLng(src.getDouble("lat"), src.getDouble("lon")))
                    }
                }
                if (points.isEmpty()) continue
                if (near == null) return@use points.first()
                // 결과가 여러 개면 내 위치에서 가장 가까운 것
                return@use points.minByOrNull {
                    val r = FloatArray(1)
                    Location.distanceBetween(near.latitude, near.longitude, it.latitude, it.longitude, r)
                    r[0]
                }
            } catch (_: Exception) {
                // 다음 서버 시도
            }
        }
        null
    }
}
