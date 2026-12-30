package com.example.automediaplayer.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveSafetyPolicyTest {

    private val policy = DriveSafetyPolicy()
    private val debounce = DriveSafetyPolicy.CANDIDATE_DEBOUNCE_MS

    @Test
    fun nullSpeed_isUnknown() {
        assertEquals(DriveMode.UNKNOWN, policy.update(null, 0L))
        assertEquals(DriveMode.UNKNOWN, policy.update(null, debounce * 2))
    }

    @Test
    fun zeroSpeed_needsDebounceThenParked() {
        assertEquals(DriveMode.UNKNOWN, policy.update(0f, 0L))
        assertEquals(DriveMode.UNKNOWN, policy.update(0f, debounce - 1))
        assertEquals(DriveMode.PARKED, policy.update(0f, debounce))
    }

    @Test
    fun highSpeed_needsDebounceThenDriving() {
        assertParked(policy)

        assertEquals(DriveMode.PARKED, policy.update(30f, 4_000L))
        assertEquals(DriveMode.PARKED, policy.update(30f, 4_000L + debounce - 1))
        assertEquals(DriveMode.DRIVING, policy.update(30f, 4_000L + debounce))
    }

    @Test
    fun sixKmh_doesNotLeaveDrivingImmediately() {
        assertDriving(policy)

        // 6 km/h 在 5/10 滞回带内：即使持续很久也不降级。
        assertEquals(DriveMode.DRIVING, policy.update(6f, 20_000L))
        assertEquals(DriveMode.DRIVING, policy.update(6f, 20_000L + debounce * 3))
        // 重新回到 >=10 仍然保持 DRIVING。
        assertEquals(DriveMode.DRIVING, policy.update(12f, 30_000L))
    }

    @Test
    fun fourKmh_afterDebounceBecomesParked() {
        assertDriving(policy)

        assertEquals(DriveMode.DRIVING, policy.update(4f, 20_000L))
        assertEquals(DriveMode.DRIVING, policy.update(4f, 20_000L + debounce - 1))
        assertEquals(DriveMode.PARKED, policy.update(4f, 20_000L + debounce))
    }

    @Test
    fun bounceInsideDebounce_doesNotFlicker() {
        assertParked(policy)

        // 方向盘抖动：9/4/9/4 每次都在 3s 内反向，模式保持。
        assertEquals(DriveMode.PARKED, policy.update(9f, 10_000L))
        assertEquals(DriveMode.PARKED, policy.update(4f, 11_000L))
        assertEquals(DriveMode.PARKED, policy.update(9f, 12_000L))
        assertEquals(DriveMode.PARKED, policy.update(4f, 13_000L))
        assertEquals(DriveMode.PARKED, policy.update(9f, 14_000L))
        assertEquals(DriveMode.PARKED, policy.update(4f, 15_000L))
    }

    @Test
    fun repeatedSameSpeed_isIdempotent() {
        assertParked(policy)
        repeat(10) { index ->
            assertEquals(DriveMode.PARKED, policy.update(0f, 20_000L + index * 500L))
        }

        assertDriving(policy)
        repeat(10) { index ->
            assertEquals(DriveMode.DRIVING, policy.update(30f, 30_000L + index * 500L))
        }
    }

    @Test
    fun losingSpeedWhileDriving_keepsDriving() {
        assertDriving(policy)
        assertEquals(DriveMode.DRIVING, policy.update(null, 30_000L))
        assertEquals(DriveMode.DRIVING, policy.update(null, 30_000L + debounce * 2))
    }

    @Test
    fun losingSpeedWhileParked_becomesUnknown() {
        assertParked(policy)
        assertEquals(DriveMode.PARKED, policy.update(null, 20_000L))
        assertEquals(DriveMode.UNKNOWN, policy.update(null, 20_000L + debounce))
    }

    @Test
    fun reset_returnsToUnknown() {
        assertDriving(policy)
        policy.reset()
        assertEquals(DriveMode.UNKNOWN, policy.mode)
        assertEquals(DriveMode.UNKNOWN, policy.update(30f, 1_000L))
    }

    @Test
    fun gatingHelpers() {
        assertTrue(DriveSafetyPolicy.canAutoEnterVisualizer(DriveMode.PARKED))
        assertFalse(DriveSafetyPolicy.canAutoEnterVisualizer(DriveMode.DRIVING))
        assertFalse(DriveSafetyPolicy.canAutoEnterVisualizer(DriveMode.UNKNOWN))

        assertTrue(DriveSafetyPolicy.canUseSearch(DriveMode.PARKED))
        assertFalse(DriveSafetyPolicy.canUseSearch(DriveMode.DRIVING))
        assertTrue(DriveSafetyPolicy.canUseSearch(DriveMode.UNKNOWN))

        assertTrue(DriveSafetyPolicy.canOpenSettings(DriveMode.PARKED))
        assertFalse(DriveSafetyPolicy.canOpenSettings(DriveMode.DRIVING))
        assertTrue(DriveSafetyPolicy.canOpenSettings(DriveMode.UNKNOWN))
    }

    /**
     * v0.9.7：双屏放宽——驾驶员屏沿用原规则，副驾屏任何车速都放行。
     */
    @Test
    fun driverDisplay_keepsRestrictions() {
        assertFalse(DriveSafetyPolicy.canUseSearch(DriveMode.DRIVING, isDriverDisplay = true))
        assertFalse(DriveSafetyPolicy.canOpenSettings(DriveMode.DRIVING, isDriverDisplay = true))
        assertFalse(
            DriveSafetyPolicy.canAutoEnterVisualizer(DriveMode.DRIVING, isDriverDisplay = true),
        )
        // 非行驶态与单参数版本保持一致。
        assertTrue(DriveSafetyPolicy.canUseSearch(DriveMode.PARKED, isDriverDisplay = true))
        assertTrue(DriveSafetyPolicy.canUseSearch(DriveMode.UNKNOWN, isDriverDisplay = true))
        assertFalse(
            DriveSafetyPolicy.canAutoEnterVisualizer(DriveMode.UNKNOWN, isDriverDisplay = true),
        )
        assertTrue(
            DriveSafetyPolicy.canAutoEnterVisualizer(DriveMode.PARKED, isDriverDisplay = true),
        )
    }

    @Test
    fun passengerDisplay_isNeverRestricted() {
        DriveMode.values().forEach { mode ->
            assertTrue(
                "search blocked on passenger display when $mode",
                DriveSafetyPolicy.canUseSearch(mode, isDriverDisplay = false),
            )
            assertTrue(
                "settings blocked on passenger display when $mode",
                DriveSafetyPolicy.canOpenSettings(mode, isDriverDisplay = false),
            )
            assertTrue(
                "visualizer blocked on passenger display when $mode",
                DriveSafetyPolicy.canAutoEnterVisualizer(mode, isDriverDisplay = false),
            )
        }
    }

    private fun assertParked(target: DriveSafetyPolicy) {
        target.update(0f, 0L)
        assertEquals(DriveMode.PARKED, target.update(0f, debounce))
    }

    private fun assertDriving(target: DriveSafetyPolicy) {
        target.update(30f, 10_000L)
        assertEquals(DriveMode.DRIVING, target.update(30f, 10_000L + debounce))
    }
}