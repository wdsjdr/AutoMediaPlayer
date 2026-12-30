package com.example.automediaplayer.innovation.zone

/**
 * 主副驾独立音区（创新预留）：依赖副驾屏与音频分区能力。
 * 本期只定义契约，不提供实现。
 */
interface AudioZoneManager {
    fun setZoneVolume(zone: AudioZone, volume: Float)
    fun getZoneVolume(zone: AudioZone): Float
}

enum class AudioZone {
    DRIVER,
    PASSENGER,
}