package com.example.automediaplayer.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.Manifest
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.automediaplayer.R
import com.example.automediaplayer.databinding.ActivityVisualizerBinding
import com.example.automediaplayer.playback.MusicPlayService
import com.example.automediaplayer.playback.PlaybackState
import com.example.automediaplayer.safety.DriveMode
import com.example.automediaplayer.safety.DriveSafetyController
import com.example.automediaplayer.util.TimeUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.7.0 INN：音频可视化全屏页。
 *
 * - 只读 [MusicPlayService] 的 PlaybackState 并下发命令，播放所有权仍在 Service；
 * - 与主屏 / 通知 / MediaSession 共享同一 controller，操作实时同步；
 * - Service 未运行时直接关闭，不隐式拉起播放。
 */
class VisualizerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityVisualizerBinding
    private var service: MusicPlayService? = null
    private var bindRequested = false
    private var stateJob: Job? = null
    private var bindTimeout: Runnable? = null

    private val handler = Handler(Looper.getMainLooper())
    private var isUserSeeking = false
    private var driveBlockToastShown = false
    private var shownCoverSongId: Long? = null

    // v0.8.1 · 真实频谱（Visualizer + RECORD_AUDIO），失败/拒绝就回退合成节奏
    private var audioFx: Visualizer? = null
    private var attachedSessionId = 0
    private var peakLevel = 1f
    private var recordAsked = false
    private var fftLogCount = 0
    private var lastPlaying: Boolean? = null

    private val hidePlayButton = Runnable {
        binding.btnVisualPlayPause.animate().alpha(0f).setDuration(220L).start()
    }

    private val recordPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                Log.i(TAG, "RECORD_AUDIO granted")
                maybeAttachAudioVisualizer(force = true)
            } else {
                Log.i(TAG, "RECORD_AUDIO denied, fallback to synthetic spectrum")
                visualizerViewFallback(showHint = true)
            }
        }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val bound = (binder as? MusicPlayService.LocalBinder)?.getService()
            if (bound == null) {
                finish()
                return
            }
            bindTimeout?.let { handler.removeCallbacks(it) }
            bindTimeout = null
            service = bound
            startStateCollection(bound)
            maybeAttachAudioVisualizer()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVisualizerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        enableImmersiveMode()
        setupControls()
        observeDriveSafety()
    }

    /** v0.9.0 安全：行驶中必须退出可视化；finish 幂等，重复调用不会崩溃。
     *
     *  v0.9.7：副驾屏豁免——可视化落在非默认 display 时，行驶中也不退出。
     */
    private fun observeDriveSafety() {
        if (isOnPassengerDisplay()) {
            Log.i(TAG, "drive-safety: secondary display, skip finishForDriving")
            return
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                DriveSafetyController.state.collect { state ->
                    if (state.mode == DriveMode.DRIVING) finishForDriving()
                }
            }
        }
    }

    private fun finishForDriving() {
        if (isFinishing || isDestroyed) return
        if (!driveBlockToastShown) {
            driveBlockToastShown = true
            Toast.makeText(this, R.string.drive_visualizer_blocked, Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    /** v0.9.7：当前页面是否落在副驾屏（非默认 display）。 */
    private fun isOnPassengerDisplay(): Boolean =
        (display?.displayId ?: android.view.Display.DEFAULT_DISPLAY) !=
            android.view.Display.DEFAULT_DISPLAY

    override fun onStart() {
        super.onStart()
        DriveSafetyController.start(this)
        bindPlaybackService()
    }

    override fun onStop() {
        super.onStop()
        DriveSafetyController.stop(this)
        stateJob?.cancel()
        stateJob = null
        bindTimeout?.let { handler.removeCallbacks(it) }
        bindTimeout = null
        if (bindRequested) {
            runCatching { unbindService(serviceConnection) }
            bindRequested = false
        }
        releaseAudioVisualizer()
        service = null
    }

    private fun bindPlaybackService() {
        if (bindRequested) return
        bindRequested = true
        val bound = runCatching {
            // 不 AUTO_CREATE：Service 没在跑就说明当前没有可可视化的播放会话。
            bindService(
                Intent(this, MusicPlayService::class.java),
                serviceConnection,
                0,
            )
        }.getOrDefault(false)
        if (!bound) {
            bindRequested = false
            finish()
            return
        }
        val timeout = Runnable {
            if (service == null && !isFinishing) finish()
        }
        bindTimeout = timeout
        handler.postDelayed(timeout, BIND_TIMEOUT_MS)
    }

    private fun startStateCollection(bound: MusicPlayService) {
        stateJob?.cancel()
        stateJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                bound.controller.state.collect { state -> render(state) }
            }
        }
    }

    private fun togglePlaybackWithFeedback() {
        service?.controller?.togglePlayPause()
        revealPlayButton()
        binding.coverVisual.animate()
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(90L)
            .withEndAction {
                binding.coverVisual.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(140L)
                    .start()
            }
            .start()
    }

    private fun setupControls() = with(binding) {
        btnVisualClose.setOnClickListener { finish() }

        btnVisualPrevious.setOnClickListener {
            service?.controller?.previous()
        }
        btnVisualNext.setOnClickListener {
            service?.controller?.next()
        }
        btnVisualPlayPause.setOnClickListener {
            togglePlaybackWithFeedback()
        }
        // v0.8.0 · UI fix — 点封面本身也能播放/暂停，并给出按下反馈
        coverVisual.setOnClickListener {
            togglePlaybackWithFeedback()
        }

        seekVisual.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    seekBar: SeekBar?,
                    progress: Int,
                    fromUser: Boolean,
                ) {
                    if (!fromUser) return
                    textVisualElapsed.text =
                        TimeUtils.formatDuration(durationMs() * progress / 100)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    isUserSeeking = true
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    isUserSeeking = false
                    val target = durationMs() * (seekBar?.progress ?: 0) / 100
                    service?.controller?.seekTo(target)
                }
            },
        )
    }

    private fun durationMs(): Long {
        val state = service?.controller?.state?.value ?: return 0L
        return state.durationMs.takeIf { it > 0L } ?: state.currentSong?.duration ?: 0L
    }

    private fun render(state: PlaybackState) = with(binding) {
        val song = state.currentSong
        textVisualTitle.text = song?.title?.takeIf { it.isNotBlank() }
            ?: getString(R.string.no_song_selected)
        textVisualArtist.text = song?.artist?.takeIf { it.isNotBlank() }
            ?: getString(R.string.unknown_artist)
        textVisualGlyph.text =
            song?.title?.trim()?.take(1)?.takeIf { it.isNotBlank() } ?: "♪"

        val duration = state.durationMs.takeIf { it > 0L } ?: song?.duration ?: 0L
        textVisualDuration.text = TimeUtils.formatDuration(duration)
        if (!isUserSeeking) {
            textVisualElapsed.text = TimeUtils.formatDuration(state.positionMs)
            seekVisual.progress = progressPercent(state.positionMs, duration)
        }

        btnVisualPlayPause.setImageResource(
            if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play,
        )
        btnVisualPlayPause.contentDescription =
            getString(if (state.isPlaying) R.string.pause else R.string.play)
        coverVisual.contentDescription =
            getString(if (state.isPlaying) R.string.pause else R.string.play)

        visualizerView.setPlayback(state.isPlaying, state.positionMs, duration)
        maybeAttachAudioVisualizer()
        syncPlayButtonVisibility(state.isPlaying)
        renderCover(state)
    }

    private fun renderCover(state: PlaybackState) = with(binding) {
        val art = state.albumArt
        val songId = state.currentSong?.id
        val key = if (art != null) songId else null
        if (key == shownCoverSongId) return
        shownCoverSongId = key

        if (art != null && songId != null) {
            imageVisualCover.setImageBitmap(art)
            imageVisualCover.visibility = View.VISIBLE
            textVisualGlyph.visibility = View.GONE
        } else {
            imageVisualCover.setImageDrawable(null)
            imageVisualCover.visibility = View.GONE
            textVisualGlyph.visibility = View.VISIBLE
        }
    }

    private fun progressPercent(positionMs: Long, durationMs: Long): Int {
        if (durationMs <= 0L) return 0
        return ((positionMs.coerceAtLeast(0L) * 100) / durationMs).toInt().coerceIn(0, 100)
    }

    // ---------------------------------------------------------------------
    // v0.8.1 · 真实频谱（Visualizer）+ 回退 + 播放键自动隐藏
    // ---------------------------------------------------------------------

    private fun hasRecordPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun maybeAttachAudioVisualizer(force: Boolean = false) {
        val session = service?.controller?.currentAudioSessionId ?: 0
        if (session == 0) {
            visualizerViewFallback(showHint = false)
            return
        }
        if (!force && audioFx != null && attachedSessionId == session) return
        if (!hasRecordPermission()) {
            visualizerViewFallback(showHint = true)
            if (!recordAsked) {
                recordAsked = true
                runCatching {
                    recordPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            return
        }
        attachAudioVisualizer(session)
    }

    private fun attachAudioVisualizer(session: Int) {
        releaseAudioVisualizer()
        runCatching {
            val fx = Visualizer(session)
            fx.captureSize = min(Visualizer.getCaptureSizeRange()[1], 1024)
            fx.setDataCaptureListener(
                object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(
                        visualizer: Visualizer?,
                        waveform: ByteArray?,
                        samplingRate: Int,
                    ) = Unit

                    override fun onFftDataCapture(
                        visualizer: Visualizer?,
                        fft: ByteArray?,
                        samplingRate: Int,
                    ) {
                        if (fft == null) return
                        runCatching {
                            val bands = bandsFromFft(fft)
                            binding.visualizerView.setSpectrum(bands)
                            if (fftLogCount++ % 40 == 0) {
                                val raw = fft.maxOfOrNull { kotlin.math.abs(it.toInt()) } ?: 0
                                Log.i(TAG, "fft peak=${bands.maxOrNull() ?: 0f} raw=$raw")
                            }
                        }
                    }
                },
                Visualizer.getMaxCaptureRate() / 2,
                false,
                true,
            )
            fx.enabled = true
            audioFx = fx
            attachedSessionId = session
            binding.textVisualMode.visibility = View.GONE
            Log.i(TAG, "Visualizer attached, session=$session fft=${fx.captureSize}")
        }.onFailure {
            Log.w(TAG, "Visualizer attach failed, fallback to synthetic", it)
            runCatching { audioFx?.release() }
            audioFx = null
            attachedSessionId = 0
            visualizerViewFallback(showHint = true)
        }
    }

    private fun releaseAudioVisualizer() {
        runCatching { audioFx?.enabled = false }
        runCatching { audioFx?.release() }
        audioFx = null
        attachedSessionId = 0
        runCatching { binding.visualizerView.setSpectrum(null) }
    }

    private fun visualizerViewFallback(showHint: Boolean) {
        if (audioFx != null) return
        runCatching {
            binding.visualizerView.setSpectrum(null)
            binding.textVisualMode.text = getString(R.string.viz_fft_synthetic)
            binding.textVisualMode.visibility = if (showHint) View.VISIBLE else View.GONE
        }
    }

    /** FFT（1024 字节 = 512 bin）→ 64 段对数分频 → 0..1；自适应峰值 + 开方压缩。 */
    private fun bandsFromFft(fft: ByteArray): FloatArray {
        val bins = fft.size / 2
        if (bins < 4) return FloatArray(64)
        val out = FloatArray(64)
        val minBin = 2
        val maxBin = min(bins - 1, 400)
        val span = (maxBin - minBin).coerceAtLeast(1)
        for (i in 0 until 64) {
            val start = minBin + span * i / 64
            val end = (minBin + span * (i + 1) / 64).coerceAtLeast(start + 1)
            var sum = 0f
            var count = 0
            for (b in start until end) {
                if (b >= bins) break
                val re = fft[2 * b].toFloat()
                val im = fft[2 * b + 1].toFloat()
                sum += sqrt(re * re + im * im)
                count++
            }
            out[i] = if (count > 0) sum / count else 0f
        }
        var maxVal = 0f
        for (v in out) if (v > maxVal) maxVal = v
        peakLevel = maxOf(maxVal, peakLevel * 0.92f).coerceAtLeast(1f)
        for (i in 0 until 64) {
            out[i] = (sqrt(out[i] / peakLevel) * 1.15f).coerceIn(0f, 1f)
        }
        return out
    }

    private fun revealPlayButton() {
        val button = binding.btnVisualPlayPause
        button.animate().cancel()
        button.alpha = 1f
        handler.removeCallbacks(hidePlayButton)
        if (lastPlaying == true) handler.postDelayed(hidePlayButton, 2_500L)
    }

    /** 播放中显示 2.5s 后淡出；暂停保持可见。只在播放状态切换时重新计时。 */
    private fun syncPlayButtonVisibility(playing: Boolean) {
        if (lastPlaying == playing) return
        lastPlaying = playing
        if (playing) {
            revealPlayButton()
        } else {
            handler.removeCallbacks(hidePlayButton)
            binding.btnVisualPlayPause.animate().cancel()
            binding.btnVisualPlayPause.alpha = 1f
        }
    }

    private fun enableImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private companion object {
        const val BIND_TIMEOUT_MS = 2_000L
        const val TAG = "VisualizerActivity"
    }
}