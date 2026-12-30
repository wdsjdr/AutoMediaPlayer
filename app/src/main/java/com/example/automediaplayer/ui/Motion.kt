package com.example.automediaplayer.ui

import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.RecyclerView

/**
 * v0.8.0 · UI — 全应用统一的动效入口。
 *
 * 原则（车机优先）：
 *  - 只有 decelerate，没有 bounce / elastic / overshoot；
 *  - 面板切换 220ms、淡出 160ms，位移上限 12dp；
 *  - 任何动画都只是 opacity + translation，不改布局尺寸，掉帧时也不会错位。
 */
object Motion {

    const val DURATION_MS = 220L
    const val FADE_MS = 160L
    const val SHIFT_DP = 12f

    private val decelerate = DecelerateInterpolator(1.6f)

    private fun dp(view: View, value: Float): Float =
        value * view.resources.displayMetrics.density

    /** 入场：淡入 + 12dp 上移。重复调用会先取消上一次动画。 */
    fun enter(view: View, delayMs: Long = 0L) {
        view.animate().cancel()
        view.alpha = 0f
        view.translationY = dp(view, SHIFT_DP)
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(DURATION_MS)
            .setStartDelay(delayMs)
            .setInterpolator(decelerate)
            .start()
    }

    /**
     * 面板切换：旧面板立即收起，新面板走 [enter]。
     *
     * 不给旧面板做淡出动画——ViewPropertyAnimator 在 cancel() 时仍会触发
     * withEndAction，连续快速切换页签会把已经重新显示的面板再次隐藏。
     */
    fun switchTo(outgoing: View?, incoming: View) {
        outgoing?.animate()?.cancel()
        outgoing?.visibility = View.GONE
        incoming.animate().cancel()
        incoming.visibility = View.VISIBLE
        enter(incoming)
    }

    /** 封面 / 位图换帧：原地淡入，不位移。 */
    fun crossFade(view: View) {
        view.animate().cancel()
        view.alpha = 0f
        view.animate()
            .alpha(1f)
            .setDuration(DURATION_MS)
            .setInterpolator(decelerate)
            .start()
    }

    /** 列表变化：统一 220ms 进出场，关闭 change 动画避免选中态闪烁。 */
    fun listAnimator(): RecyclerView.ItemAnimator = DefaultItemAnimator().apply {
        addDuration = DURATION_MS
        removeDuration = FADE_MS
        moveDuration = DURATION_MS
        changeDuration = 0L
        supportsChangeAnimations = false
    }
}