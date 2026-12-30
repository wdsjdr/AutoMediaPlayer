package com.example.automediaplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内置电台清单解析（[RadioStationCatalog.parse]）。
 *
 * 公开版不再随包分发真实电台地址清单，测试改用内联示例 fixture
 * （非真实电台 URL），只验证 JSON 结构与过滤规则。
 */
class RadioStationCatalogTest {

    private fun catalogJson(): String = """
        {"stations":[
          {"id":"sample-traffic","name":"示例交通台","category":"交通","url":"https://example.com/stream/traffic"},
          {"id":"sample-music","name":"示例音乐台","category":"音乐","url":"http://example.com/stream/music.mp3"},
          {"id":"sample-news","name":"示例新闻台","category":"新闻","url":"https://example.com/stream/news"},
          {"id":"sample-comprehensive","name":"示例综合台","category":"综合","url":"https://example.com/stream/misc"},
          {"id":"sample-arts","name":"示例文艺台","category":"文艺","url":"https://example.com/stream/arts"}
        ]}
    """.trimIndent()

    @Test
    fun `parses all stations from the inline fixture`() {
        val stations = RadioStationCatalog.parse(catalogJson())
        assertEquals(5, stations.size)
    }

    @Test
    fun `station ids are unique`() {
        val stations = RadioStationCatalog.parse(catalogJson())
        val ids = stations.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `every url is http or https`() {
        val stations = RadioStationCatalog.parse(catalogJson())
        val invalid = stations.filterNot { station ->
            val lower = station.url.lowercase()
            lower.startsWith("http://") || lower.startsWith("https://")
        }
        assertTrue("存在非 http(s) 地址：${invalid.map { it.url }}", invalid.isEmpty())
        // 解析阶段已经过 RadioUrlValidator，重复确认归一化后仍可校验通过。
        assertTrue(stations.all { RadioUrlValidator.isValid(it.url) })
    }

    @Test
    fun `category distribution matches the fixture`() {
        val counts = RadioStationCatalog.parse(catalogJson())
            .groupingBy { it.category }
            .eachCount()
        assertEquals(1, counts["交通"])
        assertEquals(1, counts["音乐"])
        assertEquals(1, counts["新闻"])
        assertEquals(1, counts["综合"])
        assertEquals(1, counts["文艺"])
        assertEquals(5, counts.values.sum())
    }

    @Test
    fun `bad entries are skipped instead of failing the whole catalog`() {
        val json = """
            {"stations":[
              {"id":"a","name":"正常台","category":"新闻","url":"http://example.com/a.mp3"},
              {"id":"","name":"缺 id","category":"新闻","url":"http://example.com/b.mp3"},
              {"id":"c","name":"","category":"新闻","url":"http://example.com/c.mp3"},
              {"id":"d","name":"缺分类","category":"","url":"http://example.com/d.mp3"},
              {"id":"e","name":"坏协议","category":"新闻","url":"ftp://example.com/e.mp3"},
              {"id":"f","name":"缺地址","category":"新闻","url":""},
              {"id":"a","name":"重复 id","category":"音乐","url":"http://example.com/g.mp3"},
              "not-an-object",
              {"id":"h","name":"大写协议","category":"综合","url":"HTTPS://example.com/h.mp3"}
            ]}
        """.trimIndent()
        val stations = RadioStationCatalog.parse(json)
        assertEquals(listOf("a", "h"), stations.map { it.id })
        assertEquals("正常台", stations.first().name)
    }

    @Test
    fun `broken json and missing root return empty list`() {
        assertEquals(emptyList<Any>(), RadioStationCatalog.parse("{"))
        assertEquals(emptyList<Any>(), RadioStationCatalog.parse("{}"))
        assertEquals(emptyList<Any>(), RadioStationCatalog.parse("""{"stations":{}}"""))
        assertEquals(emptyList<Any>(), RadioStationCatalog.parse("""{"stations":[]}"""))
    }
}
