package com.example.automediaplayer.playback

import com.example.automediaplayer.model.PlayMode
import kotlin.random.Random

/**
 * 播放队列游标计算，纯函数，便于单元测试。
 *
 * - SEQUENCE：走到末尾/开头返回 -1，表示停止。
 * - LOOP_ALL：首尾环绕。
 * - SHUFFLE：随机且不等于当前下标（size > 1）。
 */
object QueueNavigator {

    fun nextIndex(
        current: Int,
        size: Int,
        mode: PlayMode,
        random: Random = Random.Default,
    ): Int {
        if (size <= 0) return -1
        val safeCurrent = current.coerceIn(0, size - 1)
        return when (mode) {
            PlayMode.SEQUENCE -> if (safeCurrent + 1 < size) safeCurrent + 1 else -1
            PlayMode.LOOP_ALL -> (safeCurrent + 1) % size
            PlayMode.SHUFFLE -> randomIndex(safeCurrent, size, random)
            // 单曲循环只影响「自然播完」；手动切歌仍走到相邻曲目（可环绕）。
            PlayMode.REPEAT_ONE -> (safeCurrent + 1) % size
        }
    }

    fun previousIndex(
        current: Int,
        size: Int,
        mode: PlayMode,
        random: Random = Random.Default,
    ): Int {
        if (size <= 0) return -1
        val safeCurrent = current.coerceIn(0, size - 1)
        return when (mode) {
            PlayMode.SEQUENCE -> if (safeCurrent - 1 >= 0) safeCurrent - 1 else -1
            PlayMode.LOOP_ALL -> (safeCurrent - 1 + size) % size
            PlayMode.SHUFFLE -> randomIndex(safeCurrent, size, random)
            // 单曲循环下手动上一首同样环绕到相邻曲目。
            PlayMode.REPEAT_ONE -> (safeCurrent - 1 + size) % size
        }
    }

    private fun randomIndex(current: Int, size: Int, random: Random): Int {
        if (size <= 1) return if (size == 1) 0 else -1
        var candidate = random.nextInt(size)
        while (candidate == current) {
            candidate = random.nextInt(size)
        }
        return candidate
    }
}