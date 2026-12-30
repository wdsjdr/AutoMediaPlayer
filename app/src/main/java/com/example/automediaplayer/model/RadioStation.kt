package com.example.automediaplayer.model

import android.net.Uri

/**
 * v0.9.8 · 网络电台。
 *
 * 直播间只用一组稳定字段驱动 UI 与播放器：
 * - [id] 与 [name] 来自内置清单（若提供）或用户自定义；
 * - [category] 既用于列表副标题，也用于分类检索（交通 / 音乐 / 新闻 …）；
 * - [url] 为 `http` / `https` 直播流地址。
 *
 * 电台不是本地文件：不会进入 MediaStore，也不参与本地曲目排序。
 */
data class RadioStation(
    val id: String,
    val name: String,
    val category: String,
    val url: String,
) {

    /** 转成播放队列中的一条「直播曲目」；duration 固定 0，播放器据此进入直播分支。 */
    fun toMusicData(): MusicData = MusicData(
        id = stableNumericId(id),
        title = name,
        // 艺术家留空：UI / 通知按 isLive 显示本地化的「网络电台」，避免把中文写进数据层。
        artist = "",
        album = category,
        duration = 0L,
        uri = Uri.parse(url),
        filePath = url,
        isLive = true,
    )

    companion object {
        /** 自定义电台的 id 前缀，用于和内置清单区分。 */
        const val CUSTOM_ID_PREFIX = "custom:"

        /**
         * 稳定且不与 MediaStore 冲突的负数 id。
         *
         * MediaStore 的 `_ID` 恒为正数，这里统一映射到负数区间，
         * 切换队列（本地歌曲 ↔ 电台）时不会出现同 id 的两条不同曲目。
         */
        fun stableNumericId(seed: String): Long {
            val hash = seed.hashCode().toLong() and 0xFFFF_FFFFL
            return -(hash + 1L)
        }
    }
}
