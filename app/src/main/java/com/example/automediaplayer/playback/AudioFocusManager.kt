package com.example.automediaplayer.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * P5：音频焦点申请的轻量封装。
 *
 * 只负责向 [AudioManager] 申请 / 放弃焦点并把系统回调转换为 [AudioFocusEvent]；
 * 是否暂停由纯决策 [AudioFocusPolicy] 负责，是否真正持有由纯 JVM 的 [FocusSession] 记录。
 *
 * 约定：
 * - AudioAttributes = USAGE_MEDIA / CONTENT_TYPE_MUSIC；gain = AUDIOFOCUS_GAIN；
 * - 不调用 `setWillPauseWhenDucked`：产品语义是 CAN_DUCK 时压低到 20% 继续播放而不暂停；
 * - [request] 在临时失焦（LOSS_TRANSIENT）期间不得因本地 holdingFocus=true 直接返回已持有；
 * - [verifyFocusOnGain] 用于 GAIN 自动恢复前强制重新申请 / 复核焦点；
 * - 焦点回调统一 post 到主线程，避免 MediaPlayer 在非主线程被操作；
 * - minSdk = 31，无需兼容 API 26 以下的旧接口。
 */
class AudioFocusManager(
    context: Context,
    private val onFocusEvent: (AudioFocusEvent) -> Unit,
) {

    private val audioManager: AudioManager? =
        context.applicationContext.getSystemService(AudioManager::class.java)

    private val mainHandler = Handler(Looper.getMainLooper())

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        val event = when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> AudioFocusEvent.GAIN
            AudioManager.AUDIOFOCUS_LOSS -> AudioFocusEvent.LOSS
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> AudioFocusEvent.LOSS_TRANSIENT
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK
            else -> return@OnAudioFocusChangeListener
        }
        // 使用带 Handler 的监听器时系统可能在任意线程回调，这里再 post 一次保证时序一致。
        mainHandler.post {
            when (event) {
                AudioFocusEvent.LOSS_TRANSIENT -> focusSession.onTransientLoss()
                AudioFocusEvent.GAIN -> focusSession.onGain()
                AudioFocusEvent.LOSS -> focusSession.onPermanentLoss()
                else -> Unit
            }
            Log.i(
                TAG,
                "focusChange event=$event holdingFocus=${focusSession.holdingFocus} " +
                    "transientLost=${focusSession.transientLost}",
            )
            onFocusEvent(event)
        }
    }

    private val audioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private var focusRequest: AudioFocusRequest? = null

    private val focusSession = FocusSession { requestSystemFocus() }

    /** 是否真正持有焦点（申请成功且不处于 LOSS_TRANSIENT 窗口）。 */
    fun hasFocus(): Boolean = focusSession.hasFocus()

    /** 本地记录的最近一次申请结果（不叠加 transientLost 判断），用于日志 / 复核。 */
    val isHoldingFocus: Boolean
        get() = focusSession.holdingFocus

    /** manager 是否处于 LOSS_TRANSIENT 临时失焦窗口。 */
    val isTransientLost: Boolean
        get() = focusSession.transientLost

    /**
     * 申请音频焦点。
     *
     * 已真正持有时直接返回；临时失焦期间即使本地仍标记持有，也会真实重新 request。
     *
     * @return true 表示已获得焦点（或本就持有），false 表示被拒绝 / 申请失败。
     */
    fun request(): Boolean {
        if (focusSession.hasFocus()) return true
        val granted = focusSession.request()
        Log.i(
            TAG,
            "request granted=$granted holdingFocus=${focusSession.holdingFocus} " +
                "transientLost=${focusSession.transientLost}",
        )
        return granted
    }

    /**
     * GAIN 自动恢复前强制重新申请 / 复核焦点：
     * 先清空本地持有标记，再调用系统 requestAudioFocus，仅 GRANTED 返回 true。
     */
    fun verifyFocusOnGain(): Boolean {
        val granted = focusSession.verifyOnGain()
        Log.i(
            TAG,
            "verifyFocusOnGain granted=$granted holdingFocus=${focusSession.holdingFocus}",
        )
        return granted
    }

    /** 归还焦点；暂停 / 停止 / release / 被拒绝 / 永久丢失时调用。 */
    fun abandon() {
        focusRequest?.let { request ->
            audioManager?.let { manager ->
                runCatching { manager.abandonAudioFocusRequest(request) }
            }
        }
        focusSession.abandon()
        Log.i(
            TAG,
            "abandon holdingFocus=${focusSession.holdingFocus} " +
                "transientLost=${focusSession.transientLost}",
        )
    }

    private fun requestSystemFocus(): Boolean {
        val manager = audioManager ?: return false
        val request = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(audioAttributes)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener(focusChangeListener, mainHandler)
            .build()
            .also { focusRequest = it }

        val result = runCatching { manager.requestAudioFocus(request) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        Log.i(TAG, "requestAudioFocus result=$result granted=$granted")
        return granted
    }

    private companion object {
        const val TAG = "AudioFocus"
    }
}
