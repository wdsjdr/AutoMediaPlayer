package com.example.automediaplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.8 · 自定义电台的 JSON 编解码。
 *
 * 只覆盖纯 JVM 的 [RadioCustomCodec]；`SharedPreferences` 那层由设备实测覆盖。
 */
class RadioCustomStationsTest {

    @Test
    fun `encode then decode round trips`() {
        val source = listOf(
            RadioCustomStation("我的台", "http://example.com/a.mp3"),
            RadioCustomStation("News", "https://example.com/b.mp3"),
        )
        val decoded = RadioCustomCodec.decode(RadioCustomCodec.encode(source))
        assertEquals(source, decoded)
    }

    @Test
    fun `names and urls are escaped`() {
        val station = RadioCustomStation("带\"引号\"\n台", "http://example.com/a.mp3")
        val decoded = RadioCustomCodec.decode(RadioCustomCodec.encode(listOf(station)))
        assertEquals(1, decoded.size)
        assertEquals("带\"引号\"\n台", decoded.first().name)
    }

    @Test
    fun `broken json falls back to empty list instead of throwing`() {
        assertEquals(emptyList<RadioCustomStation>(), RadioCustomCodec.decode(null))
        assertEquals(emptyList<RadioCustomStation>(), RadioCustomCodec.decode(""))
        assertEquals(emptyList<RadioCustomStation>(), RadioCustomCodec.decode("{"))
        assertEquals(emptyList<RadioCustomStation>(), RadioCustomCodec.decode("""{"name":"x"}"""))
        assertEquals(emptyList<RadioCustomStation>(), RadioCustomCodec.decode("[1,2,3]"))
    }

    @Test
    fun `decode drops entries with invalid url or blank name`() {
        val raw = """
            [
              {"name":"好台","url":"http://example.com/a.mp3"},
              {"name":"坏协议","url":"ftp://example.com/b.mp3"},
              {"name":"","url":"http://example.com/c.mp3"},
              {"name":"缺地址","url":""}
            ]
        """.trimIndent()
        val decoded = RadioCustomCodec.decode(raw)
        assertEquals(1, decoded.size)
        assertEquals("好台", decoded.first().name)
    }

    @Test
    fun `decode dedupes by url keeping the first occurrence`() {
        val raw = """
            [
              {"name":"第一遍","url":"http://example.com/a.mp3"},
              {"name":"第二遍","url":"  http://example.com/a.mp3  "}
            ]
        """.trimIndent()
        val decoded = RadioCustomCodec.decode(raw)
        assertEquals(1, decoded.size)
        assertEquals("第一遍", decoded.first().name)
    }

    @Test
    fun `encode of empty list is valid empty array`() {
        assertEquals("[]", RadioCustomCodec.encode(emptyList()))
        assertTrue(RadioCustomCodec.decode("[]").isEmpty())
    }
}
