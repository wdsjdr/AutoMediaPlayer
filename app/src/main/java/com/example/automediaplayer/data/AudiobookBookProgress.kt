package com.example.automediaplayer.data

import android.content.Context
import android.content.SharedPreferences

/**
 * v0.9.5 · 有声书按「书」保存的断点（纯逻辑部分，便于单元测试）。
 *
 * 编码格式：`chapterTrackId:positionMs`，例如 `4123:84000`。
 * 解码刻意严格：任何缺字段 / 非数字 / 负值都视为坏数据并返回 null，
 * 由调用方回退到旧的单章存储 [AudiobookPositionStore] 或从头播放。
 */
object AudiobookBookProgress {

    /** 距结尾不足 3s 视为已听完，沿用 [AudiobookResume.TAIL_THRESHOLD_MS]。 */
    const val TAIL_THRESHOLD_MS = AudiobookResume.TAIL_THRESHOLD_MS

    data class Entry(val chapterTrackId: Long, val positionMs: Long)

    fun encode(entry: Entry): String = "${entry.chapterTrackId}:${entry.positionMs}"

    fun encode(chapterTrackId: Long, positionMs: Long): String =
        encode(Entry(chapterTrackId, positionMs))

    /** 解码失败返回 null；`0:` 之类缺字段同样视为坏数据。 */
    fun decode(raw: String?): Entry? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val parts = text.split(':')
        if (parts.size != 2) return null
        val trackId = parts[0].trim().toLongOrNull() ?: return null
        val position = parts[1].trim().toLongOrNull() ?: return null
        if (trackId <= 0L || position < 0L) return null
        return Entry(trackId, position)
    }

    /**
     * 续听位置：沿用单章规则——无记录 / 已到结尾 / 距结尾 ≤3s 都回到 0，
     * 其余按时长钳制，防止 seek 越界。
     */
    fun resumePosition(savedMs: Long, durationMs: Long): Long =
        AudiobookResume.resumePosition(savedMs, durationMs)
}

/**
 * `audiobook_book_progress`：key = [AudiobookLibrary.bookKey]，value = `chapterTrackId:positionMs`。
 *
 * 与 `audiobook_positions`（按单章 id 存位置）并存：前者用于书目列表展示与冷启动续听，
 * 后者继续作为单章回退，两者互不覆盖。
 */
class AudiobookBookProgressStore(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(bookKey: String): AudiobookBookProgress.Entry? {
        if (bookKey.isBlank()) return null
        return runCatching { AudiobookBookProgress.decode(prefs.getString(keyOf(bookKey), null)) }
            .getOrNull()
    }

    /** [positionMs] < 0 时按 0 存：进入新章节时需要用 0 明确标记「当前章」。 */
    fun save(bookKey: String, chapterTrackId: Long, positionMs: Long) {
        if (bookKey.isBlank() || chapterTrackId <= 0L) return
        val entry = AudiobookBookProgress.Entry(chapterTrackId, positionMs.coerceAtLeast(0L))
        runCatching {
            prefs.edit()
                .putString(keyOf(bookKey), AudiobookBookProgress.encode(entry))
                .apply()
        }
    }

    fun clear(bookKey: String) {
        if (bookKey.isBlank()) return
        runCatching { prefs.edit().remove(keyOf(bookKey)).apply() }
    }

    private fun keyOf(bookKey: String): String = bookKey

    companion object {
        const val PREFS_NAME = "audiobook_book_progress"
    }
}
