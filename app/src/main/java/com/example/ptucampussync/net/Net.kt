package com.example.ptucampussync.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 워치는 기본적으로 느린 연결(블루투스 중계 등)만 쓰는 경우가 있어서,
 * 큰 데이터를 받을 때는 Wi-Fi/모바일 망을 따로 요청한 뒤 그 망으로 접속한다.
 * 요청이 안 되면(Wi-Fi 없음 등) 기본 연결로 시도한다.
 */
object Net {
    private const val WAIT_SECONDS = 8L

    fun <T> use(context: Context, block: (open: (URL) -> HttpURLConnection) -> T): T {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        var network: Network? = null
        var callback: ConnectivityManager.NetworkCallback? = null
        try {
            val latch = CountDownLatch(1)
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(net: Network) {
                    network = net
                    latch.countDown()
                }
            }
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .build()
            cm.requestNetwork(request, cb)
            callback = cb
            latch.await(WAIT_SECONDS, TimeUnit.SECONDS)
        } catch (_: Exception) {
            // 권한 없음 등: 기본 연결 사용
        }
        try {
            val net = network
            return block { url ->
                (if (net != null) net.openConnection(url) else url.openConnection()) as HttpURLConnection
            }
        } finally {
            try { callback?.let { cm.unregisterNetworkCallback(it) } } catch (_: Exception) {}
        }
    }
}
