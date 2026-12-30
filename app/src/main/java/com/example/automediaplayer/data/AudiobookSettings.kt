package com.example.automediaplayer.data

import android.content.Context
import android.content.SharedPreferences
import com.example.automediaplayer.ui.ThemeSettings

/**
 * v0.9.1 · 有声书倍速（纯逻辑部分）。
 *
 * 车速场景只保留 5 档，避免误触跳到极端倍速；非法值一律回到 1.0×。
 */
object AudiobookSpeed {

    const val DEFAULT = 1f

    val SPEEDS: List<Float> = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

    /** 归一化：不是合法档位时回到 1.0×（读取偏好时用）。 */
    fun normalize(speed: Float): Float {
        if (speed.isNaN() || speed.isInfinite()) return DEFAULT
        return SPEEDS.firstOrNull { kotlin.math.abs(it - speed) < EPSILON } ?: DEFAULT
    }

    /** 循环到下一档；未知值从 1.0× 的下一档开始，保证点击总有反馈。 */
    fun next(current: Float): Float {
        val index = SPEEDS.indexOfFirst { kotlin.math.abs(it - normalize(current)) < EPSILON }
            .coerceAtLeast(0)
        return SPEEDS[(index + 1) % SPEEDS.size]
    }

    /** `1.0×` / `1.25×`：两位小数后去掉末位多余的 0，视觉宽度稳定。 */
    fun label(speed: Float): String {
        val text = String.format(java.util.Locale.US, "%.2f", normalize(speed))
        return (if (text.endsWith("0")) text.dropLast(1) else text) + "×"
    }

    private const val EPSILON = 0.001f
}

/**
 * v0.9.2 · 播放倍速状态（音乐 / 有声书分别记忆）。
 *
 * 纯逻辑，便于单测：当前曲目类型决定使用哪一套档位，切换曲目不会串台。
 * 音频用 [Values.music]（默认 1.0×），有声书用 [Values.audiobook]。
 */
object PlaybackSpeedState {

    data class Values(
        val audiobook: Float = AudiobookSpeed.DEFAULT,
        val music: Float = AudiobookSpeed.DEFAULT,
    )

    /** 当前曲目应使用的倍速。 */
    fun selected(isAudiobook: Boolean, values: Values): Float =
        AudiobookSpeed.normalize(if (isAudiobook) values.audiobook else values.music)

    /** 只更新当前曲目类型对应的那一套档位。 */
    fun withSpeed(isAudiobook: Boolean, values: Values, speed: Float): Values {
        val next = AudiobookSpeed.normalize(speed)
        return if (isAudiobook) values.copy(audiobook = next) else values.copy(music = next)
    }

    /** 循环到下一档，返回更新后的两套档位与本次生效的倍速。 */
    fun cycle(isAudiobook: Boolean, values: Values): Pair<Values, Float> {
        val next = AudiobookSpeed.next(selected(isAudiobook, values))
        return withSpeed(isAudiobook, values, next) to next
    }
}

/**
 * 双套倍速持久化：`ui_settings.audiobook_speed` 与 `ui_settings.music_speed`。
 *
 * 与主题 / 小宠偏好共用同一个偏好文件；保留旧 key 名，升级不清空有声书偏好。
 */
class PlaybackSpeedStore(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(isAudiobook: Boolean): Float = runCatching {
        prefs.getFloat(
            if (isAudiobook) KEY_AUDIOBOOK_SPEED else KEY_MUSIC_SPEED,
            AudiobookSpeed.DEFAULT,
        )
    }.let { AudiobookSpeed.normalize(it.getOrDefault(AudiobookSpeed.DEFAULT)) }

    /** 只写入合法档位；写入失败不影响播放。 */
    fun save(isAudiobook: Boolean, speed: Float) {
        val value = AudiobookSpeed.normalize(speed)
        val key = if (isAudiobook) KEY_AUDIOBOOK_SPEED else KEY_MUSIC_SPEED
        runCatching { prefs.edit().putFloat(key, value).apply() }
    }

    companion object {
        /** 与 [ThemeSettings.PREFS_NAME] 相同：`ui_settings`。 */
        const val PREFS_NAME = ThemeSettings.PREFS_NAME
        const val KEY_AUDIOBOOK_SPEED = "audiobook_speed"
        const val KEY_MUSIC_SPEED = "music_speed"
    }
}

/**
 * 兼容旧调用：等价于 [PlaybackSpeedStore] 的有声书一套。
 *
 * v0.9.1 只有有声书倍速时使用该名字，升级后保留避免旧调用失效。
 */
class AudiobookSpeedStore(context: Context) {

    private val delegate = PlaybackSpeedStore(context)

    fun load(): Float = delegate.load(isAudiobook = true)

    fun save(speed: Float) = delegate.save(isAudiobook = true, speed = speed)

    companion object {
        const val PREFS_NAME = PlaybackSpeedStore.PREFS_NAME
        const val KEY_SPEED = PlaybackSpeedStore.KEY_AUDIOBOOK_SPEED
    }
}