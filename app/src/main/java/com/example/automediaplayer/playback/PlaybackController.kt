package com.example.automediaplayer.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.automediaplayer.R
import com.example.automediaplayer.data.AudiobookBookProgressStore
import com.example.automediaplayer.data.AudiobookLibrary
import com.example.automediaplayer.data.AudiobookPositionStore
import com.example.automediaplayer.data.AudiobookResume
import com.example.automediaplayer.data.AudiobookSpeed
import com.example.automediaplayer.data.PlaybackSpeedState
import com.example.automediaplayer.data.PlaybackSpeedStore
import com.example.automediaplayer.data.PlaybackRestore
import com.example.automediaplayer.data.PlaybackSnapshot
import com.example.automediaplayer.data.PlaybackStateStore
import com.example.automediaplayer.data.RadioPlaybackRules
import com.example.automediaplayer.model.MusicData
import com.example.automediaplayer.model.PlayMode
import com.example.automediaplayer.ui.AppLanguageSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * 真实播放控制器：MediaStore 队列 + MediaPlayer 异步准备 + 500ms 进度轮询。
 *
 * P5 起在每次 start 之前申请音频焦点（[AudioFocusManager] + [AudioFocusPolicy]），
 * 焦点丢失时暂停并向 UI 发布提示；MediaSession / 通知由 MusicPlayService 同步。
 */
class PlaybackController(
    context: Context,
    private val stateStore: PlaybackStateStore? = null,
) : PlaybackContract {

    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val random = Random.Default

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    /** 当前 MediaPlayer 的音频会话 id；未 prepare 前为 0，可视化据此 attach/release。 */
    val currentAudioSessionId: Int
        get() = runCatching { player?.audioSessionId ?: 0 }.getOrDefault(0)

    private var player: MediaPlayer? = null
    private var playWhenPrepared = false
    private var progressJob: Job? = null

    /** P5：音频焦点申请封装 + 纯决策策略；播放前必须先拿到焦点。 */
    private val focusPolicy = AudioFocusPolicy()
    private val audioFocus = AudioFocusManager(appContext, ::onAudioFocusEvent)

    /** GAIN 自动恢复后的稳定性复核（延迟约 500ms，主线程）。 */
    private val mainHandler = Handler(Looper.getMainLooper())
    private val resumeStabilityCheck = Runnable { onResumeStabilityCheck() }

    /** GAIN 恢复触发 loadTrack 时，等 OnPrepared 真正 start 后再安排稳定性复核。 */
    private var checkStabilityAfterStart = false

    /** 内嵌封面读取（IO + 降采样），结果写入 state 供通知 / 媒体中心 / 播放页共用。 */
    private val coverLoader = CoverArtLoader(appContext)
    private var coverJob: Job? = null

    /** 坏文件记录 + 连续失败计数，决定是否自动跳过以及跳过上限。 */
    /** 坏文件记 [failures] + 连续失败计数，决定是否自动跳过以及跳过上限。 */
    private val failures = PlaybackFailureTracker()

    /** v0.7.0 INN：系统均衡器，绑定当前 MediaPlayer 音频会话。 */
    private val audioTuner = AudioTuner(appContext)

    /** 待执行的自动跳过任务（延迟一小段时间再加载，避免在 MediaPlayer 回调里同步重建）。 */
    private var skipJob: Job? = null

    /** 未 prepared 时记录的目标位置，OnPrepared 后消费。 */
    private var pendingSeekMs: Long? = null

    /** v0.9.8 · 直播流的网络 setDataSource 协程；切台 / 释放时取消。 */
    private var livePrepareJob: Job? = null

    /** v0.9.8 · 直播连接超时看门狗（20s）。 */
    private var liveTimeoutJob: Job? = null

    /**
     * Service 注入的待恢复快照，只消费一次：队列首次加载成功时应用
     * 歌曲 / 进度 / 播放模式。恢复后清空，避免排序、重扫时重复跳回旧位置。
     */
    private var restoreSnapshot: PlaybackSnapshot? = null

    /** 播放中每 1–2s 防抖落盘；暂停 / 切歌 / seek / 模式切换则立即落盘。 */
    private var persistJob: Job? = null

    /** v0.9.1：有声书逐本续播位置（`audiobook_positions`）+ 全局倍速（`ui_settings`）。 */
    private val audiobookPositions = AudiobookPositionStore(appContext)
    /** v0.9.5：按书保存断点（当前第几章 + 章内位置）。 */
    private val audiobookBookProgress = AudiobookBookProgressStore(appContext)
    private val speedStore = PlaybackSpeedStore(appContext)
    /** v0.9.2：音乐与有声书各记一套倍速，切歌时按曲目类型取用，互不串台。 */
    private var speeds: PlaybackSpeedState.Values = PlaybackSpeedState.Values(
        audiobook = speedStore.load(isAudiobook = true),
        music = speedStore.load(isAudiobook = false),
    )
    /** 进度轮询计数：每 10 拍（500ms × 10 ≈ 5s）落盘一次有声书位置。 */
    private var progressTicks = 0

    /**
     * 准备队列但保持暂停：只写入元数据，不启动 MediaPlayer。
     * 真正加载音轨发生在 playAt / resume。
     */
    fun setQueue(songs: List<MusicData>, startIndex: Int = 0) {
        stopProgressUpdates()
        releasePlayer()
        cancelLiveJobs()
        cancelSkip()
        cancelCoverLoad()
        playWhenPrepared = false
        failures.reset()
        pendingSeekMs = null
        // 队列重建等价于停止当前播放：释放焦点，避免继续占着其他应用。
        releaseFocusForUserStop()

        if (songs.isEmpty()) {
            _state.update {
                it.copy(
                    queue = emptyList(),
                    currentIndex = -1,
                    currentSong = null,
                    error = null,
                    allBroken = false,
                    albumArt = null,
                )
            }
            return
        }

        // 一次性恢复：只在队列首次加载成功时应用，且不自动播放（默认暂停）。
        // v0.9.8：电台队列不参与断点恢复，冷启动不会自动联网重连。
        if (songs.firstOrNull()?.isLive == true) restoreSnapshot = null
        val restore = restoreSnapshot
        var targetIndex = startIndex
        var restoredPositionMs = 0L
        if (restore != null) {
            restoreSnapshot = null
            val queueIds = songs.map { it.id }
            val resolved = PlaybackRestore.resolveIndex(restore.songId, queueIds)
            if (resolved >= 0) targetIndex = resolved
            // 歌曲已被删除时回到 0ms，不把旧进度错用到回退曲目上。
            restoredPositionMs = PlaybackRestore.resolvePosition(
                restore.songId,
                restore.positionMs,
                queueIds,
            )
            _state.update { it.copy(mode = restore.playMode) }
        }

        val index = targetIndex.coerceIn(songs.indices)
        val song = songs[index]
        // v0.9.1：有声书用逐本位置续播；音乐保持 P4 快照行为。
        val resumeMs = audiobookResumeMs(song, restoredPositionMs)
        pendingSeekMs = resumeMs.takeIf { it > 0L }
        _state.update {
            it.copy(
                queue = songs,
                currentIndex = index,
                currentSong = song,
                isPlaying = false,
                isPrepared = false,
                isLoading = false,
                positionMs = resumeMs,
                durationMs = if (song.isLive) 0L else if (song.duration > 0L) song.duration else 0L,
                error = null,
                allBroken = false,
                albumArt = null,
                speed = speedFor(song),
                isLive = song.isLive,
            )
        }
        loadCover(song)
        schedulePersist()
        publishResumeNotice(resumeMs)
        // v0.9.5：进入章节即把「书断点」指向该章，跨章自动续播 / 冷启动都靠它。
        persistBookProgressFor(song, resumeMs)
    }

    /** 选中指定曲目；[autoPlay] 为 false 时只加载为暂停态。 */
    fun playAt(index: Int, autoPlay: Boolean = true) {
        val queue = _state.value.queue
        if (queue.isEmpty()) return
        // 用户显式选曲 / 播放：清除临时失焦留下的自动恢复意图，避免 GAIN 时重复 start。
        focusPolicy.onUserPlay()
        cancelResumeStabilityCheck()
        checkStabilityAfterStart = false
        // P5：真正要出声前先申请焦点；被拒绝则不加载、不启动，只提示。
        if (autoPlay && !ensureAudioFocus()) return
        loadTrack(index.coerceIn(queue.indices), autoPlay = autoPlay)
    }

    /**
     * Service 创建时注入上次退出时的快照；下一次 [setQueue] 消费一次。
     * 传入 null 表示没有可恢复状态，按普通首曲暂停态加载。
     */
    fun restoreOnNextQueue(snapshot: PlaybackSnapshot?) {
        restoreSnapshot = snapshot
    }

    /**
     * v0.9.1：首次队列加载前，P4 待恢复的曲目 id。
     *
     * 音乐库分「音乐 / 有声书」两个队列后，Activity 需要先按该 id 判断应该用哪个子集
     * 作为队列，否则恢复目标会被判为"已删除"而回落到第 0 首。
     */
    fun pendingRestoreSongId(): Long? = restoreSnapshot?.songId

    /**
     * v0.7.0 INN：按 `audio_settings.eq_*` 重新下发均衡器参数。
     *
     * 设置页写入偏好后由 [MusicPlayService] 的偏好监听调用；尚未绑定会话时静默忽略，
     * 下一次 load 的 OnPrepared 会再应用一次。
     */
    fun applyTuningFromPrefs() {
        audioTuner.apply(EqSettings.load(appContext))
    }

    /** 立即落盘当前状态：退后台 / Service onDestroy 等确定性时机调用。 */
    fun savePlaybackState() {
        persistNow()
    }

    override fun play(index: Int) = playAt(index)

    /** 用户主动暂停：同时放弃音频焦点，焦点回调不会再把播放拉起来。 */
    override fun pause() {
        releaseFocusForUserStop()
        pauseInternal()
    }

    private fun pauseInternal() {
        cancelResumeStabilityCheck()
        checkStabilityAfterStart = false
        playWhenPrepared = false
        if (_state.value.isPrepared) {
            player?.let { mp -> runCatching { if (mp.isPlaying) mp.pause() } }
        }
        stopProgressUpdates()
        _state.update { it.copy(isPlaying = false) }
        persistNow()
    }

    override fun resume() {
        if (_state.value.currentSong == null) return
        // 用户显式恢复播放：清除临时失焦的待恢复意图，GAIN 到来时不会再次自动 start。
        focusPolicy.onUserPlay()
        cancelResumeStabilityCheck()
        checkStabilityAfterStart = false
        // 自动跳过尚未执行：只记录播放意图，等跳过任务按最新意图加载，避免重复加载坏文件。
        if (skipJob?.isActive == true) {
            playWhenPrepared = true
            return
        }
        if (_state.value.isPrepared) {
            // P5：start 之前必须持有音频焦点。
            if (!ensureAudioFocus()) return
            player?.let { mp ->
                runCatching { mp.start() }
                    .onSuccess {
                        focusPolicy.onPlaybackStarted()
                        _state.update { it.copy(isPlaying = true, error = null) }
                        startProgressUpdates()
                    }
                    .onFailure { failAndMaybeSkip(it) }
            }
        } else {
            val index = _state.value.currentIndex
            if (index in _state.value.queue.indices) {
                // 加载完成时 OnPrepared 会再次校验焦点；这里提前申请，拒绝则连加载都不做。
                if (!ensureAudioFocus()) return
                // 队列刷新后可能已记录待恢复进度，loadTrack 会清空它，这里补回。
                val pendingSeek = pendingSeekMs
                loadTrack(index, autoPlay = true)
                if (pendingSeek != null && player != null) {
                    pendingSeekMs = pendingSeek
                    _state.update { it.copy(positionMs = pendingSeek) }
                }
            }
        }
    }

    fun togglePlayPause() {
        if (_state.value.isPlaying) pause() else resume()
    }

    override fun next() {
        val snapshot = _state.value
        if (snapshot.queue.isEmpty()) return
        val wasPlaying = snapshot.isPlaying
        val index = QueueNavigator.nextIndex(
            snapshot.currentIndex,
            snapshot.queue.size,
            snapshot.mode,
            random,
        )
        if (index < 0) {
            // 顺序播放到末尾：停止在当前曲目
            seekTo(0L)
            pause()
        } else {
            loadTrack(index, autoPlay = wasPlaying)
        }
    }

    override fun previous() {
        val snapshot = _state.value
        if (snapshot.queue.isEmpty()) return
        val wasPlaying = snapshot.isPlaying
        val index = QueueNavigator.previousIndex(
            snapshot.currentIndex,
            snapshot.queue.size,
            snapshot.mode,
            random,
        )
        if (index < 0) {
            // 顺序播放已在首曲：回到开头重新播放
            seekTo(0L)
            if (wasPlaying && ensureAudioFocus()) {
                player?.let { mp ->
                    runCatching { mp.start() }
                        .onSuccess { focusPolicy.onPlaybackStarted() }
                }
            }
        } else {
            loadTrack(index, autoPlay = wasPlaying)
        }
    }

    override fun seekTo(positionMs: Long) {
        // v0.9.8：直播流时长未知，seek 直接忽略（拖动条在 UI 侧也是禁用的）。
        if (!RadioPlaybackRules.seekSupported(_state.value.isLive)) return
        val max: Long = _state.value.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
        val target = positionMs.coerceIn(0L, max)
        val mediaPlayer = player
        if (_state.value.isPrepared && mediaPlayer != null) {
            pendingSeekMs = null
            val intTarget = target.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            runCatching { mediaPlayer.seekTo(intTarget) }
        } else {
            // 尚未 prepared：先记录，OnPrepared 后真正 seek，避免位置被重置。
            pendingSeekMs = target
        }
        _state.update { it.copy(positionMs = target) }
        persistNow()
    }

    override fun setMode(mode: PlayMode) {
        _state.update { it.copy(mode = mode) }
        persistNow()
    }

    fun cycleMode() {
        val next = PlayMode.entries[(_state.value.mode.ordinal + 1) % PlayMode.entries.size]
        setMode(next)
    }

    fun release() {
        // 释放前先做最终落盘，Service onDestroy 时也能保留最后进度。
        persistNow()
        persistJob?.cancel()
        persistJob = null
        stopProgressUpdates()
        cancelSkip()
        cancelCoverLoad()
        // P5：Service 销毁时归还音频焦点。
        releaseFocusForUserStop()
        releasePlayer()
        scope.cancel()
        _state.update { it.copy(isPlaying = false, isPrepared = false, isLoading = false) }
    }

    // ---------------------------------------------------------------------
    // Audio focus (P5)
    // ---------------------------------------------------------------------

    /**
     * 确保持有音频焦点。
     *
     * 已真正持有时直接返回（切歌 / 恢复不重复申请）；临时失焦期间会真实重新申请；
     * 被拒绝时保持暂停、还原被压低音量并发布可见提示。
     */
    private fun ensureAudioFocus(): Boolean {
        if (audioFocus.request()) return true
        val denied = focusPolicy.onRequestDenied()
        denied.volume?.let { volume -> applyPlayerVolume(volume) }
        playWhenPrepared = false
        cancelResumeStabilityCheck()
        checkStabilityAfterStart = false
        _state.update { it.copy(isPlaying = false, isLoading = false) }
        publishFocusNotice(AudioFocusNotice.DENIED)
        return false
    }

    /** 系统焦点回调（已由 [AudioFocusManager] 切到主线程）。 */
    private fun onAudioFocusEvent(event: AudioFocusEvent) {
        val snapshot = _state.value
        val outcome = focusPolicy.onFocusChange(event, snapshot.isPlaying)
        Log.i(
            AUDIO_FOCUS_TAG,
            "onAudioFocusEvent event=$event isPlaying=${snapshot.isPlaying} " +
                "prepared=${snapshot.isPrepared} holdingFocus=${audioFocus.isHoldingFocus} " +
                "transientLost=${audioFocus.isTransientLost} pause=${outcome.pause} " +
                "resume=${outcome.resume} volume=${outcome.volume} " +
                "notice=${outcome.notice} abandon=${outcome.abandon}",
        )

        // 任何新的失焦事件都会让上一轮 GAIN 恢复的复核失效；GAIN 自身稍后按需重新安排。
        if (event != AudioFocusEvent.GAIN) cancelResumeStabilityCheck()

        if (outcome.abandon) audioFocus.abandon()

        outcome.volume?.let { volume -> applyPlayerVolume(volume) }

        if (outcome.pause) pauseInternal()

        var resumed = false
        if (outcome.resume) {
            resumed = resumeAfterGain()
        }

        // 焦点复核 / 重申请失败时不发布 RESUMED，避免误提示。
        publishFocusNotice(if (outcome.resume && !resumed) null else outcome.notice)
    }

    /**
     * GAIN 自动恢复：必须先真实重新申请 / 校验音频焦点，仅 GRANTED 才允许 start。
     * 返回 false 表示保持暂停（不启动、不提示 RESUMED）。
     */
    private fun resumeAfterGain(): Boolean {
        if (!audioFocus.verifyFocusOnGain()) {
            Log.i(AUDIO_FOCUS_TAG, "gain resume denied: focus re-request failed")
            playWhenPrepared = false
            if (_state.value.isPlaying) pauseInternal()
            return false
        }
        val snapshot = _state.value
        if (snapshot.isPrepared) {
            val mediaPlayer = player ?: return false
            // MediaPlayer 一直停在原位置，直接 start 即可保留进度。
            return runCatching { mediaPlayer.start() }
                .onSuccess {
                    focusPolicy.onPlaybackStarted()
                    _state.update { it.copy(isPlaying = true, error = null) }
                    startProgressUpdates()
                    scheduleResumeStabilityCheck()
                }
                .onFailure { failAndMaybeSkip(it) }
                .isSuccess
        }
        val index = snapshot.currentIndex
        if (index in snapshot.queue.indices) {
            loadTrack(index, autoPlay = true)
            // 真正起播在 OnPrepared；届时再安排稳定性复核。
            checkStabilityAfterStart = true
            return true
        }
        return false
    }

    /** GAIN 自动恢复后约 500ms 复核：仍在播放但焦点未真正持有 → 暂停并等待下一次真正 GAIN。 */
    private fun scheduleResumeStabilityCheck() {
        mainHandler.removeCallbacks(resumeStabilityCheck)
        mainHandler.postDelayed(resumeStabilityCheck, RESUME_STABILITY_DELAY_MS)
    }

    private fun cancelResumeStabilityCheck() {
        mainHandler.removeCallbacks(resumeStabilityCheck)
    }

    private fun onResumeStabilityCheck() {
        val snapshot = _state.value
        if (!ResumeStabilityGuard.shouldPause(
                isPlaying = snapshot.isPlaying,
                holdingFocus = audioFocus.isHoldingFocus,
                transientLost = audioFocus.isTransientLost,
            )
        ) {
            return
        }
        Log.i(
            AUDIO_FOCUS_TAG,
            "resume stability check failed: isPlaying=true " +
                "holdingFocus=${audioFocus.isHoldingFocus} " +
                "transientLost=${audioFocus.isTransientLost}",
        )
        // 回到“等待真正 GAIN 再恢复”的状态；不自动恢复成播放，也不提示 RESUMED。
        focusPolicy.onResumeUnstable()
        audioFocus.abandon()
        pauseInternal()
    }

    private fun applyPlayerVolume(volume: Float) {
        player?.let { mp -> runCatching { mp.setVolume(volume, volume) } }
    }

    /** 用户主动暂停 / 停止 / 释放：清恢复意图并把被压低（DUCK）的音量恢复为满音量。 */
    private fun releaseFocusForUserStop() {
        cancelResumeStabilityCheck()
        checkStabilityAfterStart = false
        val outcome = focusPolicy.onUserPause()
        outcome.volume?.let { volume -> applyPlayerVolume(volume) }
        audioFocus.abandon()
    }

    private fun publishFocusNotice(notice: AudioFocusNotice?) {
        if (notice == null) return
        _state.update {
            it.copy(focusNotice = notice, focusNoticeCount = it.focusNoticeCount + 1)
        }
    }

    // ---------------------------------------------------------------------
    // Internal
    // ---------------------------------------------------------------------

    private fun loadTrack(index: Int, autoPlay: Boolean) {
        val queue = _state.value.queue
        if (index !in queue.indices) return
        val song = queue[index]

        // 切歌 / 重建播放器：取消上一轮 GAIN 恢复的延迟复核（GAIN 恢复路径会在调用后重新登记）。
        cancelResumeStabilityCheck()
        checkStabilityAfterStart = false
        // v0.9.1：切歌前先把上一本有声书的进度落盘，不只依赖 5s 心跳。
        persistAudiobookPositionFor(_state.value.currentSong)
        val resumeMs = audiobookResumeMs(song)
        stopProgressUpdates()
        releasePlayer()
        cancelCoverLoad()
        playWhenPrepared = autoPlay
        pendingSeekMs = resumeMs.takeIf { it > 0L }

        _state.update {
            it.copy(
                currentIndex = index,
                currentSong = song,
                isPlaying = false,
                isPrepared = false,
                isLoading = true,
                positionMs = resumeMs,
                durationMs = if (song.isLive) 0L
                else if (song.duration > 0L) song.duration else it.durationMs,
                error = null,
                allBroken = false,
                albumArt = null,
                speed = speedFor(song),
                isLive = song.isLive,
            )
        }
        loadCover(song)
        schedulePersist()
        publishResumeNotice(resumeMs)
        // v0.9.5：进入章节即把「书断点」指向该章，跨章自动续播 / 冷启动都靠它。
        persistBookProgressFor(song, resumeMs)

        val mediaPlayer = MediaPlayer()
        mediaPlayer.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        // CAN_DUCK 后切歌：新 MediaPlayer 默认满音量，必须按策略当前被压低状态立即设为 20%，
        // 否则切歌会丢掉 duck。注意不使用 setWillPauseWhenDucked：产品语义是压低音量继续播放不暂停。
        if (focusPolicy.isDucked) {
            val duck = AudioFocusPolicy.DUCK_VOLUME
            mediaPlayer.setVolume(duck, duck)
        }
        // v0.7.0 INN：均衡器必须绑定到已创建的音频会话；audioSessionId 在 prepare
        // 之前可能仍是 0，因此 attach 放到 onPrepared 里（见 healthListeners）。
        healthListeners(mediaPlayer)

        player = mediaPlayer
        if (song.isLive) {
            // v0.9.8：直播地址是网络 I/O，setDataSource 必须离开主线程；prepareAsync 回主线程。
            prepareLiveStream(mediaPlayer, song)
        } else {
            try {
                mediaPlayer.reset()
                mediaPlayer.setDataSource(appContext, song.uri)
                mediaPlayer.prepareAsync()
            } catch (throwable: Throwable) {
                failAndMaybeSkip(throwable)
            }
        }
        // P5 音频焦点在 start 前申请（见 ensureAudioFocus），不会在仅加载时占用焦点。
        // MediaSession / 系统媒体中心由 MusicPlayService 同步。
    }

    /**
     * v0.9.8 · 直播流准备。
     *
     * 线程模型：
     * 1. [MediaPlayer] 的创建、监听器绑定、`prepareAsync()` 仍在主线程；
     * 2. 只有 `setDataSource(url)` 走 IO 线程（它会做 DNS + TCP + 首段读取，
     *    在车机上可达 8–18s，放主线程会直接 ANR）；
     * 3. 回到主线程前校验 `player === mediaPlayer`：期间切台 / 暂停 / release
     *    已经把旧播放器释放，这次结果必须丢弃，不能污染新状态。
     *
     * 失败策略与本地文件不同：停在该台并暴露错误，不自动连跳 177 台。
     */
    private fun prepareLiveStream(mediaPlayer: MediaPlayer, song: MusicData) {
        cancelLiveJobs()
        livePrepareJob = scope.launch {
            val url = song.uri.toString()
            val started = try {
                withContext(Dispatchers.IO) { mediaPlayer.setDataSource(url) }
                true
            } catch (throwable: Throwable) {
                if (player === mediaPlayer) failLive(throwable)
                false
            }
            if (!started) return@launch
            if (player !== mediaPlayer) return@launch
            runCatching { mediaPlayer.prepareAsync() }
                .onFailure { if (player === mediaPlayer) failLive(it) }
        }
        liveTimeoutJob = scope.launch {
            delay(LIVE_CONNECT_TIMEOUT_MS)
            if (player === mediaPlayer && !_state.value.isPrepared) {
                failLive(
                    IllegalStateException(
                        AppLanguageSettings.getString(appContext, R.string.radio_connect_timeout),
                    ),
                )
            }
        }
    }

    private fun cancelLiveJobs() {
        livePrepareJob?.cancel()
        livePrepareJob = null
        liveTimeoutJob?.cancel()
        liveTimeoutJob = null
    }

    /**
     * v0.9.8 · 直播失败：停在该台，不写故障集合、不自动跳过。
     * 用户重新点播放 / 点状态文字即重试同一台。
     */
    private fun failLive(throwable: Throwable) {
        cancelLiveJobs()
        stopProgressUpdates()
        releasePlayer()
        playWhenPrepared = false
        pendingSeekMs = null
        val message = throwable.message?.takeIf { it.isNotBlank() }
            ?: AppLanguageSettings.getString(appContext, R.string.radio_connect_failed)
        _state.update {
            it.copy(
                isPlaying = false,
                isPrepared = false,
                isLoading = false,
                positionMs = 0L,
                durationMs = 0L,
                error = message,
                allBroken = false,
            )
        }
    }

    /** v0.9.8 · 直播重试入口：以当前台重新连接（UI 的「点此重试」与播放键共用）。 */
    fun retryCurrent() {
        val snapshot = _state.value
        val index = snapshot.currentIndex
        if (index !in snapshot.queue.indices) return
        focusPolicy.onUserPlay()
        cancelResumeStabilityCheck()
        checkStabilityAfterStart = false
        if (!ensureAudioFocus()) return
        loadTrack(index, autoPlay = true)
    }

    private fun healthListeners(mediaPlayer: MediaPlayer) {
        mediaPlayer.setOnPreparedListener { prepared ->
            liveTimeoutJob?.cancel()
            liveTimeoutJob = null
            // v0.9.8：直播没有可信总时长，state 恒为 0，UI 用「直播」替代时间码。
            val liveNow = _state.value.currentSong?.isLive == true
            val duration = if (liveNow) {
                0L
            } else {
                prepared.duration.takeIf { it > 0 }?.toLong() ?: _state.value.durationMs
            }
            // 成功加载：重置连续失败计数（保留 failedIds，避免同一坏文件被反复重试）。
            failures.resetConsecutive()
            // v0.7.0 INN：prepare 完成后 audioSessionId 才可靠，先绑定再下发；
            // 之后 audio_settings 的每次变更都会由 Service 的偏好监听重新 apply。
            audioTuner.attach(prepared.audioSessionId)
            applyTuningFromPrefs()
            _state.update {
                it.copy(
                    isPrepared = true,
                    isLoading = false,
                    durationMs = duration,
                    error = null,
                    allBroken = false,
                )
            }
            if (liveNow) pendingSeekMs = null
            pendingSeekMs?.let { target ->
                pendingSeekMs = null
                val upperBound = duration.takeIf { it > 0L } ?: target
                val applied = target.coerceIn(0L, upperBound)
                runCatching { prepared.seekTo(applied.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
                _state.update { current -> current.copy(positionMs = applied) }
            }
            if (playWhenPrepared) {
                // P5：真正 start 之前最后一道焦点校验；拒绝则保持暂停并提示。
                if (!ensureAudioFocus()) return@setOnPreparedListener
                runCatching { prepared.start() }
                    .onSuccess {
                        focusPolicy.onPlaybackStarted()
                        _state.update { current -> current.copy(isPlaying = true) }
                        startProgressUpdates()
                        // v0.9.2：切歌后进度轮询可能已在运行（不会重复下发），这里兜底应用当前倍速。
                        applyPlaybackSpeedToPlayer()
                        if (checkStabilityAfterStart) {
                            checkStabilityAfterStart = false
                            scheduleResumeStabilityCheck()
                        }
                    }
                    .onFailure { failAndMaybeSkip(it) }
            }
        }
        mediaPlayer.setOnCompletionListener { onTrackCompleted() }
        mediaPlayer.setOnErrorListener { _, what, extra ->
            if (_state.value.currentSong?.isLive == true) {
                // v0.9.8：直播断开停当前台，不进入本地文件的「自动跳过」链路。
                failLive(
                    IllegalStateException(
                        AppLanguageSettings.getString(appContext, R.string.error_playback_media, what, extra),
                    ),
                )
                return@setOnErrorListener true
            }
            failAndMaybeSkip(
                IllegalStateException(
                    AppLanguageSettings.getString(appContext, R.string.error_playback_media, what, extra),
                ),
            )
            true
        }
        mediaPlayer.setOnSeekCompleteListener { seeked ->
            val position = runCatching { seeked.currentPosition.toLong() }
                .getOrDefault(_state.value.positionMs)
            _state.update { it.copy(positionMs = position.coerceAtLeast(0L)) }
        }
    }

    private fun onTrackCompleted() {
        stopProgressUpdates()
        val snapshot = _state.value
        // v0.9.1：有声书自然播完即清空逐本进度，下次打开从头开始。
        snapshot.currentSong?.takeIf { it.isAudiobook }?.let { audiobookPositions.clear(it.id) }

        // 单曲循环：自然播完不切歌，原地回到 0 重新播放同一首。
        // 手动 next / previous 仍走相邻曲目（见 next() / previous()）。
        if (snapshot.mode == PlayMode.REPEAT_ONE) {
            // v0.9.8：直播没有可 seek 的时长，单曲循环等价于重连当前台。
            if (snapshot.currentSong?.isLive == true) {
                loadTrack(snapshot.currentIndex, autoPlay = true)
                return
            }
            val mediaPlayer = player
            if (mediaPlayer != null && ensureAudioFocus()) {
                pendingSeekMs = null
                runCatching {
                    mediaPlayer.seekTo(0)
                    mediaPlayer.start()
                }.onSuccess {
                    focusPolicy.onPlaybackStarted()
                    _state.update { it.copy(isPlaying = true, positionMs = 0L, error = null) }
                    startProgressUpdates()
                    persistNow()
                }.onFailure { failAndMaybeSkip(it) }
            } else {
                _state.update { it.copy(isPlaying = false, positionMs = 0L) }
            }
            return
        }

        val index = QueueNavigator.nextIndex(
            snapshot.currentIndex,
            snapshot.queue.size,
            snapshot.mode,
            random,
        )
        if (index < 0) {
            // v0.9.5：整本书播完，清掉书断点，避免下次显示「已听至最后一章结尾」。
            snapshot.currentSong?.takeIf { it.isAudiobook }?.let {
                audiobookBookProgress.clear(AudiobookLibrary.bookKey(it))
            }
            _state.update { it.copy(isPlaying = false, positionMs = it.durationMs) }
        } else {
            loadTrack(index, autoPlay = true)
        }
    }

    private fun failAndMaybeSkip(throwable: Throwable) {
        val snapshot = _state.value
        val wantsPlayback = playWhenPrepared
        val queue = snapshot.queue
        snapshot.currentSong?.let { failures.markFailed(it.id) }

        stopProgressUpdates()
        releasePlayer()
        pendingSeekMs = null

        val skipIndex = if (failures.canAutoSkip(wantsPlayback, queue.size)) {
            failures.nextPlayableIndex(
                snapshot.currentIndex,
                queue.map { it.id },
                snapshot.mode,
                random,
            )
        } else {
            -1
        }

        if (skipIndex >= 0) {
            // 保持用户播放意图；若期间用户暂停，scheduleSkip 执行时会按最新意图加载为暂停态。
            playWhenPrepared = wantsPlayback
            _state.update {
                it.copy(
                    isPlaying = false,
                    isPrepared = false,
                    isLoading = true,
                    positionMs = 0L,
                    error = null,
                    allBroken = false,
                    skipNoticeCount = it.skipNoticeCount + 1,
                )
            }
            scheduleSkip(skipIndex)
            return
        }

        playWhenPrepared = false
        val allBroken = failures.allFailed(queue.size)
        val message = if (allBroken) {
            AppLanguageSettings.getString(appContext, R.string.error_playback_all_broken)
        } else {
            throwable.message?.takeIf { it.isNotBlank() }
                ?: AppLanguageSettings.getString(appContext, R.string.error_playback_failed)
        }
        _state.update {
            it.copy(
                isPlaying = false,
                isPrepared = false,
                isLoading = false,
                error = message,
                allBroken = allBroken,
            )
        }
    }

    private fun scheduleSkip(index: Int) {
        skipJob?.cancel()
        skipJob = scope.launch {
            delay(SKIP_DELAY_MS)
            skipJob = null
            if (_state.value.queue.indices.contains(index)) {
                loadTrack(index, autoPlay = playWhenPrepared)
            }
        }
    }

    private fun cancelSkip() {
        skipJob?.cancel()
        skipJob = null
    }

    /** 异步读取内嵌封面；结果只在仍播放同一首歌时写回，避免快速切歌时串图。 */
    private fun loadCover(song: MusicData) {
        coverJob?.cancel()
        // v0.9.8：直播没有内嵌封面，跳过读取（否则 http 源会在主线程发起读操作）。
        if (song.isLive) {
            coverJob = null
            return
        }
        coverJob = scope.launch {
            val art = coverLoader.load(song)
            if (_state.value.currentSong?.id == song.id) {
                _state.update { it.copy(albumArt = art) }
            }
        }
    }

    private fun cancelCoverLoad() {
        coverJob?.cancel()
        coverJob = null
    }

    // ---------------------------------------------------------------------
    // Persistence
    // ---------------------------------------------------------------------

    /** 当前真实进度：已 prepared 时读 MediaPlayer，否则用状态里记录的位置。 */
    private fun currentPositionMs(): Long {
        val mediaPlayer = player
        if (_state.value.isPrepared && mediaPlayer != null) {
            runCatching { mediaPlayer.currentPosition.toLong() }
                .getOrNull()
                ?.let { return it.coerceAtLeast(0L) }
        }
        return _state.value.positionMs.coerceAtLeast(0L)
    }

    /**
     * 立即把「当前歌曲 + 进度 + 播放模式」写入快照。
     * 空队列 / 未选曲 / 无 store 时直接返回，避免覆盖已有的有效状态
     * （例如权限未授予导致媒体库无法扫描）。
     */
    private fun persistNow() {
        val snapshot = _state.value
        val song = snapshot.currentSong ?: return
        if (snapshot.queue.isEmpty()) return
        // v0.9.8：直播不写断点快照，避免冷启动按快照自动联网重连。
        if (!RadioPlaybackRules.shouldPersistState(snapshot.isLive)) return
        // v0.9.1：有声书逐本进度独立持久化，不依赖 P4 快照是否有 store。
        persistAudiobookPositionFor(song)
        val store = stateStore ?: return
        store.savePlayback(song.id, currentPositionMs(), snapshot.mode)
    }

    /** 播放中的周期性保存：节流到每 1.5s 最多一次，避免 500ms 轮询反复写盘。 */
    private fun schedulePersist() {
        if (stateStore == null) return
        if (!RadioPlaybackRules.shouldPersistState(_state.value.isLive)) return
        if (persistJob?.isActive == true) return
        persistJob = scope.launch {
            delay(PERSIST_DEBOUNCE_MS)
            persistJob = null
            persistNow()
        }
    }

    private fun startProgressUpdates() {
        if (progressJob?.isActive == true) return
        // v0.9.1：start 之后再下发倍速——暂停态调用 setPlaybackParams 会把播放拉起来。
        applyPlaybackSpeedToPlayer()
        progressJob = scope.launch {
            while (isActive) {
                val mediaPlayer = player
                if (mediaPlayer != null && _state.value.isPrepared) {
                    val position = runCatching { mediaPlayer.currentPosition.toLong() }
                        .getOrDefault(_state.value.positionMs)
                    val duration = runCatching { mediaPlayer.duration.toLong() }
                        .getOrDefault(_state.value.durationMs)
                    _state.update {
                        val live = it.isLive
                        it.copy(
                            positionMs = if (live) 0L else position.coerceAtLeast(0L),
                            durationMs = if (live) 0L
                            else if (duration > 0L) duration else it.durationMs,
                        )
                    }
                }
                schedulePersist()
                tickAudiobookPosition()
                delay(PROGRESS_INTERVAL_MS)
            }
        }
    }

    private fun stopProgressUpdates() {
        progressJob?.cancel()
        progressJob = null
    }

    private fun releasePlayer() {
        // v0.7.0 INN：先解绑均衡器，再释放 MediaPlayer，避免悬挂的音频效果。
        audioTuner.release()
        player?.let { mediaPlayer ->
            runCatching {
                mediaPlayer.setOnPreparedListener(null)
                mediaPlayer.setOnCompletionListener(null)
                mediaPlayer.setOnErrorListener(null)
                mediaPlayer.setOnSeekCompleteListener(null)
            }
            runCatching { mediaPlayer.reset() }
            runCatching { mediaPlayer.release() }
        }
        player = null
        cancelLiveJobs()
    }

    // ---------------------------------------------------------------------
    // v0.9.1 有声书：倍速 + 逐本续播
    // ---------------------------------------------------------------------

    /** v0.9.2：所有曲目都有倍速；按曲目类型取对应那一套（音乐默认 1.0×）。 */
    private fun speedFor(song: MusicData?): Float =
        PlaybackSpeedState.selected(song?.isAudiobook == true, speeds)

    /**
     * 打开一本有声书时的续播位置：
     * 优先本次 P4 快照（同一本书重新进入进程），否则读逐本保存的位置；
     * 未播放到一半的有效记录才续播，播完的从 0 开始。
     */
    private fun audiobookResumeMs(song: MusicData, snapshotPositionMs: Long = 0L): Long {
        if (!song.isAudiobook) return snapshotPositionMs
        val stored = audiobookPositions.load(song.id)
        val candidate = if (snapshotPositionMs > 0L) snapshotPositionMs else stored
        val duration = song.duration.takeIf { it > 0L } ?: _state.value.durationMs
        return AudiobookResume.resumePosition(candidate, duration)
    }

    private fun publishResumeNotice(positionMs: Long) {
        if (positionMs <= 0L) return
        _state.update {
            it.copy(
                resumeNoticePositionMs = positionMs,
                resumeNoticeCount = it.resumeNoticeCount + 1,
            )
        }
    }

    /** 只有当前曲目是有声书且位置有效时才写入，避免用 0 覆盖旧进度。 */
    private fun persistAudiobookPositionFor(song: MusicData?) {
        if (song == null || !song.isAudiobook) return
        val position = currentPositionMs()
        val duration = _state.value.durationMs.takeIf { it > 0L } ?: song.duration
        AudiobookResume.positionToSave(position, duration)
            ?.let {
                audiobookPositions.save(song.id, it)
                // v0.9.5：单章位置照旧保存，同时刷新「书断点」的章内位置。
                persistBookProgressFor(song, it)
            }
    }

    /** v0.9.5：把当前章 + 章内位置写入按书断点；非有声书静默跳过。 */
    private fun persistBookProgressFor(song: MusicData?, positionMs: Long) {
        if (song == null || !song.isAudiobook) return
        audiobookBookProgress.save(
            AudiobookLibrary.bookKey(song),
            song.id,
            positionMs.coerceAtLeast(0L),
        )
    }

    /** 播放中的 5s 心跳（进度轮询每 500ms 一拍，10 拍落盘一次）。 */
    private fun tickAudiobookPosition() {
        val song = _state.value.currentSong ?: return
        if (!song.isAudiobook || !_state.value.isPlaying) return
        progressTicks += 1
        if (progressTicks % AUDIOBOOK_PERSIST_TICKS == 0) {
            persistAudiobookPositionFor(song)
        }
    }

    /** 播控面板的倍速按钮：0.75/1.0/1.25/1.5/2.0 循环，只改当前曲目类型那一套。 */
    fun cyclePlaybackSpeed(): Float {
        val song = _state.value.currentSong ?: return AudiobookSpeed.DEFAULT
        // v0.9.8：直播不支持倍速，点按保持原值。
        if (!RadioPlaybackRules.speedSupported(song.isLive)) return _state.value.speed
        val (updated, next) = PlaybackSpeedState.cycle(song.isAudiobook, speeds)
        speeds = updated
        speedStore.save(song.isAudiobook, next)
        _state.update { it.copy(speed = next) }
        // 暂停态不下发：MediaPlayer.seekTo 之外的 setPlaybackParams 会把它拉起来。
        if (_state.value.isPlaying) applyPlaybackSpeedToPlayer()
        return next
    }

    /** 兼容 v0.9.1 调用名：现在对所有曲目生效。 */
    fun cycleAudiobookSpeed(): Float = cyclePlaybackSpeed()

    /** 设置当前曲目类型的倍速；另一类曲目的倍速保持不变。 */
    fun setPlaybackSpeed(speed: Float): Float {
        val song = _state.value.currentSong ?: return AudiobookSpeed.normalize(speed)
        if (!RadioPlaybackRules.speedSupported(song.isLive)) return _state.value.speed
        val next = AudiobookSpeed.normalize(speed)
        speeds = PlaybackSpeedState.withSpeed(song.isAudiobook, speeds, next)
        speedStore.save(song.isAudiobook, next)
        _state.update { it.copy(speed = next) }
        if (_state.value.isPlaying) applyPlaybackSpeedToPlayer()
        return next
    }

    /** 兼容 v0.9.1 调用名。 */
    fun setAudiobookSpeed(speed: Float): Float = setPlaybackSpeed(speed)

    private fun applyPlaybackSpeedToPlayer() {
        val mediaPlayer = player ?: return
        val song = _state.value.currentSong ?: return
        if (!RadioPlaybackRules.speedSupported(song.isLive)) return
        val speed = speedFor(song)
        runCatching {
            mediaPlayer.playbackParams = PlaybackParams()
                .setSpeed(speed)
                .setPitch(1f)
        }.onFailure { Log.w(TAG, "apply playback speed failed: $speed", it) }
    }

    private companion object {
        const val TAG = "PlaybackController"
        const val AUDIO_FOCUS_TAG = "AudioFocus"
        /** GAIN 自动恢复后延迟复核焦点稳定性的时间（过渡性 GAIN 防护，450–600ms）。 */
        const val RESUME_STABILITY_DELAY_MS = 500L
        const val PROGRESS_INTERVAL_MS = 500L
        const val PERSIST_DEBOUNCE_MS = 1_500L
        const val SKIP_DELAY_MS = 200L
        /** v0.9.8 · 直播连接超时：车机/模拟器首字节可能 8–18s，20s 兜底后停在当前台。 */
        // 国内电台在弱网/模拟器上首包可达 30–40s（实测 MEmu 2026-12-09），
    // 20s 会在流即将就绪时误杀，故放宽到 60s；仍保留上限避免永久卡在连接中。
    const val LIVE_CONNECT_TIMEOUT_MS = 60_000L
        /** 有声书位置心跳：10 × 500ms 进度轮询 ≈ 5s 一次。 */
        const val AUDIOBOOK_PERSIST_TICKS = 10
    }
}