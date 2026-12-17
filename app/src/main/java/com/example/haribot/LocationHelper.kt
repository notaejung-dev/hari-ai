package com.example.haribot

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.Locale

// 태블릿 위치(GPS·네트워크)를 읽어 "경상북도 구미시 OO동" 같은 지역 이름으로 바꿔 준다.
// 구글 플레이 서비스 없이 기기 기본 기능(LocationManager, Geocoder)만 쓴다(무료).
class LocationHelper(private val context: Context) {

    private val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val mainHandler = Handler(Looper.getMainLooper())

    // 마지막으로 알아낸 지역 이름과 그 시각
    @Volatile var placeName: String = ""
        private set
    @Volatile private var updatedAt = 0L
    @Volatile private var busy = false

    // 위치 권한이 있는지
    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    // 30분이 지났거나 아직 모르면 위치를 새로 읽는다. 알아내면 onPlace로 지역 이름을 넘긴다
    @SuppressLint("MissingPermission")
    fun refreshIfStale(onPlace: (String) -> Unit) {
        if (!hasPermission() || busy) return
        if (placeName.isNotBlank() && System.currentTimeMillis() - updatedAt < REFRESH_MS) return
        busy = true
        // 1) 최근에 기기가 알고 있던 위치가 있으면 먼저 쓴다(빠르고 배터리를 안 씀)
        val last = bestLastKnown()
        if (last != null && System.currentTimeMillis() - last.time < REFRESH_MS) {
            toPlace(last, onPlace)
            return
        }
        // 2) 없으면 네트워크 위치를 한 번만 받아 온다(실내에서도 잘 잡힘). 20초 안에 안 오면 포기
        val provider = when {
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> null
        }
        if (provider == null) {
            // 위치 기능이 꺼져 있으면 예전 위치라도 쓴다
            if (last != null) toPlace(last, onPlace) else busy = false
            return
        }
        var done = false
        lateinit var listener: LocationListener
        val giveUp = Runnable {
            if (!done) {
                done = true
                manager.removeUpdates(listener)
                if (last != null) toPlace(last, onPlace) else busy = false
            }
        }
        listener = LocationListener { loc ->
            if (!done) {
                done = true
                mainHandler.removeCallbacks(giveUp)
                manager.removeUpdates(listener)
                toPlace(loc, onPlace)
            }
        }
        try {
            manager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
            mainHandler.postDelayed(giveUp, 20_000)
        } catch (_: Exception) {
            busy = false
        }
    }

    // 여러 방법으로 알고 있는 마지막 위치 중 가장 최근 것
    @SuppressLint("MissingPermission")
    private fun bestLastKnown(): Location? =
        listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { p -> runCatching { manager.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.time }

    // 좌표를 지역 이름으로 바꾼다(인터넷이 필요한 기기 기능이라 별도 스레드에서)
    private fun toPlace(loc: Location, onPlace: (String) -> Unit) {
        Thread {
            val name = try {
                @Suppress("DEPRECATION")
                val a = Geocoder(context, Locale.KOREA).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()
                if (a == null) "" else HariText.placeName(a.adminArea, a.locality, a.subLocality, a.thoroughfare)
            } catch (_: Exception) {
                ""
            }
            if (name.isNotBlank()) {
                placeName = name
                updatedAt = System.currentTimeMillis()
                mainHandler.post { onPlace(name) }
            }
            busy = false
        }.start()
    }

    companion object {
        // 위치를 다시 읽는 간격(책상 위 태블릿이라 30분이면 충분)
        private const val REFRESH_MS = 30 * 60 * 1000L
    }
}
