package com.example.automediaplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFocusPolicyTest {

    // ---- request denied ----

    @Test
    fun `denied request reports notice and never resumes`() {
        val policy = AudioFocusPolicy()
        val outcome = policy.onRequestDenied()

        assertFalse(outcome.pause)
        assertFalse(outcome.resume)
        assertEquals(AudioFocusNotice.DENIED, outcome.notice)
        assertFalse(policy.resumeOnGain)
        assertTrue(policy.autoResumeBlocked)
    }

    // ---- LOSS ----

    @Test
    fun `permanent loss pauses playing and abandons focus`() {
        val policy = AudioFocusPolicy()
        val outcome = policy.onFocusChange(AudioFocusEvent.LOSS, isPlaying = true)

        assertTrue(outcome.pause)
        assertTrue(outcome.abandon)
        assertEquals(AudioFocusNotice.LOST, outcome.notice)
        assertFalse(policy.resumeOnGain)
        assertTrue(policy.autoResumeBlocked)
    }

    @Test
    fun `loss while paused stays paused without notice change`() {
        val policy = AudioFocusPolicy()
        val outcome = policy.onFocusChange(AudioFocusEvent.LOSS, isPlaying = false)

        assertFalse(outcome.pause)
        assertTrue(outcome.abandon)
        assertEquals(AudioFocusNotice.LOST, outcome.notice)
    }

    @Test
    fun `gain after permanent loss never auto resumes`() {
        val policy = AudioFocusPolicy()
        policy.onFocusChange(AudioFocusEvent.LOSS, isPlaying = true)

        val gain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = false)

        assertFalse(gain.resume)
        assertNull(gain.notice)
        assertNull(gain.volume)
    }

    // ---- LOSS_TRANSIENT ----

    @Test
    fun `transient loss pauses and marks resume on gain`() {
        val policy = AudioFocusPolicy()
        val lost = policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT, isPlaying = true)

        assertTrue(lost.pause)
        assertFalse(lost.abandon)
        assertEquals(AudioFocusNotice.TRANSIENT_PAUSED, lost.notice)
        assertTrue(policy.resumeOnGain)

        val gain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = false)

        assertTrue(gain.resume)
        assertEquals(AudioFocusNotice.RESUMED, gain.notice)
        assertFalse(policy.resumeOnGain)
    }

    @Test
    fun `transient loss while paused does not resume on gain`() {
        val policy = AudioFocusPolicy()
        val lost = policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT, isPlaying = false)

        assertFalse(lost.pause)
        assertNull(lost.notice)
        assertFalse(policy.resumeOnGain)

        val gain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = false)
        assertFalse(gain.resume)
    }

    @Test
    fun `repeated transient loss while paused keeps pending resume intent`() {
        val policy = AudioFocusPolicy()
        policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT, isPlaying = true)
        assertTrue(policy.resumeOnGain)

        // 暂停中第二次 LOSS_TRANSIENT（通话中重复失焦回调）不得清掉待恢复意图。
        val second = policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT, isPlaying = false)
        assertFalse(second.pause)
        assertTrue(policy.resumeOnGain)

        val gain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = false)
        assertTrue(gain.resume)
        assertEquals(AudioFocusNotice.RESUMED, gain.notice)
    }

    @Test
    fun `two transient-gain rounds both resume`() {
        val policy = AudioFocusPolicy()

        policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT, isPlaying = true)
        val firstGain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = false)
        assertTrue(firstGain.resume)
        policy.onPlaybackStarted()

        policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT, isPlaying = true)
        val secondGain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = false)
        assertTrue(secondGain.resume)
        assertEquals(AudioFocusNotice.RESUMED, secondGain.notice)
    }

    @Test
    fun `manual play during transient loss clears pending resume intent`() {
        val policy = AudioFocusPolicy()
        policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT, isPlaying = true)
        assertTrue(policy.resumeOnGain)

        policy.onUserPlay()

        val gain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = false)
        assertFalse(gain.resume)
        assertNull(gain.notice)
        assertFalse(policy.resumeOnGain)
    }

    @Test
    fun `playback started during transient loss clears pending resume intent`() {
        val policy = AudioFocusPolicy()
        policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT, isPlaying = true)

        policy.onPlaybackStarted()

        val gain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = false)
        assertFalse(gain.resume)
        assertNull(gain.notice)
    }

    @Test
    fun `gain while already playing does not resume again or notify`() {
        val policy = AudioFocusPolicy()
        // 即使此前残留了恢复意图，已在播放时 GAIN 也只能恢复音量。
        policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT, isPlaying = true)

        val gain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = true)

        assertFalse(gain.resume)
        assertNull(gain.notice)
        assertNull(gain.volume)
        assertFalse(policy.resumeOnGain)

        // 残留状态复位后，下一次正常临时失焦仍可恢复。
        policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT, isPlaying = true)
        val nextGain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = false)
        assertTrue(nextGain.resume)
    }

    @Test
    fun `manual play after permanent loss clears block flag`() {
        val policy = AudioFocusPolicy()
        policy.onFocusChange(AudioFocusEvent.LOSS, isPlaying = true)
        assertTrue(policy.autoResumeBlocked)

        policy.onPlaybackStarted()
        assertFalse(policy.autoResumeBlocked)

        policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT, isPlaying = true)
        val gain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = false)
        assertTrue(gain.resume)
    }

    // ---- LOSS_TRANSIENT_CAN_DUCK ----

    @Test
    fun `duck lowers volume without pausing`() {
        val policy = AudioFocusPolicy()
        val duck = policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK, isPlaying = true)

        assertFalse(duck.pause)
        assertEquals(0.2f, duck.volume)
        assertEquals(AudioFocusNotice.DUCKED, duck.notice)
        assertTrue(policy.isDucked)
        assertEquals(AudioFocusPolicy.DUCK_VOLUME, policy.currentVolume)
    }

    @Test
    fun `gain after duck restores full volume and stays paused`() {
        val policy = AudioFocusPolicy()
        policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK, isPlaying = true)

        val gain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = true)

        assertEquals(1.0f, gain.volume)
        assertFalse(gain.resume)
        assertFalse(policy.isDucked)
        assertEquals(AudioFocusPolicy.FULL_VOLUME, policy.currentVolume)
    }

    @Test
    fun `duck is ignored while paused`() {
        val policy = AudioFocusPolicy()
        val duck = policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK, isPlaying = false)

        assertNull(duck.volume)
        assertNull(duck.notice)
        assertFalse(policy.isDucked)

        // CAN_DUCK(false) 之后的 GAIN 不应误改音量。
        val gain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = false)
        assertNull(gain.volume)
    }

    @Test
    fun `duck is idempotent and does not repeat side effects`() {
        val policy = AudioFocusPolicy()
        val first = policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK, isPlaying = true)
        assertEquals(0.2f, first.volume)
        assertEquals(AudioFocusNotice.DUCKED, first.notice)

        val second = policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK, isPlaying = true)
        assertNull(second.volume)
        assertNull(second.notice)
        assertFalse(second.pause)
        assertTrue(policy.isDucked)
    }

    @Test
    fun `periodic duck-gain cycles restore volume each time`() {
        val policy = AudioFocusPolicy()
        repeat(2) {
            val duck = policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK, isPlaying = true)
            assertEquals(0.2f, duck.volume)
            assertTrue(policy.isDucked)
            assertEquals(0.2f, policy.currentVolume)

            val gain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = true)
            assertEquals(1.0f, gain.volume)
            assertFalse(policy.isDucked)
            assertEquals(1.0f, policy.currentVolume)
        }
    }

    @Test
    fun `user pause while ducked restores full volume for next play`() {
        val policy = AudioFocusPolicy()
        policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK, isPlaying = true)
        assertTrue(policy.isDucked)

        val outcome = policy.onUserPause()

        assertEquals(1.0f, outcome.volume)
        assertFalse(policy.isDucked)
        assertEquals(1.0f, policy.currentVolume)
    }

    @Test
    fun `permanent loss while ducked restores full volume`() {
        val policy = AudioFocusPolicy()
        policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK, isPlaying = true)

        val outcome = policy.onFocusChange(AudioFocusEvent.LOSS, isPlaying = true)

        assertTrue(outcome.pause)
        assertEquals(1.0f, outcome.volume)
        assertFalse(policy.isDucked)
        assertEquals(1.0f, policy.currentVolume)
    }

    @Test
    fun `denied request while ducked restores full volume`() {
        val policy = AudioFocusPolicy()
        policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK, isPlaying = true)

        val outcome = policy.onRequestDenied()

        assertEquals(1.0f, outcome.volume)
        assertEquals(AudioFocusNotice.DENIED, outcome.notice)
        assertFalse(policy.isDucked)
        assertEquals(1.0f, policy.currentVolume)
    }

    @Test
    fun `new player while ducked keeps duck volume`() {
        val policy = AudioFocusPolicy()
        policy.onFocusChange(AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK, isPlaying = true)

        // loadTrack 新建 MediaPlayer 时读取 policy.isDucked / currentVolume 下发 0.2。
        assertTrue(policy.isDucked)
        assertEquals(AudioFocusPolicy.DUCK_VOLUME, policy.currentVolume)
    }

    // ---- resume stability recheck ----

    @Test
    fun `stability guard pauses only when playing without real focus`() {
        assertFalse(ResumeStabilityGuard.shouldPause(isPlaying = true, holdingFocus = true, transientLost = false))
        assertTrue(ResumeStabilityGuard.shouldPause(isPlaying = true, holdingFocus = false, transientLost = false))
        assertTrue(ResumeStabilityGuard.shouldPause(isPlaying = true, holdingFocus = true, transientLost = true))
        assertFalse(ResumeStabilityGuard.shouldPause(isPlaying = false, holdingFocus = false, transientLost = true))
    }

    @Test
    fun `unstable resume reschedules waiting for next real gain`() {
        val policy = AudioFocusPolicy()
        policy.onResumeUnstable()

        val gain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = false)
        assertTrue(gain.resume)
        assertEquals(AudioFocusNotice.RESUMED, gain.notice)
    }

    @Test
    fun `unstable resume does not revive blocked auto resume`() {
        val policy = AudioFocusPolicy()
        policy.onFocusChange(AudioFocusEvent.LOSS, isPlaying = true)

        policy.onResumeUnstable()

        val gain = policy.onFocusChange(AudioFocusEvent.GAIN, isPlaying = false)
        assertFalse(gain.resume)
        assertNull(gain.notice)
    }
}
