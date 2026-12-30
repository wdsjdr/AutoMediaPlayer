package com.example.automediaplayer.ui

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v1.0.2 · [PassengerDisplayPolicy] 纯 JVM 单测（默认双屏新语义）。
 *
 * 策略职责：
 * - 冷启动 / 首次打开主界面：有副屏、非副屏实例、本次进程未点过 × → shouldAutoOpenOnLaunch = true；
 * - 无副屏 → 不允许，displayAdded 恢复可用后允许；
 * - 副屏上的主界面实例（点歌）永不自动打开副屏；
 * - 副屏点 × → suppressed=true 且进程级 closedByUser=true，之后 onResume / displayAdded /
 *   registryReleased / childReturn 均不允许自动重投；只有 onUserOpenPassenger 清除并恢复；
 * - prefs 中上次运行残留的 suppressed=true 不阻止新进程首次自动打开；
 * - forProcess() 进程单例由主屏与副屏共享，resetForProcessForTest() 可模拟进程重启。
 */
class PassengerDisplayPolicyTest {

    @Before
    fun setUp() {
        PassengerDisplayPolicy.resetForProcessForTest()
    }

    @After
    fun tearDown() {
        PassengerDisplayPolicy.resetForProcessForTest()
    }

    // ---------------------------------------------------------------------
    // 基础状态与显式打开
    // ---------------------------------------------------------------------

    @Test
    fun initialState_allowsExplicitOpenAndAutoOpenOnMainDisplay() {
        val policy = PassengerDisplayPolicy()
        assertFalse(policy.suppressed)
        assertFalse(policy.closedByUser)
        assertTrue(policy.displayAvailable)
        assertTrue(policy.canOpenExplicitly())
        assertTrue(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    @Test
    fun initialSuppressedArgument_blocksNothingForExplicitOpenOrAutoOpen() {
        val policy = PassengerDisplayPolicy(initialSuppressed = true)
        assertTrue(policy.suppressed)
        assertFalse(policy.closedByUser)
        // 显式打开永远允许（显示器可用时），并清除抑制
        assertTrue(policy.canOpenExplicitly())
        assertTrue(policy.onUserOpenPassenger())
        assertFalse(policy.suppressed)
        // 初始 suppressed 来自上次运行 prefs，不阻止新进程首次默认双屏
        val fresh = PassengerDisplayPolicy(initialSuppressed = true)
        assertTrue(fresh.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    @Test
    fun automaticEvents_neverLaunchDirectly() {
        val policy = PassengerDisplayPolicy()
        assertFalse(policy.onColdStart())
        assertFalse(policy.onServiceConnected())
        assertFalse(policy.onDisplayAdded())
        assertFalse(policy.onRegistryReleased())
        assertFalse(policy.onInternalReturned())
        // 策略层面没有任何自动状态被置为 suppressed / closedByUser
        assertFalse(policy.suppressed)
        assertFalse(policy.closedByUser)
    }

    @Test
    fun userOpen_clearsSuppressionAfterManualClose() {
        val policy = PassengerDisplayPolicy()
        policy.onUserClosePassenger()
        assertTrue(policy.suppressed)
        assertTrue(policy.closedByUser)
        assertTrue(policy.canOpenExplicitly())

        assertTrue(policy.onUserOpenPassenger())
        assertFalse(policy.suppressed)
        assertFalse(policy.closedByUser)
    }

    @Test
    fun userOpen_clearsClosedByUserAndRestoresAutoOpenEligibility() {
        val policy = PassengerDisplayPolicy()
        policy.onUserClosePassenger()
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))

        assertTrue(policy.onUserOpenPassenger())
        assertFalse(policy.closedByUser)
        assertTrue(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    @Test
    fun userOpen_repeatedClicks_isIdempotent() {
        val policy = PassengerDisplayPolicy()
        assertTrue(policy.onUserOpenPassenger())
        assertTrue(policy.onUserOpenPassenger())
        assertTrue(policy.onUserOpenPassenger())
        assertFalse(policy.suppressed)
        assertFalse(policy.closedByUser)
        assertTrue(policy.displayAvailable)
    }

    @Test
    fun userOpen_withoutDisplay_returnsFalse() {
        val policy = PassengerDisplayPolicy()
        policy.onDisplayRemoved()
        assertFalse(policy.displayAvailable)
        assertFalse(policy.canOpenExplicitly())

        assertFalse(policy.onUserOpenPassenger())
        assertFalse(policy.suppressed)
        assertFalse(policy.closedByUser)

        // 显示器恢复后 onDisplayAdded 本身不启动，但可用性恢复后允许自动/显式打开
        assertFalse(policy.onDisplayAdded())
        assertTrue(policy.displayAvailable)
        assertTrue(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
        assertTrue(policy.onUserOpenPassenger())
    }

    // ---------------------------------------------------------------------
    // 冷启动默认双屏
    // ---------------------------------------------------------------------

    @Test
    fun coldStart_withPassengerDisplay_allowsAutoOpen() {
        val policy = PassengerDisplayPolicy()
        assertTrue(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    @Test
    fun coldStart_withoutPassengerDisplay_thenDisplayAdded_allowsAutoOpen() {
        val policy = PassengerDisplayPolicy()
        policy.syncDisplayAvailable(false)
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))

        assertFalse(policy.onDisplayAdded())
        assertTrue(policy.displayAvailable)
        assertTrue(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    @Test
    fun onPassengerDisplayInstance_neverAutoOpens() {
        val policy = PassengerDisplayPolicy()
        assertTrue(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = true))
    }

    @Test
    fun prefsSuppressedTrue_newProcessFirstAutoOpenStillAllowedAndSyncClearsIt() {
        val policy = PassengerDisplayPolicy()
        // 上次运行点 × 后持久化了 suppressed=true
        policy.syncSuppressed(true)
        assertTrue(policy.suppressed)
        assertFalse(policy.closedByUser)
        // 新一次冷启动仍默认双屏
        assertTrue(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))

        // 自动打开成功后写回 suppressed=false
        policy.onAutoOpened()
        assertFalse(policy.suppressed)
        assertFalse(policy.closedByUser)
    }

    @Test
    fun syncSuppressedTrue_doesNotMarkClosedByUser() {
        val policy = PassengerDisplayPolicy()
        policy.syncSuppressed(true)
        assertTrue(policy.suppressed)
        assertFalse(policy.closedByUser)
        assertTrue(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    // ---------------------------------------------------------------------
    // 副屏点 × 后本次运行不再自动重投
    // ---------------------------------------------------------------------

    @Test
    fun manualClose_blocksAutoOpenOnResume() {
        val policy = PassengerDisplayPolicy()
        policy.onUserClosePassenger()
        assertTrue(policy.suppressed)
        assertTrue(policy.closedByUser)
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
        // onColdStart / onServiceConnected 等自动事件也不允许
        assertFalse(policy.onColdStart())
        assertFalse(policy.onServiceConnected())
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    @Test
    fun manualClose_blocksAutoOpenAfterDisplayAdded() {
        val policy = PassengerDisplayPolicy()
        policy.onUserClosePassenger()
        assertFalse(policy.onDisplayAdded())
        assertTrue(policy.displayAvailable)
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    @Test
    fun manualClose_blocksAutoOpenAfterRegistryReleased() {
        val policy = PassengerDisplayPolicy()
        policy.onUserClosePassenger()
        assertFalse(policy.onRegistryReleased())
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
        assertTrue(policy.suppressed)
        assertTrue(policy.closedByUser)
    }

    @Test
    fun manualClose_blocksAutoOpenAfterChildReturn() {
        val policy = PassengerDisplayPolicy()
        policy.onUserClosePassenger()
        policy.onInternalTransitionStarted()
        assertFalse(policy.onInternalReturned())
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
        assertTrue(policy.suppressed)
        assertTrue(policy.closedByUser)
    }

    @Test
    fun manualClose_blocksAutoOpenAfterDisplayRemovedAndReAdded() {
        val policy = PassengerDisplayPolicy()
        policy.onUserClosePassenger()
        policy.onDisplayRemoved()
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
        policy.onDisplayAdded()
        assertTrue(policy.displayAvailable)
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    @Test
    fun coldStart_afterClose_neverAutoOpens() {
        val policy = PassengerDisplayPolicy()
        policy.onUserClosePassenger()
        assertTrue(policy.suppressed)
        assertTrue(policy.closedByUser)

        assertFalse(policy.onColdStart())
        assertFalse(policy.onServiceConnected())
        assertFalse(policy.onDisplayAdded())
        assertFalse(policy.onRegistryReleased())
        assertFalse(policy.onInternalReturned())
        policy.onInternalTransitionStarted()
        assertFalse(policy.onInternalReturned())
        policy.onDisplayRemoved()
        assertFalse(policy.onDisplayAdded())
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
        assertTrue(policy.suppressed)
        assertTrue(policy.closedByUser)
    }

    @Test
    fun manualClose_repeated_isIdempotent() {
        val policy = PassengerDisplayPolicy()
        policy.onUserClosePassenger()
        policy.onUserClosePassenger()
        assertTrue(policy.suppressed)
        assertTrue(policy.closedByUser)
        assertTrue(policy.canOpenExplicitly())
        assertTrue(policy.onUserOpenPassenger())
        assertFalse(policy.suppressed)
        assertFalse(policy.closedByUser)
        assertTrue(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    // ---------------------------------------------------------------------
    // 显示器热插拔 / 后台 / 内部跳转
    // ---------------------------------------------------------------------

    @Test
    fun displayRemoved_marksUnavailableAndSuppressed_noAutoOpenWhileRemoved() {
        val policy = PassengerDisplayPolicy()
        policy.onDisplayRemoved()
        assertFalse(policy.displayAvailable)
        assertTrue(policy.suppressed)
        assertFalse(policy.closedByUser)
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))

        policy.onDisplayAdded()
        assertTrue(policy.displayAvailable)
        assertTrue(policy.suppressed)
        // 移除并未被用户点 ×，可用性恢复后策略层允许自动打开（由调用方 pending 标志决定是否重试）
        assertTrue(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    @Test
    fun displayRemoved_repeated_staysUnavailable() {
        val policy = PassengerDisplayPolicy()
        policy.onDisplayRemoved()
        policy.onDisplayRemoved()
        assertFalse(policy.displayAvailable)
        assertTrue(policy.suppressed)
        assertFalse(policy.canOpenExplicitly())
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    @Test
    fun passengerActivityStopped_doesNotSetPermanentSuppression() {
        val policy = PassengerDisplayPolicy()
        policy.onPassengerActivityResumed()
        policy.onPassengerActivityStopped()
        assertFalse(policy.suppressed)
        assertFalse(policy.closedByUser)
        assertTrue(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
        assertTrue(policy.onUserOpenPassenger())
        assertFalse(policy.suppressed)
    }

    @Test
    fun passengerActivityStopped_keepsExistingSuppressionFromManualClose() {
        val policy = PassengerDisplayPolicy()
        policy.onUserClosePassenger()
        policy.onPassengerActivityStopped()
        assertTrue(policy.suppressed)
        assertTrue(policy.closedByUser)
        assertFalse(policy.onColdStart())
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
        assertTrue(policy.onUserOpenPassenger())
        assertFalse(policy.suppressed)
        assertFalse(policy.closedByUser)
    }

    @Test
    fun internalTransitionStartedAndReturned_neverTriggersExtraLaunch() {
        val policy = PassengerDisplayPolicy()
        policy.onInternalTransitionStarted()
        assertFalse(policy.onInternalReturned())
        assertFalse(policy.suppressed)
        assertTrue(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))

        policy.onUserClosePassenger()
        policy.onInternalTransitionStarted()
        assertFalse(policy.onInternalReturned())
        assertTrue(policy.suppressed)
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    @Test
    fun syncSuppressedAndDisplayAvailable_updatePureState() {
        val policy = PassengerDisplayPolicy()
        policy.syncSuppressed(true)
        assertTrue(policy.suppressed)
        policy.syncSuppressed(false)
        assertFalse(policy.suppressed)
        policy.syncDisplayAvailable(false)
        assertFalse(policy.canOpenExplicitly())
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
        assertFalse(policy.onUserOpenPassenger())
        policy.syncDisplayAvailable(true)
        assertTrue(policy.onUserOpenPassenger())
    }

    @Test
    fun registryReleased_aloneNeverLaunches() {
        val policy = PassengerDisplayPolicy(initialSuppressed = true)
        assertFalse(policy.onRegistryReleased())
        assertTrue(policy.suppressed)
        // 显式打开仍允许
        assertTrue(policy.onUserOpenPassenger())
    }

    @Test
    fun afterExplicitOpen_autoEventsNeverRelaunchAndDoNotSuppress() {
        val policy = PassengerDisplayPolicy()
        assertTrue(policy.onUserOpenPassenger())
        assertFalse(policy.onColdStart())
        assertFalse(policy.onServiceConnected())
        assertFalse(policy.onDisplayAdded())
        policy.onPassengerActivityResumed()
        policy.onPassengerActivityStopped()
        assertFalse(policy.onRegistryReleased())
        assertFalse(policy.suppressed)
        assertFalse(policy.closedByUser)
    }

    @Test
    fun closeThenOpenThenClose_cyclesSuppressionCorrectly() {
        val policy = PassengerDisplayPolicy()
        policy.onUserClosePassenger()
        assertTrue(policy.suppressed)
        assertTrue(policy.closedByUser)
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
        assertTrue(policy.onUserOpenPassenger())
        assertFalse(policy.suppressed)
        assertFalse(policy.closedByUser)
        assertTrue(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
        policy.onPassengerActivityResumed()
        policy.onUserClosePassenger()
        policy.onPassengerActivityStopped()
        assertTrue(policy.suppressed)
        assertTrue(policy.closedByUser)
        assertFalse(policy.onServiceConnected())
        assertFalse(policy.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
        assertTrue(policy.onUserOpenPassenger())
        assertFalse(policy.suppressed)
        assertFalse(policy.closedByUser)
    }

    // ---------------------------------------------------------------------
    // 进程级单例共享
    // ---------------------------------------------------------------------

    @Test
    fun processSingleton_isSharedBetweenMainAndPassengerActivities() {
        val main = PassengerDisplayPolicy.forProcess()
        val passenger = PassengerDisplayPolicy.forProcess()
        assertSame(main, passenger)
        assertTrue(main.shouldAutoOpenOnLaunch(isPassengerDisplay = false))

        // 副屏点 × 写入进程单例，主屏持有同一实例立即看到 closedByUser
        passenger.onUserClosePassenger()
        assertTrue(main.closedByUser)
        assertTrue(main.suppressed)
        assertFalse(main.shouldAutoOpenOnLaunch(isPassengerDisplay = false))

        // 主屏显式打开清除标记，副屏视图同步恢复
        assertTrue(main.onUserOpenPassenger())
        assertFalse(passenger.closedByUser)
        assertFalse(passenger.suppressed)
    }

    @Test
    fun processSingleton_survivesNewMainInstanceInSameProcess() {
        val first = PassengerDisplayPolicy.forProcess()
        first.syncSuppressed(true)
        first.syncDisplayAvailable(false)
        first.syncDisplayAvailable(true)
        // 同一进程内主屏 Back 后重建的新 MainActivity 仍取得同一实例（用户点过 × 则不再自动）
        first.onUserClosePassenger()
        val second = PassengerDisplayPolicy.forProcess()
        assertSame(first, second)
        assertTrue(second.closedByUser)
        assertFalse(second.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    @Test
    fun resetForProcessForTest_simulatesProcessRestart() {
        val before = PassengerDisplayPolicy.forProcess()
        before.onUserClosePassenger()
        assertFalse(before.shouldAutoOpenOnLaunch(isPassengerDisplay = false))

        PassengerDisplayPolicy.resetForProcessForTest()
        val after = PassengerDisplayPolicy.forProcess()
        assertNotSame(before, after)
        assertFalse(after.closedByUser)
        assertFalse(after.suppressed)
        // 模拟上次运行 prefs suppressed=true：新进程仍默认双屏
        after.syncSuppressed(true)
        assertTrue(after.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }

    @Test
    fun newPolicyInstances_areIsolatedFromProcessSingleton() {
        val singleton = PassengerDisplayPolicy.forProcess()
        val isolated = PassengerDisplayPolicy()
        assertNotSame(singleton, isolated)
        isolated.onUserClosePassenger()
        assertTrue(isolated.closedByUser)
        assertFalse(singleton.closedByUser)
        assertTrue(singleton.shouldAutoOpenOnLaunch(isPassengerDisplay = false))
    }
}
