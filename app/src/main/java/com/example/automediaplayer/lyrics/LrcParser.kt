package com.example.automediaplayer.lyrics

/**
 * 增强 LRC 的一个逐字片段：起始时间（毫秒）+ 片段文本。
 *
 * 纯数据，不依赖 Android，可直接在 JVM 单测中构造与比较。
 */
data class LrcWord(val timeMs: Long, val text: String)

/**
 * 一行 LRC 歌词：时间戳（毫秒）+ 文本，可选翻译与逐字时间。
 *
 * 纯数据，不依赖 Android，可直接在 JVM 单测中构造与比较。
 * 新增字段都带默认值，原有 `LrcLine(timeMs, text)` 位置参数构造保持兼容。
 *
 * @property timeMs 行起始时间（已应用 offset，保证 >= 0）
 * @property text 去掉行时间标签与合法逐字标签后的完整文本
 * @property translation 同一时间戳下后续不同文本合并成的翻译；没有则为 null
 * @property words 增强 LRC 的逐字片段（按时间升序、已过滤空白片段）；普通 LRC 为空列表
 */
data class LrcLine(
    val timeMs: Long,
    val text: String,
    val translation: String? = null,
    val words: List<LrcWord> = emptyList(),
)

/**
 * LRC 解析器（纯逻辑，无 Android 依赖）。
 *
 * 支持：
 * - `[mm:ss]` / `[mm:ss.x]` / `[mm:ss.xx]` / `[mm:ss.xxx]`（小数位按 1/10、1/100、1/1000 秒换算）
 * - 一行多个行时间标签（同一句歌词在多个时间点重复出现）
 * - 增强 LRC 逐字标签 `<mm:ss>` / `<mm:ss.x>` / `<mm:ss.xx>` / `<mm:ss.xxx>`：
 *   - [LrcLine.text] 为去掉行时间标签与合法逐字标签后的完整文本；
 *   - 每段文字归属它前面的逐字标签，行首没有逐字标签的文字归属该行的行时间；
 *   - [LrcLine.words] 保留片段间原始空白（仅过滤空白片段）以便直接拼接还原文本，并按时间升序稳定排序；
 *   - 非时间格式的 `<...>`（如 `<3`、`<chorus>`）不视为逐字标签，原样保留在文本中。
 * - `[offset:±ms]`：正值整体延后、负值整体提前，同时作用于行时间与逐字时间，换算后时间不会小于 0
 * - 忽略 `[ar:]`、`[ti:]`、`[al:]`、`[by:]` 等元数据标签
 * - 空文本行（只有时间标签/逐字标签没有可见内容）直接跳过，不占歌词行
 *
 * 同一时间戳的合并规则（输出按时间升序稳定排序后处理）：
 * - 文件中先出现的那条作为主行；
 * - 同一时间戳下后续文本与主行不同、且此前未出现过的行作为翻译：
 *   第一条写入 [LrcLine.translation]，之后每多一条不同翻译用 `" / "` 连接（保留出现顺序）；
 * - 与主行文本完全相同（逐字标签去掉后比较）、或与已有翻译完全相同的行视为重复行忽略，
 *   不会重复追加为翻译；翻译行的逐字标签不参与逐字时间，其 `words` 被丢弃。
 */
object LrcParser {

    private val TIME_TAG = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val WORD_TAG = Regex("""<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>""")
    private val OFFSET_TAG = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)

    private const val MS_PER_SECOND = 1_000L
    private const val MS_PER_MINUTE = 60_000L
    private const val TRANSLATION_SEPARATOR = " / "

    /**
     * 解析整份 LRC 文本；无法识别的行会被忽略而不是抛异常。
     */
    fun parse(raw: String): List<LrcLine> {
        if (raw.isBlank()) return emptyList()
        // 去掉 UTF-8 BOM，避免第一行时间标签带不可见前缀
        val source = raw.removePrefix("\uFEFF")
        val offsetMs = OFFSET_TAG.find(source)
            ?.groupValues
            ?.getOrNull(1)
            ?.toLongOrNull()
            ?: 0L

        val collected = ArrayList<LrcLine>()
        for (line in source.lineSequence()) {
            val tags = TIME_TAG.findAll(line).toList()
            if (tags.isEmpty()) continue
            val content = TIME_TAG.replace(line, "").trim()
            if (content.isEmpty()) continue
            val hasWordTags = WORD_TAG.containsMatchIn(content)
            val displayText = if (hasWordTags) WORD_TAG.replace(content, "").trim() else content
            if (displayText.isEmpty()) continue
            for (tag in tags) {
                val rawTime = tagTimeMs(tag) ?: continue
                val lineTime = (rawTime + offsetMs).coerceAtLeast(0L)
                val words = if (hasWordTags) parseWords(content, lineTime, offsetMs) else emptyList()
                collected += LrcLine(timeMs = lineTime, text = displayText, words = words)
            }
        }
        if (collected.isEmpty()) return emptyList()
        return mergeByTime(collected)
    }

    /**
     * 二分查找最后一条 `timeMs <= positionMs` 的行下标。
     *
     * @return 行下标；position 早于第一行或歌词为空时返回 -1。
     */
    fun findLineIndex(lines: List<LrcLine>, positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        var low = 0
        var high = lines.lastIndex
        var found = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return found
    }

    /**
     * 拆出逐字片段。`content` 已去掉行时间标签并 trim，且至少包含一个合法逐字标签。
     */
    private fun parseWords(content: String, lineTimeMs: Long, offsetMs: Long): List<LrcWord> {
        val matches = WORD_TAG.findAll(content).toList()
        if (matches.isEmpty()) return emptyList()

        val words = ArrayList<LrcWord>(matches.size + 1)
        val prefix = content.substring(0, matches.first().range.first)
        if (prefix.isNotBlank()) {
            // 行首没有逐字标签的文字归属行时间
            words += LrcWord(lineTimeMs, prefix)
        }
        matches.forEachIndexed { index, match ->
            val segmentStart = match.range.last + 1
            val segmentEnd = if (index + 1 < matches.size) matches[index + 1].range.first else content.length
            val segment = content.substring(segmentStart, segmentEnd)
            if (segment.isBlank()) return@forEachIndexed
            val rawTime = tagTimeMs(match) ?: return@forEachIndexed
            val time = (rawTime + offsetMs).coerceAtLeast(0L)
            words += LrcWord(time, segment)
        }
        if (words.size <= 1) return words
        return words.sortedBy { it.timeMs }
    }

    /**
     * 按时间稳定排序，并把同一时间戳的后续不同文本合并为翻译。
     */
    private fun mergeByTime(collected: List<LrcLine>): List<LrcLine> {
        val sorted = collected.sortedBy { it.timeMs }
        val result = ArrayList<LrcLine>(sorted.size)
        val translations = ArrayList<String>()
        var lastTime = Long.MIN_VALUE
        var primaryText: String? = null

        for (entry in sorted) {
            if (primaryText == null || entry.timeMs != lastTime) {
                result += entry
                lastTime = entry.timeMs
                primaryText = entry.text
                translations.clear()
                continue
            }
            // 同一时间戳：与主行或已有翻译完全相同的文本视为重复行
            if (entry.text == primaryText || translations.contains(entry.text)) continue
            translations += entry.text
            val index = result.lastIndex
            result[index] = result[index].copy(
                translation = translations.joinToString(TRANSLATION_SEPARATOR),
            )
        }
        return result
    }

    private fun tagTimeMs(tag: MatchResult): Long? {
        val minutes = tag.groupValues[1].toLongOrNull() ?: return null
        val seconds = tag.groupValues[2].toLongOrNull() ?: return null
        val millis = fractionToMillis(tag.groupValues[3])
        return minutes * MS_PER_MINUTE + seconds * MS_PER_SECOND + millis
    }

    private fun fractionToMillis(raw: String): Long {
        if (raw.isEmpty()) return 0L
        val value = raw.toLongOrNull() ?: return 0L
        return when (raw.length) {
            1 -> value * 100L
            2 -> value * 10L
            else -> value
        }
    }
}
