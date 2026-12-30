package com.example.automediaplayer.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v0.9.7 · [PassengerDisplayRegistry] 纯 JVM 单测。
 *
 * 注册表刻意不 import 任何 Android 类型，因此可以直接在 local unit test 中跑。
 */
class PassengerDisplayRegistryTest {

    @Before
    fun setUp() {
        PassengerDisplayRegistry.reset()
    }

    @After
    fun tearDown() {
        PassengerDisplayRegistry.reset()
    }

    @Test
    fun occupy_thenIsOccupied() {
        assertFalse(PassengerDisplayRegistry.isOccupied(2))
        assertTrue(PassengerDisplayRegistry.occupy(2))
        assertTrue(PassengerDisplayRegistry.isOccupied(2))
        assertEquals(setOf(2), PassengerDisplayRegistry.occupiedDisplayIds())
    }

    @Test
    fun release_clearsOccupancy() {
        PassengerDisplayRegistry.occupy(2)
        assertTrue(PassengerDisplayRegistry.release(2))
        assertFalse(PassengerDisplayRegistry.isOccupied(2))
        assertTrue(PassengerDisplayRegistry.occupiedDisplayIds().isEmpty())
    }

    @Test
    fun defaultDisplay_isAlwaysIgnored() {
        assertFalse(PassengerDisplayRegistry.occupy(PassengerDisplayRegistry.DEFAULT_DISPLAY_ID))
        assertFalse(PassengerDisplayRegistry.isOccupied(PassengerDisplayRegistry.DEFAULT_DISPLAY_ID))
        assertFalse(PassengerDisplayRegistry.release(PassengerDisplayRegistry.DEFAULT_DISPLAY_ID))
        assertTrue(PassengerDisplayRegistry.occupiedDisplayIds().isEmpty())
    }

    @Test
    fun repeatedOccupyAndRelease_areIdempotent() {
        assertTrue(PassengerDisplayRegistry.occupy(3))
        assertFalse(PassengerDisplayRegistry.occupy(3))
        assertFalse(PassengerDisplayRegistry.occupy(3))
        assertEquals(setOf(3), PassengerDisplayRegistry.occupiedDisplayIds())

        assertTrue(PassengerDisplayRegistry.release(3))
        assertFalse(PassengerDisplayRegistry.release(3))
        assertFalse(PassengerDisplayRegistry.isOccupied(3))
    }

    @Test
    fun multipleDisplays_areIndependent() {
        PassengerDisplayRegistry.occupy(2)
        PassengerDisplayRegistry.occupy(4)
        PassengerDisplayRegistry.release(2)
        assertFalse(PassengerDisplayRegistry.isOccupied(2))
        assertTrue(PassengerDisplayRegistry.isOccupied(4))
        assertEquals(setOf(4), PassengerDisplayRegistry.occupiedDisplayIds())
    }

    @Test
    fun listeners_receiveOccupyAndRelease() {
        val events = mutableListOf<Pair<Int, Boolean>>()
        val listener: (Int, Boolean) -> Unit = { id, occupied -> events += id to occupied }
        PassengerDisplayRegistry.addListener(listener)

        PassengerDisplayRegistry.occupy(5)
        PassengerDisplayRegistry.release(5)

        assertEquals(listOf(5 to true, 5 to false), events)
    }

    @Test
    fun listener_notNotifiedOnIdempotentChange() {
        val events = mutableListOf<Pair<Int, Boolean>>()
        PassengerDisplayRegistry.addListener { id, occupied -> events += id to occupied }

        PassengerDisplayRegistry.occupy(2)
        PassengerDisplayRegistry.occupy(2)
        PassengerDisplayRegistry.release(2)
        PassengerDisplayRegistry.release(2)

        assertEquals(listOf(2 to true, 2 to false), events)
    }

    @Test
    fun removedListener_stopsReceivingEvents() {
        var count = 0
        val listener: (Int, Boolean) -> Unit = { _, _ -> count++ }
        PassengerDisplayRegistry.addListener(listener)
        PassengerDisplayRegistry.occupy(2)
        assertEquals(1, count)

        PassengerDisplayRegistry.removeListener(listener)
        PassengerDisplayRegistry.release(2)
        assertEquals(1, count)
    }

    @Test
    fun duplicateListenerRegistration_isIgnored() {
        var count = 0
        val listener: (Int, Boolean) -> Unit = { _, _ -> count++ }
        PassengerDisplayRegistry.addListener(listener)
        PassengerDisplayRegistry.addListener(listener)

        PassengerDisplayRegistry.occupy(2)
        assertEquals(1, count)
    }

    @Test
    fun listener_mayMutateRegistryWithoutConcurrentModification() {
        val seen = mutableListOf<Int>()
        var selfRef: ((Int, Boolean) -> Unit)? = null
        val selfRemoving: (Int, Boolean) -> Unit = { id, _ ->
            seen += id
            // 回调内改注册表（移除自己 + 再登记别的屏）必须安全。
            selfRef?.let { PassengerDisplayRegistry.removeListener(it) }
            PassengerDisplayRegistry.occupy(7)
        }
        selfRef = selfRemoving
        PassengerDisplayRegistry.addListener(selfRemoving)

        assertTrue(PassengerDisplayRegistry.occupy(2))
        assertEquals(listOf(2), seen)
        assertTrue(PassengerDisplayRegistry.isOccupied(7))
    }

    @Test
    fun reset_clearsDisplaysAndListeners() {
        PassengerDisplayRegistry.occupy(2)
        var count = 0
        PassengerDisplayRegistry.addListener { _, _ -> count++ }

        PassengerDisplayRegistry.reset()

        assertTrue(PassengerDisplayRegistry.occupiedDisplayIds().isEmpty())
        PassengerDisplayRegistry.occupy(3)
        assertEquals(0, count)
    }
}
