package com.example.automediaplayer.ui

import kotlin.math.roundToInt

/**
 * v0.10.0 · 副驾屏纯逻辑：歌姬互动、播放外推、歌词浏览与空态判定。
 *
 * 全部为纯 Kotlin（无 Android 依赖），可在 JVM 单测中直接验证。
 */
object PassengerUiLogic {

    /** 歌姬台词气泡完整停留时长（淡入后计时，毫秒）。 */
    const val BUBBLE_VISIBLE_MS = 2000L

    /** 气泡淡入 / 淡出时长（毫秒）。 */
    const val BUBBLE_FADE_MS = 180L

    /** 歌词浏览停止交互后自动回到当前行的等待时长（毫秒）。 */
    const val AUTO_RETURN_MS = 1500L

    /** 跟随播放切行时的平滑滚动时长（毫秒）。 */
    const val SCROLL_ANIM_MS = 320L

    /** 浏览结束后平滑回中时长（毫秒）。 */
    const val RETURN_ANIM_MS = 360L

    /** 歌词视图刷新周期（毫秒，约 25fps）。 */
    const val TICK_MS = 40L

    /** 歌姬台词条数（mascot_bubble_1..6）。 */
    const val MASCOT_BUBBLE_COUNT = 6

    /** 轻触歌姬时可随机触发的情绪（与 PassengerMascotView.react 约定一致）。 */
    val MASCOT_MOODS: List<String> = listOf("happy", "shy", "surprised")

    /**
     * 一次歌姬轻触互动的结果。
     *
     * @property mood 传给 `PassengerMascotView.react` 的情绪
     * @property bubbleIndex 台词下标（`0 until MASCOT_BUBBLE_COUNT`）
     */
    data class MascotReaction(val mood: String, val bubbleIndex: Int)

    /** 歌词区空态类型（决定显示哪一条占位文案）。 */
    enum class LyricEmptyKind { NONE, NO_SONG, LIVE, LOADING, NO_LYRICS }

    /**
     * 选择下一次轻触互动的情绪与台词，尽量不与上一次重复。
     *
     * [moodRoll] / [bubbleRoll] 可为任意整数（含负数），内部按非负取模映射到有效范围；
     * 若结果与上一次相同，则顺延一格。`prevMood == null` 或 `prevBubbleIndex` 越界时不触发去重。
     */
    fun nextMascotReaction(
        prevMood: String?,
        prevBubbleIndex: Int,
        moodRoll: Int,
        bubbleRoll: Int,
    ): MascotReaction {
        var moodIndex = floorMod(moodRoll, MASCOT_MOODS.size)
        if (prevMood != null && MASCOT_MOODS[moodIndex] == prevMood) {
            moodIndex = (moodIndex + 1) % MASCOT_MOODS.size
        }
        var bubble = floorMod(bubbleRoll, MASCOT_BUBBLE_COUNT)
        if (bubble == prevBubbleIndex) {
            bubble = (bubble + 1) % MASCOT_BUBBLE_COUNT
        }
        return MascotReaction(MASCOT_MOODS[moodIndex], bubble)
    }

    /** 歌姬是否应处于跟唱嘴动状态：正在播放且不在加载中。 */
    fun shouldMascotSing(isPlaying: Boolean, isLoading: Boolean = false): Boolean =
        isPlaying && !isLoading

    /** 把任意台词下标规整到 `0 until MASCOT_BUBBLE_COUNT`（负数也可安全使用）。 */
    fun mascotBubbleResIndex(index: Int): Int = floorMod(index, MASCOT_BUBBLE_COUNT)

    /**
     * 根据播放锚点外推当前播放位置（毫秒）。
     *
     * - 暂停或 `nowElapsed <= anchorElapsed`：返回夹到 `[0, durationMs]` 的锚点位置；
     * - 播放中：`anchorPos + (nowElapsed - anchorElapsed) * speed`，结果永不为负；
     * - `durationMs > 0` 时结果夹到 `durationMs`；`durationMs <= 0` 视为时长未知，不设上限；
     * - `speed` 非有限或 `<= 0` 时按 `1.0` 处理；计算结果溢出/非有限时回退到锚点位置。
     */
    fun extrapolatePosition(
        anchorPos: Long,
        anchorElapsed: Long,
        nowElapsed: Long,
        isPlaying: Boolean,
        speed: Float,
        durationMs: Long,
    ): Long {
        val base = anchorPos.coerceAtLeast(0L)
        if (!isPlaying || nowElapsed <= anchorElapsed) return clampToDuration(base, durationMs)
        val safeSpeed = if (speed.isFinite() && speed > 0f) speed.toDouble() else 1.0
        val raw = base.toDouble() + (nowElapsed - anchorElapsed).toDouble() * safeSpeed
        if (!raw.isFinite()) return clampToDuration(base, durationMs)
        val advanced = raw.coerceIn(0.0, Long.MAX_VALUE.toDouble()).toLong()
        return clampToDuration(advanced, durationMs)
    }

    /**
     * 把浏览偏移（相对当前行，正数 = 更靠后的行）夹到合法范围。
     *
     * `lineCount <= 0` 时返回 0；[currentIndex] 会先夹到 `0 until lineCount`。
     */
    fun clampBrowseOffset(offset: Int, currentIndex: Int, lineCount: Int): Int {
        if (lineCount <= 0) return 0
        val current = currentIndex.coerceIn(0, lineCount - 1)
        return offset.coerceIn(-current, lineCount - 1 - current)
    }

    /**
     * 计算聚焦行绝对下标：`currentIndex + offset` 夹到 `0 until lineCount`。
     *
     * `lineCount <= 0` 返回 -1（无行可聚焦）。
     */
    fun focusIndex(currentIndex: Int, browseOffset: Int, lineCount: Int): Int {
        if (lineCount <= 0) return -1
        val raw = currentIndex.toLong() + browseOffset.toLong()
        return raw.coerceIn(0L, (lineCount - 1).toLong()).toInt()
    }

    /**
     * 是否已到自动回中时机：正在浏览、未在拖动，且距上次交互已达到 [timeoutMs]。
     *
     * 时钟回拨（`nowMs < lastInteractionMs`）时返回 false，避免误触发。
     */
    fun shouldAutoReturn(
        browsing: Boolean,
        isDragging: Boolean,
        lastInteractionMs: Long,
        nowMs: Long,
        timeoutMs: Long = AUTO_RETURN_MS,
    ): Boolean {
        if (!browsing || isDragging) return false
        if (nowMs < lastInteractionMs) return false
        val elapsed = nowMs - lastInteractionMs
        // 极端负的 lastInteractionMs 会让减法溢出为负；按已超时处理更符合直觉。
        if (elapsed < 0L) return true
        return elapsed >= timeoutMs.coerceAtLeast(0L)
    }

    /**
     * 把垂直拖动距离换算成聚焦行步数：上拖（`totalDyPx < 0`）为正，四舍五入。
     *
     * `stepPx <= 0`、非有限值或非有限拖动距离一律返回 0。
     */
    fun dragSteps(totalDyPx: Float, stepPx: Float): Int {
        if (!totalDyPx.isFinite() || !stepPx.isFinite() || stepPx <= 0f) return 0
        val steps = (-(totalDyPx / stepPx)).roundToInt()
        return steps
    }

    /**
     * 歌词区空态判定，优先级：无歌 → 直播 → 有歌词 → 加载中 → 无歌词。
     *
     * 有歌词时返回 [LyricEmptyKind.NONE]（正常绘制歌词，不显示占位）。
     */
    fun lyricEmptyKind(
        hasSong: Boolean,
        isLive: Boolean,
        isLoading: Boolean,
        hasLyrics: Boolean,
    ): LyricEmptyKind = when {
        !hasSong -> LyricEmptyKind.NO_SONG
        isLive -> LyricEmptyKind.LIVE
        hasLyrics -> LyricEmptyKind.NONE
        isLoading -> LyricEmptyKind.LOADING
        else -> LyricEmptyKind.NO_LYRICS
    }

    private fun clampToDuration(value: Long, durationMs: Long): Long {
        val nonNegative = value.coerceAtLeast(0L)
        return if (durationMs > 0L) nonNegative.coerceAtMost(durationMs) else nonNegative
    }

    private fun floorMod(value: Int, modulus: Int): Int {
        val mod = value % modulus
        return if (mod < 0) mod + modulus else mod
    }
}
