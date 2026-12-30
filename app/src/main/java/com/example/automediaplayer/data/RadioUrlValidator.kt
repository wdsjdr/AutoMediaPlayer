package com.example.automediaplayer.data

/**
 * v0.9.8 · 电台地址校验（纯 JVM）。
 *
 * 只接受 `http://` / `https://`：国内直播流仍大量使用明文 http，
 * 因此 App 侧必须允许 cleartext；`ftp`、`javascript:`、空串、含空白的输入一律拒绝。
 */
object RadioUrlValidator {

    fun validate(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.any { it.isWhitespace() }) return null
        val lower = trimmed.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val hostPart = trimmed.substringAfter("://", "")
        if (hostPart.isBlank() || hostPart.startsWith("/")) return null
        return trimmed
    }

    fun isValid(raw: String?): Boolean = validate(raw) != null
}
