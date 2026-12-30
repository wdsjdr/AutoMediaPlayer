package com.example.automediaplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.6 · 拼音词典解析与前缀候选。
 *
 * 全部走 `parse(String, String)` 字符串入口，不依赖 Android assets。
 */
class PinyinDictionaryTest {

    /** 含 BOM、空行、缺列、词频非数字等脏行。 */
    private fun sampleWords(): String = buildString {
        append('\uFEFF').append("yige\t一个\t142747\n")
        append('\n')
        append("yehang\t夜航\t900\n")
        append("yeshi\t也是\t900\n")
        append("women\t我们\t98740\n")
        append("没有制表符的坏行\n")
        append("badfreq\t坏频\tnotanumber\n")
        append("twocol\t只有两列\n")
    }

    private fun sampleChars(): String = buildString {
        append('\uFEFF').append("了\tle/liao\t883634\n")
        append('\n')
        append("夜\tye\t5000\n")
        append("航\thang\t4000\n")
        append("重\tzhong/chong\t3000\n")
        append("我\two\t900\n")
        append("坏\t\t100\n")
        append("坏频\tx\tnotanumber\n")
        append("onlytwo\n")
    }

    private fun dict(): PinyinDictionary = PinyinDictionary.parse(sampleWords(), sampleChars())

    @Test
    fun `parses sample while skipping bom blank and malformed lines`() {
        val dict = dict()
        assertEquals(4, dict.wordCount)

        val one = dict.candidates("yige").single()
        assertEquals("一个", one.text)
        assertEquals("yige", one.pinyin)
        assertEquals(142747, one.frequency)
        assertTrue(one.isWord)

        assertTrue(dict.candidates("badfreq").isEmpty())
        assertTrue(dict.candidates("twocol").isEmpty())
    }

    @Test
    fun `prefix candidates are ordered by frequency descending`() {
        val result = dict().candidates("y")
        assertEquals(listOf("一个", "夜航", "也是", "夜"), result.map { it.text })
        assertEquals(listOf(142747, 900, 900, 5000), result.map { it.frequency })
    }

    @Test
    fun `same frequency breaks ties by pinyin then text`() {
        val result = dict().candidates("ye")
        // 夜航 / 也是 同词频 900，按全拼 yehang < yeshi 排。
        assertEquals(listOf("夜航", "也是"), result.filter { it.isWord }.map { it.text })
    }

    @Test
    fun `words come before chars even when the char is more frequent`() {
        val result = dict().candidates("w")
        assertEquals(2, result.size)
        assertTrue(result[0].isWord)
        assertEquals("我们", result[0].text)
        assertFalse(result[1].isWord)
        assertEquals("我", result[1].text)
        // 「我」的字频（900）低于「我们」的词频（98740），但词候选永远排在前面。
        assertEquals(900, result[1].frequency)
        assertEquals(98740, result[0].frequency)
    }

    @Test
    fun `char candidates match any reading`() {
        val dict = dict()
        val chong = dict.candidates("ch").single()
        assertEquals("重", chong.text)
        assertEquals("chong", chong.pinyin)
        assertFalse(chong.isWord)

        val liao = dict.candidates("li").single()
        assertEquals("了", liao.text)
        assertEquals("liao", liao.pinyin)
    }

    @Test
    fun `multi reading char returns every reading`() {
        val dict = dict()
        assertEquals(listOf("le", "liao"), dict.pinyinForChar('了'))
        assertEquals(listOf("zhong", "chong"), dict.pinyinForChar('重'))
        assertEquals(listOf("ye"), dict.pinyinForChar('夜'))
        assertTrue(dict.pinyinForChar('Z').isEmpty())
        assertTrue(dict.pinyinForChar('船').isEmpty())
    }

    @Test
    fun `illegal or empty prefix returns empty list`() {
        val dict = dict()
        assertTrue(dict.candidates("").isEmpty())
        assertTrue(dict.candidates("   ").isEmpty())
        assertTrue(dict.candidates("ye1").isEmpty())
        assertTrue(dict.candidates("夜").isEmpty())
        assertTrue(dict.candidates("ye-hang").isEmpty())
        // trim + 小写后仍可用。
        assertEquals("夜航", dict.candidates("  YeHang  ").first().text)
    }

    @Test
    fun `limit is honoured for words`() {
        val words = buildString {
            for (i in 0 until 10) {
                val pinyin = "aq" + ('a' + i)
                append(pinyin).append('\t').append("词").append(i).append('\t').append(i + 1).append('\n')
            }
        }
        val dict = PinyinDictionary.parse(words, "")
        val top3 = dict.candidates("aq", limit = 3)
        assertEquals(listOf("词9", "词8", "词7"), top3.map { it.text })
        assertEquals(1, dict.candidates("aq", limit = 1).size)
        assertEquals(10, dict.candidates("aq", limit = 100).size)
        assertTrue(dict.candidates("aq", limit = 0).isEmpty())
    }

    @Test
    fun `limit is honoured for chars`() {
        val chars = buildString {
            append("啊\ta\t100\n")
            append("阿\ta\t90\n")
            append("吖\ta\t80\n")
            append("腌\ta\t70\n")
            append("锕\ta\t60\n")
        }
        val dict = PinyinDictionary.parse("", chars)
        assertEquals(5, dict.charEntryCount)
        assertEquals(listOf("啊", "阿", "吖"), dict.candidates("a", limit = 3).map { it.text })
        assertEquals(5, dict.candidates("a", limit = 30).size)
    }

    @Test
    fun `char candidates fill only the remaining slots after words`() {
        val words = buildString {
            for (i in 0 until 4) {
                append("ab").append('\t').append("词").append(i).append('\t').append(100 - i).append('\n')
            }
        }
        val chars = buildString {
            append("啊\ta\t100\n")
            append("阿\ta\t90\n")
            append("吖\ta\t80\n")
        }
        val dict = PinyinDictionary.parse(words, chars)
        val result = dict.candidates("a", limit = 5)
        assertEquals(4, result.count { it.isWord })
        assertEquals(1, result.count { !it.isWord })
        assertEquals("词0", result.first().text)
    }

    @Test
    fun `empty dictionary never throws`() {
        val dict = PinyinDictionary.parse("", "")
        assertEquals(0, dict.wordCount)
        assertTrue(dict.candidates("a").isEmpty())
        assertTrue(dict.pinyinForChar('夜').isEmpty())
    }

    // ------------------------------------------------------------------
    // v0.9.6 · 组合候选（词表缺词时按音节拼字）
    // ------------------------------------------------------------------

    /** 组合候选小词典：夜 ye/4020、航 hang/1072、你 ni/5000、好 hao/4000 + 词「你好」。 */
    private fun composeDict(
        words: String = "nihao\t你好\t1000\n",
        chars: String = buildString {
            append("夜\tye\t4020\n")
            append("航\thang\t1072\n")
            append("你\tni\t5000\n")
            append("好\thao\t4000\n")
        }
    ): PinyinDictionary = PinyinDictionary.parse(words, chars)

    @Test
    fun `composed candidates build a missing word from syllables`() {
        val dict = composeDict()
        // 词表里没有「夜航」，前缀检索必然为空。
        assertTrue(dict.candidates("yehang").isEmpty())

        val result = dict.composedCandidates("yehang")
        val composed = result.firstOrNull { it.text == "夜航" }
        assertTrue("组合候选应含「夜航」，实际 = ${result.map { it.text }}", composed != null)
        assertEquals("yehang", composed!!.pinyin)
        assertFalse(composed.isWord)
        // 组合分 = 各字字频之和。
        assertEquals(4020 + 1072, composed.frequency)
    }

    @Test
    fun `composed candidates keep word hits in front and deduplicate`() {
        val dict = composeDict()
        val result = dict.composedCandidates("nihao")
        assertEquals("你好", result.first().text)
        assertTrue(result.first().isWord)
        // 组合出的「你+好」与词重复，只保留词那一条。
        assertEquals(1, result.count { it.text == "你好" })
    }

    @Test
    fun `composed candidates ignore empty and illegal input`() {
        val dict = composeDict()
        assertEquals(dict.candidates(""), dict.composedCandidates(""))
        assertEquals(dict.candidates("ye hang"), dict.composedCandidates("ye hang"))
        assertEquals(dict.candidates("ye1"), dict.composedCandidates("ye1"))
        assertEquals(dict.candidates("夜"), dict.composedCandidates("夜"))
        assertTrue(dict.composedCandidates("").isEmpty())
        assertTrue(dict.composedCandidates("ye1").isEmpty())
        // 单音节输入不生成组合（已由前缀检索覆盖）。
        assertEquals(dict.candidates("ye"), dict.composedCandidates("ye"))
    }

    @Test
    fun `composed candidates give up on unsplittable or overlong input`() {
        val dict = PinyinDictionary.parse(
            "qqqq\t怪词\t5\nyehangyehangyehangyehangyehang\t长词\t1\n",
            "夜\tye\t4020\n航\thang\t1072\n"
        )
        // 无合法切分：base 原样返回。
        assertEquals(dict.candidates("qqqq"), dict.composedCandidates("qqqq"))
        assertEquals("怪词", dict.composedCandidates("qqqq").single().text)
        // 超过 24 字符：不切分，base 原样返回。
        val overlong = "yehangyehangyehangyehangyehang"
        assertEquals(dict.candidates(overlong), dict.composedCandidates(overlong))
        assertEquals("长词", dict.composedCandidates(overlong).single().text)
    }

    @Test
    fun `composed candidates honour limit stay unique and rank by joint frequency`() {
        val chars = buildString {
            append("也\tye\t307851\n")
            append("页\tye\t4911\n")
            append("夜\tye\t4020\n")
            append("行\thang\t22128\n")
            append("航\thang\t1072\n")
            append("杭\thang\t540\n")
        }
        val dict = PinyinDictionary.parse("", chars)
        val all = dict.composedCandidates("yehang", limit = 30)
        // 3 × 3 = 9 条组合，base 为空。
        assertEquals(9, all.size)
        assertEquals(all.map { it.text }.distinct(), all.map { it.text })
        // 组合分最高：也（307851）× 行（22128）。
        assertEquals("也行", all.first().text)

        val top2 = dict.composedCandidates("yehang", limit = 2)
        assertEquals(2, top2.size)
        assertEquals("也行", top2[0].text)
        assertTrue(dict.composedCandidates("yehang", limit = 0).isEmpty())
    }

    @Test
    fun `composed candidates split ambiguous input into two syllables`() {
        val chars = buildString {
            append("先\txian\t9000\n")
            append("现\txian\t100\n")
            append("西\txi\t8000\n")
            append("安\tan\t7000\n")
        }
        val dict = PinyinDictionary.parse("", chars)
        val result = dict.composedCandidates("xian")
        // 整段 xian 是合法音节，但组合要求 ≥ 2 段，因此切成 xi + an。
        assertEquals("先", result.first().text)
        assertTrue("应含「西安」，实际 = ${result.map { it.text }}", result.any { it.text == "西安" })
    }

    /**
     * 真实资产校验：43k 词表里确实没有「夜航」，组合候选要能补上。
     * 这是本轮的缺陷回归用例 —— 记录真实语料缺口。
     */
    @Test
    fun `real assets compose yehang while the word table lacks it`() {
        val wordsFile = java.io.File("src/main/assets/pinyin/pinyin_words.tsv")
        val charsFile = java.io.File("src/main/assets/pinyin/pinyin_chars.tsv")
        org.junit.Assume.assumeTrue(
            "assets 未找到，跳过",
            wordsFile.isFile && charsFile.isFile
        )
        val dict = PinyinDictionary.parse(
            wordsFile.bufferedReader(Charsets.UTF_8),
            charsFile.bufferedReader(Charsets.UTF_8)
        )
        // 语料缺口：真实词表没有「夜航」。
        assertTrue(dict.candidates("yehang").isEmpty())

        val startedAt = System.nanoTime()
        val composed = dict.composedCandidates("yehang")
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
        println("composedCandidates(yehang) = ${elapsedMs}ms，${composed.size} 条")

        assertTrue(
            "组合候选应含「夜航」，实际 = ${composed.map { it.text }}",
            composed.any { it.text == "夜航" }
        )
        assertTrue(composed.size in 1..30)
        assertTrue(composed.all { it.pinyin == "yehang" && !it.isWord })
        assertEquals(composed.map { it.text }.distinct(), composed.map { it.text })

        // 有词命中时，词仍排第一。
        assertEquals("中国", dict.composedCandidates("zhongguo").first().text)
        assertTrue(dict.composedCandidates("zhongguo").first().isWord)
    }

    /**
     * 真实资产校验：解析打包进 APK 的两个 TSV，确认行数、排序与常见查询。
     * 找不到文件时跳过（例如在别的 module 目录下执行）。
     */
    @Test
    fun `parses the shipped assets`() {
        val wordsFile = java.io.File("src/main/assets/pinyin/pinyin_words.tsv")
        val charsFile = java.io.File("src/main/assets/pinyin/pinyin_chars.tsv")
        org.junit.Assume.assumeTrue(
            "assets 未找到，跳过",
            wordsFile.isFile && charsFile.isFile
        )
        val startedAt = System.nanoTime()
        val dict = PinyinDictionary.parse(
            wordsFile.bufferedReader(Charsets.UTF_8),
            charsFile.bufferedReader(Charsets.UTF_8)
        )
        val parseMs = (System.nanoTime() - startedAt) / 1_000_000
        println("真实资产解析耗时 = ${parseMs}ms")
        val warmStart = System.nanoTime()
        PinyinDictionary.parse(
            wordsFile.bufferedReader(Charsets.UTF_8),
            charsFile.bufferedReader(Charsets.UTF_8)
        )
        println("二次解析（JIT 热）耗时 = ${(System.nanoTime() - warmStart) / 1_000_000}ms")

        assertEquals(43554, dict.wordCount)
        assertEquals(53015, dict.charEntryCount)

        val queryStart = System.nanoTime()
        val zhongguo = dict.candidates("zhongguo")
        val queryMs = (System.nanoTime() - queryStart) / 1_000_000
        println("zhongguo 前缀查询 = ${queryMs}ms")
        assertEquals("中国", zhongguo.first().text)
        assertEquals(129470, zhongguo.first().frequency)

        assertEquals(listOf("le", "liao"), dict.pinyinForChar('了'))
        assertEquals(listOf("zhong", "chong", "tong"), dict.pinyinForChar('重'))
        assertTrue(dict.candidates("y").size <= 30)
        assertTrue(dict.candidates("y").all { it.pinyin.startsWith("y") })
    }

    /**
     * 性能冒烟：3000 条词、200 次前缀查询。只验证结果规模与不超时上限，
     * 不断言绝对毫秒，避免 CI 抖动。
     */
    @Test
    fun `prefix lookup stays responsive on a few thousand entries`() {
        val words = buildString {
            for (i in 0 until 3000) {
                val pinyin = "aq" + ('a' + (i % 26)) + ('a' + ((i / 26) % 26))
                append(pinyin).append('\t').append("词").append(i).append('\t').append(i + 1).append('\n')
            }
        }
        val dict = PinyinDictionary.parse(words, "了\tle/liao\t100\n")
        val startedAt = System.nanoTime()
        var total = 0
        repeat(200) { total += dict.candidates("aq").size }
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

        assertEquals(30, dict.candidates("aq").size)
        assertTrue(total > 0)
        println("PinyinDictionary 前缀查询 x200 = ${elapsedMs}ms")
        assertTrue("200 次查询耗时异常：${elapsedMs}ms", elapsedMs < 10_000)
    }
}
