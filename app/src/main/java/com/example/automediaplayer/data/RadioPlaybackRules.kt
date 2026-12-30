package com.example.automediaplayer.data

/**
 * v0.9.8 · 直播与本地文件的播放规则差异（纯函数，供单测与播放器共用）。
 *
 * 直播流没有总时长、不可 seek、倍速无意义，也不应把进度写进断点快照——
 * 否则冷启动会按快照自动联网重新连接电台。
 */
object RadioPlaybackRules {

    /** 直播不允许拖动进度条（时长未知，seek 结果不可预测）。 */
    fun seekSupported(isLive: Boolean): Boolean = !isLive

    /** 直播不写 `PlaybackStateStore` 断点：避免下次启动自动联网。 */
    fun shouldPersistState(isLive: Boolean): Boolean = !isLive

    /** 直播不支持倍速：PlaybackParams 在直播流上会破坏播放或无明显效果。 */
    fun speedSupported(isLive: Boolean): Boolean = !isLive

    /** 直播失败不自动跳到下一台：177 台连跳会瞬间打爆网络与 UI。 */
    fun autoSkipSupported(isLive: Boolean): Boolean = !isLive

    /** 直播的展示时长恒为 0（UI 用「直播」替代时间码）。 */
    fun displayDuration(isLive: Boolean, reportedDurationMs: Long): Long =
        if (isLive) 0L else reportedDurationMs.coerceAtLeast(0L)
}
