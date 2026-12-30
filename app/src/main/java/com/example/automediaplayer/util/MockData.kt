package com.example.automediaplayer.util

import android.net.Uri
import com.example.automediaplayer.model.MusicData

/**
 * 骨架阶段使用的演示数据。后续由 MediaStore 扫描结果替换。
 */
object MockData {

    fun songs(): List<MusicData> = listOf(
        track(1, "夜航星", "陈墨", "夜航", 252_000),
        track(2, "城市漫游", "林岸", "城市日记", 218_000),
        track(3, "晚风电台", "苏晚", "晚风", 236_000),
        track(4, "高速公路", "北屿", "公路电影", 274_000),
        track(5, "雨落车窗", "陈墨", "夜航", 198_000),
        track(6, "星河入梦", "白露", "星河", 305_000),
        track(7, "落日飞车", "北屿", "公路电影", 241_000),
        track(8, "霓虹街角", "林岸", "城市日记", 226_000),
        track(9, "清晨出发", "苏晚", "晚风", 189_000),
        track(10, "山海之间", "白露", "星河", 267_000),
        track(11, "静默宇宙", "陈墨", "夜航", 288_000),
        track(12, "归途", "林岸", "城市日记", 214_000),
    )

    private fun track(
        id: Long,
        title: String,
        artist: String,
        album: String,
        duration: Long,
    ): MusicData = MusicData(
        id = id,
        title = title,
        artist = artist,
        album = album,
        duration = duration,
        uri = Uri.parse("content://media/external/audio/media/$id"),
        filePath = "/storage/emulated/0/Music/demo_$id.mp3",
    )
}