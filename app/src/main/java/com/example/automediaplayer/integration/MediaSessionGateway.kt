package com.example.automediaplayer.integration

/**
 * 系统媒体集成契约（MediaSession / 媒体中心 / 方控）。
 * 骨架阶段只定义入口，第 4 次课接入实现。
 */
interface MediaSessionGateway {
    fun connect()
    fun release()
}