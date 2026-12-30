package com.example.automediaplayer.innovation.scenario

/**
 * 场景自适应播放（创新预留）：根据时间、车速、电量等信号选择播放策略。
 * 本期只定义契约，不提供实现。
 */
interface ScenarioProvider {
    val id: String
    fun resolveProfile(): ScenarioProfile?
}

data class ScenarioProfile(
    val id: String,
    val displayName: String,
    val playlistTags: List<String> = emptyList(),
    val volumeBias: Int = 0,
)