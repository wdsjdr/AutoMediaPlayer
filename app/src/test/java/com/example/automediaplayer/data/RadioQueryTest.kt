package com.example.automediaplayer.data

import com.example.automediaplayer.model.RadioStation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.8 · 电台检索：中文子串 / 分类 / 拼音全拼与首字母 / 空查询。
 */
class RadioQueryTest {

    private val stations = listOf(
        RadioStation("1", "上海交通广播", "交通", "http://example.com/1.mp3"),
        RadioStation("2", "音乐之声", "音乐", "http://example.com/2.mp3"),
        RadioStation("3", "中国之声", "新闻", "http://example.com/3.mp3"),
        RadioStation("4", "自定义台", RadioCustomStation.CUSTOM_CATEGORY, "http://example.com/4.mp3"),
    )

    /** 只收录测试用到的汉字，验证拼音路径而不拉起 43k 词典。 */
    private fun dict(): PinyinDictionary = PinyinDictionary.parse(
        words = buildString {
            append("jiaotong\t交通\t900\n")
            append("yinyue\t音乐\t800\n")
        },
        chars = buildString {
            append("上\tshang\t5000\n")
            append("海\thai\t4000\n")
            append("交\tjiao\t3000\n")
            append("通\ttong\t2000\n")
            append("音\tyin\t1500\n")
            append("乐\tyue\t1400\n")
        },
    )

    @Test
    fun `empty query returns every station`() {
        assertEquals(stations.size, RadioQuery.filter(stations, "").size)
        assertEquals(stations.size, RadioQuery.filter(stations, "   ").size)
    }

    @Test
    fun `chinese substring matches station name`() {
        val result = RadioQuery.filter(stations, "交通")
        assertEquals(listOf("1"), result.map { it.id })
    }

    @Test
    fun `category query matches whole category`() {
        assertEquals(listOf("2"), RadioQuery.filter(stations, "音乐").map { it.id })
        assertEquals(listOf("1"), RadioQuery.filter(stations, "交通").map { it.id })
        assertEquals(listOf("4"), RadioQuery.filter(stations, "自定义").map { it.id })
    }

    @Test
    fun `pinyin full spelling and initials match the name`() {
        val dictionary = dict()
        assertTrue(RadioQuery.matches(stations[0], "jiaotong", dictionary))
        assertTrue(RadioQuery.matches(stations[0], "jt", dictionary))
        assertTrue(RadioQuery.matches(stations[0], "shanghai", dictionary))
        assertFalse(RadioQuery.matches(stations[0], "beijing", dictionary))
    }

    @Test
    fun `without dictionary falls back to substring only`() {
        assertTrue(RadioQuery.matches(stations[0], "上海", null))
        assertFalse(RadioQuery.matches(stations[0], "shanghai", null))
    }

    @Test
    fun `case insensitive for latin fragments`() {
        val station = RadioStation("9", "CNR-1 中国之声", "新闻", "http://example.com/9.mp3")
        assertTrue(RadioQuery.matches(station, "cnr", null))
        assertTrue(RadioQuery.matches(station, "CNR", null))
    }
}
