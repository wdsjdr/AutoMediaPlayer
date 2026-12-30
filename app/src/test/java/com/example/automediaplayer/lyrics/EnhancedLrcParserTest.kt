package com.example.automediaplayer.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 增强 LRC（逐字时间标签）与同一时间戳翻译行配对的解析测试。
 */
class EnhancedLrcParserTest {

    private fun wordTimes(words: List<LrcWord>) = words.map { it.timeMs }
    private fun wordTexts(words: List<LrcWord>) = words.map { it.text }

    // ---- 数据模型兼容 ----

    @Test
    fun `two arg LrcLine constructor keeps default translation and words`() {
        val line = LrcLine(1_000L, "plain")
        assertEquals(1_000L, line.timeMs)
        assertEquals("plain", line.text)
        assertNull(line.translation)
        assertTrue(line.words.isEmpty())

        val (timeMs, text) = line
        assertEquals(1_000L, timeMs)
        assertEquals("plain", text)
    }

    // ---- 增强逐字解析 ----

    @Test
    fun `parses enhanced word timestamps with mixed chinese and english`() {
        val line = LrcParser.parse(
            "[00:12.00]<00:12.00>夜<00:12.40>色 <00:12.80>Hello <00:13.20>world",
        ).single()
        assertEquals(12_000L, line.timeMs)
        assertEquals("夜色 Hello world", line.text)
        assertEquals(listOf(12_000L, 12_400L, 12_800L, 13_200L), wordTimes(line.words))
        assertEquals(listOf("夜", "色 ", "Hello ", "world"), wordTexts(line.words))
        assertEquals(line.text, line.words.joinToString("") { it.text })
        assertNull(line.translation)
    }

    @Test
    fun `parses word timestamps with one two three fraction digits and no fraction`() {
        val line = LrcParser.parse(
            "[00:01.00]<00:01.5>a<00:02.50>b<00:03.500>c<00:04>d",
        ).single()
        assertEquals("abcd", line.text)
        assertEquals(listOf(1_500L, 2_500L, 3_500L, 4_000L), wordTimes(line.words))
        assertEquals(listOf("a", "b", "c", "d"), wordTexts(line.words))
    }

    @Test
    fun `word timestamps are sorted ascending even if written out of order`() {
        val line = LrcParser.parse(
            "[00:04.00]<00:05.00>later<00:04.50>earlier",
        ).single()
        assertEquals(4_000L, line.timeMs)
        assertEquals("laterearlier", line.text)
        assertEquals(listOf(4_500L, 5_000L), wordTimes(line.words))
        assertEquals(listOf("earlier", "later"), wordTexts(line.words))
    }

    @Test
    fun `leading untimed text is assigned to line time`() {
        val line = LrcParser.parse(
            "[00:05.00]前奏 <00:05.50>正文",
        ).single()
        assertEquals(5_000L, line.timeMs)
        assertEquals("前奏 正文", line.text)
        assertEquals(listOf(5_000L, 5_500L), wordTimes(line.words))
        assertEquals(listOf("前奏 ", "正文"), wordTexts(line.words))
        assertEquals(line.text, line.words.joinToString("") { it.text })
    }

    @Test
    fun `plain line without word tags keeps empty words`() {
        val line = LrcParser.parse("[00:01.00]普通歌词").single()
        assertEquals("普通歌词", line.text)
        assertTrue(line.words.isEmpty())
    }

    @Test
    fun `non time angle bracket content is preserved as plain text`() {
        val lines = LrcParser.parse(
            """
            [00:01.00]I <3 you <chorus>
            [00:02.00]<not:time>keep tags
            """.trimIndent(),
        )
        assertEquals(2, lines.size)
        assertEquals("I <3 you <chorus>", lines[0].text)
        assertTrue(lines[0].words.isEmpty())
        assertEquals("<not:time>keep tags", lines[1].text)
        assertTrue(lines[1].words.isEmpty())
    }

    @Test
    fun `blank word segments are filtered`() {
        val line = LrcParser.parse(
            "[00:01.00]<00:01.00>a<00:01.50> <00:02.00>b",
        ).single()
        assertEquals("a b", line.text)
        assertEquals(listOf(1_000L, 2_000L), wordTimes(line.words))
        assertEquals(listOf("a", "b"), wordTexts(line.words))
    }

    @Test
    fun `line with only word tags and no visible text is skipped`() {
        val lines = LrcParser.parse(
            """
            [00:01.00]<00:01.00><00:01.50>
            [00:02.00]real
            """.trimIndent(),
        )
        assertEquals(1, lines.size)
        assertEquals(2_000L, lines[0].timeMs)
        assertEquals("real", lines[0].text)
    }

    @Test
    fun `positive offset applies to both line and word timestamps`() {
        val line = LrcParser.parse(
            """
            [offset:+500]
            [00:01.00]<00:01.00>a<00:01.50>b
            """.trimIndent(),
        ).single()
        assertEquals(1_500L, line.timeMs)
        assertEquals(listOf(1_500L, 2_000L), wordTimes(line.words))
        assertEquals("ab", line.text)
    }

    @Test
    fun `negative offset clamps word and line timestamps at zero`() {
        val line = LrcParser.parse(
            """
            [offset:-1200]
            [00:01.00]<00:01.00>a<00:01.50>b
            """.trimIndent(),
        ).single()
        assertEquals(0L, line.timeMs)
        assertEquals(listOf(0L, 300L), wordTimes(line.words))
        assertEquals("ab", line.text)
    }

    @Test
    fun `word timestamps stay within line repeated at multiple line timestamps`() {
        val lines = LrcParser.parse(
            "[00:01.00][00:03.00]<00:01.00>repeat <00:01.50>me",
        )
        assertEquals(2, lines.size)
        assertEquals(listOf(1_000L, 3_000L), lines.map { it.timeMs })
        assertTrue(lines.all { it.text == "repeat me" })
        assertEquals(listOf(1_000L, 1_500L), wordTimes(lines[0].words))
        assertEquals(listOf(1_000L, 1_500L), wordTimes(lines[1].words))
    }

    // ---- 翻译行配对 ----

    @Test
    fun `second line at same timestamp becomes translation`() {
        val line = LrcParser.parse(
            """
            [00:10.00]Hello
            [00:10.00]你好
            """.trimIndent(),
        ).single()
        assertEquals(10_000L, line.timeMs)
        assertEquals("Hello", line.text)
        assertEquals("你好", line.translation)
        assertTrue(line.words.isEmpty())
    }

    @Test
    fun `translation line with enhanced word tags is stripped to translation text`() {
        val line = LrcParser.parse(
            """
            [00:10.00]<00:10.00>Hello <00:10.40>world
            [00:10.00]<00:10.00>你好<00:10.50>世界
            """.trimIndent(),
        ).single()
        assertEquals("Hello world", line.text)
        assertEquals("你好世界", line.translation)
        assertEquals(listOf(10_000L, 10_400L), wordTimes(line.words))
        assertEquals(listOf("Hello ", "world"), wordTexts(line.words))
    }

    @Test
    fun `identical duplicate lines at same timestamp are ignored`() {
        val plain = LrcParser.parse(
            """
            [00:10.00]same
            [00:10.00]same
            """.trimIndent(),
        ).single()
        assertEquals("same", plain.text)
        assertNull(plain.translation)

        val enhanced = LrcParser.parse(
            """
            [00:10.00]<00:10.00>same
            [00:10.00]same
            """.trimIndent(),
        ).single()
        assertEquals("same", enhanced.text)
        assertNull(enhanced.translation)
        assertEquals(listOf(10_000L), wordTimes(enhanced.words))
        assertEquals(listOf("same"), wordTexts(enhanced.words))
    }

    @Test
    fun `multiple different translations are joined with slash separator`() {
        val line = LrcParser.parse(
            """
            [00:10.00]Hello
            [00:10.00]你好
            [00:10.00]こんにちは
            [00:10.00]你好
            [00:10.00]Hello
            """.trimIndent(),
        ).single()
        assertEquals("Hello", line.text)
        assertEquals("你好 / こんにちは", line.translation)
    }

    @Test
    fun `translation pairing works after sorting out of order lines`() {
        val lines = LrcParser.parse(
            """
            [00:20.00]second
            [00:10.00]first
            [00:10.00]第一
            [00:20.00]第二
            """.trimIndent(),
        )
        assertEquals(2, lines.size)
        assertEquals(listOf(10_000L, 20_000L), lines.map { it.timeMs })
        assertEquals("first", lines[0].text)
        assertEquals("第一", lines[0].translation)
        assertEquals("second", lines[1].text)
        assertEquals("第二", lines[1].translation)
    }

    @Test
    fun `translation does not leak across different timestamps`() {
        val lines = LrcParser.parse(
            """
            [00:10.00]one
            [00:10.00]一
            [00:20.00]two
            [00:30.00]three
            [00:30.00]三
            """.trimIndent(),
        )
        assertEquals(3, lines.size)
        assertEquals("一", lines[0].translation)
        assertNull(lines[1].translation)
        assertEquals("三", lines[2].translation)
    }

    @Test
    fun `translation pairing does not suppress distinct lines at different times`() {
        val lines = LrcParser.parse(
            """
            [00:01.00][00:03.00]chorus
            [00:01.00][00:03.00]副歌
            """.trimIndent(),
        )
        assertEquals(2, lines.size)
        assertEquals(listOf(1_000L, 3_000L), lines.map { it.timeMs })
        assertTrue(lines.all { it.text == "chorus" })
        assertTrue(lines.all { it.translation == "副歌" })
    }
}
