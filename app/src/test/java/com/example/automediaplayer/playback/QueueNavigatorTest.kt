package com.example.automediaplayer.playback

import com.example.automediaplayer.model.PlayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class QueueNavigatorTest {

    // ---- next / SEQUENCE ----

    @Test
    fun `sequence next advances`() {
        assertEquals(2, QueueNavigator.nextIndex(1, 3, PlayMode.SEQUENCE))
    }

    @Test
    fun `sequence next stops at end`() {
        assertEquals(-1, QueueNavigator.nextIndex(2, 3, PlayMode.SEQUENCE))
    }

    // ---- next / LOOP_ALL ----

    @Test
    fun `loop all next wraps to start`() {
        assertEquals(0, QueueNavigator.nextIndex(2, 3, PlayMode.LOOP_ALL))
    }

    @Test
    fun `loop all previous wraps to end`() {
        assertEquals(2, QueueNavigator.previousIndex(0, 3, PlayMode.LOOP_ALL))
    }

    // ---- REPEAT_ONE（单曲循环：只改自然结束行为，手动切歌仍走相邻曲目） ----

    @Test
    fun `repeat one manual next advances and wraps`() {
        assertEquals(2, QueueNavigator.nextIndex(1, 3, PlayMode.REPEAT_ONE))
        assertEquals(0, QueueNavigator.nextIndex(2, 3, PlayMode.REPEAT_ONE))
    }

    @Test
    fun `repeat one manual previous moves back and wraps`() {
        assertEquals(1, QueueNavigator.previousIndex(2, 3, PlayMode.REPEAT_ONE))
        assertEquals(2, QueueNavigator.previousIndex(0, 3, PlayMode.REPEAT_ONE))
    }

    @Test
    fun `repeat one single track stays on track`() {
        assertEquals(0, QueueNavigator.nextIndex(0, 1, PlayMode.REPEAT_ONE))
        assertEquals(0, QueueNavigator.previousIndex(0, 1, PlayMode.REPEAT_ONE))
    }

    // ---- previous / SEQUENCE ----

    @Test
    fun `sequence previous moves back`() {
        assertEquals(1, QueueNavigator.previousIndex(2, 3, PlayMode.SEQUENCE))
    }

    @Test
    fun `sequence previous stops at start`() {
        assertEquals(-1, QueueNavigator.previousIndex(0, 3, PlayMode.SEQUENCE))
    }

    // ---- SHUFFLE ----

    @Test
    fun `shuffle never returns current index`() {
        repeat(500) { seed ->
            val random = Random(seed)
            val next = QueueNavigator.nextIndex(2, 5, PlayMode.SHUFFLE, random)
            assertNotEquals(2, next)
            assertTrue(next in 0 until 5)
        }
    }

    @Test
    fun `shuffle previous never returns current index`() {
        repeat(500) { seed ->
            val random = Random(seed)
            val previous = QueueNavigator.previousIndex(3, 5, PlayMode.SHUFFLE, random)
            assertNotEquals(3, previous)
            assertTrue(previous in 0 until 5)
        }
    }

    // ---- edge cases ----

    @Test
    fun `empty queue always returns minus one`() {
        assertEquals(-1, QueueNavigator.nextIndex(0, 0, PlayMode.LOOP_ALL))
        assertEquals(-1, QueueNavigator.previousIndex(0, 0, PlayMode.SHUFFLE))
    }

    @Test
    fun `single track wraps to itself`() {
        assertEquals(0, QueueNavigator.nextIndex(0, 1, PlayMode.LOOP_ALL))
        assertEquals(0, QueueNavigator.previousIndex(0, 1, PlayMode.LOOP_ALL))
    }

    @Test
    fun `single track sequence stops`() {
        assertEquals(-1, QueueNavigator.nextIndex(0, 1, PlayMode.SEQUENCE))
        assertEquals(-1, QueueNavigator.previousIndex(0, 1, PlayMode.SEQUENCE))
    }

    @Test
    fun `single track shuffle stays on track`() {
        assertEquals(0, QueueNavigator.nextIndex(0, 1, PlayMode.SHUFFLE, Random(7)))
    }

    @Test
    fun `out of range current is clamped`() {
        assertEquals(0, QueueNavigator.nextIndex(99, 3, PlayMode.LOOP_ALL))
        assertEquals(2, QueueNavigator.previousIndex(-5, 3, PlayMode.LOOP_ALL))
    }
}