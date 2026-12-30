package com.example.automediaplayer.playback

/**
 * P5：音频焦点事件（与 Android 解耦，便于纯 JVM 单测）。
 *
 * - [GAIN]：重新获得焦点（应恢复音量，必要时自动恢复播放）；
 * - [LOSS]：焦点被永久夺走（通常停止播放 / 放弃焦点并不再自动恢复）；
 * - [LOSS_TRANSIENT]：暂时失去焦点（来电、语音助手等），可恢复；
 * - [LOSS_TRANSIENT_CAN_DUCK]：允许压低音量继续播放；
 * - [DENIED]：申请焦点被拒绝（不应继续占用焦点）。
 */
enum class AudioFocusEvent {
    GAIN,
    LOSS,
    LOSS_TRANSIENT,
    LOSS_TRANSIENT_CAN_DUCK,
    DENIED,
}

/** 需要展示给用户的焦点提示，UI 层负责映射到字符串资源。 */
enum class AudioFocusNotice {
    DENIED,
    LOST,
    TRANSIENT_PAUSED,
    DUCKED,
    RESUMED,
}

/**
 * [AudioFocusPolicy] 的决策结果：告诉控制器做什么，而不是直接操作 MediaPlayer。
 *
 * @param pause 需要暂停播放（音频焦点不再归本应用时总为 true）。
 * @param resume 需要恢复播放（仅在临时失焦后真正 GAIN 且原本在播时为 true）。
 * @param volume 需要设置的音量；null 表示不改变。
 * @param notice 需要提示用户的焦点事件；null 表示不提示。
 * @param abandon 需要放弃音频焦点（所有权丢失时）。
 */
data class AudioFocusOutcome(
    val pause: Boolean = false,
    val resume: Boolean = false,
    val volume: Float? = null,
    val notice: AudioFocusNotice? = null,
    val abandon: Boolean = false,
)

/**
 * 音频焦点的纯决策逻辑。
 *
 * 规则（对应 P5-A）：
 * - [AudioFocusEvent.LOSS]：暂停播放、不可自动恢复、放弃焦点；
 * - [AudioFocusEvent.LOSS_TRANSIENT]：暂停播放并记录 [resumeOnGain]；
 *   暂停中重复收到 LOSS_TRANSIENT 时不得覆盖/清除已有的待恢复意图；
 * - [AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK]：不暂停，仅把音量压到 [DUCK_VOLUME]；
 *   注意：产品语义是压低到 20% 继续播放，不使用 `setWillPauseWhenDucked`；
 * - [AudioFocusEvent.GAIN]：还原音量；仅在原本在播且有待恢复意图时请求恢复播放；
 *   若已在播放（手动恢复 / 重复 GAIN），只恢复音量，绝不重复 resume / 提示 RESUMED；
 * - 任何“暂停 / 丢失 / 拒绝 / 用户暂停”都要把被压低的音量恢复为 [FULL_VOLUME]，
 *   避免状态已清但播放器音量仍停在 0.2 的泄漏。
 *
 * 该类不依赖 Context，也不依赖 Android 类型，可在 `test/` 中直接实例化。
 */
class AudioFocusPolicy {

    /** 临时失焦前是否在播放；GAIN 时决定是否恢复。 */
    var resumeOnGain: Boolean = false
        private set

    /** 永久丢失后阻止任何 GAIN 自动恢复；用户手动播放时由 [onPlaybackStarted] 清除。 */
    var autoResumeBlocked: Boolean = false
        private set

    /** 当前是否处于被压低音量的状态。 */
    var isDucked: Boolean = false
        private set

    private var playingBeforeInterruption: Boolean = false

    /** 新建 MediaPlayer 时应使用的初始音量（duck 中为 0.2，否则 1.0）。 */
    val currentVolume: Float
        get() = if (isDucked) DUCK_VOLUME else FULL_VOLUME

    /**
     * 用户主动暂停 / 停止：清除待恢复意图并复位 duck，
     * 若此前被压低则返回 [FULL_VOLUME] 让控制器立即还原播放器音量。
     */
    fun onUserPause(): AudioFocusOutcome {
        resumeOnGain = false
        playingBeforeInterruption = false
        val restoreVolume = if (isDucked) FULL_VOLUME else null
        isDucked = false
        return AudioFocusOutcome(volume = restoreVolume)
    }

    /**
     * 用户显式播放（手动 resume / playAt / 通知播放）：清除临时失焦留下的待恢复意图，
     * 避免真正 GAIN 到来时再次自动 start 或误提示 RESUMED。
     * `autoResumeBlocked` 仍由 [onPlaybackStarted] 在真正起播后清除。
     */
    fun onUserPlay() {
        resumeOnGain = false
        playingBeforeInterruption = false
    }

    /** 真正开始播放：清除自动恢复阻断标记与残留的临时恢复意图。 */
    fun onPlaybackStarted() {
        autoResumeBlocked = false
        resumeOnGain = false
        playingBeforeInterruption = false
    }

    /** 申请焦点被拒绝：保持暂停提示，清恢复意图并还原被压低的音量。 */
    fun onRequestDenied(): AudioFocusOutcome {
        resumeOnGain = false
        playingBeforeInterruption = false
        autoResumeBlocked = true
        val restoreVolume = if (isDucked) FULL_VOLUME else null
        isDucked = false
        return AudioFocusOutcome(volume = restoreVolume, notice = AudioFocusNotice.DENIED)
    }

    /**
     * GAIN 恢复后的延迟稳定性复核失败（仍在播但焦点未真正持有）：
     * 重新登记待恢复意图，等待下一次真正的 GAIN 再恢复；若已阻断则不建立意图。
     */
    fun onResumeUnstable() {
        if (autoResumeBlocked) {
            resumeOnGain = false
            playingBeforeInterruption = false
        } else {
            playingBeforeInterruption = true
            resumeOnGain = true
        }
    }

    fun onFocusChange(event: AudioFocusEvent, isPlaying: Boolean): AudioFocusOutcome = when (event) {
        AudioFocusEvent.GAIN -> handleGain(isPlaying)
        AudioFocusEvent.LOSS -> handleLoss(isPlaying)
        AudioFocusEvent.LOSS_TRANSIENT -> handleTransientLoss(isPlaying)
        AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK -> handleDuck(isPlaying)
        AudioFocusEvent.DENIED -> onRequestDenied()
    }

    private fun handleGain(isPlaying: Boolean): AudioFocusOutcome {
        val restoreVolume = if (isDucked) FULL_VOLUME else null
        isDucked = false
        // 已在播放时 GAIN 只负责恢复音量并复位残留，不重复恢复播放、不提示 RESUMED。
        val shouldResume = !isPlaying && resumeOnGain && playingBeforeInterruption && !autoResumeBlocked
        resumeOnGain = false
        playingBeforeInterruption = false
        return AudioFocusOutcome(
            resume = shouldResume,
            volume = restoreVolume,
            notice = if (shouldResume) AudioFocusNotice.RESUMED else null,
        )
    }

    private fun handleLoss(isPlaying: Boolean): AudioFocusOutcome {
        playingBeforeInterruption = false
        resumeOnGain = false
        autoResumeBlocked = true
        val restoreVolume = if (isDucked) FULL_VOLUME else null
        isDucked = false
        return AudioFocusOutcome(
            pause = isPlaying,
            volume = restoreVolume,
            notice = AudioFocusNotice.LOST,
            abandon = true,
        )
    }

    private fun handleTransientLoss(isPlaying: Boolean): AudioFocusOutcome {
        if (isPlaying) {
            playingBeforeInterruption = true
            resumeOnGain = true
            return AudioFocusOutcome(
                pause = true,
                notice = AudioFocusNotice.TRANSIENT_PAUSED,
            )
        }
        // 暂停中再次收到 LOSS_TRANSIENT（如通话中的重复失焦回调）：
        // 若已在等待恢复，不得覆盖已有的 resumeOnGain / playingBeforeInterruption。
        if (!(resumeOnGain && playingBeforeInterruption)) {
            resumeOnGain = false
            playingBeforeInterruption = false
        }
        return AudioFocusOutcome()
    }

    private fun handleDuck(isPlaying: Boolean): AudioFocusOutcome {
        if (!isPlaying) return AudioFocusOutcome()
        // 幂等：已处于 duck 状态时不重复下发音量 / 提示。
        if (isDucked) return AudioFocusOutcome()
        isDucked = true
        return AudioFocusOutcome(
            volume = DUCK_VOLUME,
            notice = AudioFocusNotice.DUCKED,
        )
    }

    companion object {
        const val DUCK_VOLUME = 0.2f
        const val FULL_VOLUME = 1.0f
    }
}
