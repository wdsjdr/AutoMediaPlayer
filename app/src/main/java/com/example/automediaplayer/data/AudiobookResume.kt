package com.example.automediaplayer.data

import android.content.Context
import android.content.SharedPreferences

/**
 * v0.9.1 · 有声书逐本续播位置（纯逻辑部分）。
 *
 * 与 P4 的单条播放快照（[PlaybackStateStore]）不同：这里按歌曲 id 各存一份，
 * 音乐不使用该存储，保证音乐仍是原来的 P4 行为。
 */
object AudiobookResume {

    /**
     * 距结尾不足 3s 视为已听完：续播会立刻跳下一本，不如从头开始。
     *
     * 实测 119857/120000 这类记录（距结尾 0.14s）原本会从最后一点起播后马上切书。
     */
    const val TAIL_THRESHOLD_MS = 3_000L

    /**
     * 恢复位置：无记录 / 记录非法 → 0；记录已到结尾或距结尾不足 [TAIL_THRESHOLD_MS] → 0
     * （重新开始，避免一打开就播完）；其余按曲目时长钳制，防止 MediaPlayer seek 越界。
     */
    fun resumePosition(savedMs: Long, durationMs: Long): Long = when {
        savedMs <= 0L -> 0L
        durationMs <= 0L -> savedMs
        savedMs >= durationMs -> 0L
        savedMs >= durationMs - TAIL_THRESHOLD_MS -> 0L
        else -> savedMs
    }

    /** 只在位置有效时返回保存值，避免把 0 写回去覆盖旧进度。 */
    fun positionToSave(positionMs: Long, durationMs: Long): Long? {
        if (positionMs <= 0L) return null
        if (durationMs > 0L && positionMs >= durationMs) return null
        return positionMs
    }
}

/**
 * `audiobook_positions`：key = 歌曲 id，value = 毫秒位置。
 *
 * 写入全部按 key 增量提交，不会因为并发刷新而互相覆盖。
 */
class AudiobookPositionStore(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(songId: Long): Long = runCatching {
        prefs.getLong(keyOf(songId), 0L)
    }.getOrDefault(0L)

    /** [positionMs] <= 0 时不写入（避免暂停在 0 时覆盖掉真实进度）。 */
    fun save(songId: Long, positionMs: Long) {
        if (positionMs <= 0L) return
        runCatching { prefs.edit().putLong(keyOf(songId), positionMs).apply() }
    }

    fun clear(songId: Long) {
        runCatching { prefs.edit().remove(keyOf(songId)).apply() }
    }

    private fun keyOf(songId: Long): String = songId.toString()

    companion object {
        const val PREFS_NAME = "audiobook_positions"
    }
}