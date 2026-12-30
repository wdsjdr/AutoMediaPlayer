package com.example.automediaplayer

import com.example.automediaplayer.data.AudiobookResume
import com.example.automediaplayer.data.AudiobookSpeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** v0.9.1 · 有声书倍速档位 / 循环 / 非法值归一化。 */
class AudiobookSpeedTest {

    @Test
    fun `speeds are the five car friendly steps`() {
        assertEquals(listOf(0.75f, 1f, 1.25f, 1.5f, 2f), AudiobookSpeed.SPEEDS)
        assertEquals(1f, AudiobookSpeed.DEFAULT, 0f)
    }

    @Test
    fun `cycling walks through every step and wraps around`() {
        assertEquals(1f, AudiobookSpeed.next(0.75f), 0f)
        assertEquals(1.25f, AudiobookSpeed.next(1f), 0f)
        assertEquals(1.5f, AudiobookSpeed.next(1.25f), 0f)
        assertEquals(2f, AudiobookSpeed.next(1.5f), 0f)
        assertEquals(0.75f, AudiobookSpeed.next(2f), 0f)
    }

    @Test
    fun `invalid speeds fall back to 1x`() {
        assertEquals(1f, AudiobookSpeed.normalize(0f), 0f)
        assertEquals(1f, AudiobookSpeed.normalize(-1f), 0f)
        assertEquals(1f, AudiobookSpeed.normalize(3.3f), 0f)
        assertEquals(1f, AudiobookSpeed.normalize(Float.NaN), 0f)
        assertEquals(1f, AudiobookSpeed.normalize(Float.POSITIVE_INFINITY), 0f)
    }

    @Test
    fun `valid speeds are kept`() {
        AudiobookSpeed.SPEEDS.forEach { speed ->
            assertEquals(speed, AudiobookSpeed.normalize(speed), 0f)
        }
    }

    @Test
    fun `labels keep one or two decimals`() {
        assertEquals("0.75×", AudiobookSpeed.label(0.75f))
        assertEquals("1.0×", AudiobookSpeed.label(1f))
        assertEquals("1.25×", AudiobookSpeed.label(1.25f))
        assertEquals("1.5×", AudiobookSpeed.label(1.5f))
        assertEquals("2.0×", AudiobookSpeed.label(2f))
    }

    @Test
    fun `unknown value cycles from the default step`() {
        assertEquals(1.25f, AudiobookSpeed.next(0.3f), 0f)
    }
}

/** v0.9.1 · 有声书续播位置钳制：越界 / 已播完 / 非法值都要安全。 */
class AudiobookResumeTest {

    @Test
    fun `no saved position starts at zero`() {
        assertEquals(0L, AudiobookResume.resumePosition(0L, 120_000L))
        assertEquals(0L, AudiobookResume.resumePosition(-5L, 120_000L))
    }

    @Test
    fun `valid saved position is kept`() {
        assertEquals(83_000L, AudiobookResume.resumePosition(83_000L, 120_000L))
    }

    @Test
    fun `position beyond duration restarts`() {
        assertEquals(0L, AudiobookResume.resumePosition(120_000L, 120_000L))
        assertEquals(0L, AudiobookResume.resumePosition(999_000L, 120_000L))
    }

    /**
     * 实测 119857/120000：从最后 0.14s 起播会立刻跳到下一本，应视为已听完从头开始。
     * 距结尾恰好 3s 属于尾部区间，再多 1ms 才保留。
     */
    @Test
    fun `near tail restarts instead of playing the last seconds`() {
        assertEquals(0L, AudiobookResume.resumePosition(119_857L, 120_000L))
        assertEquals(0L, AudiobookResume.resumePosition(119_999L, 120_000L))
        assertEquals(0L, AudiobookResume.resumePosition(117_000L, 120_000L))
        assertEquals(116_999L, AudiobookResume.resumePosition(116_999L, 120_000L))
    }

    @Test
    fun `unknown duration trusts the saved position`() {
        assertEquals(42_000L, AudiobookResume.resumePosition(42_000L, 0L))
        assertEquals(45_000L, AudiobookResume.resumePosition(45_000L, -1L))
    }

    @Test
    fun `zero position is never written back`() {
        assertNull(AudiobookResume.positionToSave(0L, 120_000L))
        assertEquals(20_000L, AudiobookResume.positionToSave(20_000L, 120_000L))
        assertNull(AudiobookResume.positionToSave(120_000L, 120_000L))
    }
}