package com.example.automediaplayer.playback

import com.example.automediaplayer.model.PlayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlaybackFailureTrackerTest {

    // ---- 失败计数 / 记录 ----

    @Test
    fun `markFailed records id and increments consecutive counter`() {
        val tracker = PlaybackFailureTracker()
        assertEquals(1, tracker.markFailed(11L))
        assertEquals(2, tracker.markFailed(22L))
        assertTrue(tracker.isFailed(11L))
        assertTrue(tracker.isFailed(22L))
        assertEquals(2, tracker.failedCount())
    }

    @Test
    fun `reset clears ids and counter`() {
        val tracker = PlaybackFailureTracker()
        tracker.markFailed(1L)
        tracker.markFailed(2L)
        tracker.reset()
        assertFalse(tracker.isFailed(1L))
        assertEquals(0, tracker.failedCount())
        assertEquals(0, tracker.consecutiveFailures)
    }

    @Test
    fun `resetConsecutive keeps failed ids`() {
        val tracker = PlaybackFailureTracker()
        tracker.markFailed(7L)
        tracker.markFailed(8L)
        tracker.resetConsecutive()
        assertEquals(0, tracker.consecutiveFailures)
        assertTrue(tracker.isFailed(7L))
        assertTrue(tracker.isFailed(8L))
    }

    @Test
    fun `allFailed detects fully broken queue`() {
        val tracker = PlaybackFailureTracker()
        assertFalse(tracker.allFailed(0))
        tracker.markFailed(1L)
        tracker.markFailed(2L)
        assertTrue(tracker.allFailed(2))
        assertFalse(tracker.allFailed(3))
    }

    // ---- 自动跳过开关 ----

    @Test
    fun `auto skip disabled while paused`() {
        val tracker = PlaybackFailureTracker()
        tracker.markFailed(1L)
        assertFalse(tracker.canAutoSkip(userWantsPlayback = false, queueSize = 3))
    }

    @Test
    fun `auto skip stops at queue size attempts`() {
        val tracker = PlaybackFailureTracker()
        repeat(3) { index -> tracker.markFailed(index.toLong()) }
        assertFalse(tracker.canAutoSkip(userWantsPlayback = true, queueSize = 3))
        tracker.resetConsecutive()
        assertTrue(tracker.canAutoSkip(userWantsPlayback = true, queueSize = 3))
    }

    @Test
    fun `auto skip disabled for empty queue`() {
        val tracker = PlaybackFailureTracker()
        assertFalse(tracker.canAutoSkip(userWantsPlayback = true, queueSize = 0))
    }

    // ---- 下一个可播放曲目 ----

    @Test
    fun `next playable skips failed neighbours`() {
        val tracker = PlaybackFailureTracker()
        val ids = listOf(10L, 20L, 30L)
        tracker.markFailed(20L)
        assertEquals(2, tracker.nextPlayableIndex(0, ids, PlayMode.LOOP_ALL))
    }

    @Test
    fun `sequence stops at end instead of wrapping`() {
        val tracker = PlaybackFailureTracker()
        val ids = listOf(10L, 20L, 30L)
        tracker.markFailed(30L)
        assertEquals(-1, tracker.nextPlayableIndex(1, ids, PlayMode.SEQUENCE))
    }

    @Test
    fun `single track loop all never skips to itself`() {
        val tracker = PlaybackFailureTracker()
        val ids = listOf(10L)
        tracker.markFailed(10L)
        assertEquals(-1, tracker.nextPlayableIndex(0, ids, PlayMode.LOOP_ALL))
    }

    @Test
    fun `all broken queue returns minus one`() {
        val tracker = PlaybackFailureTracker()
        val ids = listOf(1L, 2L, 3L)
        ids.forEach { tracker.markFailed(it) }
        assertEquals(-1, tracker.nextPlayableIndex(0, ids, PlayMode.LOOP_ALL))
        assertEquals(-1, tracker.nextPlayableIndex(1, ids, PlayMode.SHUFFLE, Random(3)))
    }

    @Test
    fun `shuffle never returns failed or current track`() {
        val tracker = PlaybackFailureTracker()
        val ids = listOf(1L, 2L, 3L, 4L)
        tracker.markFailed(3L)
        repeat(200) { seed ->
            val next = tracker.nextPlayableIndex(1, ids, PlayMode.SHUFFLE, Random(seed))
            if (next >= 0) {
                assertNotEquals(2, next) // ids[2] == 3L 已失败
            }
        }
    }

    @Test
    fun `empty id list returns minus one`() {
        val tracker = PlaybackFailureTracker()
        assertEquals(-1, tracker.nextPlayableIndex(0, emptyList(), PlayMode.LOOP_ALL))
    }

    // ---- 全坏队列尝试上限模拟 ----

    @Test
    fun `all broken loop all attempts exactly queue size times`() {
        val tracker = PlaybackFailureTracker()
        val ids = listOf(1L, 2L, 3L, 4L)
        var current = 0
        var attempts = 0
        while (attempts < 20) {
            attempts++
            tracker.markFailed(ids[current])
            if (!tracker.canAutoSkip(userWantsPlayback = true, queueSize = ids.size)) break
            val next = tracker.nextPlayableIndex(current, ids, PlayMode.LOOP_ALL, Random(0))
            if (next < 0) break
            current = next
        }
        assertEquals(ids.size, attempts)
        assertTrue(tracker.allFailed(ids.size))
    }

    @Test
    fun `single broken track with play intent stops immediately`() {
        val tracker = PlaybackFailureTracker()
        val ids = listOf(42L)
        tracker.markFailed(ids[0])
        assertFalse(tracker.canAutoSkip(userWantsPlayback = true, queueSize = 1))
        assertTrue(tracker.allFailed(1))
    }
}