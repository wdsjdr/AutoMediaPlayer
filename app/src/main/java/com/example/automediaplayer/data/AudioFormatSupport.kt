package com.example.automediaplayer.data

import java.util.Locale

/**
 * v1.0.0：音频格式识别（纯 Kotlin，不依赖 Android 类，便于 JVM 单测）。
 *
 * 判定顺序：
 * 1. `video/…` 一律拒绝（避免把视频容器里的音轨当音乐）；
 * 2. MIME 为 `audio/…` 或 [EXTRA_AUDIO_MIME_TYPES] 中列出的非常规音频 MIME → 接受；
 * 3. 否则回退到文件扩展名，命中 [SUPPORTED_EXTENSIONS] 即接受。
 *
 * 这样 MediaStore 返回空 / `application/octet-stream` 等非常规 MIME 但扩展名受支持的
 * 音频（尤其是 U 盘上的文件）也能进入曲库，同时保持既有 `audio/…` 全接受不回归。
 */
object AudioFormatSupport {

    /** 受支持的音频扩展名（小写，不含点）。 */
    val SUPPORTED_EXTENSIONS: Set<String> = setOf(
        // 主流有损 / 无损
        "mp3", "flac", "wav", "wave", "m4a", "m4b", "m4p", "mp4a", "aac",
        "ogg", "oga", "opus", "mka", "wma", "mp2", "m2a",
        // 语音 / 录音
        "amr", "awb", "gsm", "3ga",
        // MIDI 系列
        "mid", "midi", "xmf", "mxmf", "rtttl", "imy", "ota",
        // 其他常见无损 / 容器
        "aif", "aiff", "aifc", "ape", "dsf", "dff",
    )

    /** 非 `audio/…` 前缀但实际承载音频的 MIME（小写）。 */
    val EXTRA_AUDIO_MIME_TYPES: Set<String> = setOf(
        "application/ogg",
        "application/x-ogg",
        "application/flac",
        "application/x-flac",
        "application/x-midi",
        "application/x-ima-adpcm",
        "application/vnd.rn-realmedia",
    )

    /** 扩展名 → 展示标签。 */
    private val EXTENSION_LABELS: Map<String, String> = mapOf(
        "mp3" to "MP3",
        "mp2" to "MP3",
        "m2a" to "MP3",
        "flac" to "FLAC",
        "wav" to "WAV",
        "wave" to "WAV",
        "m4a" to "M4A",
        "m4b" to "M4A",
        "m4p" to "M4A",
        "mp4a" to "M4A",
        "aac" to "AAC",
        "ogg" to "OGG",
        "oga" to "OGG",
        "opus" to "OPUS",
        "amr" to "AMR",
        "awb" to "AMR",
        "mka" to "MKA",
        "wma" to "WMA",
        "mid" to "MIDI",
        "midi" to "MIDI",
        "xmf" to "MIDI",
        "mxmf" to "MIDI",
        "rtttl" to "MIDI",
        "imy" to "MIDI",
        "ota" to "MIDI",
        "aif" to "AIFF",
        "aiff" to "AIFF",
        "aifc" to "AIFF",
        "ape" to "APE",
        "dsf" to "DSD",
        "dff" to "DSD",
        "3ga" to "AMR",
        "gsm" to "GSM",
    )

    private val MIME_LABELS: Map<String, String> = mapOf(
        "audio/mpeg" to "MP3",
        "audio/mp3" to "MP3",
        "audio/mpeg3" to "MP3",
        "audio/x-mpeg" to "MP3",
        "audio/flac" to "FLAC",
        "audio/x-flac" to "FLAC",
        "audio/wav" to "WAV",
        "audio/x-wav" to "WAV",
        "audio/wave" to "WAV",
        "audio/vnd.wave" to "WAV",
        "audio/mp4" to "M4A",
        "audio/m4a" to "M4A",
        "audio/x-m4a" to "M4A",
        "audio/aac" to "AAC",
        "audio/aacp" to "AAC",
        "audio/ogg" to "OGG",
        "application/ogg" to "OGG",
        "audio/opus" to "OPUS",
        "audio/amr" to "AMR",
        "audio/amr-wb" to "AMR",
        "audio/x-matroska" to "MKA",
        "audio/midi" to "MIDI",
        "audio/x-midi" to "MIDI",
        "audio/sp-midi" to "MIDI",
        "audio/imelody" to "MIDI",
        "audio/x-ms-wma" to "WMA",
        "audio/aiff" to "AIFF",
        "audio/x-aiff" to "AIFF",
        "audio/ape" to "APE",
        "audio/dsd" to "DSD",
    )

    private const val UNKNOWN_LABEL = "未知"

    /**
     * 提取小写扩展名（不含点）。忽略 query / fragment 与 `file://` 前缀；无扩展名返回空串。
     */
    fun extensionOf(pathOrName: String?): String {
        val raw = pathOrName?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val cleaned = raw
            .substringBefore('?')
            .substringBefore('#')
            .trimEnd('/')
        val name = cleaned.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return ""
        return name.substring(dot + 1).lowercase(Locale.US)
    }

    /** 归一化 MIME：小写、去参数（`; xxx`）、去空白。 */
    fun normalizeMime(mimeType: String?): String =
        mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()

    /**
     * 是否为受支持的音频。
     *
     * @param mimeType MediaStore 提供的 MIME，可空
     * @param filePath 文件路径或文件名，可空；MIME 不可用 / 非常规时按扩展名兜底
     */
    fun isSupportedAudio(mimeType: String?, filePath: String?): Boolean {
        val mime = normalizeMime(mimeType)
        // 1) 明确非音频的 MIME 直接拒绝：即使文件名扩展名看起来像音频，
        //    也不把视频容器 / 图片 / 文本（含安装盘上的说明文件、镜像元数据）当音乐。
        if (mime.startsWith("video/")) return false
        if (mime.startsWith("image/") || mime.startsWith("text/")) return false
        // 2) 合法 audio/*（或其非常规音频 MIME 白名单）接受；
        //    content:// 且无扩展名时也依赖这里。
        if (mime.startsWith("audio/") && mime.length > "audio/".length) return true
        if (mime in EXTRA_AUDIO_MIME_TYPES) return true
        // 3) 其余 MIME（空 / application/octet-stream 等）回退到扩展名白名单；
        //    未知扩展名 / 无扩展名不接受（除上面 audio/* 与白名单外）。
        val ext = extensionOf(filePath)
        return ext.isNotEmpty() && ext in SUPPORTED_EXTENSIONS
    }

    /** 供日志 / 调试展示的格式标签，如 `MP3`、`FLAC`；无法识别返回 "未知"。 */
    fun formatLabel(mimeType: String?, filePath: String?): String {
        val ext = extensionOf(filePath)
        EXTENSION_LABELS[ext]?.let { return it }
        val mime = normalizeMime(mimeType)
        MIME_LABELS[mime]?.let { return it }
        return UNKNOWN_LABEL
    }
}
