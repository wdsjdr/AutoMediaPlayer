package com.example.automediaplayer.playback

/**
 * 与 Android 无关的音频焦点持有状态机（纯 JVM 可测）。
 *
 * 为什么需要它：
 * - LOSS_TRANSIENT 之后虽然旧实现里 `holdingFocus` 仍为 true，但重新启动播放前
 *   必须真正向系统复核 / 重申焦点；否则过渡性 GAIN 会让播放器先出声，
 *   紧接着又被第二个 LOSS_TRANSIENT / LOSS 暂停（真车“通话结束后自动播放没多久又暂停”）。
 * - 因此 LOSS_TRANSIENT 置 [transientLost]；此期间 [request] 不得因 [holdingFocus]
 *   为 true 直接返回成功，必须再次调用底层 [requester]。
 * - [verifyOnGain] 专用于 GAIN 自动恢复前：先清空本地持有标记，再真实申请一次，
 *   只有底层返回 true（GRANTED）才允许恢复播放。
 */
class FocusSession(private val requester: () -> Boolean) {

    /** 底层最近一次申请是否成功（GRANTED）。 */
    var holdingFocus: Boolean = false
        private set

    /** 是否处于 LOSS_TRANSIENT 的临时失焦窗口内。 */
    var transientLost: Boolean = false
        private set

    /** 真正持有焦点：申请成功且不处于临时失焦窗口。 */
    fun hasFocus(): Boolean = holdingFocus && !transientLost

    /**
     * 申请焦点。
     *
     * 已真正持有时直接返回 true；临时失焦期间即使 [holdingFocus] 仍为 true，
     * 也必须重新向底层申请。
     */
    fun request(): Boolean {
        if (holdingFocus && !transientLost) return true
        return performRequest()
    }

    /**
     * GAIN 自动恢复前的强制复核：先清空本地持有标记，再真实申请一次。
     *
     * @return true 表示系统重新授予焦点，false 表示被拒绝 / 失败。
     */
    fun verifyOnGain(): Boolean {
        holdingFocus = false
        transientLost = false
        return performRequest()
    }

    private fun performRequest(): Boolean {
        val granted = runCatching(requester).getOrDefault(false)
        holdingFocus = granted
        if (granted) transientLost = false
        return granted
    }

    /** 收到 LOSS_TRANSIENT：进入临时失焦窗口。 */
    fun onTransientLoss() {
        transientLost = true
    }

    /** 收到 GAIN：临时失焦窗口结束（恢复前仍需 [verifyOnGain] 真实复核）。 */
    fun onGain() {
        transientLost = false
    }

    /** 收到永久 LOSS：本地不再视为持有焦点。 */
    fun onPermanentLoss() {
        holdingFocus = false
        transientLost = false
    }

    /** 主动放弃焦点。 */
    fun abandon() {
        holdingFocus = false
        transientLost = false
    }
}

/**
 * GAIN 恢复后的延迟稳定性复核判定（纯 JVM 可测、幂等）：
 * 仅当仍在播放且焦点未真正持有时才应暂停，正常持续播放不会被误暂停。
 */
object ResumeStabilityGuard {
    fun shouldPause(isPlaying: Boolean, holdingFocus: Boolean, transientLost: Boolean): Boolean =
        isPlaying && !(holdingFocus && !transientLost)
}
