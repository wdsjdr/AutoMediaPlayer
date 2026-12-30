package com.example.automediaplayer.data

import com.example.automediaplayer.model.RadioStation

/**
 * v0.9.8 · 电台检索（纯 JVM）。
 *
 * 复用 v0.9.6 的 [PinyinMatcher]：台名支持中文子串、全拼、首字母；
 * 分类（交通 / 音乐 / 新闻 …）只做原文包含——用户通常直接敲中文分类。
 *
 * 词典尚未预热（`dict == null`）时退化为原文包含，不会把结果筛空。
 */
object RadioQuery {

    fun matches(station: RadioStation, query: String, dict: PinyinDictionary? = null): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        if (station.name.contains(q, ignoreCase = true)) return true
        if (station.category.contains(q, ignoreCase = true)) return true
        if (dict == null) return false
        return PinyinMatcher.matches(station.name, q, dict)
    }

    fun filter(
        stations: List<RadioStation>,
        query: String,
        dict: PinyinDictionary? = null,
    ): List<RadioStation> {
        val q = query.trim()
        if (q.isEmpty()) return stations
        return stations.filter { matches(it, q, dict) }
    }
}
