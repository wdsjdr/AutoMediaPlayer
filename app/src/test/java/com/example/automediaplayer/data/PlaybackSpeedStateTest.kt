package com.example.automediaplayer.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** v0.9.2：音乐与有声书分别记忆倍速，切歌不串台。 */
class PlaybackSpeedStateTest {

    @Test
    fun `music starts at 1x while audiobook keeps its own`() {
        val values = PlaybackSpeedState.Values()
        assertEquals(1f, PlaybackSpeedState.selected(isAudiobook = false, values))
        assertEquals(1f, PlaybackSpeedState.selected(isAudiobook = true, values))
    }

    @Test
    fun `cycling music leaves audiobook speed untouched`() {
        val values = PlaybackSpeedState.Values(audiobook = 1.5f, music = 1f)
        val (updated, next) = PlaybackSpeedState.cycle(isAudiobook = false, values)
        assertEquals(1.25f, next)
        assertEquals(1.5f, updated.audiobook)
        assertEquals(1.25f, PlaybackSpeedState.selected(isAudiobook = false, updated))
    }

    @Test
    fun `cycling audiobook leaves music speed untouched`() {
        val values = PlaybackSpeedState.Values(audiobook = 1f, music = 0.75f)
        val (updated, next) = PlaybackSpeedState.cycle(isAudiobook = true, values)
        assertEquals(1.25f, next)
        assertEquals(0.75f, updated.music)
        assertEquals(1.25f, PlaybackSpeedState.selected(isAudiobook = true, updated))
    }

    @Test
    fun `music cycle walks every step and wraps`() {
        var values = PlaybackSpeedState.Values()
        val seen = mutableListOf<Float>()
        repeat(AudiobookSpeed.SPEEDS.size) {
            val (updated, next) = PlaybackSpeedState.cycle(isAudiobook = false, values)
            values = updated
            seen += next
        }
        assertEquals(listOf(1.25f, 1.5f, 2f, 0.75f, 1f), seen)
        assertEquals(1f, PlaybackSpeedState.selected(isAudiobook = true, values))
    }

    @Test
    fun `switching track type reads its own memory`() {
        val values = PlaybackSpeedState.Values(audiobook = 2f, music = 1.25f)
        assertEquals(1.25f, PlaybackSpeedState.selected(isAudiobook = false, values))
        assertEquals(2f, PlaybackSpeedState.selected(isAudiobook = true, values))
    }

    @Test
    fun `invalid speed falls back to 1x only for the active type`() {
        val values = PlaybackSpeedState.Values(audiobook = 1.25f, music = 1.25f)
        val updated = PlaybackSpeedState.withSpeed(isAudiobook = false, values, 9f)
        assertEquals(1f, PlaybackSpeedState.selected(isAudiobook = false, updated))
        assertEquals(1.25f, PlaybackSpeedState.selected(isAudiobook = true, updated))
    }
}