package com.example.automediaplayer.util

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * 运行时媒体权限工具。
 *
 * API 33+ 使用 READ_MEDIA_AUDIO；API 32 及以下使用 READ_EXTERNAL_STORAGE（MEmu 为 API 31）。
 */
object PermissionUtils {

    fun audioPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun hasAudioPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            audioPermission(),
        ) == PackageManager.PERMISSION_GRANTED

    /** 跳转到本应用的系统设置页，供“权限被永久拒绝”后手动开启。 */
    fun openAppSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }
}