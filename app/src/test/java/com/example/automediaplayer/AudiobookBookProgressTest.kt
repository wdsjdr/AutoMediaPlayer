package com.example.automediaplayer

import com.example.automediaplayer.data.AudiobookBookProgress
import com.example.automediaplayer.data.AudiobookResume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.9.5 · 按书断点的编码 / 解码 / 坏数据回退 / 尾部阈值。
 */
class AudiobookBookProgressTest {

    @Test
    fun `encode and decode round trip`() {
        val encoded = AudiobookBookProgress.encode(4123L, 84_000L)
        assertEquals("4123:84000", encoded)
        val decoded = AudiobookBookProgress.decode(encoded)
        assertEquals(4123L, decoded?.chapterTrackId)
        assertEquals(84_000L, decoded?.positionMs)
    }

    @Test
    fun `encodes chapter start as zero position`() {
        val decoded = AudiobookBookProgress.decode(AudiobookBookProgress.encode(7L, 0L))
        assertEquals(7L, decoded?.chapterTrackId)
        assertEquals(0L, decoded?.positionMs)
    }

    @Test
    fun `rejects malformed data`() {
        assertNull(AudiobookBookProgress.decode(null))
        assertNull(AudiobookBookProgress.decode(""))
        assertNull(AudiobookBookProgress.decode("   "))
        assertNull(AudiobookBookProgress.decode("abc"))
        assertNull(AudiobookBookProgress.decode("1:2:3"))
        assertNull(AudiobookBookProgress.decode("0:100"))
        assertNull(AudiobookBookProgress.decode("-5:100"))
        assertNull(AudiobookBookProgress.decode("5:-1"))
        assertNull(AudiobookBookProgress.decode(":100"))
        assertNull(AudiobookBookProgress.decode("5:"))
        assertNull(AudiobookBookProgress.decode("9999999999999999999999:1"))
    }

    @Test
    fun `tail threshold returns zero within three seconds of end`() {
        val duration = 60_000L
        assertEquals(0L, AudiobookBookProgress.resumePosition(duration - 3_000L, duration))
        assertEquals(0L, AudiobookBookProgress.resumePosition(duration - 10L, duration))
        assertEquals(0L, AudiobookBookProgress.resumePosition(duration, duration))
        assertEquals(duration - 3_001L, AudiobookBookProgress.resumePosition(duration - 3_001L, duration))
    }

    @Test
    fun `tail threshold matches legacy single chapter rule`() {
        val duration = 120_000L
        listOf(0L, 1L, 50_000L, 116_999L, 117_000L, 119_000L, 120_000L, 130_000L)
            .forEach { saved ->
                assertEquals(
                    AudiobookResume.resumePosition(saved, duration),
                    AudiobookBookProgress.resumePosition(saved, duration),
                )
            }
    }

    @Test
    fun `tail threshold constant stays at three seconds`() {
        assertEquals(3_000L, AudiobookBookProgress.TAIL_THRESHOLD_MS)
    }
}
