package com.example.automediaplayer.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaSession
import android.media.session.PlaybackState as SessionPlaybackState
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.service.media.MediaBrowserService
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.automediaplayer.R
import com.example.automediaplayer.data.PlaybackStateStore
import com.example.automediaplayer.model.MusicData
import com.example.automediaplayer.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 后台播放服务：全进程唯一的 [PlaybackController] 持有者，同时对外暴露
 * [MediaSession]（系统媒体中心 / 媒体键）与 [MediaBrowserService]（外部浏览器）。
 *
 * 职责
 * - 持有 MediaPlayer 生命周期，Activity 只通过 [LocalBinder] 下发命令；
 * - 创建并激活 MediaSession，把播放状态 / 元数据 / 封面同步到系统媒体中心；
 * - 通过 MediaBrowserService 向外部 MediaBrowser 返回 root 与当前播放队列
 *   （mediaId = song.id），队列变化时 notifyChildrenChanged；
 * - 前台通知使用 MediaStyle + sessionToken + 封面 largeIcon。
 *
 * 说明：MediaBrowserService 的默认 onBind 只处理
 * `android.media.browse.MediaBrowserService` 动作；本类覆写 onBind，
 * 其他显式绑定（Activity 的 LocalBinder）仍然返回 [binder]，因此播放器依旧唯一。
 */
class MusicPlayService : MediaBrowserService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var playbackController: PlaybackController

    private lateinit var mediaSession: MediaSession

    private var lastState = PlaybackState()
    private var isForeground = false
    private var notificationKey: String? = null

    /** 通知进度只按 1s 节拍刷新；暂停 / seek / 切歌时由状态流立即补一次。 */
    private val progressHandler = Handler(Looper.getMainLooper())
    private var progressTickerRunning = false
    private var lastNotifiedPositionMs = 0L

    /** 上一次通知里写入的进度位置；用于识别 seek 造成的跳变并立即刷新。 */
    private val progressTicker = object : Runnable {
        override fun run() {
            if (!isForeground) {
                progressTickerRunning = false
                return
            }
            val state = playbackController.state.value
            if (!state.isPlaying || state.currentSong == null) {
                progressTickerRunning = false
                return
            }
            postNotification(state)
            progressHandler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }

    /** 只在歌曲 / 时长 / 封面有无变化时重建 metadata，避免 500ms 进度刷新反复写入。 */
    private var metadataSongId: Long? = null
    private var metadataDuration: Long = -1L
    private var metadataHasArt: Boolean = false

    /** 上一次同步给浏览器的队列 id 序列，用于判断是否需要 notifyChildrenChanged。 */
    private var browserQueueIds: List<Long> = emptyList()

    /** Activity 通过 LocalBinder 取得 controller，复用同一个播放器。 */
    val controller: PlaybackController get() = playbackController

    /**
     * v0.7.0 INN：设置页写入 `audio_settings.eq_*` 后立即下发到当前播放会话；
     * Service 销毁时反注册，避免静态偏好持有已销毁的 Service。
     */
    private lateinit var eqPrefs: SharedPreferences
    private val eqPrefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key in EqSettings.KEYS) {
                playbackController.applyTuningFromPrefs()
            }
        }

    inner class LocalBinder : Binder() {
        fun getService(): MusicPlayService = this@MusicPlayService
    }

    private val binder = LocalBinder()

    private val sessionCallback = object : MediaSession.Callback() {
        override fun onPlay() = playbackController.resume()

        override fun onPause() = playbackController.pause()

        override fun onSkipToNext() = playbackController.next()

        override fun onSkipToPrevious() = playbackController.previous()

        override fun onSeekTo(pos: Long) = playbackController.seekTo(pos)

        override fun onStop() {
            playbackController.pause()
            stopPlaybackForeground()
        }

        override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
            val id = mediaId?.toLongOrNull() ?: return
            val index = playbackController.state.value.queue.indexOfFirst { it.id == id }
            if (index >= 0) playbackController.playAt(index, autoPlay = true)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // P4：Service 统一编排恢复。这里只读一次快照并注入 Controller，
        // 真正应用发生在 Activity 扫描完成后的首次 setQueue（保持暂停态）。
        val stateStore = PlaybackStateStore(this)
        playbackController = PlaybackController(this, stateStore)
        playbackController.restoreOnNextQueue(stateStore.load())
        // v0.7.0 INN：监听均衡器偏好，设置页改动即时生效。
        eqPrefs = EqSettings.prefs(this)
        eqPrefs.registerOnSharedPreferenceChangeListener(eqPrefsListener)
        createNotificationChannel()
        createMediaSession()
        serviceScope.launch {
            playbackController.state.collect { state -> onStateChanged(state) }
        }
    }

    private fun createMediaSession() {
        mediaSession = MediaSession(this, MEDIA_SESSION_TAG).apply {
            setCallback(sessionCallback, Handler(Looper.getMainLooper()))
            setFlags(
                MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS,
            )
            setSessionActivity(contentPendingIntent())
            isActive = true
        }
        setSessionToken(mediaSession.sessionToken)
    }

    override fun onBind(intent: Intent?): IBinder? {
        // 外部 MediaBrowser 使用系统约定的动作；其余绑定（Activity）走 LocalBinder。
        if (intent?.action == MediaBrowserService.SERVICE_INTERFACE) {
            return super.onBind(intent)
        }
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> playbackController.togglePlayPause()
            ACTION_PREVIOUS -> playbackController.previous()
            ACTION_NEXT -> playbackController.next()
            else -> Unit // ACTION_WARM_UP：只用于把服务拉起来并立即 startForeground 占位。
        }
        // startForegroundService 要求 5s 内进入前台；重复使用同一通知 id 避免刷新抖动。
        ensureForeground()
        return START_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        stopProgressTicker()
        progressHandler.removeCallbacksAndMessages(null)
        stopPlaybackForeground()
        if (::eqPrefs.isInitialized) {
            runCatching { eqPrefs.unregisterOnSharedPreferenceChangeListener(eqPrefsListener) }
        }
        if (::mediaSession.isInitialized) {
            runCatching { mediaSession.isActive = false }
            runCatching { mediaSession.release() }
        }
        playbackController.release()
        isForeground = false
        notificationKey = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // MediaBrowserService
    // ---------------------------------------------------------------------

    override fun onGetRoot(
        clientPackageName: String,
        clientUid: Int,
        rootHints: Bundle?,
    ): BrowserRoot {
        // 车机场景下媒体中心、蓝牙、语音助手都可能连接；root 不包含敏感数据，允许所有客户端。
        return BrowserRoot(ROOT_ID, null)
    }

    override fun onLoadChildren(
        parentId: String,
        result: Result<MutableList<MediaBrowser.MediaItem>>,
    ) {
        if (parentId != ROOT_ID) {
            result.sendResult(mutableListOf())
            return
        }
        val items = playbackController.state.value.queue
            .map { song -> song.toMediaItem() }
            .toMutableList()
        result.sendResult(items)
    }

    private fun MusicData.toMediaItem(): MediaBrowser.MediaItem {
        val description = MediaDescription.Builder()
            .setMediaId(id.toString())
            .setTitle(title)
            .setSubtitle(artist)
            .setIconUri(uri)
            .setExtras(
                Bundle().apply {
                    putString(EXTRA_ALBUM, album)
                    putLong(EXTRA_DURATION_MS, duration)
                },
            )
            .build()
        return MediaBrowser.MediaItem(description, MediaBrowser.MediaItem.FLAG_PLAYABLE)
    }

    // ---------------------------------------------------------------------
    // State -> session / notification
    // ---------------------------------------------------------------------

    private fun onStateChanged(state: PlaybackState) {
        lastState = state
        publishSessionState(state)
        publishSessionMetadata(state)
        notifyBrowserQueueChanged(state.queue)

        val song = state.currentSong

        if (song == null) {
            // 无歌：移除通知（进度随之消失）。
            stopProgressTicker()
            if (isForeground) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                isForeground = false
                notificationKey = null
            }
            return
        }

        // 播放开始但尚未进入前台（例如通过 binder 恢复播放），补一次 startForeground。
        if (state.isPlaying && !isForeground) {
            isForeground = true
            notificationKey = notificationKeyOf(state)
            lastNotifiedPositionMs = state.positionMs
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(state),
                FOREGROUND_SERVICE_TYPE,
            )
            startProgressTicker()
            return
        }

        if (!isForeground) return

        val key = notificationKeyOf(state)
        val positionJumped =
            abs(state.positionMs - lastNotifiedPositionMs) > POSITION_JUMP_THRESHOLD_MS
        when {
            // 歌曲 / 播放态 / 封面等结构变化：整条重建，保持既有行为。
            key != notificationKey -> {
                notificationKey = key
                lastNotifiedPositionMs = state.positionMs
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotification(state),
                    FOREGROUND_SERVICE_TYPE,
                )
            }
            // 暂停 / seek：不等 1s 节拍，立即刷新一次进度与播控图标。
            !state.isPlaying || positionJumped -> postNotification(state)
        }

        if (state.isPlaying) startProgressTicker() else stopProgressTicker()
    }

    private fun postNotification(state: PlaybackState) {
        lastNotifiedPositionMs = state.positionMs
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(state))
    }

    private fun startProgressTicker() {
        if (progressTickerRunning) return
        progressTickerRunning = true
        progressHandler.removeCallbacks(progressTicker)
        progressHandler.postDelayed(progressTicker, PROGRESS_INTERVAL_MS)
    }

    private fun stopProgressTicker() {
        progressTickerRunning = false
        progressHandler.removeCallbacks(progressTicker)
    }

    private fun publishSessionState(state: PlaybackState) {
        val sessionState = when {
            state.error != null -> SessionPlaybackState.STATE_ERROR
            state.isLoading -> SessionPlaybackState.STATE_BUFFERING
            state.isPlaying -> SessionPlaybackState.STATE_PLAYING
            state.currentSong != null -> SessionPlaybackState.STATE_PAUSED
            else -> SessionPlaybackState.STATE_NONE
        }
        val durationMs = state.durationMs.takeIf { it > 0L } ?: state.currentSong?.duration ?: 0L
        val builder = SessionPlaybackState.Builder()
            .setActions(SESSION_ACTIONS)
            .setState(
                sessionState,
                state.positionMs.coerceAtLeast(0L),
                if (state.isPlaying) state.speed.coerceAtLeast(0.1f) else 0f,
            )
            .setBufferedPosition(durationMs.coerceAtLeast(0L))
        state.error?.let { builder.setErrorMessage(it) }
        mediaSession.setPlaybackState(builder.build())
    }

    private fun publishSessionMetadata(state: PlaybackState) {
        val song = state.currentSong ?: return
        // v0.9.8：直播没有时长，也不应把「上一首」的时长带进媒体中心。
        val durationMs = if (song.isLive) 0L else state.durationMs.takeIf { it > 0L } ?: song.duration
        val hasArt = state.albumArt != null
        if (song.id == metadataSongId && durationMs == metadataDuration && hasArt == metadataHasArt) {
            return
        }
        metadataSongId = song.id
        metadataDuration = durationMs
        metadataHasArt = hasArt

        val builder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, song.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, displayArtist(song))
            .putString(MediaMetadata.METADATA_KEY_ALBUM, song.album)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs.coerceAtLeast(0L))
        state.albumArt?.let { builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
        mediaSession.setMetadata(builder.build())
    }

    private fun notifyBrowserQueueChanged(queue: List<MusicData>) {
        val ids = queue.map { it.id }
        if (ids == browserQueueIds) return
        browserQueueIds = ids
        notifyChildrenChanged(ROOT_ID)
    }

    private fun ensureForeground() {
        if (isForeground) return
        isForeground = true
        notificationKey = notificationKeyOf(lastState)
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(lastState),
            FOREGROUND_SERVICE_TYPE,
        )
    }

    private fun stopPlaybackForeground() {
        if (!isForeground) return
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        isForeground = false
        notificationKey = null
    }

    /** 通知只在「歌曲 / 播放态 / 错误 / 封面」变化时刷新，避免 500ms 进度轮询引起闪烁。 */
    private fun notificationKeyOf(state: PlaybackState): String =
        "${state.currentSong?.id}|${state.isPlaying}|${state.error}|" +
            "${state.isLoading}|${state.albumArt != null}"

    /**
     * v0.9.8 · 列表 / 通知 / 媒体中心共用的艺术家文案：
     * 直播曲目在数据层不带艺术家，按当前语言显示「网络电台」。
     */
    private fun displayArtist(song: MusicData): String = song.artist.takeIf { it.isNotBlank() }
        ?: getString(if (song.isLive) R.string.radio_network else R.string.unknown_artist)

    private fun buildNotification(state: PlaybackState): Notification {
        val song = state.currentSong
        val title = song?.title?.takeIf { it.isNotBlank() } ?: getString(R.string.no_song_selected)
        val artist = song?.let { displayArtist(it) } ?: getString(R.string.unknown_artist)
        val playing = state.isPlaying

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentTitle(title)
            .setContentText(artist)
            .setContentIntent(contentPendingIntent())
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setColor(ContextCompat.getColor(this, R.color.accent))
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(playing)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_skip_previous),
                    getString(R.string.cd_previous),
                    servicePendingIntent(ACTION_PREVIOUS, REQUEST_PREVIOUS),
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(
                        this,
                        if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                    ),
                    getString(if (playing) R.string.pause else R.string.play),
                    servicePendingIntent(ACTION_TOGGLE, REQUEST_TOGGLE),
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_skip_next),
                    getString(R.string.cd_next),
                    servicePendingIntent(ACTION_NEXT, REQUEST_NEXT),
                ).build(),
            )
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2),
            )

        // 信息层级：标题=歌名，正文=艺术家，副标题=专辑（为空时整行不显示）。
        song?.album?.takeIf { it.isNotBlank() }?.let { builder.setSubText(it) }

        // 封面：有内嵌封面用封面，没有时用音符占位，避免大图标区域留空。
        val art = state.albumArt
        if (art != null) {
            builder.setLargeIcon(art)
        } else {
            builder.setLargeIcon(Icon.createWithResource(this, R.drawable.ic_music_note))
        }

        // 进度：duration 有效且未播完时才展示，否则隐藏（暂停时保持当前百分比）。
        val durationMs = state.durationMs.takeIf { it > 0L } ?: song?.duration ?: 0L
        if (durationMs > 0L && state.positionMs < durationMs) {
            val positionMs = state.positionMs.coerceIn(0L, durationMs)
            val percent = ((positionMs * PROGRESS_MAX) / durationMs).toInt()
            builder.setProgress(PROGRESS_MAX, percent.coerceIn(0, PROGRESS_MAX), false)
        } else {
            builder.setProgress(0, 0, false)
        }
        return builder.build()
    }

    private fun contentPendingIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        REQUEST_CONTENT,
        Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, MusicPlayService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_playback),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_playback_desc)
            setShowBadge(false)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "playback"
        const val NOTIFICATION_ID = 1001

        /** MediaBrowser 的根节点；其 children 即当前播放队列。 */
        const val ROOT_ID = "root"

        /** 队列项 extras。 */
        const val EXTRA_ALBUM = "com.example.automediaplayer.extra.ALBUM"
        const val EXTRA_DURATION_MS = "com.example.automediaplayer.extra.DURATION_MS"

        /** 本服务用于与 Activity / 通知动作通信。 */
        const val ACTION_WARM_UP = "com.example.automediaplayer.action.WARM_UP"
        const val ACTION_TOGGLE = "com.example.automediaplayer.action.TOGGLE"
        const val ACTION_PREVIOUS = "com.example.automediaplayer.action.PREVIOUS"
        const val ACTION_NEXT = "com.example.automediaplayer.action.NEXT"

        private const val MEDIA_SESSION_TAG = "AutoMediaPlayerSession"
        private const val REQUEST_CONTENT = 100
        private const val REQUEST_PREVIOUS = 101
        private const val REQUEST_TOGGLE = 102
        private const val REQUEST_NEXT = 103

        private const val FOREGROUND_SERVICE_TYPE = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK

        /** 通知进度条：固定 1000 分度、每 1s 刷新一次。 */
        private const val PROGRESS_MAX = 1000
        private const val PROGRESS_INTERVAL_MS = 1000L

        /** 位置跳变超过该阈值（seek）时立即刷新，不等下一个 1s 节拍。 */
        private const val POSITION_JUMP_THRESHOLD_MS = 1500L

        private val SESSION_ACTIONS: Long =
            SessionPlaybackState.ACTION_PLAY or
                SessionPlaybackState.ACTION_PAUSE or
                SessionPlaybackState.ACTION_PLAY_PAUSE or
                SessionPlaybackState.ACTION_STOP or
                SessionPlaybackState.ACTION_SEEK_TO or
                SessionPlaybackState.ACTION_SKIP_TO_NEXT or
                SessionPlaybackState.ACTION_SKIP_TO_PREVIOUS or
                SessionPlaybackState.ACTION_PLAY_FROM_MEDIA_ID

        /** 从 Activity 调用：拉起/唤醒服务（不改变播放状态）。 */
        fun warmUp(context: Context) {
            val intent = Intent(context, MusicPlayService::class.java).setAction(ACTION_WARM_UP)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}