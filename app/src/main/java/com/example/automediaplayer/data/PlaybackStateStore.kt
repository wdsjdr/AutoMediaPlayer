package com.example.automediaplayer.data

import android.content.Context
import com.example.automediaplayer.model.PlayMode

/**
 * 可持久化的播放状态快照。
 *
 * [songId] 为 MediaStore 的音频 id；媒体库为空 / 尚未选择歌曲时为 null。
 * [savedAt] 仅用于记录保存时间，恢复流程不做时效淘汰。
 */
data class PlaybackSnapshot(
    val songId: Long?,
    val positionMs: Long,
    val playMode: PlayMode,
    val sortMode: SortMode,
    val savedAt: Long,
)

/**
 * 快照的字符串编解码，纯 Kotlin 实现（不依赖 org.json / Android 框架），
 * 便于在本地单元测试里做 round-trip 与损坏数据测试。
 *
 * 格式：`v1|songId|positionMs|playMode|sortMode|savedAt`
 * 字段均为数字或枚举名，不含分隔符；songId 为空串表示未选择歌曲。
 */
object SnapshotCodec {

    private const val PREFIX = "v1"
    private const val SEPARATOR = '|'
    private const val FIELD_COUNT = 6

    fun encode(snapshot: PlaybackSnapshot): String = buildString {
        append(PREFIX)
        append(SEPARATOR)
        append(snapshot.songId?.toString().orEmpty())
        append(SEPARATOR)
        append(snapshot.positionMs.coerceAtLeast(0L))
        append(SEPARATOR)
        append(snapshot.playMode.name)
        append(SEPARATOR)
        append(snapshot.sortMode.name)
        append(SEPARATOR)
        append(snapshot.savedAt.coerceAtLeast(0L))
    }

    /**
     * 解析失败（空串、格式损坏、字段缺失、版本不符）返回 null；
     * 单个字段非法时退化为安全默认值，避免一次异常数据就永久丢失恢复能力。
     */
    fun decode(raw: String?): PlaybackSnapshot? {
        if (raw.isNullOrBlank()) return null
        val partList = raw.split(SEPARATOR)
        if (partList.size != FIELD_COUNT) return null
        if (partList[0] != PREFIX) return null

        val positionMs = partList[2].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val savedAt = partList[5].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        return PlaybackSnapshot(
            songId = partList[1].toLongOrNull(),
            positionMs = positionMs,
            playMode = playModeOf(partList[3]),
            sortMode = sortModeOf(partList[4]),
            savedAt = savedAt,
        )
    }

    fun playModeOf(raw: String?): PlayMode {
        val key = raw?.trim().orEmpty()
        return PlayMode.entries.firstOrNull { it.name == key } ?: PlayMode.LOOP_ALL
    }

    fun sortModeOf(raw: String?): SortMode {
        val key = raw?.trim().orEmpty()
        return SortMode.entries.firstOrNull { it.name == key } ?: SortMode.RECENT
    }
}

/**
 * 恢复目标计算：按 id 找回歌曲下标；歌曲已被删除时回退到第一首（0），
 * 队列为空返回 -1（调用方不应继续恢复）。
 */
object PlaybackRestore {

    fun resolveIndex(songId: Long?, queueIds: List<Long>): Int {
        if (queueIds.isEmpty()) return -1
        val id = songId ?: return 0
        val index = queueIds.indexOf(id)
        return if (index >= 0) index else 0
    }

    /**
     * 只有保存的歌曲仍存在时才沿用进度；歌曲被删除 / 从未选择时回到 0ms，
     * 避免把旧进度错误地应用到回退后的第一首。
     */
    fun resolvePosition(songId: Long?, positionMs: Long, queueIds: List<Long>): Long {
        if (queueIds.isEmpty()) return 0L
        val id = songId ?: return 0L
        return if (queueIds.contains(id)) positionMs.coerceAtLeast(0L) else 0L
    }
}

/**
 * SharedPreferences 持久化：单 key 存一份快照。
 *
 * 写入全部走 [mutate] 的读-改-写，保证「播放进度」与「排序模式」两个写入方
 * （Service / Controller 与 Activity）不会互相覆盖对方字段。
 * Access 加进程级锁，兼容多实例（Service 与 Activity 各持一个 store）。
 */
class PlaybackStateStore(
    context: Context,
    prefsName: String = PREFS_NAME,
) {

    private val prefs = context.applicationContext
        .getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    fun load(): PlaybackSnapshot? = SnapshotCodec.decode(
        runCatching { prefs.getString(KEY_SNAPSHOT, null) }.getOrNull(),
    )

    /** 启动时读取排序模式；无有效快照时退回 [SortMode.RECENT]。 */
    fun loadSortMode(): SortMode = load()?.sortMode ?: SortMode.RECENT

    /** 整体覆盖快照；主要供测试与显式重置使用。 */
    fun save(snapshot: PlaybackSnapshot) {
        mutate { snapshot }
    }

    /**
     * 保存播放进度相关字段，保留已有排序模式。
     * 由 PlaybackController 在播放 / 暂停 / 切歌 / seek / 模式切换时调用。
     */
    fun savePlayback(songId: Long, positionMs: Long, playMode: PlayMode) {
        mutate { current ->
            PlaybackSnapshot(
                songId = songId,
                positionMs = positionMs.coerceAtLeast(0L),
                playMode = playMode,
                sortMode = current?.sortMode ?: SortMode.RECENT,
                savedAt = System.currentTimeMillis(),
            )
        }
    }

    /** 只更新排序模式，不刷新 savedAt（排序不是播放进度）。 */
    fun saveSortMode(sortMode: SortMode) {
        mutate { current ->
            if (current == null) {
                PlaybackSnapshot(
                    songId = null,
                    positionMs = 0L,
                    playMode = PlayMode.LOOP_ALL,
                    sortMode = sortMode,
                    savedAt = 0L,
                )
            } else {
                current.copy(sortMode = sortMode)
            }
        }
    }

    fun clear() {
        synchronized(LOCK) {
            runCatching { prefs.edit().remove(KEY_SNAPSHOT).commit() }
        }
    }

    private fun mutate(block: (PlaybackSnapshot?) -> PlaybackSnapshot?) {
        synchronized(LOCK) {
            // 读写异常（磁盘满 / 数据损坏）时保留旧值，不影响播放。
            runCatching {
                val next = block(load())
                if (next == null) {
                    prefs.edit().remove(KEY_SNAPSHOT).commit()
                } else {
                    prefs.edit()
                        .putString(KEY_SNAPSHOT, SnapshotCodec.encode(next))
                        .commit()
                }
            }
        }
    }

    companion object {
        const val PREFS_NAME = "playback_state"

        private const val KEY_SNAPSHOT = "snapshot"

        /** 进程级锁：Service 与 Activity 可能各持一个 store 实例。 */
        private val LOCK = Any()
    }
}