package com.example.automediaplayer.playback

import com.example.automediaplayer.model.PlayMode

/**
 * 播放能力契约。骨架阶段只定义接口，具体实现放到后续迭代的 MusicPlayService。
 */
interface PlaybackContract {
    fun play(index: Int)
    fun pause()
    fun resume()
    fun next()
    fun previous()
    fun seekTo(positionMs: Long)
    fun setMode(mode: PlayMode)
}