package com.example.automediaplayer

import com.example.automediaplayer.data.AudiobookLibrary
import com.example.automediaplayer.data.AudiobookTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.5 · 有声书同书归组 / 章节标记剥离 / 章节排序（纯逻辑，不依赖 Android）。
 */
class AudiobookLibraryTest {

    private fun track(
        id: Long,
        title: String,
        path: String,
        trackNumber: Int? = null,
        parentDir: String? = path.substringBeforeLast('/', "").ifBlank { null },
        audiobook: Boolean = true,
    ): AudiobookTrack = AudiobookTrack(
        id = id,
        title = title,
        filePath = path,
        durationMs = 60_000L,
        trackNumber = trackNumber,
        parentDir = parentDir,
        isAudiobook = audiobook,
    )

    private fun bookDir(name: String, file: String): String =
        "/storage/emulated/0/Music/AudiobookTest/$name/$file"

    // ------------------------------------------------------------------
    // 章节标记剥离
    // ------------------------------------------------------------------

    @Test
    fun `strips chinese chapter markers`() {
        assertEquals("", AudiobookLibrary.normalizeBookTitle("第01章"))
        assertEquals("", AudiobookLibrary.normalizeBookTitle("第一回"))
        assertEquals("", AudiobookLibrary.normalizeBookTitle("第 12 节"))
        assertEquals("夜航手记", AudiobookLibrary.normalizeBookTitle("夜航手记 第3卷"))
        assertEquals("夜航手记", AudiobookLibrary.normalizeBookTitle("夜航手记第4集"))
        assertEquals("", AudiobookLibrary.normalizeBookTitle("第十二回"))
        assertEquals("", AudiobookLibrary.normalizeBookTitle("第3部"))
        assertEquals("", AudiobookLibrary.normalizeBookTitle("第6篇"))
    }

    @Test
    fun `strips english chapter markers`() {
        assertEquals("", AudiobookLibrary.normalizeBookTitle("Chapter 1"))
        assertEquals("", AudiobookLibrary.normalizeBookTitle("CHAPTER 12"))
        assertEquals("The Hobbit", AudiobookLibrary.normalizeBookTitle("The Hobbit Chapter 3"))
        assertEquals("Dune", AudiobookLibrary.normalizeBookTitle("Dune chapter 07"))
    }

    @Test
    fun `strips leading index and parenthesized numbers`() {
        assertEquals("Intro", AudiobookLibrary.normalizeBookTitle("01 - Intro"))
        assertEquals("Intro", AudiobookLibrary.normalizeBookTitle("01_Intro"))
        assertEquals("Intro", AudiobookLibrary.normalizeBookTitle("01. Intro"))
        assertEquals("Intro", AudiobookLibrary.normalizeBookTitle("01 Intro"))
        assertEquals("", AudiobookLibrary.normalizeBookTitle("(1)"))
        assertEquals("夜航手记", AudiobookLibrary.normalizeBookTitle("夜航手记（2）"))
    }

    @Test
    fun `keeps plain titles unchanged`() {
        assertEquals("夜航手记", AudiobookLibrary.normalizeBookTitle("夜航手记"))
        assertEquals("The Hobbit", AudiobookLibrary.normalizeBookTitle("The Hobbit"))
    }

    @Test
    fun `parses chapter numbers`() {
        assertEquals(3, AudiobookLibrary.chapterNumber("第3章 起航"))
        assertEquals(12, AudiobookLibrary.chapterNumber("第十二回"))
        assertEquals(7, AudiobookLibrary.chapterNumber("Chapter 7"))
        assertEquals(1, AudiobookLibrary.chapterNumber("01 - Intro"))
        assertEquals(null, AudiobookLibrary.chapterNumber("夜航手记"))
    }

    // ------------------------------------------------------------------
    // 归组
    // ------------------------------------------------------------------

    @Test
    fun `groups same directory into one book`() {
        val tracks = listOf(
            track(1, "第01章", bookDir("夜航手记", "第01章.wav")),
            track(2, "第02章", bookDir("夜航手记", "第02章.wav")),
            track(3, "第03章", bookDir("夜航手记", "第03章.wav")),
        )
        val books = AudiobookLibrary.buildBooksFromTracks(tracks)
        assertEquals(1, books.size)
        assertEquals("夜航手记", books[0].title)
        assertEquals(3, books[0].chapters.size)
        assertEquals(listOf(1L, 2L, 3L), books[0].chapters.map { it.trackId })
    }

    @Test
    fun `does not merge different directories`() {
        val tracks = listOf(
            track(1, "第01章", bookDir("夜航手记", "第01章.wav")),
            track(2, "第01章", bookDir("白夜行", "第01章.wav")),
        )
        val books = AudiobookLibrary.buildBooksFromTracks(tracks)
        assertEquals(2, books.size)
        assertEquals(setOf("夜航手记", "白夜行"), books.map { it.title }.toSet())
    }

    @Test
    fun `keeps different books in one directory apart`() {
        val tracks = listOf(
            track(1, "夜航手记 第01章", bookDir("合集", "夜航手记 第01章.mp3")),
            track(2, "夜航手记 第02章", bookDir("合集", "夜航手记 第02章.mp3")),
            track(3, "白夜行 第01章", bookDir("合集", "白夜行 第01章.mp3")),
        )
        val books = AudiobookLibrary.buildBooksFromTracks(tracks)
        assertEquals(2, books.size)
        val first = books.first { it.title == "夜航手记" }
        assertEquals(2, first.chapters.size)
    }

    @Test
    fun `falls back to book name when directory is missing`() {
        val tracks = listOf(
            track(1, "夜航手记 第01章", "/Music/夜航手记 第01章.mp3", parentDir = null),
            track(2, "夜航手记 第02章", "/Music/夜航手记 第02章.mp3", parentDir = null),
        )
        val books = AudiobookLibrary.buildBooksFromTracks(tracks)
        assertEquals(1, books.size)
        assertEquals("夜航手记", books[0].title)
    }

    @Test
    fun `single chapter book is kept`() {
        val books = AudiobookLibrary.buildBooksFromTracks(
            listOf(track(9, "第01章", bookDir("独章书", "第01章.wav"))),
        )
        assertEquals(1, books.size)
        assertEquals(1, books[0].chapters.size)
        assertEquals("独章书", books[0].title)
    }

    @Test
    fun `ignores music tracks`() {
        val books = AudiobookLibrary.buildBooksFromTracks(
            listOf(
                track(1, "第01章", bookDir("夜航手记", "第01章.wav")),
                track(2, "Funky Stars", "/Music/Funky Stars.mp3", audiobook = false),
            ),
        )
        assertEquals(1, books.size)
        assertEquals(listOf(1L), books[0].chapters.map { it.trackId })
    }

    @Test
    fun `book key matches single track key`() {
        val tracks = listOf(
            track(1, "第01章", bookDir("夜航手记", "第01章.wav")),
            track(2, "第02章", bookDir("夜航手记", "第02章.wav")),
        )
        val book = AudiobookLibrary.buildBooksFromTracks(tracks).single()
        assertEquals(book.key, AudiobookLibrary.bookKeyOf(tracks[0]))
        assertEquals(book.key, AudiobookLibrary.bookKeyOf(tracks[1]))
        assertNotEquals(
            book.key,
            AudiobookLibrary.bookKeyOf(track(3, "第01章", bookDir("白夜行", "第01章.wav"))),
        )
    }

    // ------------------------------------------------------------------
    // 排序
    // ------------------------------------------------------------------

    @Test
    fun `sorts by track number first`() {
        val tracks = listOf(
            track(3, "第03章", bookDir("夜航手记", "第03章.wav"), trackNumber = 3),
            track(1, "第01章", bookDir("夜航手记", "第01章.wav"), trackNumber = 1),
            track(2, "第02章", bookDir("夜航手记", "第02章.wav"), trackNumber = 2),
        )
        val chapters = AudiobookLibrary.buildBooksFromTracks(tracks).single().chapters
        assertEquals(listOf(1L, 2L, 3L), chapters.map { it.trackId })
        assertEquals(listOf(0, 1, 2), chapters.map { it.position })
    }

    @Test
    fun `sorts by natural file name without track numbers`() {
        val tracks = listOf(
            track(10, "第10章", bookDir("夜航手记", "第10章.wav")),
            track(2, "第2章", bookDir("夜航手记", "第2章.wav")),
            track(1, "第1章", bookDir("夜航手记", "第1章.wav")),
        )
        val chapters = AudiobookLibrary.buildBooksFromTracks(tracks).single().chapters
        assertEquals(listOf(1L, 2L, 10L), chapters.map { it.trackId })
    }

    @Test
    fun `falls back to title when file names are equal`() {
        val tracks = listOf(
            track(2, "A 第02章", bookDir("夜航手记", "chapter.mp3")),
            track(1, "A 第01章", bookDir("夜航手记", "chapter.mp3")),
        )
        val chapters = AudiobookLibrary.buildBooksFromTracks(tracks).single().chapters
        assertEquals(listOf(1L, 2L), chapters.map { it.trackId })
    }

    @Test
    fun `natural compare handles numeric runs`() {
        assertTrue(AudiobookLibrary.naturalCompare("第2章", "第10章") < 0)
        assertTrue(AudiobookLibrary.naturalCompare("第10章", "第2章") > 0)
        assertEquals(0, AudiobookLibrary.naturalCompare("第2章", "第2章"))
        assertTrue(AudiobookLibrary.naturalCompare("a1", "a2") < 0)
    }

    @Test
    fun `chapter title falls back to file name`() {
        val chapters = AudiobookLibrary.buildBooksFromTracks(
            listOf(track(1, "第01章", bookDir("夜航手记", "第01章.wav"))),
        ).single().chapters
        assertEquals("第01章", chapters[0].title)
        assertEquals("第01章.wav", chapters[0].fileName)
    }
}
