package com.example.automediaplayer.model

import androidx.annotation.StringRes
import com.example.automediaplayer.R

/**
 * 播放模式：顺序播放、列表循环、随机播放、单曲循环。
 *
 * 只暴露字符串资源 id，界面按当前 Locale 解析，切换语言后即时生效。
 */
enum class PlayMode(@param:StringRes val labelRes: Int) {
    SEQUENCE(R.string.play_mode_sequence),
    LOOP_ALL(R.string.play_mode_loop_all),
    SHUFFLE(R.string.play_mode_shuffle),
    REPEAT_ONE(R.string.play_mode_repeat_one),
}