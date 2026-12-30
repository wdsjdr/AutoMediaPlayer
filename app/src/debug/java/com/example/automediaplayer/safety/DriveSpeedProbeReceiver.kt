package com.example.automediaplayer.safety

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.automediaplayer.ui.ThemeSettings

/**
 * v0.9.0 · 安全：仅 debug 构建注册的 adb 演示入口。
 *
 * 用法：
 * ```
 * adb shell am broadcast -a com.example.automediaplayer.DEBUG_SPEED --ef kmh 30
 * adb shell am broadcast -a com.example.automediaplayer.DEBUG_SPEED --ef kmh -1   # 清除，回退 GPS
 * ```
 *
 * 写入 `ui_settings.drive_demo_speed_kmh`，[MockDriveSpeedSource] 每秒读取一次，
 * 因此不需要重启 App 或额外唤醒 Service。
 */
class DriveSpeedProbeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != ACTION_DEBUG_SPEED) return
        val kmh = intent.getFloatExtra(EXTRA_KMH, -1f)
        val prefs = context.applicationContext
            .getSharedPreferences(ThemeSettings.PREFS_NAME, Context.MODE_PRIVATE)
        if (kmh < 0f) {
            prefs.edit().remove(DriveSpeedSource.KEY_DEMO_SPEED_KMH).apply()
            Log.i(TAG, "debug speed cleared, fallback to GPS")
        } else {
            prefs.edit().putFloat(DriveSpeedSource.KEY_DEMO_SPEED_KMH, kmh).apply()
            Log.i(TAG, "debug speed=$kmh km/h")
        }
    }

    companion object {
        const val ACTION_DEBUG_SPEED = "com.example.automediaplayer.DEBUG_SPEED"
        const val EXTRA_KMH = "kmh"
        private const val TAG = "DriveSpeedProbe"
    }
}