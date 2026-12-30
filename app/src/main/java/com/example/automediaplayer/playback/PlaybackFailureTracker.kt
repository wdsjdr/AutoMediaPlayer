package com.example.automediaplayer.playback

import com.example.automediaplayer.model.PlayMode
import kotlin.random.Random

/**
 * 播放失败追踪（纯逻辑，便于单元测试）。
 *
 * 职责：
 * - 记录已失败的曲目 id，避免同一坏文件被反复重试。
 * - 统计连续失败次数，作为自动跳转的死循环上限（最多尝试 queue.size 次）。
 * - 计算“下一个未失败”的曲目下标；SEQUENCE 末尾 / 单曲队列返回 -1，表示应当停止。
 */
class PlaybackFailureTracker {

    private val failedIds = mutableSetOf<Long>()

    var consecutiveFailures: Int = 0
        private set

    /** 新队列：清空全部失败状态。 */
    fun reset() {
        failedIds.clear()
        consecutiveFailures = 0
    }

    /** 成功 prepared：只重置连续计数，保留 failedIds 以免同一坏文件被重试。 */
    fun resetConsecutive() {
        consecutiveFailures = 0
    }

    fun markFailed(id: Long): Int {
        failedIds.add(id)
        consecutiveFailures += 1
        return consecutiveFailures
    }

    fun isFailed(id: Long): Boolean = id in failedIds

    fun failedCount(): Int = failedIds.size

    /** 队列中的曲目是否全部失败（用于“队列中的文件均无法播放”提示）。 */
    fun allFailed(queueSize: Int): Boolean = queueSize > 0 && failedIds.size >= queueSize

    /**
     * 是否允许自动跳过：
     * - 用户期望播放（playWhenPrepared）才自动跳过，暂停态不自动出声。
     * - 连续失败次数必须小于队列长度，保证全坏队列最多尝试 queue.size 次。
     */
    fun canAutoSkip(userWantsPlayback: Boolean, queueSize: Int): Boolean =
        userWantsPlayback && queueSize > 0 && consecutiveFailures < queueSize

    /**
     * 从 [current] 出发按 [mode] 找到下一个不在 failedIds 里的曲目。
     * 最多向前探测 [ids].size 次，天然防止 LOOP_ALL / SHUFFLE 无限循环。
     *
     * @return 可播放下标；-1 表示没有可跳转目标（SEQUENCE 末尾、单曲、或全部失败）。
     */
    fun nextPlayableIndex(
        current: Int,
        ids: List<Long>,
        mode: PlayMode,
        random: Random = Random.Default,
    ): Int {
        val size = ids.size
        if (size <= 1) return -1
        var cursor = current.coerceIn(0, size - 1)
        repeat(size) {
            val candidate = QueueNavigator.nextIndex(cursor, size, mode, random)
            if (candidate < 0) return -1
            if (!isFailed(ids[candidate])) return candidate
            cursor = candidate
        }
        return -1
    }
}