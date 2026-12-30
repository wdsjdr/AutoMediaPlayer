package com.example.automediaplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.6 · 标题拼音匹配（全拼 / 首字母 / 原文）。
 *
 * 词典只有 4 个汉字 + 2 个词，其中不含「船」，用来验证未收录字符的回退行为。
 */
class PinyinMatcherTest {

    private fun dict(): PinyinDictionary = PinyinDictionary.parse(
        words = buildString {
            append("yehang\t夜航\t900\n")
            append("chongqing\t重庆\t800\n")
        },
        chars = buildString {
            append("夜\tye\t5000\n")
            append("航\thang\t4000\n")
            append("重\tzhong/chong\t3000\n")
            append("庆\tqing\t2000\n")
        }
    )

    @Test
    fun `chinese query matches title directly`() {
        val dict = dict()
        assertTrue(PinyinMatcher.matches("夜航船", "夜航", dict))
        assertTrue(PinyinMatcher.matches("夜航船", "航船", dict))
        assertFalse(PinyinMatcher.matches("夜航船", "航线", dict))
    }

    @Test
    fun `full pinyin prefix and infix match`() {
        val dict = dict()
        assertTrue(PinyinMatcher.matches("夜航船", "yehang", dict))
        assertTrue(PinyinMatcher.matches("夜航船", "yeh", dict))
        assertTrue(PinyinMatcher.matches("夜航船", "ehang", dict))
        assertFalse(PinyinMatcher.matches("夜航船", "hangye", dict))
    }

    @Test
    fun `initials match`() {
        val dict = dict()
        assertTrue(PinyinMatcher.matches("夜航船", "yh", dict))
        assertTrue(PinyinMatcher.matches("夜航船", "y", dict))
        assertTrue(PinyinMatcher.matches("夜航船", "h", dict))
        assertFalse(PinyinMatcher.matches("夜航船", "yhh", dict))
    }

    @Test
    fun `matching is case insensitive`() {
        val dict = dict()
        assertTrue(PinyinMatcher.matches("夜航", "YH", dict))
        assertTrue(PinyinMatcher.matches("夜航", "YeHang", dict))
        assertTrue(PinyinMatcher.matches("夜航", "夜航", dict))
    }

    @Test
    fun `digits match directly and inside pinyin stream`() {
        val dict = dict()
        assertTrue(PinyinMatcher.matches("2024 夜航", "2024", dict))
        assertTrue(PinyinMatcher.matches("2024 夜航", "2024yehang", dict))
        assertFalse(PinyinMatcher.matches("2024 夜航", "ye2024", dict))
        assertEquals("2024yehang", PinyinMatcher.titleFullPinyin("2024 夜航", dict))
    }

    @Test
    fun `mixed chinese english title`() {
        val dict = dict()
        assertEquals("helloyehang", PinyinMatcher.titleFullPinyin("Hello 夜航", dict))
        assertEquals("helloyh", PinyinMatcher.titleInitials("Hello 夜航", dict))
        assertTrue(PinyinMatcher.matches("Hello 夜航", "helloyehang", dict))
        assertTrue(PinyinMatcher.matches("Hello 夜航", "hello", dict))
        assertTrue(PinyinMatcher.matches("Hello 夜航", "helloyh", dict))
    }

    @Test
    fun `empty query matches everything`() {
        val dict = dict()
        assertTrue(PinyinMatcher.matches("任意标题", "", dict))
        assertTrue(PinyinMatcher.matches("任意标题", "   ", dict))
        assertTrue(PinyinMatcher.matches("", "", dict))
    }

    @Test
    fun `unknown char falls back to direct matching`() {
        val dict = dict()
        // 「船」未收录：注音时被跳过，全拼/首字母只覆盖已收录字符。
        assertEquals("yehang", PinyinMatcher.titleFullPinyin("夜航船", dict))
        assertEquals("yh", PinyinMatcher.titleInitials("夜航船", dict))
        assertFalse(PinyinMatcher.matches("夜航船", "yehangchuan", dict))
        // 但原文包含仍然可用。
        assertTrue(PinyinMatcher.matches("夜航船", "船", dict))
    }

    @Test
    fun `longest word wins over single char readings`() {
        val dict = dict()
        // 单字「重」第一读音是 zhong，词「重庆」应为 chongqing。
        assertEquals("zhong", PinyinMatcher.titleFullPinyin("重", dict))
        assertEquals("chongqing", PinyinMatcher.titleFullPinyin("重庆", dict))
        assertEquals("zq", PinyinMatcher.titleInitials("重庆", dict))
        assertTrue(PinyinMatcher.matches("重庆", "chongqing", dict))
        assertTrue(PinyinMatcher.matches("重庆", "zq", dict))
    }

    @Test
    fun `punctuation and spaces are stripped from pinyin stream`() {
        val dict = dict()
        assertEquals("yehangvol2", PinyinMatcher.titleFullPinyin("夜航 Vol.2", dict))
        assertEquals("zqfm", PinyinMatcher.titleInitials("重庆 FM", dict))
        assertTrue(PinyinMatcher.matches("夜航 Vol.2", "vol2", dict))
        // ASCII 空格 query 退化为原文匹配，不做拼音拼接。
        assertFalse(PinyinMatcher.matches("夜航 Vol.2", "ye hang", dict))
        assertFalse(PinyinMatcher.matches("夜航", "夜航!", dict))
    }

    @Test
    fun `empty dictionary degrades to plain contains`() {
        val empty = PinyinDictionary.parse("", "")
        assertTrue(PinyinMatcher.matches("夜航", "夜", empty))
        assertFalse(PinyinMatcher.matches("夜航", "yh", empty))
        assertEquals("", PinyinMatcher.titleFullPinyin("夜航", empty))
        assertEquals("", PinyinMatcher.titleInitials("夜航", empty))
        assertEquals("", PinyinMatcher.titleFullPinyin("", empty))
        assertFalse(PinyinMatcher.matches("", "yh", empty))
    }

    @Test
    fun `duplicate word entries prefer the most frequent reading`() {
        val dict = PinyinDictionary.parse(
            words = "chongqing\t重庆\t900\nzhongqing\t重庆\t100\n",
            chars = "重\tzhong\t10\n庆\tqing\t10\n"
        )
        assertEquals("chongqing", PinyinMatcher.titleFullPinyin("重庆", dict))
        assertEquals("chongqing", dict.candidates("chong").first().pinyin)
    }

    @Test
    fun `english only title keeps letters and digits`() {
        val dict = dict()
        assertEquals("nightflight2", PinyinMatcher.titleFullPinyin("Night Flight 2", dict))
        assertEquals("nightflight2", PinyinMatcher.titleInitials("Night Flight 2", dict))
        assertTrue(PinyinMatcher.matches("Night Flight 2", "night", dict))
        assertTrue(PinyinMatcher.matches("Night Flight 2", "flight2", dict))
        assertFalse(PinyinMatcher.matches("Night Flight 2", "day", dict))
    }
}
