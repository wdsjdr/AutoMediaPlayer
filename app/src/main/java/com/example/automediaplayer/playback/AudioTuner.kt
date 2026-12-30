package com.example.automediaplayer.playback

import android.content.Context
import android.content.SharedPreferences
import android.media.audiofx.Equalizer
import android.util.Log

/**
 * 均衡器预设：归一化到 -1..1 的 5 段基准增益。
 *
 * 实际下发时按 [Equalizer.getBandLevelRange] 缩放，并线性插值到设备真实频段数，
 * 因此 5 段 / 10 段设备都不会越界。
 */
enum class EqPreset(val prefValue: String, val bandGains: FloatArray) {
    OFF("off", floatArrayOf(0f, 0f, 0f, 0f, 0f)),
    POP("pop", floatArrayOf(-0.2f, 0.1f, 0.4f, 0.2f, -0.1f)),
    ROCK("rock", floatArrayOf(0.5f, 0.2f, -0.2f, 0.3f, 0.5f)),
    VOCAL("vocal", floatArrayOf(-0.3f, 0.1f, 0.5f, 0.4f, 0f)),
    BASS_BOOST("bass_boost", floatArrayOf(0.8f, 0.5f, 0f, -0.1f, 0f));

    companion object {
        fun fromPref(raw: String?): EqPreset {
            val key = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.prefValue == key } ?: OFF
        }
    }
}

/** 均衡器完整配置：预设 + 低音 / 高音滑杆（-10..+10）。 */
data class EqConfig(
    val preset: EqPreset = EqPreset.OFF,
    val bass: Int = 0,
    val treble: Int = 0,
) {
    val isFlat: Boolean
        get() = preset == EqPreset.OFF && bass == 0 && treble == 0
}

/**
 * `audio_settings` 持久化：设置页写入，播放服务只读。
 *
 * 与 `ui_settings`（主题）和播放快照分开，互不覆盖。
 */
object EqSettings {

    const val PREFS_NAME = "audio_settings"
    const val KEY_PRESET = "eq_preset"
    const val KEY_BASS = "eq_bass"
    const val KEY_TREBLE = "eq_treble"

    const val SLIDER_MIN = -10
    const val SLIDER_MAX = 10
    const val SLIDER_DEFAULT = 0

    /** Service 只关心这三个键的变化。 */
    val KEYS: Set<String> = setOf(KEY_PRESET, KEY_BASS, KEY_TREBLE)

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): EqConfig {
        val prefs = prefs(context)
        val preset = EqPreset.fromPref(
            runCatching { prefs.getString(KEY_PRESET, null) }.getOrNull(),
        )
        val bass = runCatching { prefs.getInt(KEY_BASS, SLIDER_DEFAULT) }
            .getOrDefault(SLIDER_DEFAULT)
            .coerceIn(SLIDER_MIN, SLIDER_MAX)
        val treble = runCatching { prefs.getInt(KEY_TREBLE, SLIDER_DEFAULT) }
            .getOrDefault(SLIDER_DEFAULT)
            .coerceIn(SLIDER_MIN, SLIDER_MAX)
        return EqConfig(preset, bass, treble)
    }

    fun save(context: Context, config: EqConfig) {
        prefs(context).edit()
            .putString(KEY_PRESET, config.preset.prefValue)
            .putInt(KEY_BASS, config.bass.coerceIn(SLIDER_MIN, SLIDER_MAX))
            .putInt(KEY_TREBLE, config.treble.coerceIn(SLIDER_MIN, SLIDER_MAX))
            .apply()
    }

    /** v0.9.4 · 恢复默认（移除落盘值，回落 OFF / 0 / 0）。 */
    fun reset(context: Context) {
        prefs(context).edit()
            .remove(KEY_PRESET)
            .remove(KEY_BASS)
            .remove(KEY_TREBLE)
            .apply()
    }
}

/**
 * 系统均衡器封装：绑定 [MediaPlayer.audioSessionId][android.media.MediaPlayer.getAudioSessionId]，
 * 把预设 / 滑杆映射到设备真实频段。
 *
 * 设备不支持音频效果时只记录并降级（[isAvailable] = false），绝不向播放链路抛异常。
 */
class AudioTuner(private val context: Context) {

    private var equalizer: Equalizer? = null
    private var bandCount = 0
    private var minLevel = 0
    private var maxLevel = 0

    /** 首次 attach 后是否成功；false 表示设备不支持 / 创建失败。 */
    var isAvailable: Boolean = true
        private set

    /**
     * 绑定播放会话。每次重建 MediaPlayer 都要重新调用；旧 Equalizer 先释放。
     *
     * @return 是否成功绑定
     */
    fun attach(sessionId: Int): Boolean {
        release()
        if (sessionId <= 0) {
            isAvailable = false
            Log.w(TAG, "attach skipped: invalid audio session $sessionId")
            return false
        }
        return try {
            val effect = Equalizer(0, sessionId)
            val bands = effect.numberOfBands.toInt()
            if (bands <= 0) {
                runCatching { effect.release() }
                isAvailable = false
                Log.w(TAG, "attach failed: equalizer reports no bands (session=$sessionId)")
                return false
            }
            val range = effect.bandLevelRange
            equalizer = effect
            bandCount = bands
            minLevel = range[0].toInt()
            maxLevel = range[1].toInt()
            isAvailable = true
            Log.i(
                TAG,
                "attached session=$sessionId bands=$bands levelRange=[$minLevel,$maxLevel]",
            )
            apply(EqSettings.load(context))
            true
        } catch (throwable: Throwable) {
            isAvailable = false
            equalizer = null
            bandCount = 0
            Log.w(TAG, "attach failed for session=$sessionId: ${throwable.message}", throwable)
            false
        }
    }

    /** 应用预设 + 滑杆；未绑定会话时静默返回（下次 attach / prepare 会重放）。 */
    fun applyPreset(preset: EqPreset, bass: Int, treble: Int) {
        apply(EqConfig(preset, bass, treble))
    }

    fun apply(config: EqConfig) {
        val effect = equalizer ?: return
        try {
            val span = minOf(-minLevel, maxLevel).coerceAtLeast(0)
            val bassLevel = sliderToLevel(config.bass, span)
            val trebleLevel = sliderToLevel(config.treble, span)
            val applied = IntArray(bandCount)
            for (index in 0 until bandCount) {
                var level = (sampleGain(config.preset.bandGains, index) * span).toInt()
                if (index == 0) level += bassLevel
                if (index == bandCount - 1) level += trebleLevel
                val clamped = level.coerceIn(minLevel, maxLevel)
                effect.setBandLevel(index.toShort(), clamped.toShort())
                applied[index] = clamped
            }
            val active = !config.isFlat
            effect.enabled = active
            Log.i(
                TAG,
                "apply preset=${config.preset.prefValue} bass=${config.bass} " +
                    "treble=${config.treble} enabled=$active levels=${applied.joinToString()}",
            )
        } catch (throwable: Throwable) {
            isAvailable = false
            Log.w(TAG, "apply failed, equalizer disabled: ${throwable.message}", throwable)
            release()
        }
    }

    fun release() {
        equalizer?.let { effect ->
            runCatching { effect.enabled = false }
            runCatching { effect.release() }
        }
        equalizer = null
        bandCount = 0
    }

    /** 把 5 段基准增益线性插值到实际频段位置。 */
    private fun sampleGain(gains: FloatArray, bandIndex: Int): Float {
        if (bandCount <= 1) return gains[gains.size / 2]
        val position = bandIndex.toFloat() / (bandCount - 1) * (gains.size - 1)
        val lower = position.toInt()
        val upper = (lower + 1).coerceAtMost(gains.size - 1)
        val fraction = position - lower
        return gains[lower] + (gains[upper] - gains[lower]) * fraction
    }

    /** 滑杆 -10..+10 映射到 ±满量程，0 保持中位。 */
    private fun sliderToLevel(value: Int, span: Int): Int {
        val clamped = value.coerceIn(EqSettings.SLIDER_MIN, EqSettings.SLIDER_MAX)
        return (clamped / EqSettings.SLIDER_MAX.toFloat() * span).toInt()
    }

    companion object {
        private const val TAG = "AudioTuner"

        /** 探测缓存：设置页据此提示“设备不支持均衡器”。 */
        @Volatile
        private var supportCache: Boolean? = null

        fun isSupported(): Boolean? = supportCache

        /**
         * 用全局输出会话探测一次音频效果能力（只创建 / 释放，不改任何参数）。
         * 部分设备 / 模拟器没有 audiofx 实现时会抛异常，此处同样视为不支持。
         */
        fun probeSupport(context: Context): Boolean {
            supportCache?.let { return it }
            val supported = try {
                val effect = Equalizer(0, 0)
                val bands = effect.numberOfBands.toInt()
                runCatching { effect.release() }
                bands > 0
            } catch (throwable: Throwable) {
                Log.w(TAG, "probe failed: ${throwable.message}", throwable)
                false
            }
            supportCache = supported
            Log.i(TAG, "equalizer supported=$supported")
            return supported
        }
    }
}