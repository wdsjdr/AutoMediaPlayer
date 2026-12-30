package com.example.automediaplayer.ui

/**
 * 副驾屏展示策略（纯 JVM，无 Android 依赖，便于单元测试）。
 *
 * v1.0.1 架构调整后，副屏改由真实 Activity（[PassengerDisplayActivity]）承载，
 * 由系统任务栈管理前后台，不再有 Presentation 窗口、延迟重投或失焦自动抑制。
 *
 * v1.0.2 起默认双屏启动：
 * - 每个新建的主屏 MainActivity 实例在首次 onResume（或随后副屏 onDisplayAdded）时，
 *   通过 [shouldAutoOpenOnLaunch] 判断是否自动打开一次副屏，由 MainActivity 保证
 *   「每个新主实例只自动尝试一次」；
 * - [shouldAutoOpenOnLaunch] 只受三类状态控制：显示器可用（[displayAvailable]）、
 *   当前实例是否位于副屏（isPassengerDisplay）、以及进程级「用户本次运行已点 ×」
 *   （[closedByUser]）。上次运行持久化的 prefs suppressed 不会阻止新一次冷启动默认双屏；
 * - 只有用户在主屏点「副屏」按钮调用 [onUserOpenPassenger] 才清除 closedByUser / suppressed
 *   并返回是否允许启动；
 * - 副屏点 × 调用 [onUserClosePassenger] 置 suppressed=true 且 closedByUser=true，
 *   本次进程内之后任何自动事件都不会重投，只能再次由 [onUserOpenPassenger] 显式清除；
 * - 自动事件（服务绑定、内部页面返回、Registry 释放、副屏 Activity onStop 等）本身
 *   不会直接拉起副屏（返回 false / Unit）；
 * - 副屏 Activity onStop 只释放占用（由宿主调用 Registry.release），不写永久抑制。
 *
 * 主屏 MainActivity 与副屏 [PassengerDisplayActivity] 通过 [forProcess] 共享同一个
 * 进程级实例；进程重启后自动重置。单元测试使用独立新实例，或用
 * [resetForProcessForTest] 重置进程单例。
 */
class PassengerDisplayPolicy(
    initialSuppressed: Boolean = false,
    initialClosedByUser: Boolean = false,
) {

    /** 用户手动关闭（×）后为 true；持久化由调用方同步 [PassengerDisplaySettings]。 */
    var suppressed: Boolean = initialSuppressed
        private set

    /** 副屏显示器当前是否可用。 */
    var displayAvailable: Boolean = true
        private set

    /**
     * 本次进程运行内用户是否点过副屏 ×。
     * 只由 [onUserClosePassenger] 置 true、[onUserOpenPassenger] 清除；进程重启自动重置。
     * 注意：[syncSuppressed]（上次运行持久化的 prefs）不会改动它。
     */
    var closedByUser: Boolean = initialClosedByUser
        private set

    /** 当前是否允许显式打开（只看显示器是否可用，与 suppressed 无关）。 */
    fun canOpenExplicitly(): Boolean = displayAvailable

    /**
     * v1.0.2 冷启动 / 首次打开主界面是否应自动打开副屏（默认双屏）。
     *
     * 只受显示器可用、当前实例是否为副屏、进程级「本次运行已点 ×」控制；
     * 上次运行残留的 prefs suppressed 不阻止新一次冷启动的默认双屏。
     */
    fun shouldAutoOpenOnLaunch(isPassengerDisplay: Boolean): Boolean =
        displayAvailable && !isPassengerDisplay && !closedByUser

    /**
     * 主屏「副屏」按钮：用户显式打开。
     *
     * 清除抑制与进程级关闭标记；返回本次是否应真正向副屏发起启动 Intent。
     */
    fun onUserOpenPassenger(): Boolean {
        suppressed = false
        closedByUser = false
        return displayAvailable
    }

    /** 自动启动成功后清除（prefs 同步的）抑制；不改动 closedByUser。 */
    fun onAutoOpened() {
        suppressed = false
    }

    /** 副屏点 ×：真正关闭并抑制，本次进程内之后只能由 [onUserOpenPassenger] 重新打开。 */
    fun onUserClosePassenger() {
        suppressed = true
        closedByUser = true
    }

    // ---------------------------------------------------------------------
    // 自动事件：本身均不触发副屏启动（自动打开资格统一由 shouldAutoOpenOnLaunch 判定）
    // ---------------------------------------------------------------------

    /** 主屏冷启动（自动启动由 MainActivity 按 shouldAutoOpenOnLaunch 驱动，这里恒 false）。 */
    fun onColdStart(): Boolean = false

    /** 主屏 / 副屏 Service 绑定成功。 */
    fun onServiceConnected(): Boolean = false

    /** 副屏 Activity onStop：只代表退到后台，不写永久抑制。 */
    fun onPassengerActivityStopped() = Unit

    /** 副屏 Activity onResume。 */
    fun onPassengerActivityResumed() = Unit

    /** 副屏内部跳转（设置 / 点歌）开始。 */
    fun onInternalTransitionStarted() = Unit

    /** 副屏内部子页面返回：不会额外启动或拉起副屏。 */
    fun onInternalReturned(): Boolean = false

    /** PassengerDisplayRegistry 释放副屏占用：不会自动恢复展示。 */
    fun onRegistryReleased(): Boolean = false

    // ---------------------------------------------------------------------
    // 显示器热插拔
    // ---------------------------------------------------------------------

    /**
     * 副屏重新插入：只更新可用性，不自动清除抑制、不直接返回展示资格。
     * MainActivity 在回调后按 [shouldAutoOpenOnLaunch] + autoLaunchPending 决定是否尝试。
     */
    fun onDisplayAdded(): Boolean {
        displayAvailable = true
        return false
    }

    /** 副屏被移除：不可用并抑制；不写 closedByUser，重新插入后可用性恢复。 */
    fun onDisplayRemoved() {
        displayAvailable = false
        suppressed = true
    }

    // ---------------------------------------------------------------------
    // 外部状态同步（prefs / DisplayManager）
    // ---------------------------------------------------------------------

    /** 同步 prefs 中的 suppressed；不会改动进程级 [closedByUser]。 */
    fun syncSuppressed(value: Boolean) {
        suppressed = value
    }

    fun syncDisplayAvailable(value: Boolean) {
        displayAvailable = value
    }

    companion object {
        @Volatile
        private var processInstance: PassengerDisplayPolicy? = null

        /** 进程级共享单例：主屏 MainActivity 与副屏 PassengerDisplayActivity 共用。 */
        fun forProcess(): PassengerDisplayPolicy {
            processInstance?.let { return it }
            return synchronized(this) {
                processInstance ?: PassengerDisplayPolicy().also { processInstance = it }
            }
        }

        /** 仅测试用：重置进程级单例（模拟进程重启）。 */
        fun resetForProcessForTest() {
            synchronized(this) {
                processInstance = null
            }
        }
    }
}
