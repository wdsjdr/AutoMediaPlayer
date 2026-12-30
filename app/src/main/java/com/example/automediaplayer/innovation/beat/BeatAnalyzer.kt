package com.example.automediaplayer.innovation.beat

/**
 * 节拍可视化（创新预留）：从 PCM 采样估算 BPM，驱动 UI 呼吸与氛围色。
 * 本期只定义契约，不提供实现。
 */
interface BeatAnalyzer {
    fun estimateBpm(samples: ShortArray): Float?
}