package com.example.automediaplayer.safety

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * v0.9.0 · 安全：车速感知的全局单例。
 *
 * MainActivity / VisualizerActivity / SettingsActivity 各自在 onStart/onStop 里成对调用
 * [start] / [stop]，内部按引用计数只保留一份 [LocationDriveSpeedSource] 与轮询，
 * 避免页面切换时反复注册定位监听。
 *
 * 状态始终在主线程更新，Activity 侧用 `repeatOnLifecycle(STARTED)` 收集即可。
 */
object DriveSafetyController {

    private const val TAG = "DriveSafetyController"

    private val _state = MutableStateFlow(DriveSafetyState())
    val state: StateFlow<DriveSafetyState> = _state.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    private var policy = DriveSafetyPolicy()
    private var source: DriveSpeedSource? = null
    private var refCount = 0
    private var lastLoggedMode: DriveMode? = null

    /** 已启动的引用数，仅用于调试/日志。 */
    val activeReferences: Int
        get() = synchronized(lock) { refCount }

    fun start(context: Context) {
        val appContext = context.applicationContext
        synchronized(lock) {
            refCount++
            if (refCount > 1) return
        }
        Log.i(TAG, "start speed tracking")
        policy.reset()
        val speedSource = MockDriveSpeedSource(appContext)
        source = speedSource
        // 先发布 UNKNOWN，避免上一轮残留的 DRIVING/PARKED 影响首帧。
        emit(DriveSafetyState(null, DriveMode.UNKNOWN, SOURCE_NONE))
        speedSource.start { speedKmh, sourceName -> onSpeed(speedKmh, sourceName) }
    }

    fun stop(context: Context) {
        synchronized(lock) {
            if (refCount == 0) return
            refCount--
            if (refCount > 0) return
        }
        Log.i(TAG, "stop speed tracking")
        val active = source
        source = null
        active?.stop()
        policy.reset()
        emit(DriveSafetyState())
    }

    fun isDriving(): Boolean = _state.value.mode == DriveMode.DRIVING

    /*
     * v0.9.7：`isDriverDisplay = false` 表示调用方跑在副驾屏上，行驶中同样放行。
     * 默认值 true 保持 0.9.6 的主驾语义，既有调用点无需改动。
     */
    fun canAutoEnterVisualizer(isDriverDisplay: Boolean = true): Boolean =
        DriveSafetyPolicy.canAutoEnterVisualizer(_state.value.mode, isDriverDisplay)

    fun canUseSearch(isDriverDisplay: Boolean = true): Boolean =
        DriveSafetyPolicy.canUseSearch(_state.value.mode, isDriverDisplay)

    fun canOpenSettings(isDriverDisplay: Boolean = true): Boolean =
        DriveSafetyPolicy.canOpenSettings(_state.value.mode, isDriverDisplay)

    private fun onSpeed(speedKmh: Float?, sourceName: String) {
        val nowMs = SystemClock.elapsedRealtime()
        runOnMain {
            val mode = policy.update(speedKmh, nowMs)
            emit(DriveSafetyState(speedKmh, mode, sourceName))
        }
    }

    private fun emit(next: DriveSafetyState) {
        val changed = _state.value != next
        if (changed) _state.value = next
        if (next.mode != lastLoggedMode) {
            lastLoggedMode = next.mode
            Log.i(TAG, "mode=${next.mode} speed=${next.speedKmh} source=${next.source}")
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}