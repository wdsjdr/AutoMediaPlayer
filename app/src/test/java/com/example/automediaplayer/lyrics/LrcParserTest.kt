package com.example.automediaplayer.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserTest {

    private fun times(lines: List<LrcLine>) = lines.map { it.timeMs }

    // ---- 正常解析 ----

    @Test
    fun `parses standard two digit fraction`() {
        val lines = LrcParser.parse("[00:12.34]夜色落在车窗上")
        assertEquals(1, lines.size)
        assertEquals(12_340L, lines[0].timeMs)
        assertEquals("夜色落在车窗上", lines[0].text)
    }

    @Test
    fun `parses three digit fraction`() {
        val lines = LrcParser.parse("[01:02.345]line")
        assertEquals(62_345L, lines[0].timeMs)
    }

    @Test
    fun `parses one digit fraction as tenths`() {
        val lines = LrcParser.parse("[00:01.5]line")
        assertEquals(1_500L, lines[0].timeMs)
    }

    @Test
    fun `parses timestamp without fraction`() {
        val lines = LrcParser.parse("[02:03]line")
        assertEquals(123_000L, lines[0].timeMs)
    }

    // ---- 多时间戳 / 乱序 / 去重 ----

    @Test
    fun `one line with multiple timestamps repeats text`() {
        val lines = LrcParser.parse("[00:01.00][00:03.50]副歌")
        assertEquals(listOf(1_000L, 3_500L), times(lines))
        assertTrue(lines.all { it.text == "副歌" })
    }

    @Test
    fun `out of order input is sorted ascending`() {
        val lines = LrcParser.parse(
            """
            [00:30.00]third
            [00:10.00]first
            [00:20.00]second
            """.trimIndent(),
        )
        assertEquals(listOf(10_000L, 20_000L, 30_000L), times(lines))
        assertEquals(listOf("first", "second", "third"), lines.map { it.text })
    }

    @Test
    fun `duplicate timestamps keep first text and attach distinct text as translation`() {
        val lines = LrcParser.parse(
            """
            [00:05.00]keep me
            [00:05.00]drop me
            """.trimIndent(),
        )
        assertEquals(1, lines.size)
        assertEquals("keep me", lines[0].text)
        assertEquals("drop me", lines[0].translation)
    }

    // ---- offset ----

    @Test
    fun `positive offset delays lines`() {
        val lines = LrcParser.parse("[offset:+500]\n[00:01.00]line")
        assertEquals(1_500L, lines[0].timeMs)
    }

    @Test
    fun `negative offset advances lines and clamps at zero`() {
        val late = LrcParser.parse("[offset:-250]\n[00:01.00]line")
        assertEquals(750L, late[0].timeMs)

        val negative = LrcParser.parse("[offset:-5000]\n[00:01.00]line")
        assertEquals(0L, negative[0].timeMs)
    }

    // ---- 元数据 / 空内容 ----

    @Test
    fun `metadata tags are ignored`() {
        val lines = LrcParser.parse(
            """
            [ar:Some Artist]
            [ti:Some Title]
            [al:Some Album]
            [by:someone]
            [00:01.00]real line
            """.trimIndent(),
        )
        assertEquals(1, lines.size)
        assertEquals("real line", lines[0].text)
    }

    @Test
    fun `empty text lines are skipped`() {
        val lines = LrcParser.parse(
            """
            [00:01.00]
            [00:02.00]   
            [00:03.00]real
            """.trimIndent(),
        )
        assertEquals(1, lines.size)
        assertEquals(3_000L, lines[0].timeMs)
    }

    @Test
    fun `blank or empty file yields empty list`() {
        assertTrue(LrcParser.parse("").isEmpty())
        assertTrue(LrcParser.parse("   \n\n  ").isEmpty())
        assertTrue(LrcParser.parse("[ar:only metadata]").isEmpty())
    }

    @Test
    fun `utf8 bom is stripped`() {
        val lines = LrcParser.parse("\uFEFF[00:01.00]line")
        assertEquals(1_000L, lines[0].timeMs)
    }

    // ---- findLineIndex 边界 ----

    @Test
    fun `find line index before first line returns minus one`() {
        val lines = LrcParser.parse("[00:10.00]a\n[00:20.00]b")
        assertEquals(-1, LrcParser.findLineIndex(lines, 0L))
        assertEquals(-1, LrcParser.findLineIndex(lines, 9_999L))
    }

    @Test
    fun `find line index matches exact timestamps`() {
        val lines = LrcParser.parse("[00:10.00]a\n[00:20.00]b")
        assertEquals(0, LrcParser.findLineIndex(lines, 10_000L))
        assertEquals(1, LrcParser.findLineIndex(lines, 20_000L))
    }

    @Test
    fun `find line index picks last line at or before position`() {
        val lines = LrcParser.parse("[00:10.00]a\n[00:20.00]b\n[00:30.00]c")
        assertEquals(0, LrcParser.findLineIndex(lines, 19_999L))
        assertEquals(1, LrcParser.findLineIndex(lines, 29_999L))
        assertEquals(2, LrcParser.findLineIndex(lines, 99_999L))
    }

    @Test
    fun `find line index on empty list returns minus one`() {
        assertEquals(-1, LrcParser.findLineIndex(emptyList(), 1_000L))
    }
}