package com.example.automediaplayer.util

import java.util.Locale

object TimeUtils {

    /** 将毫秒格式化为 m:ss。 */
    fun formatDuration(durationMs: Long): String {
        val totalSeconds = (durationMs / 1000).coerceAtLeast(0)
        return String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60)
    }
}