package com.example.automediaplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.8 · 直播与本地文件的播放规则差异。
 *
 * 这组纯函数被 [com.example.automediaplayer.playback.PlaybackController] 直接调用，
 * 单测锁死「不 seek / 不落盘 / 不倍速 / 不连跳 / 时长恒 0」五条硬约束。
 */
class RadioPlaybackRulesTest {

    @Test
    fun `live streams cannot seek`() {
        assertFalse(RadioPlaybackRules.seekSupported(true))
        assertTrue(RadioPlaybackRules.seekSupported(false))
    }

    @Test
    fun `live streams are never persisted as a resume point`() {
        assertFalse(RadioPlaybackRules.shouldPersistState(true))
        assertTrue(RadioPlaybackRules.shouldPersistState(false))
    }

    @Test
    fun `live streams ignore playback speed`() {
        assertFalse(RadioPlaybackRules.speedSupported(true))
        assertTrue(RadioPlaybackRules.speedSupported(false))
    }

    @Test
    fun `live failures do not auto skip to the next station`() {
        assertFalse(RadioPlaybackRules.autoSkipSupported(true))
        assertTrue(RadioPlaybackRules.autoSkipSupported(false))
    }

    @Test
    fun `live display duration is always zero`() {
        assertEquals(0L, RadioPlaybackRules.displayDuration(true, 123_456L))
        assertEquals(0L, RadioPlaybackRules.displayDuration(true, 0L))
        assertEquals(123_456L, RadioPlaybackRules.displayDuration(false, 123_456L))
    }

    @Test
    fun `local duration is clamped to non negative`() {
        assertEquals(0L, RadioPlaybackRules.displayDuration(false, -1L))
        assertEquals(0L, RadioPlaybackRules.displayDuration(false, 0L))
    }
}
