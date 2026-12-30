package com.example.automediaplayer.playback

import android.graphics.Bitmap
import com.example.automediaplayer.model.MusicData
import com.example.automediaplayer.model.PlayMode

/**
 * 播放器对外暴露的不可变状态。
 *
 * UI 只读取该状态，不直接触碰 MediaPlayer。
 */
data class PlaybackState(
    val queue: List<MusicData> = emptyList(),
    val currentIndex: Int = -1,
    val currentSong: MusicData? = null,
    val isPlaying: Boolean = false,
    val isPrepared: Boolean = false,
    val isLoading: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val mode: PlayMode = PlayMode.LOOP_ALL,
    val error: String? = null,
    /** 坏文件被自动跳过的次数（单调递增，UI 据此去重提示）。 */
    val skipNoticeCount: Int = 0,
    /** 队列中的曲目全部无法播放。 */
    val allBroken: Boolean = false,
    /** 当前曲目内嵌封面（已降采样到可跨 Binder 传输的尺寸）；无封面时为 null。 */
    val albumArt: Bitmap? = null,
    /** P5：最近一次音频焦点事件；UI 映射为提示条文案。 */
    val focusNotice: AudioFocusNotice? = null,
    /** P5：焦点提示计数（单调递增，UI 据此去重，避免重复提示）。 */
    val focusNoticeCount: Int = 0,
    /** v0.9.1 · 当前实际播放速度（音乐恒为 1.0；MediaSession 同步该值）。 */
    val speed: Float = 1f,
    /** v0.9.1 · 本次打开有声书时自动续播的位置（毫秒），无续播时为 0。 */
    val resumeNoticePositionMs: Long = 0L,
    /** v0.9.1 · 续播提示计数（单调递增，UI 据此去重提示）。 */
    val resumeNoticeCount: Int = 0,
    /** v0.9.8 · 当前曲目是网络电台直播：UI 显示「直播」、隐藏进度与倍速，且不落盘断点。 */
    val isLive: Boolean = false,
)