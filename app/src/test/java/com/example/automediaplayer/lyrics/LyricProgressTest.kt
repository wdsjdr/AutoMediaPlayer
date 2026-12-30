package com.example.automediaplayer.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯逻辑歌词进度 [LyricProgress] 与可见窗口测试。
 */
class LyricProgressTest {

    private val delta = 1e-4f

    private fun lines(count: Int): List<LrcLine> = (0 until count).map { LrcLine(it * 1_000L, "line$it") }

    // ---- lineProgress：普通 LRC 线性近似 ----

    @Test
    fun `linear progress interpolates between line time and next line`() {
        val line = LrcLine(1_000L, "a")
        assertEquals(0f, LyricProgress.lineProgress(1_000L, line, 5_000L), delta)
        assertEquals(0.25f, LyricProgress.lineProgress(2_000L, line, 5_000L), delta)
        assertEquals(0.5f, LyricProgress.lineProgress(3_000L, line, 5_000L), delta)
        assertEquals(0.99975f, LyricProgress.lineProgress(4_999L, line, 5_000L), delta)
        assertEquals(1f, LyricProgress.lineProgress(5_000L, line, 5_000L), delta)
        assertEquals(1f, LyricProgress.lineProgress(99_000L, line, 5_000L), delta)
    }

    @Test
    fun `progress before line time returns zero`() {
        val plain = LrcLine(1_000L, "a")
        assertEquals(0f, LyricProgress.lineProgress(0L, plain, 5_000L), delta)
        assertEquals(0f, LyricProgress.lineProgress(999L, plain, 5_000L), delta)

        val withWords = LrcLine(1_000L, "ab", words = listOf(LrcWord(1_000L, "a"), LrcWord(1_500L, "b")))
        assertEquals(0f, LyricProgress.lineProgress(500L, withWords, 5_000L), delta)
        assertEquals(0f, LyricProgress.lineProgress(999L, withWords, 5_000L), delta)
    }

    @Test
    fun `last line without next line uses fallback duration ends at one`() {
        val line = LrcLine(2_000L, "last")
        assertEquals(0f, LyricProgress.lineProgress(2_000L, line, null), delta)
        assertEquals(0.5f, LyricProgress.lineProgress(4_000L, line, null), delta)
        assertEquals(0.75f, LyricProgress.lineProgress(5_000L, line, null), delta)
        assertEquals(1f, LyricProgress.lineProgress(6_000L, line, null), delta)
        assertEquals(1f, LyricProgress.lineProgress(60_000L, line, null), delta)
    }

    @Test
    fun `custom fallback line duration is honoured`() {
        val line = LrcLine(2_000L, "last")
        assertEquals(0.5f, LyricProgress.lineProgress(2_500L, line, null, fallbackLineMs = 1_000L), delta)
        assertEquals(1f, LyricProgress.lineProgress(3_000L, line, null, fallbackLineMs = 1_000L), delta)
        assertEquals(1f, LyricProgress.lineProgress(3_500L, line, null, fallbackLineMs = 1_000L), delta)
    }

    @Test
    fun `next line time not after line time falls back to fallback duration`() {
        val line = LrcLine(2_000L, "a")
        assertEquals(0.5f, LyricProgress.lineProgress(3_000L, line, 2_000L, fallbackLineMs = 2_000L), delta)
        assertEquals(1f, LyricProgress.lineProgress(4_000L, line, 2_000L, fallbackLineMs = 2_000L), delta)

        val earlierNext = LrcParser.parse("[00:01.00]a\n[00:02.00]b")
        // 人为传入早于当前行的时间也不应产生负进度或除零
        assertEquals(0.5f, LyricProgress.lineProgress(2_500L, earlierNext[1], 1_000L, fallbackLineMs = 1_000L), delta)
        assertEquals(1f, LyricProgress.lineProgress(3_000L, earlierNext[1], 1_000L, fallbackLineMs = 1_000L), delta)
    }

    @Test
    fun `non positive fallback duration is treated as one millisecond`() {
        val line = LrcLine(1_000L, "a")
        assertEquals(0f, LyricProgress.lineProgress(1_000L, line, null, fallbackLineMs = 0L), delta)
        assertEquals(1f, LyricProgress.lineProgress(1_001L, line, null, fallbackLineMs = 0L), delta)
        assertEquals(1f, LyricProgress.lineProgress(1_001L, line, null, fallbackLineMs = -500L), delta)
    }

    // ---- lineProgress：增强 LRC 逐字推进 ----

    @Test
    fun `word progress advances within each word and reaches one at line end`() {
        val line = LrcLine(
            timeMs = 1_000L,
            text = "Hi there",
            words = listOf(LrcWord(1_000L, "Hi "), LrcWord(1_500L, "there")),
        )
        assertEquals(0f, LyricProgress.lineProgress(1_000L, line, 3_000L), delta)
        assertEquals(0.25f, LyricProgress.lineProgress(1_250L, line, 3_000L), delta)
        // 第二个词从 1500 开始，到下一行 3000 插值：(1 + 0.5) / 2
        assertEquals(0.5f, LyricProgress.lineProgress(1_500L, line, 3_000L), delta)
        assertEquals(0.75f, LyricProgress.lineProgress(2_250L, line, 3_000L), delta)
        assertEquals(0.9996667f, LyricProgress.lineProgress(2_999L, line, 3_000L), delta)
        assertEquals(1f, LyricProgress.lineProgress(3_000L, line, 3_000L), delta)
        assertEquals(1f, LyricProgress.lineProgress(9_000L, line, 3_000L), delta)
    }

    @Test
    fun `word progress is monotonic across line`() {
        val line = LrcLine(
            timeMs = 1_000L,
            text = "a b c",
            words = listOf(LrcWord(1_000L, "a "), LrcWord(1_400L, "b "), LrcWord(1_900L, "c")),
        )
        var previous = -1f
        for (position in 1_000L..3_000L step 50L) {
            val progress = LyricProgress.lineProgress(position, line, 3_000L)
            assertTrue("progress regressed at $position", progress >= previous)
            assertTrue("progress out of range at $position", progress in 0f..1f)
            previous = progress
        }
        assertEquals(1f, previous, delta)
    }

    @Test
    fun `word progress before first word returns zero`() {
        val line = LrcLine(
            timeMs = 1_000L,
            text = "late",
            words = listOf(LrcWord(1_500L, "late")),
        )
        assertEquals(0f, LyricProgress.lineProgress(1_000L, line, 3_000L), delta)
        assertEquals(0f, LyricProgress.lineProgress(1_200L, line, 3_000L), delta)
        assertEquals(0f, LyricProgress.lineProgress(1_499L, line, 3_000L), delta)
        // 1500→3000 插值，单字 50%
        assertEquals(0f, LyricProgress.lineProgress(1_500L, line, 3_000L), delta)
        assertEquals(0.5f, LyricProgress.lineProgress(2_250L, line, 3_000L), delta)
        assertEquals(1f, LyricProgress.lineProgress(3_000L, line, 3_000L), delta)
    }

    @Test
    fun `last word without next line uses default word duration then stays at one`() {
        val line = LrcLine(
            timeMs = 1_000L,
            text = "ab",
            words = listOf(LrcWord(1_000L, "a"), LrcWord(1_500L, "b")),
        )
        assertEquals(0f, LyricProgress.lineProgress(1_000L, line, null), delta)
        assertEquals(0.25f, LyricProgress.lineProgress(1_250L, line, null), delta)
        assertEquals(0.5f, LyricProgress.lineProgress(1_500L, line, null), delta)
        // 末词默认 300ms：1500→1800
        assertEquals(0.75f, LyricProgress.lineProgress(1_650L, line, null), delta)
        assertEquals(1f, LyricProgress.lineProgress(1_800L, line, null), delta)
        assertEquals(1f, LyricProgress.lineProgress(2_500L, line, null), delta)
        assertEquals(1f, LyricProgress.lineProgress(5_000L, line, null), delta)
    }

    @Test
    fun `single word without next line fills over default word duration`() {
        val line = LrcLine(
            timeMs = 1_000L,
            text = "la",
            words = listOf(LrcWord(1_000L, "la")),
        )
        assertEquals(0f, LyricProgress.lineProgress(1_000L, line, null), delta)
        assertEquals(0.5f, LyricProgress.lineProgress(1_150L, line, null), delta)
        assertEquals(1f, LyricProgress.lineProgress(1_300L, line, null), delta)
        assertEquals(1f, LyricProgress.lineProgress(4_000L, line, null), delta)
    }

    @Test
    fun `equal word timestamps advance to later word without division by zero`() {
        val line = LrcLine(
            timeMs = 1_000L,
            text = "ab",
            words = listOf(LrcWord(1_000L, "a"), LrcWord(1_000L, "b")),
        )
        assertEquals(0.5f, LyricProgress.lineProgress(1_000L, line, 2_000L), delta)
        assertEquals(0.75f, LyricProgress.lineProgress(1_500L, line, 2_000L), delta)
        assertEquals(1f, LyricProgress.lineProgress(2_000L, line, 2_000L), delta)
    }

    @Test
    fun `word progress respects negative offset clamped word times`() {
        val line = LrcParser.parse(
            """
            [offset:-1200]
            [00:01.00]<00:01.00>a<00:01.50>b
            """.trimIndent(),
        ).single()
        assertEquals(listOf(0L, 300L), line.words.map { it.timeMs })
        assertEquals(0f, LyricProgress.lineProgress(0L, line, 1_000L), delta)
        assertEquals(0.25f, LyricProgress.lineProgress(150L, line, 1_000L), delta)
        assertEquals(0.5f, LyricProgress.lineProgress(300L, line, 1_000L), delta)
        assertEquals(0.75f, LyricProgress.lineProgress(650L, line, 1_000L), delta)
        assertEquals(1f, LyricProgress.lineProgress(1_000L, line, 1_000L), delta)
    }

    // ---- visibleWindow ----

    @Test
    fun `visible window empty list returns all minus one`() {
        assertEquals(LyricWindow(-1, -1, -1), LyricProgress.visibleWindow(emptyList(), 0))
        assertEquals(LyricWindow(-1, -1, -1), LyricProgress.visibleWindow(emptyList(), -1, 3))
        assertEquals(LyricWindow(-1, -1, -1), LyricProgress.visibleWindow(emptyList(), 99))
    }

    @Test
    fun `visible window centers on current with default radius two`() {
        val list = lines(10)
        assertEquals(LyricWindow(5, 3, 7), LyricProgress.visibleWindow(list, 5))
        assertEquals(LyricWindow(5, 2, 8), LyricProgress.visibleWindow(list, 5, radius = 3))
    }

    @Test
    fun `visible window clamps at start and end of list`() {
        val list = lines(10)
        assertEquals(LyricWindow(0, 0, 2), LyricProgress.visibleWindow(list, 0))
        assertEquals(LyricWindow(1, 0, 3), LyricProgress.visibleWindow(list, 1))
        assertEquals(LyricWindow(8, 6, 9), LyricProgress.visibleWindow(list, 8))
        assertEquals(LyricWindow(9, 7, 9), LyricProgress.visibleWindow(list, 9))
    }

    @Test
    fun `visible window clamps out of range current index`() {
        val list = lines(10)
        assertEquals(LyricWindow(0, 0, 2), LyricProgress.visibleWindow(list, -1))
        assertEquals(LyricWindow(0, 0, 2), LyricProgress.visibleWindow(list, -100, radius = 2))
        assertEquals(LyricWindow(9, 7, 9), LyricProgress.visibleWindow(list, 10))
        assertEquals(LyricWindow(9, 7, 9), LyricProgress.visibleWindow(list, 999))
    }

    @Test
    fun `visible window radius zero or negative shows only current`() {
        val list = lines(5)
        assertEquals(LyricWindow(2, 2, 2), LyricProgress.visibleWindow(list, 2, radius = 0))
        assertEquals(LyricWindow(2, 2, 2), LyricProgress.visibleWindow(list, 2, radius = -3))
    }

    @Test
    fun `visible window radius larger than list covers whole list`() {
        val list = lines(3)
        assertEquals(LyricWindow(1, 0, 2), LyricProgress.visibleWindow(list, 1, radius = 50))
        val two = lines(2)
        assertEquals(LyricWindow(1, 0, 1), LyricProgress.visibleWindow(two, 1))
    }
}
