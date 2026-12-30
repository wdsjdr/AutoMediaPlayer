package com.example.automediaplayer.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v0.9.2 · LyricsRepository 中不依赖 Android 的纯逻辑部分。
 */
class LyricsRepositoryTest {

    @Test
    fun `lrc file name uses same basename`() {
        assertEquals("01_star_chapter1.lrc", LyricsRepository.lrcFileName("01_star_chapter1"))
    }

    @Test
    fun `cache key combines song id and absolute path`() {
        assertEquals(
            "470|/sdcard/Music/Audiobooks/01_star_chapter1.lrc",
            LyricsRepository.cacheKey(470L, "/sdcard/Music/Audiobooks/01_star_chapter1.lrc"),
        )
    }
}