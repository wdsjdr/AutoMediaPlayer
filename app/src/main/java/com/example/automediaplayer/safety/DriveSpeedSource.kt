package com.example.automediaplayer.safety

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.automediaplayer.ui.ThemeSettings

/**
 * 车速来源抽象：回调在主线程，[speed] 为 null 表示当前无法得到速度。
 *
 * 优先级由 [MockDriveSpeedSource] 保证：mock > gps。
 */
interface DriveSpeedSource {

    fun start(callback: (speedKmh: Float?, source: String) -> Unit)

    fun stop()

    companion object {
        const val SOURCE_GPS = "gps"
        const val SOURCE_MOCK = "mock"
        const val SOURCE_CAR = "car"
        const val SOURCE_UNAVAILABLE = "gps-unavailable"

        /** debug 演示速度：`ui_settings.drive_demo_speed_kmh`，-1 表示关闭。 */
        const val KEY_DEMO_SPEED_KMH = "drive_demo_speed_kmh"
    }
}

/**
 * 真实 GPS 速度源。
 *
 * 只读取 [LocationManager.GPS_PROVIDER] 的 [Location.getSpeed]，不做导航、不上传。
 * 权限缺失 / 定位关闭 / 任何 SecurityException 都退化为 `(null, gps-unavailable)`，
 * 由策略侧保持 UNKNOWN，绝不崩溃。
 */
class LocationDriveSpeedSource(context: Context) : DriveSpeedSource {

    private val appContext = context.applicationContext
    private var listener: LocationListener? = null
    private var started = false

    override fun start(callback: (Float?, String) -> Unit) {
        if (started) return
        started = true

        val manager = runCatching {
            appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        }.getOrNull()
        if (manager == null) {
            callback(null, DriveSpeedSource.SOURCE_UNAVAILABLE)
            return
        }
        if (ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.i(TAG, "ACCESS_FINE_LOCATION not granted, speed unavailable")
            callback(null, DriveSpeedSource.SOURCE_UNAVAILABLE)
            return
        }
        val providerEnabled = runCatching {
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        }.getOrDefault(false)
        if (!providerEnabled) {
            Log.i(TAG, "GPS provider disabled, speed unavailable")
            callback(null, DriveSpeedSource.SOURCE_UNAVAILABLE)
            return
        }

        val locationListener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                callback(readSpeed(location), DriveSpeedSource.SOURCE_GPS)
            }

            override fun onProviderEnabled(provider: String) = Unit

            override fun onProviderDisabled(provider: String) {
                callback(null, DriveSpeedSource.SOURCE_UNAVAILABLE)
            }
        }
        listener = locationListener

        val registered = runCatching {
            manager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                UPDATE_INTERVAL_MS,
                MIN_DISTANCE_M,
                locationListener,
                Looper.getMainLooper(),
            )
        }.isSuccess
        if (!registered) {
            listener = null
            callback(null, DriveSpeedSource.SOURCE_UNAVAILABLE)
            return
        }

        // 冷启动时先用最近一次已知位置，避免几秒内一直无状态。
        runCatching { manager.getLastKnownLocation(LocationManager.GPS_PROVIDER) }
            .getOrNull()
            ?.let { location ->
                if (location.hasSpeed()) {
                    callback(readSpeed(location), DriveSpeedSource.SOURCE_GPS)
                }
            }
    }

    override fun stop() {
        if (!started) return
        started = false
        val active = listener
        listener = null
        if (active == null) return
        val manager = runCatching {
            appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        }.getOrNull() ?: return
        runCatching { manager.removeUpdates(active) }
    }

    private fun readSpeed(location: Location): Float? =
        if (location.hasSpeed()) (location.speed * MPS_TO_KMH).coerceAtLeast(0f) else null

    private companion object {
        const val TAG = "DriveSpeedSource"
        const val UPDATE_INTERVAL_MS = 1_000L
        const val MIN_DISTANCE_M = 0f
        const val MPS_TO_KMH = 3.6f
    }
}

/**
 * 演示速度源：优先读取 `ui_settings.drive_demo_speed_kmh`。
 *
 * - >= 0：直接上报该速度，来源 `mock`，每秒轮询一次，方便 adb 现场切换；
 * - < 0（默认 -1）：回退到 [fallback]（默认 GPS）。
 *
 * 这样同一套策略既能路测真实 GPS，也能在无 GPS 环境（模拟器 / 台架）验证限速逻辑。
 */
class MockDriveSpeedSource(
    context: Context,
    private val fallback: DriveSpeedSource = LocationDriveSpeedSource(context),
    private val pollMs: Long = 1_000L,
) : DriveSpeedSource {

    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var callback: ((Float?, String) -> Unit)? = null
    private var running = false
    private var usingFallback = false
    private var lastMockKmh: Float? = null

    private val poll = object : Runnable {
        override fun run() {
            if (!running) return
            val mockKmh = readMockKmh()
            if (mockKmh != null) {
                if (usingFallback) {
                    usingFallback = false
                    fallback.stop()
                }
                if (lastMockKmh != mockKmh) {
                    lastMockKmh = mockKmh
                    Log.i(TAG, "mock speed=$mockKmh")
                }
                callback?.invoke(mockKmh, DriveSpeedSource.SOURCE_MOCK)
            } else {
                lastMockKmh = null
                if (!usingFallback) {
                    usingFallback = true
                    fallback.start { speed, source -> callback?.invoke(speed, source) }
                }
            }
            handler.postDelayed(this, pollMs)
        }
    }

    override fun start(callback: (Float?, String) -> Unit) {
        if (running) return
        running = true
        this.callback = callback
        handler.post(poll)
    }

    override fun stop() {
        running = false
        handler.removeCallbacks(poll)
        callback = null
        if (usingFallback) {
            usingFallback = false
            fallback.stop()
        }
        lastMockKmh = null
    }

    private fun readMockKmh(): Float? {
        val prefs = appContext.getSharedPreferences(ThemeSettings.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getFloat(DriveSpeedSource.KEY_DEMO_SPEED_KMH, -1f)
        return if (raw >= 0f) raw else null
    }

    private companion object {
        const val TAG = "MockDriveSpeedSource"
    }
}
