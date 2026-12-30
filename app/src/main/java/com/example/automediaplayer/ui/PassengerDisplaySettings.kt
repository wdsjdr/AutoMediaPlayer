package com.example.automediaplayer.ui

import android.content.Context

/**
 * 副驾屏展示抑制偏好。
 * 用户点副驾屏的 × 手动关闭后写为 true；只有主屏点「副屏」按钮时才清除。
 * 偏好与 [ThemeSettings] 共用 `ui_settings`。
 */
object PassengerDisplaySettings {

    const val PREFS_NAME = ThemeSettings.PREFS_NAME
    const val KEY_SUPPRESSED = "passenger_display_suppressed"

    fun isSuppressed(context: Context): Boolean {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return runCatching { prefs.getBoolean(KEY_SUPPRESSED, false) }.getOrDefault(false)
    }

    fun setSuppressed(context: Context, suppressed: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SUPPRESSED, suppressed)
            .apply()
    }
}

/**
 * 副屏内部子页面（设置 / 点歌完整主界面）finish 后的返回桥。
 *
 * 仅用于用户主动从 [PassengerDisplayActivity] 跳转到子页面后、子页面正常 finish 的
 * 返回场景：若子页面在独立 task 中关闭后没有自然露出副屏页面，由
 * [PassengerDisplayActivity] 把自身任务带回副屏前台。
 * 绝不用于 Home / 切换其他应用等自动事件。
 */
object PassengerChildReturn {

    @Volatile
    var onChildFinished: ((Int) -> Unit)? = null

    fun notifyChildFinished(displayId: Int) {
        onChildFinished?.invoke(displayId)
    }
}
