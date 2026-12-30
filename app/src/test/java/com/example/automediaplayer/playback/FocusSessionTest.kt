package com.example.automediaplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusSessionTest {

    private class FakeFocusRequester(var granted: Boolean = true) {
        var requestCount = 0
        fun request(): Boolean {
            requestCount += 1
            return granted
        }
    }

    @Test
    fun `request grants once and reuses while truly holding focus`() {
        val fake = FakeFocusRequester(granted = true)
        val session = FocusSession(fake::request)

        assertTrue(session.request())
        assertTrue(session.request())
        assertEquals(1, fake.requestCount)
        assertTrue(session.hasFocus())
    }

    @Test
    fun `request during transient loss must really re-request`() {
        val fake = FakeFocusRequester(granted = true)
        val session = FocusSession(fake::request)
        assertTrue(session.request())
        assertEquals(1, fake.requestCount)

        session.onTransientLoss()
        assertFalse(session.hasFocus())

        // LOSS_TRANSIENT 后不得因 holdingFocus=true 直接返回“已持有”。
        assertTrue(session.request())
        assertEquals(2, fake.requestCount)
        assertTrue(session.hasFocus())
    }

    @Test
    fun `request during transient loss fails when system denies`() {
        val fake = FakeFocusRequester(granted = true)
        val session = FocusSession(fake::request)
        session.request()

        session.onTransientLoss()
        fake.granted = false

        assertFalse(session.request())
        assertEquals(2, fake.requestCount)
        assertFalse(session.holdingFocus)
        assertFalse(session.hasFocus())
    }

    @Test
    fun `gain resume must verify focus with a real request when granted`() {
        val fake = FakeFocusRequester(granted = true)
        val session = FocusSession(fake::request)
        session.request()

        session.onTransientLoss()
        session.onGain()
        assertEquals(1, fake.requestCount)

        // GAIN 恢复前必须真实 re-request 一次。
        assertTrue(session.verifyOnGain())
        assertEquals(2, fake.requestCount)
        assertTrue(session.holdingFocus)
        assertTrue(session.hasFocus())
    }

    @Test
    fun `gain resume is denied when re-request fails`() {
        val fake = FakeFocusRequester(granted = true)
        val session = FocusSession(fake::request)
        session.request()

        session.onTransientLoss()
        session.onGain()
        fake.granted = false

        assertFalse(session.verifyOnGain())
        assertEquals(2, fake.requestCount)
        assertFalse(session.holdingFocus)
        assertFalse(session.hasFocus())
    }

    @Test
    fun `verify on gain clears stale local holding before requesting`() {
        val fake = FakeFocusRequester(granted = false)
        val session = FocusSession(fake::request)
        fake.granted = true
        assertTrue(session.request())
        fake.granted = false

        assertFalse(session.verifyOnGain())
        assertFalse(session.holdingFocus)
        assertEquals(2, fake.requestCount)
    }

    @Test
    fun `abandon clears holding and transient state`() {
        val fake = FakeFocusRequester(granted = true)
        val session = FocusSession(fake::request)
        session.request()
        session.onTransientLoss()

        session.abandon()

        assertFalse(session.holdingFocus)
        assertFalse(session.transientLost)
        assertFalse(session.hasFocus())
        // 放弃后再次申请必须真实请求。
        assertTrue(session.request())
        assertEquals(2, fake.requestCount)
    }

    @Test
    fun `permanent loss clears holding and transient state`() {
        val fake = FakeFocusRequester(granted = true)
        val session = FocusSession(fake::request)
        session.request()
        session.onTransientLoss()

        session.onPermanentLoss()

        assertFalse(session.holdingFocus)
        assertFalse(session.transientLost)
        assertFalse(session.hasFocus())
    }

    @Test
    fun `requester failure is treated as denied`() {
        val session = FocusSession { error("boom") }

        assertFalse(session.request())
        assertFalse(session.hasFocus())
        assertFalse(session.verifyOnGain())
    }
}
