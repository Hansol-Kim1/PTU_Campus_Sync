package com.example.ptucampussync.nav

import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.hypot

/** 캠퍼스맵 그림 속 위치(px, py)와 실제 좌표를 아는 건물 */
data class Anchor(val px: Double, val py: Double, val lat: Double, val lon: Double)

/**
 * 캠퍼스맵 그림(북쪽이 위)에서의 위치를 실제 좌표로 바꿔 준다.
 * 실제 좌표를 아는 건물이 2곳 이상 있어야 하고, 그 중 그림에서 가장 멀리 떨어진 두 곳으로 축척을 구한다.
 * 안드로이드 코드 없음.
 */
object LayoutEstimator {
    private const val M_PER_DEG_LAT = 111_320.0
    private const val MIN_PIXEL_DISTANCE = 60.0
    private const val MAX_ANGLE_DEG = 35.0

    fun estimate(anchors: List<Anchor>, px: Double, py: Double): Pair<Double, Double>? {
        if (anchors.size < 2) return null
        var best: Pair<Anchor, Anchor>? = null
        var bestDist = 0.0
        for (i in anchors.indices) for (j in i + 1 until anchors.size) {
            val d = hypot(anchors[i].px - anchors[j].px, anchors[i].py - anchors[j].py)
            if (d > bestDist) { bestDist = d; best = anchors[i] to anchors[j] }
        }
        val (a, b) = best ?: return null
        if (bestDist < MIN_PIXEL_DISTANCE) return null

        val mLon = M_PER_DEG_LAT * cos(Math.toRadians(a.lat))
        val de = (b.lon - a.lon) * mLon             // a -> b 동쪽 방향 거리(m)
        val dn = (b.lat - a.lat) * M_PER_DEG_LAT    // a -> b 북쪽 방향 거리(m)
        val geoDist = hypot(de, dn)
        if (geoDist < 1.0) return null

        // 그림 방향(오른쪽=동, 아래=남)과 실제 방향이 크게 다르면 입력이 잘못된 것
        val vx = b.px - a.px
        val vy = -(b.py - a.py)
        val cosAngle = (vx * de + vy * dn) / (bestDist * geoDist)
        val angle = Math.toDegrees(acos(cosAngle.coerceIn(-1.0, 1.0)))
        if (angle > MAX_ANGLE_DEG) return null

        val scale = geoDist / bestDist              // 그림 1px = 몇 m
        // 두 기준 건물에서 각각 계산한 뒤 평균
        fun from(anchor: Anchor): Pair<Double, Double> {
            val east = (px - anchor.px) * scale
            val north = -(py - anchor.py) * scale
            return (anchor.lat + north / M_PER_DEG_LAT) to (anchor.lon + east / mLon)
        }
        val p1 = from(a)
        val p2 = from(b)
        return ((p1.first + p2.first) / 2) to ((p1.second + p2.second) / 2)
    }
}
