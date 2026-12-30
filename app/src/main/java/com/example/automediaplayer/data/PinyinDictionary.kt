package com.example.automediaplayer.data

import java.io.BufferedReader
import java.util.Locale
import java.util.PriorityQueue

/**
 * 拼音检索候选：词（多字）或单字。
 *
 * @param text 候选文本，例如「夜航」或「夜」
 * @param pinyin 命中的全拼，例如 `yehang`；单字候选为命中的那条读音
 * @param frequency 词频 / 字频，越大越常用
 * @param isWord true = 词表条目，false = 单字条目
 */
data class PinyinCandidate(
    val text: String,
    val pinyin: String,
    val frequency: Int,
    val isWord: Boolean
)

/** 词表条目：`全拼<TAB>词<TAB>词频`。 */
internal data class WordEntry(
    val pinyin: String,
    val text: String,
    val frequency: Int
)

/** 单字条目：一个汉字的一条读音一条记录（多音字会有多条）。 */
internal data class CharEntry(
    val pinyin: String,
    val text: String,
    val frequency: Int
)

/** 组合候选的内部结构：拼接文本 + 字频和 + 排序得分（对数和）。 */
internal data class ComposedCombo(
    val text: String,
    val frequency: Int,
    val score: Double
)

/**
 * 单个音节的候选池。
 *
 * @param maxFrequency 该读音下所有汉字的最高字频，供切分 DP 打分（与展示顺序无关）
 * @param chars 参与组合的汉字：本音优先 → 字频降序 → 文本升序，最多 `PER_SYLLABLE_DEPTH` 个
 */
internal class SyllablePool(
    val maxFrequency: Int,
    val chars: List<CharEntry>
)

/**
 * v0.9.6 · 本地拼音词典（纯 JVM，不依赖 Android）。
 *
 * 数据来自 `assets/pinyin/pinyin_words.tsv`（43,554 条词）与
 * `assets/pinyin/pinyin_chars.tsv`（44,440 个汉字、多音字最多 4 读），
 * 许可见 `assets/pinyin/licenses/`。
 *
 * 结构：
 * - [words] 按全拼升序、同全拼按词频降序排列 —— 前缀查询用二分定位区间；
 * - [charEntries] 每个「汉字 × 读音」一条，按读音升序、同读音按字频降序；
 * - [readingsByChar] 汉字 → 全部读音（最多 4），供多音字与标题注音使用；
 * - [wordPinyinByText] 词 → 全拼，供标题「最长词优先」分词使用。
 *
 * 线程安全：构造后所有集合只读，可跨线程共享。
 */
class PinyinDictionary internal constructor(
    private val words: List<WordEntry>,
    private val charEntries: List<CharEntry>,
    private val readingsByChar: Map<String, List<String>>,
    private val wordPinyinByText: Map<String, String>,
    /**
     * 合法音节表：读音 → 该读音下字频最高的若干个汉字（字频降序）。
     * 解析时一次性构建，键集合即「合法音节集合」，供组合候选切分使用。
     */
    private val syllableIndex: Map<String, SyllablePool>
) {

    /**
     * 前缀检索：先词后字。
     *
     * 复杂度：词段 `O(log n + m·log limit)`，字段 `O(log c + m'·log limit)`，
     * 其中 `n`/`c` 为总条目数，`m`/`m'` 为命中区间长度，堆选 top-K 使单字母
     * 这类大区间也不会退化为全量排序。实测（43k 词 + 44k 字）单次查询 < 5ms。
     *
     * @param prefix 全拼前缀，仅接受 `[a-z]`；会先 `trim()` 并转小写
     * @param limit 最多返回条数
     */
    fun candidates(prefix: String, limit: Int = 30): List<PinyinCandidate> {
        val key = prefix.trim().lowercase(Locale.ROOT)
        if (key.isEmpty() || limit <= 0) return emptyList()
        for (c in key) {
            if (c < 'a' || c > 'z') return emptyList()
        }

        val result = ArrayList<PinyinCandidate>(minOf(limit, 32))
        val usedTexts = HashSet<String>(minOf(limit * 2, 64))

        // 词候选：二分定位区间 + 大小为 limit 的最大堆（堆顶为排序最差者）。
        val wordHeap = PriorityQueue<WordEntry>(WORD_ORDER.reversed())
        var wordIndex = lowerBoundWords(key)
        while (wordIndex < words.size) {
            val entry = words[wordIndex]
            if (!entry.pinyin.startsWith(key)) break
            wordHeap.add(entry)
            if (wordHeap.size > limit) wordHeap.poll()
            wordIndex++
        }
        for (entry in wordHeap.sortedWith(WORD_ORDER)) {
            result.add(PinyinCandidate(entry.text, entry.pinyin, entry.frequency, isWord = true))
            usedTexts.add(entry.text)
        }

        // 字候选：只在词候选未占满时补齐，避免候选条被单字淹没。
        val remaining = limit - result.size
        if (remaining > 0) {
            val charHeap = PriorityQueue<CharEntry>(CHAR_ORDER.reversed())
            var charIndex = lowerBoundChars(key)
            while (charIndex < charEntries.size) {
                val entry = charEntries[charIndex]
                if (!entry.pinyin.startsWith(key)) break
                if (entry.text !in usedTexts) {
                    charHeap.add(entry)
                    if (charHeap.size > remaining) charHeap.poll()
                }
                charIndex++
            }
            for (entry in charHeap.sortedWith(CHAR_ORDER)) {
                // 多音字两条读音都命中同一前缀时只保留一条。
                if (!usedTexts.add(entry.text)) continue
                result.add(PinyinCandidate(entry.text, entry.pinyin, entry.frequency, isWord = false))
            }
        }
        return result
    }

    /**
     * 组合候选：词表 / 单字都没命中时，把整串拼音切成合法音节后取每音节高频字组合。
     *
     * 例：词表里没有「夜航」，输入 `yehang` 时切分为 `ye` + `hang`，
     * 取 `夜/叶/业/也…` × `航/行/杭…` 中字频组合分最高的若干条。
     *
     * 结果顺序：[candidates] 的原样结果在前（词候选仍是最优解），组合候选补在后，
     * 且与已有文字去重、总数不超过 [limit]。
     *
     * 复杂度：切分 DP `O(n² · MAX_SYLLABLES)`（n ≤ 24），组合上限
     * `PER_SYLLABLE_DEPTH^4 = 1296` 条后排序取 top-K，不遍历全词典。
     *
     * @param prefix 全拼，仅接受 `[a-z]`；先 `trim()` 再转小写
     * @param limit 最多返回条数（含 [candidates] 的结果）
     */
    fun composedCandidates(prefix: String, limit: Int = 30): List<PinyinCandidate> {
        val base = candidates(prefix, limit)
        if (limit <= 0 || base.size >= limit) return base

        val key = prefix.trim().lowercase(Locale.ROOT)
        if (key.length < MIN_COMPOSED_INPUT || key.length > MAX_COMPOSED_INPUT) return base
        for (c in key) {
            if (c < 'a' || c > 'z') return base
        }

        val segments = bestSegmentation(key) ?: return base
        val combos = composeCombinations(segments)
        if (combos.isEmpty()) return base

        val result = ArrayList<PinyinCandidate>(minOf(limit, base.size + combos.size))
        result.addAll(base)
        val usedTexts = HashSet<String>(base.size * 2 + 16)
        for (candidate in base) usedTexts.add(candidate.text)

        var emitted = 0
        for (combo in combos) {
            if (result.size >= limit) break
            if (!usedTexts.add(combo.text)) continue
            result.add(
                PinyinCandidate(
                    text = combo.text,
                    pinyin = key,
                    frequency = combo.frequency,
                    isWord = false
                )
            )
            emitted++
        }
        return if (emitted == 0) base else result
    }

    /**
     * 在 [key] 上做音节切分 DP，返回切分结果（2–4 段），优先最少段数。
     *
     * 段内评分 = 各音节最高频单字的 `log(freq + 1)` 之和；但**先按段数取最少**：
     * 2 段能切通就不看 3/4 段（最长匹配），否则 `yehang` 会被拆成 `ye+ha+ng`
     * 这类更碎、更不可读的组合。同段数内取分数最高的切分。
     * 找不到合法切分返回 null。
     */
    private fun bestSegmentation(key: String): List<String>? {
        val n = key.length
        val negInf = Double.NEGATIVE_INFINITY
        val best = Array(MAX_COMPOSED_SYLLABLES + 1) { DoubleArray(n + 1) { negInf } }
        val from = Array(MAX_COMPOSED_SYLLABLES + 1) { IntArray(n + 1) { -1 } }
        best[0][0] = 0.0

        for (count in 1..MAX_COMPOSED_SYLLABLES) {
            val prevRow = best[count - 1]
            val row = best[count]
            val fromRow = from[count]
            for (end in 1..n) {
                var rowBest = negInf
                var rowFrom = -1
                val minStart = maxOf(0, end - MAX_SYLLABLE_LENGTH)
                for (start in minStart until end) {
                    val prevScore = prevRow[start]
                    if (prevScore == negInf) continue
                    val pool = syllableIndex[key.substring(start, end)] ?: continue
                    val score = prevScore + Math.log(pool.maxFrequency + 1.0)
                    if (score > rowBest) {
                        rowBest = score
                        rowFrom = start
                    }
                }
                row[end] = rowBest
                fromRow[end] = rowFrom
            }
        }

        var bestCount = -1
        for (count in MIN_COMPOSED_SYLLABLES..MAX_COMPOSED_SYLLABLES) {
            if (best[count][n] > negInf) {
                bestCount = count
                break
            }
        }
        if (bestCount < 0) return null

        val out = ArrayList<String>(bestCount)
        var end = n
        var count = bestCount
        while (count > 0) {
            val start = from[count][end]
            if (start < 0) return null
            out.add(key.substring(start, end))
            end = start
            count--
        }
        out.reverse()
        return out
    }

    /**
     * 笛卡尔积：每个音节取字频前 [PER_SYLLABLE_DEPTH] 个汉字，组合分 = 各字频之积
     * （按 `log(freq + 1)` 之和排序，避免 Int 溢出且与切分评分同一量纲）。
     * 返回按组合分降序、同分按文本升序的稳定结果，最多 `PER_SYLLABLE_DEPTH^4` 条。
     */
    private fun composeCombinations(segments: List<String>): List<ComposedCombo> {
        val pools = ArrayList<List<CharEntry>>(segments.size)
        for (segment in segments) {
            val pool = syllableIndex[segment]?.chars ?: return emptyList()
            if (pool.isEmpty()) return emptyList()
            pools.add(pool)
        }

        val combos = ArrayList<ComposedCombo>(PER_SYLLABLE_DEPTH * PER_SYLLABLE_DEPTH * 4)
        val text = StringBuilder(8)
        fun walk(index: Int, score: Double, frequencySum: Int) {
            if (index == pools.size) {
                combos.add(ComposedCombo(text.toString(), frequencySum, score))
                return
            }
            val pool = pools[index]
            val lengthBefore = text.length
            for (entry in pool) {
                text.append(entry.text)
                walk(
                    index + 1,
                    score + Math.log(entry.frequency + 1.0),
                    frequencySum + entry.frequency
                )
                text.setLength(lengthBefore)
            }
        }
        walk(0, 0.0, 0)
        combos.sortWith(COMPOSED_ORDER)
        return combos
    }

    /** 单字全部读音（最多 4 条），未收录返回空列表。 */
    fun pinyinForChar(ch: Char): List<String> = readingsByChar[ch.toString()] ?: emptyList()

    /** 按 Unicode 码点取读音，兼容 BMP 之外的扩展汉字。 */
    internal fun readingsForCodePoint(codePoint: Int): List<String> {
        val key = if (codePoint <= 0xFFFF) {
            codePoint.toChar().toString()
        } else {
            String(Character.toChars(codePoint))
        }
        return readingsByChar[key] ?: emptyList()
    }

    /** 词 → 全拼；未收录返回 null。供标题最长词优先分词使用。 */
    internal fun wordPinyin(text: String): String? = wordPinyinByText[text]

    /** 词表条数（测试 / 诊断用）。 */
    val wordCount: Int get() = words.size

    /** 单字读音条目数（测试 / 诊断用）。 */
    val charEntryCount: Int get() = charEntries.size

    private fun lowerBoundWords(key: String): Int {
        var lo = 0
        var hi = words.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (words[mid].pinyin < key) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun lowerBoundChars(key: String): Int {
        var lo = 0
        var hi = charEntries.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (charEntries[mid].pinyin < key) lo = mid + 1 else hi = mid
        }
        return lo
    }

    companion object {
        /**
         * 候选排序：词频降序 → 全拼升序 → 文本升序（保证结果稳定）。
         * 手写 Comparator 避免 `compareBy` 在每次比较时装箱 Int。
         */
        private val WORD_ORDER: Comparator<WordEntry> = Comparator { a, b ->
            var result = b.frequency.compareTo(a.frequency)
            if (result != 0) return@Comparator result
            result = a.pinyin.compareTo(b.pinyin)
            if (result != 0) return@Comparator result
            a.text.compareTo(b.text)
        }

        /** 存储排序：全拼升序 → 词频降序 → 文本升序（二分查找依赖此顺序）。 */
        private val WORD_STORAGE_ORDER: Comparator<WordEntry> = Comparator { a, b ->
            var result = a.pinyin.compareTo(b.pinyin)
            if (result != 0) return@Comparator result
            result = b.frequency.compareTo(a.frequency)
            if (result != 0) return@Comparator result
            a.text.compareTo(b.text)
        }

        /** 字候选排序：字频降序 → 文本升序。 */
        private val CHAR_ORDER: Comparator<CharEntry> = Comparator { a, b ->
            val result = b.frequency.compareTo(a.frequency)
            if (result != 0) return@Comparator result
            a.text.compareTo(b.text)
        }

        /** 字存储排序：读音升序 → 字频降序 → 文本升序（二分查找依赖此顺序）。 */
        private val CHAR_STORAGE_ORDER: Comparator<CharEntry> = Comparator { a, b ->
            var result = a.pinyin.compareTo(b.pinyin)
            if (result != 0) return@Comparator result
            result = b.frequency.compareTo(a.frequency)
            if (result != 0) return@Comparator result
            a.text.compareTo(b.text)
        }

        /** 组合候选排序：组合分降序 → 文本升序（保证结果稳定）。 */
        private val COMPOSED_ORDER: Comparator<ComposedCombo> = Comparator { a, b ->
            var result = b.score.compareTo(a.score)
            if (result != 0) return@Comparator result
            a.text.compareTo(b.text)
        }

        /** 解析 assets 流；不关闭调用方传入的 reader。 */
        fun parse(words: BufferedReader, chars: BufferedReader): PinyinDictionary {
            val wordList = buildWords(words.lineSequence())
            val charResult = buildChars(chars.lineSequence())
            return PinyinDictionary(
                words = wordList,
                charEntries = charResult.entries,
                readingsByChar = charResult.readings,
                wordPinyinByText = buildWordPinyinMap(wordList),
                syllableIndex = buildSyllableIndex(charResult.entries, charResult.readings)
            )
        }

        /** 字符串入口，便于单测与离线校验。 */
        fun parse(words: String, chars: String): PinyinDictionary =
            parse(words.reader().buffered(), chars.reader().buffered())

        private fun buildWords(lines: Sequence<String>): List<WordEntry> {
            val list = ArrayList<WordEntry>(48_000)
            for (raw in lines) {
                val line = stripBom(raw)
                if (line.isEmpty()) continue
                val tab1 = line.indexOf('\t')
                if (tab1 <= 0) continue
                val tab2 = line.indexOf('\t', tab1 + 1)
                if (tab2 <= tab1 + 1) continue
                val text = line.substring(tab1 + 1, tab2).trim()
                if (text.isEmpty()) continue
                val pinyin = parsePinyinField(line, 0, tab1) ?: continue
                val frequency = parseFrequency(line, tab2 + 1, line.length) ?: continue
                list.add(WordEntry(pinyin, text, frequency))
            }
            list.sortWith(WORD_STORAGE_ORDER)
            return list
        }

        private fun buildChars(lines: Sequence<String>): CharParseResult {
            val entries = ArrayList<CharEntry>(56_000)
            val readings = HashMap<String, List<String>>(48_000)
            for (raw in lines) {
                val line = stripBom(raw)
                if (line.isEmpty()) continue
                val tab1 = line.indexOf('\t')
                if (tab1 <= 0) continue
                val tab2 = line.indexOf('\t', tab1 + 1)
                if (tab2 <= tab1 + 1) continue
                val text = line.substring(0, tab1).trim()
                if (text.isEmpty()) continue
                val frequency = parseFrequency(line, tab2 + 1, line.length) ?: continue
                val parsed = parseReadings(line, tab1 + 1, tab2)
                if (parsed.isEmpty()) continue
                // 重复汉字行（理论上不应出现）只保留首条，避免候选出现重复。
                if (readings.put(text, parsed) != null) continue
                for (pinyin in parsed) {
                    entries.add(CharEntry(pinyin, text, frequency))
                }
            }
            entries.sortWith(CHAR_STORAGE_ORDER)
            return CharParseResult(entries, readings)
        }

        private fun stripBom(raw: String): String =
            if (raw.isNotEmpty() && raw[0] == '\uFEFF') raw.substring(1) else raw

        /**
         * 解析一段 `[a-z]+` 字段，顺手转小写；含其他字符返回 null。
         * 数据本身全是小写，因此常见路径零分配（直接 substring）。
         */
        private fun parsePinyinField(line: String, from: Int, to: Int): String? {
            var start = from
            var end = to
            while (start < end && line[start].isWhitespace()) start++
            while (end > start && line[end - 1].isWhitespace()) end--
            if (start >= end) return null
            var needsLowercase = false
            for (i in start until end) {
                val c = line[i]
                if (c in 'a'..'z') continue
                if (c in 'A'..'Z') {
                    needsLowercase = true
                    continue
                }
                return null
            }
            if (!needsLowercase) return line.substring(start, end)
            val sb = StringBuilder(end - start)
            for (i in start until end) sb.append(line[i].lowercaseChar())
            return sb.toString()
        }

        /** 解析读音列（`le/liao`），最多取 [MAX_READINGS] 条并去重。 */
        private fun parseReadings(line: String, from: Int, to: Int): List<String> {
            val out = ArrayList<String>(MAX_READINGS)
            var start = from
            var i = from
            while (i <= to) {
                if (i == to || line[i] == '/') {
                    val reading = parsePinyinField(line, start, i)
                    if (reading != null && reading !in out) {
                        out.add(reading)
                        if (out.size == MAX_READINGS) return out
                    }
                    start = i + 1
                }
                i++
            }
            return out
        }

        /** 解析十进制词频；非数字返回 null（脏行直接跳过）。 */
        private fun parseFrequency(line: String, from: Int, to: Int): Int? {
            var start = from
            var end = to
            while (start < end && line[start].isWhitespace()) start++
            while (end > start && line[end - 1].isWhitespace()) end--
            if (start >= end) return null
            var negative = false
            var i = start
            if (line[i] == '-') {
                negative = true
                i++
            } else if (line[i] == '+') {
                i++
            }
            if (i >= end) return null
            var value = 0L
            while (i < end) {
                val c = line[i]
                if (c < '0' || c > '9') return null
                value = value * 10 + (c - '0')
                if (value > Int.MAX_VALUE.toLong()) return null
                i++
            }
            return if (negative) -value.toInt() else value.toInt()
        }

        private fun buildWordPinyinMap(words: List<WordEntry>): Map<String, String> {
            val map = HashMap<String, String>(words.size * 2)
            var hasDuplicateText = false
            for (entry in words) {
                if (map.put(entry.text, entry.pinyin) != null) hasDuplicateText = true
            }
            if (hasDuplicateText) {
                // 极少见：同词多条读音。按词频择大重算一遍。
                val best = HashMap<String, Int>(1024)
                for (entry in words) {
                    val previous = best[entry.text]
                    if (previous == null || entry.frequency > previous) {
                        best[entry.text] = entry.frequency
                        map[entry.text] = entry.pinyin
                    }
                }
            }
            return map
        }

        /**
         * 构建合法音节表：读音 → [SyllablePool]。
         *
         * [entries] 已按「读音升序 → 字频降序」排好，顺序扫描即可：
         * 首个条目即该读音的最高字频；先收前 `PER_SYLLABLE_DEPTH * 2` 个汉字，
         * 再按「本音优先（该字的常用读音正好是这个音节）→ 字频降序」重排截断。
         *
         * 本音优先是必要的：真实字表里「夜」在 `ye` 读音下只排第 7，被 喝（he/ye）、
         * 射（she/ye）这些生僻读音占位，不区分主次就读不出「夜航」。
         */
        private fun buildSyllableIndex(
            entries: List<CharEntry>,
            readings: Map<String, List<String>>
        ): Map<String, SyllablePool> {
            val collected = HashMap<String, ArrayList<CharEntry>>(4096)
            val maxFrequency = HashMap<String, Int>(4096)
            val limit = PER_SYLLABLE_DEPTH * 2
            for (entry in entries) {
                val pool = collected[entry.pinyin]
                if (pool == null) {
                    val created = ArrayList<CharEntry>(limit)
                    created.add(entry)
                    collected[entry.pinyin] = created
                    maxFrequency[entry.pinyin] = entry.frequency
                    continue
                }
                if (pool.size >= limit) continue
                var duplicated = false
                for (i in pool.indices) {
                    if (pool[i].text == entry.text) {
                        duplicated = true
                        break
                    }
                }
                if (!duplicated) pool.add(entry)
            }

            val index = HashMap<String, SyllablePool>(collected.size)
            for ((syllable, candidates) in collected) {
                val ordered = candidates.sortedWith(
                    Comparator { a, b ->
                        val primaryA = readings[a.text]?.firstOrNull() == syllable
                        val primaryB = readings[b.text]?.firstOrNull() == syllable
                        var result = if (primaryA == primaryB) 0 else if (primaryA) -1 else 1
                        if (result != 0) return@Comparator result
                        result = b.frequency.compareTo(a.frequency)
                        if (result != 0) return@Comparator result
                        a.text.compareTo(b.text)
                    }
                )
                index[syllable] = SyllablePool(
                    maxFrequency = maxFrequency.getValue(syllable),
                    chars = ordered.subList(0, minOf(PER_SYLLABLE_DEPTH, ordered.size))
                )
            }
            return index
        }

        /** 多音字最多 4 读（数据约定）。 */
        private const val MAX_READINGS = 4

        /** 组合候选：少于 2 个字母不需要切分（单音节已由 [candidates] 覆盖）。 */
        private const val MIN_COMPOSED_INPUT = 2

        /** 组合候选：输入长度上限，超出直接放弃，避免长串带来无意义开销。 */
        private const val MAX_COMPOSED_INPUT = 24

        /** 组合候选：音节数范围；1 段没有组合意义，超过 4 段几无命中。 */
        private const val MIN_COMPOSED_SYLLABLES = 2
        private const val MAX_COMPOSED_SYLLABLES = 4

        /** 单个音节最长拼音（`zhuang` / `chuang` / `shuang`）。 */
        private const val MAX_SYLLABLE_LENGTH = 6

        /**
         * 每个音节参与组合的字数。
         *
         * 取 6 而不是 4：真实字表里「夜」在 `ye` 读音下排第 5（也 307851 / 页 4911 /
         * 叶 4617 / 业 4553 / 夜 4020），只取前 4 永远拼不出「夜航」。
         * 6^4 = 1296 条仍是有界的小规模，排序取 top-K 即可。
         */
        private const val PER_SYLLABLE_DEPTH = 6

        private class CharParseResult(
            val entries: List<CharEntry>,
            val readings: Map<String, List<String>>
        )
    }
}
