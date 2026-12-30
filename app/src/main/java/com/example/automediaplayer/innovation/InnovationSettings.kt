package com.example.automediaplayer.innovation

import android.content.Context
import com.example.automediaplayer.ui.ThemeSettings

/**
 * 创新功能开关（v0.7.0 INN）：与主题共用 `ui_settings`，设置页写入、功能模块读取。
 *
 * v0.9.9 起旧“桌面小宠”已移除，改为“副驾歌姬”（[KEY_MASCOT]，默认开启，仅在副驾屏显示）。
 * [reset] 会顺带清理旧小宠遗留的偏好键（`inn_pet_enabled` / `pet_pos_x_frac` / `pet_pos_y_frac`）。
 */
object InnovationSettings {

    const val KEY_VISUALIZER = "inn_visualizer_enabled"
    /** 副驾歌姬开关，默认开启。 */
    const val KEY_MASCOT = "inn_mascot_enabled"
    /** 无操作自动进入可视化的秒数，默认 15；测试时可用 adb 写入 5。 */
    const val KEY_VISUALIZER_IDLE_SEC = "inn_visualizer_idle_sec"

    /** 旧桌面小宠遗留键：只用于 [reset] 迁移清理，不再读写。 */
    private const val LEGACY_KEY_PET = "inn_pet_enabled"
    private const val LEGACY_KEY_PET_X_FRAC = "pet_pos_x_frac"
    private const val LEGACY_KEY_PET_Y_FRAC = "pet_pos_y_frac"

    fun isVisualizerEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_VISUALIZER, false)

    fun setVisualizerEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_VISUALIZER, enabled).apply()
    }

    /** 副驾歌姬是否启用，默认 true（新用户 / 未设置过时直接开启）。 */
    fun isMascotEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MASCOT, true)

    fun setMascotEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MASCOT, enabled).apply()
    }

    /** v0.9.4 · restore defaults: clear all innovation keys（含旧小宠遗留键）。 */
    fun reset(context: Context) {
        prefs(context).edit()
            .remove(KEY_VISUALIZER)
            .remove(KEY_MASCOT)
            .remove(KEY_VISUALIZER_IDLE_SEC)
            .remove(LEGACY_KEY_PET)
            .remove(LEGACY_KEY_PET_X_FRAC)
            .remove(LEGACY_KEY_PET_Y_FRAC)
            .apply()
    }

    /**
     * 无操作自动进入可视化的超时（毫秒）。
     *
     * 通过 `inn_visualizer_idle_sec` 覆盖，读取时兼容 int / long / string，
     * 便于 `adb shell run-as ... cat > shared_prefs` 之类的现场调试写入。
     */
    fun visualizerIdleMillis(context: Context): Long {
        val raw = prefs(context).all[KEY_VISUALIZER_IDLE_SEC]
        val seconds = when (raw) {
            is Number -> raw.toLong()
            is String -> raw.trim().toLongOrNull()
            else -> null
        } ?: DEFAULT_VISUALIZER_IDLE_SEC
        return seconds.coerceIn(MIN_IDLE_SEC, MAX_IDLE_SEC) * 1_000L
    }

    private const val DEFAULT_VISUALIZER_IDLE_SEC = 15L
    private const val MIN_IDLE_SEC = 3L
    private const val MAX_IDLE_SEC = 3_600L

    private fun prefs(context: Context) = context.applicationContext
        .getSharedPreferences(ThemeSettings.PREFS_NAME, Context.MODE_PRIVATE)
}
