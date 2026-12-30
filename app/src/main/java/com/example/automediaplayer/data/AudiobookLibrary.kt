package com.example.automediaplayer.data

import com.example.automediaplayer.model.MusicData
import java.util.Locale

/**
 * v0.9.5 · 有声书多章节：一本书的一个章节。
 *
 * @param position 章节在书内的序号（0 起），由 [AudiobookLibrary] 排序后写入
 */
data class AudiobookChapter(
    val trackId: Long,
    val title: String,
    val trackNumber: Int?,
    val fileName: String,
    val durationMs: Long,
    val position: Int,
)

/**
 * v0.9.5 · 有声书多章节：一本书。
 *
 * @param key 稳定分组键（目录 + 规范化书名），同时用作按书保存进度的存储键
 */
data class AudiobookBook(
    val key: String,
    val title: String,
    val dir: String?,
    val chapters: List<AudiobookChapter>,
)

/**
 * 归组所需的纯数据（不依赖 android.net.Uri），供单元测试直接构造。
 */
data class AudiobookTrack(
    val id: Long,
    val title: String,
    val filePath: String,
    val durationMs: Long,
    val trackNumber: Int? = null,
    val parentDir: String? = null,
    val isAudiobook: Boolean = true,
)

/**
 * v0.9.5 · 同书多文件自动归组（纯 Kotlin，无 Android 依赖，便于单元测试）。
 *
 * 归组规则：
 * 1. 只处理 [MusicData.isAudiobook] 的曲目，音乐不参与；
 * 2. 分组键 = `parentDir + "|" + 剥掉章节标记后的规范化书名`（统一转小写）；
 *    文件名只剩章节标记时（常见的一书一目录布局），用目录名兜底；
 *    没有目录也没有书名时退回原标题，保证不会把所有匿名章节并成一本书；
 * 3. 排序：`trackNumber > 0` 优先 → 文件名里的数字自然序 → 标题。
 */
object AudiobookLibrary {

    /** `第1章 / 第一回 / 第 12 节 / 第3卷 / 第4集 / 第5部 / 第6篇`。 */
    private val CN_CHAPTER = Regex(
        """第\s*[0-9０-９零〇一二三四五六七八九十百千万两]+\s*[章回节節卷集部篇]""",
    )

    /** `Chapter 12` / `chapter 1`，忽略大小写。 */
    private val EN_CHAPTER = Regex(
        """(?i)\bchapter\s*[0-9]+""",
    )

    /** `(1)` / `（12）`。 */
    private val PAREN_NUMBER = Regex("""[\(（]\s*[0-9]{1,4}\s*[\)）]""")

    /** 开头的 `01 -` / `01_` / `01.` / `01、` / `01 `。 */
    private val LEADING_INDEX = Regex(
        """^\s*[0-9]{1,4}\s*(?:[-_—–.．、:：]|\s)\s*""",
    )

    /** 章节序号提取：与剥离规则保持同一套标记。 */
    private val CHAPTER_NUMBER = Regex(
        """(?:第\s*([0-9０-９零〇一二三四五六七八九十百千万两]+)\s*[章回节節卷集部篇])""" +
            """|(?i:chapter)\s*([0-9]+)""" +
            """|^\s*[\(（]?\s*([0-9]{1,4})\s*[\)）]?""",
    )

    private val PUNCTUATION = charArrayOf(
        '-', '_', '—', '–', '·', '・', ':', '：', '、', ',', '，', '.', '。',
        '(', ')', '（', '）', '[', ']', '【', '】', '《', '》', '|', '/', '\\',
    )

    /** 把媒体库曲目归组为书目列表；单章书同样返回（`chapters.size == 1`）。 */
    fun buildBooks(tracks: List<MusicData>): List<AudiobookBook> =
        buildBooksFromTracks(tracks.map { it.toTrack() })

    /** 纯数据版本，逻辑与 [buildBooks] 完全一致，供单元测试使用。 */
    fun buildBooksFromTracks(tracks: List<AudiobookTrack>): List<AudiobookBook> {
        val groups = LinkedHashMap<String, MutableList<AudiobookTrack>>()
        tracks.filter { it.isAudiobook }.forEach { track ->
            groups.getOrPut(bookKeyOf(track)) { mutableListOf() }.add(track)
        }
        return groups.map { (key, members) ->
            val sorted = members.sortedWith(::compareChapters)
            val dir = sorted.first().parentDir?.takeIf { it.isNotBlank() }
            val title = displayTitle(sorted)
            AudiobookBook(
                key = key,
                title = title,
                dir = dir,
                chapters = sorted.mapIndexed { index, track ->
                    AudiobookChapter(
                        trackId = track.id,
                        title = chapterTitle(track),
                        trackNumber = track.trackNumber?.takeIf { it > 0 },
                        fileName = track.filePath.substringAfterLast('/'),
                        durationMs = track.durationMs,
                        position = index,
                    )
                },
            )
        }.sortedWith(compareBy({ it.dir.orEmpty() }, { it.title.lowercase(Locale.ROOT) }))
    }

    /** 单曲所属书的稳定键；与 [buildBooks] 的分组键完全一致，供播放层写按书进度。 */
    fun bookKey(track: MusicData): String = bookKeyOf(track.toTrack())

    fun bookKeyOf(track: AudiobookTrack): String {
        val dir = track.parentDir.orEmpty().trim().trimEnd('/')
        val normalized = normalizeBookTitle(track.title)
        val name = when {
            normalized.isNotEmpty() -> normalized
            dir.isNotEmpty() -> dir.substringAfterLast('/')
            else -> track.title.trim()
        }
        return "$dir|${name.lowercase(Locale.ROOT)}"
    }

    fun bookKey(book: AudiobookBook): String = book.key

    /**
     * 剥掉章节标记，得到书名候选。
     *
     * 反复剥离直到不再变化，最后去掉首尾标点与空白；全部被剥掉时返回空串，
     * 由调用方用目录名 / 原标题兜底。
     */
    fun normalizeBookTitle(raw: String): String {
        var text = raw.trim()
        while (true) {
            val next = text
                .replace(CN_CHAPTER, " ")
                .replace(EN_CHAPTER, " ")
                .replace(PAREN_NUMBER, " ")
                .replace(LEADING_INDEX, "")
                .trim()
            if (next == text) break
            text = next
        }
        return text.trim(*PUNCTUATION).trim()
    }

    /** 章节序号：`第3章` → 3、`Chapter 12` → 12、`01 -` → 1；无标记返回 null。 */
    fun chapterNumber(title: String): Int? {
        val match = CHAPTER_NUMBER.find(title) ?: return null
        val raw = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: return null
        return parseNumber(raw)
    }

    /** 章节显示名：剥掉标记后的标题；为空时退回文件名（去扩展名），再退回原标题。 */
    fun chapterTitle(track: AudiobookTrack): String {
        val normalized = normalizeBookTitle(track.title)
        if (normalized.isNotEmpty()) return normalized
        val fileName = track.filePath.substringAfterLast('/')
        val base = fileName.substringBeforeLast('.')
        return base.ifBlank { track.title }
    }

    /** 阿拉伯 / 中文数字解析；无法解析返回 null。 */
    fun parseNumber(raw: String): Int? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val arabic = text.toIntOrNull()
        if (arabic != null) return arabic
        return parseChineseNumber(text)
    }

    private fun displayTitle(members: List<AudiobookTrack>): String {
        val first = members.first()
        val normalized = normalizeBookTitle(first.title)
        if (normalized.isNotEmpty()) return normalized
        val dirName = first.parentDir?.trim()?.trimEnd('/')?.substringAfterLast('/').orEmpty()
        if (dirName.isNotBlank()) return dirName
        return first.title.trim().ifBlank { first.filePath.substringAfterLast('/') }
    }

    /** 章节排序：有效 trackNumber 优先，其次文件名数字自然序，最后标题。 */
    private fun compareChapters(a: AudiobookTrack, b: AudiobookTrack): Int {
        val trackA = a.trackNumber?.takeIf { it > 0 }
        val trackB = b.trackNumber?.takeIf { it > 0 }
        if (trackA != null || trackB != null) {
            when {
                trackA == null -> return 1
                trackB == null -> return -1
                trackA != trackB -> return trackA.compareTo(trackB)
            }
        }
        val nameA = a.filePath.substringAfterLast('/')
        val nameB = b.filePath.substringAfterLast('/')
        val natural = naturalCompare(nameA, nameB)
        if (natural != 0) return natural
        return a.title.compareTo(b.title, ignoreCase = true)
    }

    /** 文件名自然序：把连续数字当整数比较，避免 `第10章` 排在 `第2章` 前面。 */
    fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var endA = i
                while (endA < a.length && a[endA].isDigit()) endA++
                var endB = j
                while (endB < b.length && b[endB].isDigit()) endB++
                val numA = a.substring(i, endA).trimStart('0')
                val numB = b.substring(j, endB).trimStart('0')
                if (numA.length != numB.length) return numA.length.compareTo(numB.length)
                val cmp = numA.compareTo(numB)
                if (cmp != 0) return cmp
                i = endA
                j = endB
                continue
            }
            if (ca.lowercaseChar() != cb.lowercaseChar()) {
                return ca.lowercaseChar().compareTo(cb.lowercaseChar())
            }
            i++
            j++
        }
        return (a.length - i).compareTo(b.length - j)
    }

    private fun parseChineseNumber(text: String): Int? {
        val digits = mapOf(
            '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
        )
        val units = mapOf('十' to 10, '百' to 100, '千' to 1000, '万' to 10000)
        if (text.all { it.isDigit() }) return text.toIntOrNull()
        var total = 0
        var current = 0
        var seen = false
        text.forEach { ch ->
            val digit = digits[ch]
            val unit = units[ch]
            when {
                digit != null -> {
                    current = digit
                    seen = true
                }
                unit != null -> {
                    seen = true
                    val base = if (current == 0) 1 else current
                    total += base * unit
                    current = 0
                }
                else -> return null
            }
        }
        if (!seen) return null
        return total + current
    }

    private fun MusicData.toTrack(): AudiobookTrack = AudiobookTrack(
        id = id,
        title = title,
        filePath = filePath,
        durationMs = duration,
        trackNumber = trackNumber,
        parentDir = parentDir,
        isAudiobook = isAudiobook,
    )
}
