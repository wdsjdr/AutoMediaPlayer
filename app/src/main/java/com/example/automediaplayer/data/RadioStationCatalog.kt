package com.example.automediaplayer.data

import android.content.Context
import com.example.automediaplayer.model.RadioStation
import java.util.concurrent.atomic.AtomicReference

/**
 * v0.9.8 · 可选的内置电台清单（`assets/radio/radio_stations.json`）。
 *
 * 公开版不随包分发任何真实电台地址：资产缺失时 [load] 直接返回空列表，
 * 界面只展示用户手动添加的自定义电台。如需内置清单，可按
 * `docs/radio_stations.example.json` 的格式自行创建该资产文件。
 *
 * 解析逻辑与 Android 完全解耦：[parse] 是纯函数，单测直接喂 JSON 字符串。
 */
object RadioStationCatalog {

    /** assets 相对路径。 */
    const val ASSET_PATH = "radio/radio_stations.json"

    private val cache = AtomicReference<List<RadioStation>?>(null)

    /** 读取并解析内置清单；失败时返回空列表（UI 退化为「只有自定义电台」）。 */
    fun load(context: Context): List<RadioStation> {
        cache.get()?.let { return it }
        val text = runCatching {
            context.assets.open(ASSET_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return emptyList()
        val stations = runCatching { parse(text) }.getOrDefault(emptyList())
        if (stations.isNotEmpty()) cache.set(stations)
        return stations
    }

    /** 仅用于测试 / 重建缓存：丢弃已解析结果。 */
    fun clearCache() {
        cache.set(null)
    }

    /**
     * 纯解析：坏条目逐条跳过，不因一条脏数据丢掉整份清单。
     *
     * 过滤规则：id / name / category / url 均非空，url 只接受 http(s)，
     * 且 id 首见优先（重复 id 视为同一条）。
     */
    fun parse(json: String): List<RadioStation> {
        val root = runCatching { MiniJson.parse(json) }.getOrNull() as? Map<*, *>
            ?: return emptyList()
        val rawStations = root["stations"] as? List<*> ?: return emptyList()
        val seen = HashSet<String>()
        val stations = ArrayList<RadioStation>(rawStations.size)
        for (raw in rawStations) {
            val map = raw as? Map<*, *> ?: continue
            val id = (map["id"] as? String)?.trim().orEmpty()
            val name = (map["name"] as? String)?.trim().orEmpty()
            val category = (map["category"] as? String)?.trim().orEmpty()
            val url = (map["url"] as? String)?.trim().orEmpty()
            if (id.isEmpty() || name.isEmpty() || category.isEmpty()) continue
            val normalizedUrl = RadioUrlValidator.validate(url) ?: continue
            if (!seen.add(id)) continue
            stations.add(RadioStation(id = id, name = name, category = category, url = normalizedUrl))
        }
        return stations
    }
}
