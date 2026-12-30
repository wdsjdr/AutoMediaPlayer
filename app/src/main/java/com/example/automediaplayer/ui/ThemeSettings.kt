package com.example.automediaplayer.ui

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/**
 * 主题偏好：默认暗夜，保留 P4 的视觉基线；浅色 / 跟随系统在设置中切换。
 *
 * [prefValue] 是落盘值（light / dark / system），大小写与空白容错，
 * 非法值回落到 [DARK]，避免历史脏数据让界面进入未定义状态。
 */
enum class ThemeMode(val prefValue: String) {
    LIGHT("light"),
    DARK("dark"),
    SYSTEM("system");

    val nightMode: Int
        get() = when (this) {
            LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            DARK -> AppCompatDelegate.MODE_NIGHT_YES
            SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }

    companion object {
        fun fromPref(raw: String?): ThemeMode {
            val key = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.prefValue == key } ?: DARK
        }
    }
}

/** `ui_settings` 里的 `ui_theme_mode`；与播放状态存储分开，互不影响。 */
object ThemeSettings {

    const val PREFS_NAME = "ui_settings"
    const val KEY_THEME_MODE = "ui_theme_mode"

    fun load(context: Context): ThemeMode {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return ThemeMode.fromPref(
            runCatching { prefs.getString(KEY_THEME_MODE, null) }.getOrNull(),
        )
    }

    fun save(context: Context, mode: ThemeMode) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME_MODE, mode.prefValue)
            .apply()
    }

    /** v0.9.4 · 恢复默认主题（移除落盘值，回落 [ThemeMode.DARK]）。 */
    fun reset(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_THEME_MODE)
            .apply()
    }

    /**
     * 必须在 `super.onCreate` 之前调用：AppCompat 在 attachBaseContext 阶段决定
     * 使用哪套 values-night，过早/过晚都会让首帧闪一下旧主题。
     */
    fun apply(context: Context) {
        AppCompatDelegate.setDefaultNightMode(load(context).nightMode)
    }
}