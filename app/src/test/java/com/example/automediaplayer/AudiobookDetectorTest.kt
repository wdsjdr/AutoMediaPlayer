package com.example.automediaplayer

import com.example.automediaplayer.data.AudiobookDetector
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.1 · 有声书识别：目录优先、元数据兜底，且不能把普通音乐误判成有声书。
 */
class AudiobookDetectorTest {

    @Test
    fun `relative path under Audiobooks is detected`() {
        assertTrue(
            AudiobookDetector.isAudiobook(
                relativePath = "Music/Audiobooks/",
                filePath = "/storage/emulated/0/Music/Audiobooks/01_star_chapter1.mp3",
                title = "星海拾遗·第一章",
                album = "星海拾遗",
            ),
        )
    }

    @Test
    fun `path matching ignores case spaces underscores and hyphens`() {
        assertTrue(AudiobookDetector.matchesPath("music/audio books/"))
        assertTrue(AudiobookDetector.matchesPath("Music/AUDIO_BOOKS"))
        assertTrue(AudiobookDetector.matchesPath("Music/Audio-Books"))
        assertTrue(AudiobookDetector.matchesPath("Music/有声书/"))
        assertTrue(AudiobookDetector.matchesPath("Podcast/听书/"))
    }

    @Test
    fun `data path is used when relative path is missing`() {
        assertTrue(
            AudiobookDetector.isAudiobook(
                relativePath = null,
                filePath = "/sdcard/Music/Audiobooks/02_night_notes_prologue.mp3",
                title = "夜航手记·序章",
                album = "夜航手记",
            ),
        )
    }

    @Test
    fun `metadata keyword fallback detects audiobooks outside the folder`() {
        assertTrue(
            AudiobookDetector.isAudiobook(
                relativePath = "Music/",
                filePath = "/sdcard/Music/chapter01.mp3",
                title = "第 1 章",
                album = "有声书 · 三体",
            ),
        )
        assertTrue(
            AudiobookDetector.isAudiobook(
                relativePath = null,
                filePath = null,
                title = "Audiobook - Dune",
                album = null,
            ),
        )
    }

    @Test
    fun `plain music is not flagged`() {
        assertFalse(
            AudiobookDetector.isAudiobook(
                relativePath = "Music/",
                filePath = "/sdcard/Music/夜航船.mp3",
                title = "夜航船",
                album = "Demo Album",
            ),
        )
        assertFalse(
            AudiobookDetector.isAudiobook(
                relativePath = "Music/Podcasts/",
                filePath = null,
                title = "Book Club",
                album = "Weekly",
            ),
        )
    }

    @Test
    fun `blank inputs are safe`() {
        assertFalse(AudiobookDetector.matchesPath(null))
        assertFalse(AudiobookDetector.matchesPath("   "))
        assertFalse(AudiobookDetector.matchesMetadata(""))
        assertFalse(
            AudiobookDetector.isAudiobook(
                relativePath = null,
                filePath = null,
                title = null,
                album = null,
            ),
        )
    }
}