package com.example.automediaplayer.safety

/**
 * v0.9.0 · 安全：车速派生的驾驶模式。
 *
 * - PARKED：0–5 km/h，全量 UI 与可交互可视化；
 * - DRIVING：>=10 km/h，禁止自动进入可视化、搜索与设置；
 * - UNKNOWN：无 GPS / 无速度，自动进入关闭，手动可视化允许但提示。
 *
 * 6..9 km/h 为滞回带，保持当前模式，避免在阈值附近抖动。
 */
enum class DriveMode { PARKED, DRIVING, UNKNOWN }

/**
 * 对外暴露的安全状态快照。
 *
 * @param speedKmh 最近一次采样的车速；null 表示不可用
 * @param mode 去抖后的驾驶模式
 * @param source 速度来源（gps / mock / gps-unavailable / none）
 */
data class DriveSafetyState(
    val speedKmh: Float? = null,
    val mode: DriveMode = DriveMode.UNKNOWN,
    val source: String = SOURCE_NONE,
)

/** 无速度来源时的占位，与 [DriveSpeedSource] 的字符串约定保持一致。 */
const val SOURCE_NONE: String = "none"

/**
 * 纯策略：不依赖 Android，便于单元测试。
 *
 * 语义：
 * - 目标模式发生变化时必须连续保持 [debounceMs] 才真正切换；
 * - 进入 DRIVING 用 10 km/h，离开 DRIVING 用 5 km/h（滞回）；
 * - 行驶中丢失车速不会退回 UNKNOWN：宁可保持限制，也不在 GPS 丢失时放开搜索/设置。
 */
class DriveSafetyPolicy(
    private val parkedMaxKmh: Float = PARKED_MAX_KMH,
    private val drivingMinKmh: Float = DRIVING_MIN_KMH,
    private val debounceMs: Long = CANDIDATE_DEBOUNCE_MS,
) {

    var mode: DriveMode = DriveMode.UNKNOWN
        private set

    var lastSpeedKmh: Float? = null
        private set

    private var candidate: DriveMode? = null
    private var candidateSinceMs: Long? = null

    /**
     * 输入一次速度采样并推进时间去抖，返回当前稳定模式。
     *
     * @param speedKmh null / NaN / 负数视为速度不可用
     * @param nowMs 单调时钟（例如 SystemClock.elapsedRealtime()）
     */
    fun update(speedKmh: Float?, nowMs: Long): DriveMode {
        lastSpeedKmh = speedKmh
        val target = targetFor(speedKmh)
        if (target == null || target == mode) {
            candidate = null
            candidateSinceMs = null
            return mode
        }
        val since = candidateSinceMs
        if (since == null || candidate != target) {
            candidate = target
            candidateSinceMs = nowMs
            return mode
        }
        if (nowMs - since >= debounceMs) {
            mode = target
            candidate = null
            candidateSinceMs = null
        }
        return mode
    }

    /** 控制器完全停止时复位，下一次启动从 UNKNOWN 重新建立判断。 */
    fun reset() {
        mode = DriveMode.UNKNOWN
        lastSpeedKmh = null
        candidate = null
        candidateSinceMs = null
    }

    /** null 表示“保持当前模式”（滞回带，或行驶中车速暂时丢失）。 */
    private fun targetFor(speedKmh: Float?): DriveMode? {
        if (speedKmh == null || speedKmh.isNaN() || speedKmh < 0f) {
            return if (mode == DriveMode.DRIVING) null else DriveMode.UNKNOWN
        }
        return when {
            speedKmh >= drivingMinKmh -> DriveMode.DRIVING
            speedKmh <= parkedMaxKmh -> DriveMode.PARKED
            else -> null
        }
    }

    companion object {
        const val PARKED_MAX_KMH = 5f
        const val DRIVING_MIN_KMH = 10f
        const val CANDIDATE_DEBOUNCE_MS = 3_000L

        fun canAutoEnterVisualizer(mode: DriveMode): Boolean = mode == DriveMode.PARKED

        fun canUseSearch(mode: DriveMode): Boolean = mode != DriveMode.DRIVING

        fun canOpenSettings(mode: DriveMode): Boolean = mode != DriveMode.DRIVING

        /*
         * v0.9.7 · 按 display 放宽：车载双屏中只有驾驶员屏需要行驶限制。
         * 副驾屏（isDriverDisplay = false）任何车速都放行，主驾行为与 0.9.6 完全一致。
         */

        fun canAutoEnterVisualizer(mode: DriveMode, isDriverDisplay: Boolean): Boolean =
            !isDriverDisplay || canAutoEnterVisualizer(mode)

        fun canUseSearch(mode: DriveMode, isDriverDisplay: Boolean): Boolean =
            !isDriverDisplay || canUseSearch(mode)

        fun canOpenSettings(mode: DriveMode, isDriverDisplay: Boolean): Boolean =
            !isDriverDisplay || canOpenSettings(mode)
    }
}