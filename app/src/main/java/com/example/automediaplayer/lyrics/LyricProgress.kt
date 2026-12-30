package com.example.automediaplayer.lyrics

/**
 * 歌词可见窗口（闭区间下标）。
 *
 * @property currentIndex 生效的当前行下标（已夹到 `0..lines.lastIndex`）
 * @property fromIndex 可见窗口起始下标（含）
 * @property toIndex 可见窗口结束下标（含）
 */
data class LyricWindow(val currentIndex: Int, val fromIndex: Int, val toIndex: Int)

/**
 * 歌词行内进度与可见窗口的纯计算工具（纯 Kotlin，无 Android 依赖）。
 *
 * [lineProgress] 约定：
 * - 返回值始终在 `0f..1f`；`positionMs` 早于行时间返回 `0f`，到达或超过行结束返回 `1f`。
 * - 普通 LRC（[LrcLine.words] 为空）：按 `line.timeMs → 下一行时间` 线性推进；
 *   没有下一行时行结束为 `line.timeMs + fallbackLineMs`。普通 LRC 没有逐字时间，
 *   这里的线性推进只是近似（假设一句在下一句出现前匀速唱完），不会伪造逐字时间。
 * - 增强 LRC（[LrcLine.words] 非空）：按逐字时间推进。
 *   已完成词数占比 + 当前词内的线性插值：当前词结束边界依次取 下一词时间 / 下一行时间（最后一个词）/
 *   词的默认时长 [DEFAULT_WORD_MS]（缺少可用边界时）。早于第一个词时（行前奏）返回 `0f`。
 */
object LyricProgress {

    /** 未提供下一行且未显式指定时的行默认时长（毫秒）。 */
    const val DEFAULT_FALLBACK_LINE_MS = 4_000L

    /** 逐字片段缺少可用结束边界时使用的词默认时长（毫秒）。 */
    const val DEFAULT_WORD_MS = 300L

    /**
     * 计算当前行已播放比例。
     *
     * @param positionMs 当前播放位置（毫秒）
     * @param line 当前行
     * @param nextLineTimeMs 下一行时间；为 null 或不在行时间之后时回退到 [fallbackLineMs]
     * @param fallbackLineMs 无有效下一行时的行默认时长（至少按 1ms 处理）
     */
    fun lineProgress(
        positionMs: Long,
        line: LrcLine,
        nextLineTimeMs: Long?,
        fallbackLineMs: Long = DEFAULT_FALLBACK_LINE_MS,
    ): Float {
        val startMs = line.timeMs
        if (positionMs < startMs) return 0f

        val nextLine = nextLineTimeMs?.takeIf { it > startMs }
        val lineEndMs = nextLine ?: (startMs + fallbackLineMs.coerceAtLeast(1L))
        if (positionMs >= lineEndMs) return 1f

        val words = line.words
        if (words.isEmpty()) {
            val duration = (lineEndMs - startMs).coerceAtLeast(1L)
            return ((positionMs - startMs).toDouble() / duration.toDouble())
                .toFloat()
                .coerceIn(0f, 1f)
        }

        // 当前词：最后一个 timeMs <= positionMs 的片段
        var current = -1
        for (index in words.indices) {
            if (words[index].timeMs <= positionMs) current = index
        }
        if (current < 0) return 0f

        val wordStart = words[current].timeMs
        val nextWordTime = words.getOrNull(current + 1)?.timeMs
        val wordEnd = when {
            nextWordTime != null && nextWordTime > wordStart -> nextWordTime
            current == words.lastIndex && nextLine != null && nextLine > wordStart -> nextLine
            else -> wordStart + DEFAULT_WORD_MS
        }
        val wordDuration = (wordEnd - wordStart).coerceAtLeast(1L)
        val fraction = ((positionMs - wordStart).toDouble() / wordDuration.toDouble())
            .coerceIn(0.0, 1.0)
        return ((current + fraction) / words.size)
            .toFloat()
            .coerceIn(0f, 1f)
    }

    /**
     * 计算以 [currentIndex] 为中心、前后各 [radius] 行的可见窗口（闭区间）。
     *
     * 越界安全：空列表返回 `(-1, -1, -1)`；`currentIndex` 夹到 `0..lines.lastIndex`；
     * 负数 [radius] 按 0 处理；窗口起止夹在列表范围内。
     */
    fun visibleWindow(
        lines: List<LrcLine>,
        currentIndex: Int,
        radius: Int = 2,
    ): LyricWindow {
        if (lines.isEmpty()) return LyricWindow(-1, -1, -1)
        val lastIndex = lines.lastIndex
        val current = currentIndex.coerceIn(0, lastIndex)
        val safeRadius = radius.coerceAtLeast(0)
        val from = (current - safeRadius).coerceAtLeast(0)
        val to = (current + safeRadius).coerceAtMost(lastIndex)
        return LyricWindow(currentIndex = current, fromIndex = from, toIndex = to)
    }
}
