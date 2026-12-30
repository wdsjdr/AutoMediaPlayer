package com.example.automediaplayer.model

import android.net.Uri

/**
 * 歌曲元数据。字段与播放器约定保持一致。
 */
data class MusicData(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val duration: Long,
    val uri: Uri,
    val filePath: String,
    /** v0.9.1：本地有声书（按媒体库相对路径 / 元数据关键字识别）。 */
    val isAudiobook: Boolean = false,
    /** v0.9.5：MediaStore TRACK 序号（0 或缺失时视为无效），用于章节排序。 */
    val trackNumber: Int? = null,
    /** v0.9.5：所在目录（媒体库相对路径，缺失时退回 DATA 的父目录），用于同书归组。 */
    val parentDir: String? = null,
    /** v0.9.8：网络电台直播流（uri 为 http/https 地址，duration 未知、不可 seek）。 */
    val isLive: Boolean = false,
    /** v1.0.0：MediaStore VOLUME_NAME（external_primary / U 盘卷 id），缺失时回退解析 filePath。 */
    val volumeName: String? = null,
)