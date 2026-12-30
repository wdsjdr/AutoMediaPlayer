package com.example.automediaplayer.data

import java.util.Locale

/**
 * v0.9.1 · 有声书识别（纯 Kotlin，便于单元测试）。
 *
 * 判定顺序：
 * 1. 媒体库相对路径（[android.provider.MediaStore.Audio.Media.RELATIVE_PATH]）或绝对路径
 *    命中 `audiobook` / `audio books` / `有声书` / `听书` —— 主判据，用户把文件放在
 *    `Music/Audiobooks/` 这类目录时即可识别，不依赖元数据是否规范；
 * 2. 标题 / 专辑关键字兜底，兼容把单章文件直接丢在音乐根目录的情况。
 *
 * 判定刻意保守：只认明确的“有声书 / 听书 / audiobook”字样，避免把普通音乐误判。
 */
object AudiobookDetector {

    /** 路径关键字：匹配前会去掉空格、下划线、连字符并转小写。 */
    private val PATH_KEYWORDS = listOf(
        "audiobook",
        "audiobooks",
        "audiobooklibrary",
        "有声书",
        "听书",
    )

    /** 元数据（标题 / 专辑）关键字：按原样做忽略大小写的包含匹配。 */
    private val METADATA_KEYWORDS = listOf(
        "audiobook",
        "audio book",
        "有声书",
        "听书",
    )

    /**
     * 综合判定。任意一个路径命中即为有声书；路径不可用时再看标题 / 专辑。
     *
     * @param relativePath `RELATIVE_PATH`，例如 `Music/Audiobooks/`
     * @param filePath `DATA` 绝对路径，部分设备相对路径为空时使用
     */
    fun isAudiobook(
        relativePath: String?,
        filePath: String?,
        title: String?,
        album: String?,
    ): Boolean {
        if (matchesPath(relativePath) || matchesPath(filePath)) return true
        return matchesMetadata(title) || matchesMetadata(album)
    }

    fun matchesPath(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val normalized = normalize(path)
        if (normalized.isEmpty()) return false
        return PATH_KEYWORDS.any { normalized.contains(normalize(it)) }
    }

    fun matchesMetadata(value: String?): Boolean {
        val text = value?.trim().orEmpty()
        if (text.isEmpty()) return false
        val lower = text.lowercase(Locale.ROOT)
        return METADATA_KEYWORDS.any { lower.contains(it) }
    }

    /** 去掉空白 / 下划线 / 连字符并转小写，使 `Audio Books` 与 `audiobooks` 等价。 */
    private fun normalize(raw: String): String = buildString(raw.length) {
        raw.forEach { ch ->
            when {
                ch.isWhitespace() -> Unit
                ch == '_' || ch == '-' -> Unit
                else -> append(ch.lowercaseChar())
            }
        }
    }
}