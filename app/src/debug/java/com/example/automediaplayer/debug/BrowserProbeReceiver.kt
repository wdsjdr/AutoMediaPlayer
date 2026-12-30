package com.example.automediaplayer.debug

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.browse.MediaBrowser
import android.util.Log
import com.example.automediaplayer.playback.MusicPlayService

/**
 * 仅 debug 构建：用真实 [MediaBrowser] 连接本 App 的 MediaBrowserService，
 * 把 root / children 数量与 mediaId 打到 logcat，便于调试与联调。
 *
 * 触发：
 * `adb shell am broadcast -a com.example.automediaplayer.DEBUG_BROWSER_PROBE`
 */
class BrowserProbeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        lateinit var browser: MediaBrowser
        val callback = object : MediaBrowser.ConnectionCallback() {
            override fun onConnected() {
                val root = browser.root
                Log.i(TAG, "PROBE connected root=$root")
                if (root == null) {
                    browser.disconnect()
                    return
                }
                browser.subscribe(root, object : MediaBrowser.SubscriptionCallback() {
                    override fun onChildrenLoaded(
                        parentId: String,
                        children: List<MediaBrowser.MediaItem>,
                    ) {
                        val ids = children.joinToString(",") { it.mediaId.orEmpty() }
                        val titles = children.map { it.description.title?.toString().orEmpty() }
                            .joinToString("|")
                        Log.i(
                            TAG,
                            "PROBE parent=$parentId children=${children.size} " +
                                "ids=$ids titles=$titles",
                        )
                        browser.unsubscribe(parentId)
                        browser.disconnect()
                    }

                    override fun onError(parentId: String) {
                        Log.e(TAG, "PROBE error parent=$parentId")
                        browser.disconnect()
                    }
                })
            }

            override fun onConnectionFailed() {
                Log.e(TAG, "PROBE connection failed")
            }

            override fun onConnectionSuspended() {
                Log.w(TAG, "PROBE connection suspended")
            }
        }
        browser = MediaBrowser(
            app,
            ComponentName(app, MusicPlayService::class.java),
            callback,
            null,
        )
        browser.connect()
    }

    private companion object {
        const val TAG = "BrowserProbe"
    }
}