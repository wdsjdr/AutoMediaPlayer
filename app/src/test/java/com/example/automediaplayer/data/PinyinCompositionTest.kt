package com.example.automediaplayer.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v0.9.6 · 自绘键盘组合串纯逻辑测试。
 *
 * 覆盖：光标前取字母、中文/空格/标点/大写边界、最长截断、光标 0 / 越界、
 * 代理对、替换后光标位置。
 */
class PinyinCompositionTest {

    // ------------------------------------------------------------------
    // trailingLetters
    // ------------------------------------------------------------------

    @Test
    fun trailingLetters_returnsLettersBeforeCursor() {
        assertEquals("yehang", PinyinComposition.trailingLetters("yehang", 6))
    }

    @Test
    fun trailingLetters_onlyLooksBackwardsFromCursor() {
        assertEquals("yeh", PinyinComposition.trailingLetters("yehang", 3))
    }

    @Test
    fun trailingLetters_stopsAtChinese() {
        assertEquals("hang", PinyinComposition.trailingLetters("夜航hang", 6))
    }

    @Test
    fun trailingLetters_stopsAtSpace() {
        assertEquals("hang", PinyinComposition.trailingLetters("ye hang", 7))
    }

    @Test
    fun trailingLetters_stopsAtPunctuation() {
        // 光标在尾部时，紧邻的 `g` 之前是 `n`…`h`，遇到 `-` 停止。
        assertEquals("hang", PinyinComposition.trailingLetters("ye-hang", 7))
        assertEquals("ye", PinyinComposition.trailingLetters("ye-hang", 2))
    }

    @Test
    fun trailingLetters_uppercaseIsBoundary() {
        assertEquals("ehang", PinyinComposition.trailingLetters("Yehang", 6))
        assertEquals("", PinyinComposition.trailingLetters("YE", 2))
    }

    @Test
    fun trailingLetters_truncatesToMaxLength() {
        val long = "a".repeat(40)
        assertEquals(
            PinyinComposition.MAX_TRAILING_LETTERS,
            PinyinComposition.trailingLetters(long, long.length).length,
        )
    }

    @Test
    fun trailingLetters_cursorZeroIsEmpty() {
        assertEquals("", PinyinComposition.trailingLetters("yehang", 0))
    }

    @Test
    fun trailingLetters_negativeCursorIsEmpty() {
        assertEquals("", PinyinComposition.trailingLetters("yehang", -3))
    }

    @Test
    fun trailingLetters_cursorBeyondLengthClamps() {
        assertEquals("yehang", PinyinComposition.trailingLetters("yehang", 99))
    }

    @Test
    fun trailingLetters_emptyText() {
        assertEquals("", PinyinComposition.trailingLetters("", 0))
        assertEquals("", PinyinComposition.trailingLetters("", 10))
    }

    @Test
    fun trailingLetters_surrogatePairIsBoundary() {
        // 😀 是代理对，占两个 Char；其后的字母仍能正确取出。
        val text = "\uD83D\uDE00abc"
        assertEquals("abc", PinyinComposition.trailingLetters(text, text.length))
    }

    @Test
    fun trailingLetters_cursorInsideSurrogatePairIsSafe() {
        val text = "\uD83D\uDE00abc"
        // 光标落在高/低代理之间时也不应崩溃，且在代理对之前时为空。
        assertEquals("", PinyinComposition.trailingLetters(text, 1))
    }

    // ------------------------------------------------------------------
    // replaceTrailingLetters
    // ------------------------------------------------------------------

    @Test
    fun replaceTrailingLetters_replacesWholeComposition() {
        val builder = StringBuilder("yehang")
        val cursor = PinyinComposition.replaceTrailingLetters(builder, 6, "夜航")
        assertEquals("夜航", builder.toString())
        assertEquals(2, cursor)
    }

    @Test
    fun replaceTrailingLetters_onlyReplacesSegmentBeforeCursor() {
        val builder = StringBuilder("yehang")
        val cursor = PinyinComposition.replaceTrailingLetters(builder, 3, "夜")
        assertEquals("夜ang", builder.toString())
        assertEquals(1, cursor)
    }

    @Test
    fun replaceTrailingLetters_emptyReplacementDeletesLetters() {
        val builder = StringBuilder("yehang")
        val cursor = PinyinComposition.replaceTrailingLetters(builder, 6, "")
        assertEquals("", builder.toString())
        assertEquals(0, cursor)
    }

    @Test
    fun replaceTrailingLetters_noLettersPrependsReplacement() {
        val builder = StringBuilder("")
        val cursor = PinyinComposition.replaceTrailingLetters(builder, 0, "夜")
        assertEquals("夜", builder.toString())
        assertEquals(1, cursor)
    }

    @Test
    fun replaceTrailingLetters_stopsAtChineseBoundary() {
        val builder = StringBuilder("夜hang")
        val cursor = PinyinComposition.replaceTrailingLetters(builder, 5, "航")
        assertEquals("夜航", builder.toString())
        assertEquals(2, cursor)
    }

    @Test
    fun replaceTrailingLetters_cursorBeyondLengthClamps() {
        val builder = StringBuilder("yh")
        val cursor = PinyinComposition.replaceTrailingLetters(builder, 99, "夜航")
        assertEquals("夜航", builder.toString())
        assertEquals(2, cursor)
    }

    @Test
    fun replaceTrailingLetters_surrogateSafe() {
        val builder = StringBuilder("\uD83D\uDE00yh")
        val cursor = PinyinComposition.replaceTrailingLetters(builder, builder.length, "夜航")
        assertEquals("\uD83D\uDE00夜航", builder.toString())
        assertEquals(4, cursor)
    }

    @Test
    fun replaceTrailingLetters_longerReplacementMovesCursor() {
        val builder = StringBuilder("yh")
        val cursor = PinyinComposition.replaceTrailingLetters(builder, 2, "夜航手记")
        assertEquals("夜航手记", builder.toString())
        assertEquals(4, cursor)
    }
}
