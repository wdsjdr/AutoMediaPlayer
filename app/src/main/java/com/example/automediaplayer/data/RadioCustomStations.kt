package com.example.automediaplayer.data

import android.content.Context
import com.example.automediaplayer.model.RadioStation

/** 用户自建电台（只有台名 + 地址）。 */
data class RadioCustomStation(
    val name: String,
    val url: String,
) {
    /** 转成与内置台同构的 [RadioStation]，id 带 `custom:` 前缀。 */
    fun toRadioStation(): RadioStation = RadioStation(
        id = RadioStation.CUSTOM_ID_PREFIX + url,
        name = name,
        category = CUSTOM_CATEGORY,
        url = url,
    )

    companion object {
        /** 自定义台的分类标记；列表中用「自定义」角标区分。 */
        const val CUSTOM_CATEGORY = "自定义"
    }
}

/**
 * v0.9.8 · 自定义电台的 JSON 编解码（纯 JVM，单测直接覆盖）。
 *
 * 存储格式固定为 `[{"name":"…","url":"…"}]`；坏数据一律回退为空列表，
 * 不让一条手改坏的偏好把整个自定义列表清空。
 */
object RadioCustomCodec {

    fun encode(stations: List<RadioCustomStation>): String {
        val sb = StringBuilder("[")
        stations.forEachIndexed { index, station ->
            if (index > 0) sb.append(',')
            sb.append("{\"name\":").append(quote(station.name))
                .append(",\"url\":").append(quote(station.url)).append('}')
        }
        return sb.append(']').toString()
    }

    fun decode(raw: String?): List<RadioCustomStation> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return emptyList()
        val root = runCatching { MiniJson.parse(text) }.getOrNull() as? List<*> ?: return emptyList()
        val seen = HashSet<String>()
        val result = ArrayList<RadioCustomStation>(root.size)
        for (item in root) {
            val map = item as? Map<*, *> ?: continue
            val name = (map["name"] as? String)?.trim().orEmpty()
            val url = (map["url"] as? String)?.trim().orEmpty()
            if (name.isEmpty()) continue
            val normalized = RadioUrlValidator.validate(url) ?: continue
            if (!seen.add(normalized)) continue
            result.add(RadioCustomStation(name, normalized))
        }
        return result
    }

    private fun quote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        return sb.append('"').toString()
    }
}

/**
 * 自定义电台的持久化：`SharedPreferences("radio_custom")` 里存一段 JSON。
 *
 * 读写在调用线程完成（数据量极小，几十条以内），由 Activity 在点击「添加」时调用。
 */
class RadioCustomStations(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): List<RadioCustomStation> = RadioCustomCodec.decode(prefs.getString(KEY_STATIONS, null))

    /** 新增一条：同名同地址去重；返回去重后的完整列表。 */
    fun add(name: String, url: String): List<RadioCustomStation> {
        val trimmedName = name.trim().ifEmpty { url.trim() }
        val normalized = RadioUrlValidator.validate(url) ?: return load()
        val current = load()
        if (current.any { it.url == normalized }) return current
        val updated = current + RadioCustomStation(trimmedName, normalized)
        save(updated)
        return updated
    }

    fun remove(url: String): List<RadioCustomStation> {
        val updated = load().filterNot { it.url == url }
        save(updated)
        return updated
    }

    private fun save(stations: List<RadioCustomStation>) {
        prefs.edit().putString(KEY_STATIONS, RadioCustomCodec.encode(stations)).apply()
    }

    companion object {
        const val PREFS_NAME = "radio_custom"
        const val KEY_STATIONS = "stations"
    }
}
