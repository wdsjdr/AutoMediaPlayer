package com.example.automediaplayer.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.TextView
import com.example.automediaplayer.R
import com.example.automediaplayer.databinding.PresentationPassengerBinding
import com.example.automediaplayer.innovation.InnovationSettings
import com.example.automediaplayer.lyrics.LrcLine
import com.example.automediaplayer.lyrics.LrcParser
import com.example.automediaplayer.lyrics.Lyrics
import com.example.automediaplayer.lyrics.LyricsRepository
import com.example.automediaplayer.model.MusicData
import com.example.automediaplayer.model.PlayMode
import com.example.automediaplayer.playback.PlaybackController
import com.example.automediaplayer.playback.PlaybackState
import com.example.automediaplayer.util.TimeUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * 副驾界面的宿主无关控制器。
 *
 * 原先渲染 / 歌词 / 歌姬 / 播控逻辑全部写在 `PassengerPresentation` 里；改为真实
 * Activity（[PassengerDisplayActivity]）承载副屏后，这部分逻辑抽到这里，由 Activity
 * 负责生命周期、Service 绑定与显示器跳转。
 *
 * - 仅读取 [PlaybackController.state]，并通过同一个 controller 下发播放命令；
 * - 不持有 Service / Activity，不自行启动或关闭任何窗口；
 * - 内部跳转（设置 / 点歌）与关闭 × 通过回调交还给宿主处理。
 */
class PassengerScreenController(
    private val context: Context,
    private val binding: PresentationPassengerBinding,
    private val scope: CoroutineScope,
    private val playbackController: PlaybackController,
    private val onOpenSettings: () -> Unit,
    private val onOpenMain: () -> Unit,
    private val onClose: () -> Unit,
) {
    private val lyricsRepository = LyricsRepository()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var started = false
    private var released = false
    private var renderJob: Job? = null

    // ---- 歌词加载状态 ----
    private var lyricLoadJob: Job? = null
    private var lyricSongId: Long? = null
    private var currentLyrics: Lyrics? = null
    private var currentLyricIndex: Int = Int.MIN_VALUE
    private var boundLyricLines: List<LrcLine>? = null
    private var boundLyricDurationMs: Long = -1L

    // ---- 歌姬 ----
    private var mascotEnabled = false
    private var mascotFallbackActive = false
    /** 最近一次下发给歌姬的歌唱状态；null 表示尚未下发（或已释放）。 */
    private var mascotSinging: Boolean? = null
    private var lastMascotMood: String? = null
    private var lastBubbleIndex: Int = -1
    private var bubbleGeneration = 0
    private var bubbleHideTask: Runnable? = null

    /** 挂接控件监听、初始化歌姬并开始收集播放状态。重复调用无副作用。 */
    fun start() {
        if (started || released) return
        started = true
        setupControls()
        setupMascot()
        renderJob = scope.launch {
            playbackController.state.collect { state -> render(state) }
        }
    }

    /** 释放歌姬 / 协程 / 回调；宿主 onStop 或 onDestroy 时调用，重复调用安全。 */
    fun release() {
        if (released) return
        released = true
        mainHandler.removeCallbacksAndMessages(null)
        bubbleGeneration++
        bubbleHideTask = null
        mascotSinging = null
        lyricLoadJob?.cancel()
        lyricLoadJob = null
        renderJob?.cancel()
        renderJob = null
        currentLyrics = null
        runCatching { binding.lyricsView.onSeek = null }
        runCatching {
            binding.textMascotBubble.animate().cancel()
            binding.mascotView.onReady = null
            binding.mascotView.onTap = null
            binding.mascotView.onError = null
            binding.mascotView.destroy()
        }.onFailure { Log.w(TAG, "释放副驾歌姬失败", it) }
    }

    private fun setupControls() = with(binding) {
        btnPrevious.setOnClickListener { playbackController.previous() }
        btnNext.setOnClickListener { playbackController.next() }
        btnPlayPause.setOnClickListener { playbackController.togglePlayPause() }
        btnRewind.setOnClickListener { seekBy(-SEEK_STEP_MS) }
        btnForward.setOnClickListener { seekBy(SEEK_STEP_MS) }
        btnClosePassenger.setOnClickListener { onClose() }
        btnPassengerSettings.setOnClickListener { onOpenSettings() }
        btnPassengerLibrary.setOnClickListener { onOpenMain() }
        lyricsView.onSeek = { timeMs ->
            val state = playbackController.state.value
            if (!state.isLive && state.currentSong != null) {
                playbackController.seekTo(timeMs.coerceAtLeast(0L))
            }
        }
    }

    private fun seekBy(deltaMs: Long) {
        val state = playbackController.state.value
        if (state.isLive) return
        val song = state.currentSong ?: return
        val duration = state.durationMs.takeIf { it > 0L }
            ?: song.duration.takeIf { it > 0L }
            ?: Long.MAX_VALUE
        val target = (state.positionMs + deltaMs).coerceIn(0L, duration)
        playbackController.seekTo(target)
    }

    // ---------------------------------------------------------------------
    // 副驾歌姬（模型资产可选；未内置时直接回退封面）
    // ---------------------------------------------------------------------

    private fun setupMascot() = with(binding) {
        if (!hasMascotAssets()) {
            Log.i(TAG, "未内置副驾歌姬资产，直接回退封面")
            mascotEnabled = false
            mascotFallbackActive = true
            showMascotFallback()
            return@with
        }
        val enabled = InnovationSettings.isMascotEnabled(context)
        mascotEnabled = enabled
        if (!enabled) {
            mascotFallbackActive = true
            showMascotFallback()
            return@with
        }
        mascotFallbackActive = false
        stageFallback.visibility = View.GONE
        mascotView.visibility = View.VISIBLE
        mascotView.onReady = {
            if (!mascotFallbackActive) mascotView.greeting()
        }
        mascotView.onTap = { onMascotTapped() }
        mascotView.onError = { message ->
            Log.w(TAG, "副驾歌姬加载失败，回退封面: $message")
            fallbackMascot()
        }
    }

    private fun fallbackMascot() {
        if (mascotFallbackActive) return
        mascotFallbackActive = true
        mascotSinging = null
        binding.mascotView.onReady = null
        binding.mascotView.onTap = null
        binding.mascotView.onError = null
        runCatching { binding.mascotView.destroy() }
            .onFailure { Log.w(TAG, "销毁副驾歌姬失败", it) }
        showMascotFallback()
    }

    private fun showMascotFallback() = with(binding) {
        hideMascotBubble()
        mascotView.visibility = View.GONE
        stageFallback.visibility = View.VISIBLE
    }

    /** 公开版不内置 `assets/live2d/`；目录缺失或为空时不创建 WebView，直接走封面回退。 */
    private fun hasMascotAssets(): Boolean = runCatching {
        !context.assets.list(LIVE2D_ASSET_DIR).isNullOrEmpty()
    }.getOrDefault(false)

    private fun onMascotTapped() {
        if (mascotFallbackActive) return
        val reaction = PassengerUiLogic.nextMascotReaction(
            prevMood = lastMascotMood,
            prevBubbleIndex = lastBubbleIndex,
            moodRoll = Random.nextInt(PassengerUiLogic.MASCOT_MOODS.size),
            bubbleRoll = Random.nextInt(PassengerUiLogic.MASCOT_BUBBLE_COUNT),
        )
        lastMascotMood = reaction.mood
        lastBubbleIndex = reaction.bubbleIndex
        binding.mascotView.react(reaction.mood)
        showMascotBubble(context.getString(mascotBubbleRes(reaction.bubbleIndex)))
    }

    private fun mascotBubbleRes(index: Int): Int =
        when (PassengerUiLogic.mascotBubbleResIndex(index)) {
            0 -> R.string.mascot_bubble_1
            1 -> R.string.mascot_bubble_2
            2 -> R.string.mascot_bubble_3
            3 -> R.string.mascot_bubble_4
            4 -> R.string.mascot_bubble_5
            else -> R.string.mascot_bubble_6
        }

    private fun showMascotBubble(text: String) {
        val bubble = binding.textMascotBubble
        bubbleGeneration++
        val generation = bubbleGeneration
        bubbleHideTask?.let { mainHandler.removeCallbacks(it) }
        bubble.animate().cancel()
        bubble.text = text
        bubble.alpha = 0f
        bubble.visibility = View.VISIBLE
        bubble.animate()
            .alpha(1f)
            .setDuration(PassengerUiLogic.BUBBLE_FADE_MS)
            .start()
        val hide = Runnable {
            if (generation != bubbleGeneration) return@Runnable
            bubble.animate().cancel()
            bubble.animate()
                .alpha(0f)
                .setDuration(PassengerUiLogic.BUBBLE_FADE_MS)
                .withEndAction {
                    if (generation == bubbleGeneration) {
                        bubble.visibility = View.GONE
                    }
                }
                .start()
        }
        bubbleHideTask = hide
        mainHandler.postDelayed(hide, PassengerUiLogic.BUBBLE_VISIBLE_MS)
    }

    private fun hideMascotBubble() {
        bubbleGeneration++
        bubbleHideTask?.let { mainHandler.removeCallbacks(it) }
        bubbleHideTask = null
        val bubble = binding.textMascotBubble
        bubble.animate().cancel()
        bubble.visibility = View.GONE
    }

    private fun tickMascot(state: PlaybackState) {
        if (mascotFallbackActive || !mascotEnabled) return
        val singing = PassengerUiLogic.shouldMascotSing(state.isPlaying, state.isLoading)
        if (mascotSinging != singing) {
            mascotSinging = singing
            binding.mascotView.setSinging(singing)
        }
    }

    // ---------------------------------------------------------------------
    // 状态渲染
    // ---------------------------------------------------------------------

    private fun render(state: PlaybackState) = with(binding) {
        val song = state.currentSong
        val live = state.isLive
        applyTitle(
            textTitle,
            song?.title?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.no_song_selected),
        )
        textArtist.text = when {
            live -> context.getString(R.string.radio_network)
            else -> song?.artist?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.unknown_artist)
        }
        textAlbum.text = when {
            live -> context.getString(R.string.radio_live)
            else -> song?.album?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.unknown_album)
        }

        val duration = state.durationMs.takeIf { it > 0L } ?: song?.duration ?: 0L
        if (live) {
            val liveLabel = context.getString(R.string.radio_live)
            textElapsed.text = liveLabel
            textDuration.text = liveLabel
            progressPlayback.progress = 0
            progressPlayback.isEnabled = false
            progressPlayback.alpha = LIVE_PROGRESS_ALPHA
        } else {
            textElapsed.text = TimeUtils.formatDuration(state.positionMs)
            textDuration.text = TimeUtils.formatDuration(duration)
            progressPlayback.progress = progressOf(state.positionMs, duration)
            progressPlayback.isEnabled = true
            progressPlayback.alpha = 1f
        }

        textQueue.text = queueSummary(state)
        renderLyrics(state)
        tickMascot(state)

        btnPlayPause.setImageResource(
            if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play,
        )
        btnPlayPause.contentDescription =
            context.getString(if (state.isPlaying) R.string.pause else R.string.play)
        val enabled = song != null
        btnPlayPause.isEnabled = enabled
        btnPrevious.isEnabled = enabled
        btnNext.isEnabled = enabled
        val seekEnabled = enabled && !live
        btnRewind.isEnabled = seekEnabled
        btnForward.isEnabled = seekEnabled

        renderCover(state)
    }

    private fun applyTitle(view: TextView, text: String) {
        if (view.text.toString() != text) {
            view.text = text
        }
    }

    private fun renderLyrics(state: PlaybackState) {
        val live = state.isLive
        val song = state.currentSong ?: state.queue.getOrNull(state.currentIndex)
        val durationMs = state.durationMs.takeIf { it > 0L } ?: song?.duration ?: 0L
        binding.lyricsView.setPlayback(
            positionMs = if (live) 0L else state.positionMs,
            isPlaying = state.isPlaying && !live,
            speed = state.speed,
        )

        if (song == null || live) {
            resetLyricState()
            lyricSongId = null
        } else if (song.id != lyricSongId) {
            resetLyricState()
            lyricSongId = song.id
            startLyricLoad(song)
        }

        val lyrics = currentLyrics
        val kind = PassengerUiLogic.lyricEmptyKind(
            hasSong = song != null && !live,
            isLive = live && song != null,
            isLoading = lyricLoadJob?.isActive == true,
            hasLyrics = lyrics != null,
        )
        when (kind) {
            PassengerUiLogic.LyricEmptyKind.NO_SONG -> {
                binding.lyricsView.setEmptyText(context.getString(R.string.passenger_empty))
                bindLyricsLines(emptyList(), 0L)
            }

            PassengerUiLogic.LyricEmptyKind.LIVE -> {
                binding.lyricsView.setEmptyText(context.getString(R.string.radio_lyric_placeholder))
                bindLyricsLines(emptyList(), durationMs)
            }

            PassengerUiLogic.LyricEmptyKind.NONE -> {
                val loaded = lyrics ?: return
                binding.lyricsView.setEmptyText("")
                bindLyricsLines(loaded.lines, durationMs)
                currentLyricIndex = LrcParser.findLineIndex(loaded.lines, state.positionMs)
            }

            PassengerUiLogic.LyricEmptyKind.LOADING -> {
                binding.lyricsView.setEmptyText("")
                bindLyricsLines(emptyList(), durationMs)
            }

            PassengerUiLogic.LyricEmptyKind.NO_LYRICS -> {
                binding.lyricsView.setEmptyText(context.getString(R.string.lyrics_empty))
                bindLyricsLines(emptyList(), durationMs)
            }
        }
    }

    private fun resetLyricState() {
        lyricLoadJob?.cancel()
        lyricLoadJob = null
        currentLyrics = null
        currentLyricIndex = Int.MIN_VALUE
    }

    private fun bindLyricsLines(lines: List<LrcLine>, durationMs: Long) {
        if (boundLyricLines === lines && boundLyricDurationMs == durationMs) return
        boundLyricLines = lines
        boundLyricDurationMs = durationMs
        binding.lyricsView.setLyrics(lines, durationMs)
    }

    private fun startLyricLoad(song: MusicData) {
        lyricLoadJob?.cancel()
        lyricLoadJob = scope.launch {
            val lyrics = try {
                lyricsRepository.load(song)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(TAG, "读取歌词失败 songId=${song.id}", error)
                null
            }
            if (song.id != lyricSongId) return@launch
            lyricLoadJob = null
            currentLyrics = lyrics
            currentLyricIndex = Int.MIN_VALUE
            renderLyrics(playbackController.state.value)
        }
    }

    private fun renderCover(state: PlaybackState) = with(binding) {
        val art = state.albumArt
        val glyph = state.currentSong?.title?.trim()?.take(1)
            ?.takeIf { it.isNotBlank() } ?: "?"
        if (art != null) {
            imageCover.setImageBitmap(art)
            imageCover.visibility = View.VISIBLE
            textCoverGlyph.visibility = View.GONE
            imageStageCover.setImageBitmap(art)
            imageStageCover.visibility = View.VISIBLE
            textStageCoverGlyph.visibility = View.GONE
        } else {
            imageCover.setImageDrawable(null)
            imageCover.visibility = View.GONE
            textCoverGlyph.visibility = View.VISIBLE
            textCoverGlyph.text = glyph
            imageStageCover.setImageDrawable(null)
            imageStageCover.visibility = View.GONE
            textStageCoverGlyph.visibility = View.VISIBLE
            textStageCoverGlyph.text = glyph
        }
    }

    private fun queueSummary(state: PlaybackState): String {
        val size = state.queue.size
        if (size == 0) return context.getString(R.string.passenger_empty)
        val next = nextTitle(state)
        return if (next != null) {
            context.getString(R.string.passenger_queue_next_format, size, next)
        } else {
            context.getString(R.string.passenger_queue_format, size)
        }
    }

    private fun nextTitle(state: PlaybackState): String? {
        if (state.mode == PlayMode.SHUFFLE) return null
        val size = state.queue.size
        if (size <= 1) return null
        val nextIndex = (state.currentIndex + 1).takeIf { it in 0 until size } ?: return null
        return state.queue[nextIndex].title.takeIf { it.isNotBlank() }
    }

    private fun progressOf(positionMs: Long, durationMs: Long): Int {
        if (durationMs <= 0L) return 0
        return ((positionMs.coerceAtLeast(0L) * PROGRESS_MAX) / durationMs)
            .toInt()
            .coerceIn(0, PROGRESS_MAX)
    }

    private companion object {
        const val TAG = "PassengerScreen"
        const val LIVE2D_ASSET_DIR = "live2d"
        const val SEEK_STEP_MS = 10_000L
        const val PROGRESS_MAX = 1_000
        const val LIVE_PROGRESS_ALPHA = 0.45f
    }
}
