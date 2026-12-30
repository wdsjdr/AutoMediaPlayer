package com.example.automediaplayer.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import androidx.core.content.ContextCompat
import com.example.automediaplayer.R
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * v0.7.0 INN：全屏音频可视化。
 *
 * 只做“节奏可视化”：由播放进度与暂停状态驱动合成节拍，不做真实 FFT，
 * 因此不需要 RECORD_AUDIO，也不参与任何播放逻辑。60fps 由 Choreographer 驱动，
 * 暂停且余晖收敛后自动停帧，避免空转。
 */
class AudioVisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    private var isPlaying = false
    private var positionMs = 0L
    private var durationMs = 0L

    private var attached = false
    private var frameScheduled = false
    private var lastFrameNanos = 0L
    /** 只在播放时前进的动画时钟，暂停后画面停在当前相位并缓慢收敛。 */
    private var clockMs = 0f
    private var energy = 0f

    private val barCount = BAR_COUNT
    private val noise = FloatArray(barCount) { index ->
        // 固定相位的伪随机，保证同一根柱子节奏稳定（不是真实频谱）。
        val a = sin(index * 12.9898f) * 43758.5453f
        abs(a - kotlin.math.floor(a))
    }

    private val peakPhase = FloatArray(barCount) { index -> (index * 0.6180339f) % 1f }
    private val spectrumLevels = FloatArray(barCount)
    private val smoothedLevels = FloatArray(barCount)
    private var hasSpectrum = false

    private val colors = intArrayOf(
        ContextCompat.getColor(context, R.color.viz_bar_red),
        ContextCompat.getColor(context, R.color.viz_bar_pink),
        ContextCompat.getColor(context, R.color.viz_bar_blue),
    )

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.viz_bg)
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = ContextCompat.getColor(context, R.color.viz_ring)
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = blend(ContextCompat.getColor(context, R.color.viz_bar_pink), Color.WHITE, 0.25f)
    }

    private var glowShader: Shader? = null
    private var shaderWidth = 0
    private var shaderHeight = 0

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            frameScheduled = false
            if (!attached) return
            val dt = if (lastFrameNanos == 0L) {
                0f
            } else {
                ((frameTimeNanos - lastFrameNanos) / 1_000_000f).coerceIn(0f, 64f)
            }
            lastFrameNanos = frameTimeNanos
            clockMs += dt * if (isPlaying) 1f else 0.18f
            val target = if (isPlaying) 1f else 0.06f
            energy += (target - energy) * (dt / 180f).coerceIn(0f, 1f)
            invalidate()
            if (isPlaying || energy > 0.05f) scheduleFrame()
        }
    }

    fun setPlayback(playing: Boolean, positionMs: Long, durationMs: Long) {
        this.isPlaying = playing
        this.positionMs = positionMs.coerceAtLeast(0L)
        this.durationMs = durationMs.coerceAtLeast(0L)
        if (playing) scheduleFrame() else invalidate()
        invalidate()
    }

    /**
     * v0.8.1 · 真实 FFT：由 [Visualizer] 采集当前 audioSession 的频谱，64 段归一化后塞进来。
     * 传 null 表示回到内置合成节奏（未授权 / 会话失效 / 构造失败）。
     */
    fun setSpectrum(levels: FloatArray?) {
        if (levels == null) {
            hasSpectrum = false
            postInvalidateOnAnimation()
            return
        }
        val n = min(levels.size, barCount)
        for (i in 0 until n) spectrumLevels[i] = levels[i].coerceIn(0f, 1f)
        hasSpectrum = true
        postInvalidateOnAnimation()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        scheduleFrame()
    }

    override fun onDetachedFromWindow() {
        attached = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        frameScheduled = false
        super.onDetachedFromWindow()
    }

    private fun scheduleFrame() {
        if (!attached || frameScheduled) return
        frameScheduled = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == shaderWidth && h == shaderHeight) return
        shaderWidth = w
        shaderHeight = h
        glowShader = RadialGradient(
            w / 2f,
            h / 2f,
            max(1f, min(w, h) * 0.62f),
            intArrayOf(
                adjustAlpha(ContextCompat.getColor(context, R.color.viz_bar_red), 0.20f),
                adjustAlpha(ContextCompat.getColor(context, R.color.viz_bar_blue), 0.10f),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val maxRadius = min(w, h) / 2f

        glowPaint.shader = glowShader
        canvas.drawRect(0f, 0f, w, h, backgroundPaint)
        canvas.drawCircle(cx, cy, maxRadius, glowPaint)

        // 内圈的封面直径按 300dp 估算，柱条从封面外缘开始。
        val coverRadius = 125f * density
        val inner = max(maxRadius * 0.46f, coverRadius + 14f * density)
        val maxLen = max(18f * density, min(maxRadius - inner - 10f * density, 52f * density))

        // 两条静态参考环，压住深色背景的空白。
        canvas.drawCircle(cx, cy, inner, ringPaint)
        canvas.drawCircle(cx, cy, inner + maxLen * 0.62f, ringPaint)

        val progressRatio = if (durationMs > 0L) {
            (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
        } else {
            0f
        }
        // 合成节拍：播放时 0.55s 一拍，再接一层慢呼吸。
        val beatPhase = (clockMs / 550f) % 1f
        val beat = (1f - beatPhase) * (1f - beatPhase)
        val breathing = 0.5f + 0.5f * sin(clockMs / 1900f)
        val spin = clockMs / 9000f * (Math.PI * 2).toFloat()
        val live = 0.25f + 0.75f * energy

        for (i in 0 until barCount) {
            val angle = i * (Math.PI * 2 / barCount).toFloat() + spin
            val wave = 0.5f + 0.5f * sin(
                clockMs / 260f + noise[i] * PI2 + i * 0.55f,
            )
            val accent = 0.55f + 0.45f * sin(i * 0.31f + clockMs / 700f)
            val amp = if (hasSpectrum) {
                // 真实频谱：一点点跟随 + 自然回落，避免整屏乱跳
                smoothedLevels[i] += (spectrumLevels[i] - smoothedLevels[i]) * 0.35f
                smoothedLevels[i].coerceIn(0f, 1f)
            } else {
                (0.18f + 0.62f * wave * (0.55f + 0.45f * beat) + 0.25f * breathing) *
                    live * (0.65f + 0.35f * accent)
            }
            val length = (maxLen * amp.coerceIn(0f, 1f)).coerceAtLeast(2f * density)

            val cosA = cos(angle)
            val sinA = sin(angle)
            val startX = cx + cosA * inner
            val startY = cy + sinA * inner
            val endX = cx + cosA * (inner + length)
            val endY = cy + sinA * (inner + length)

            barPaint.color = barColor(i / barCount.toFloat(), (0.35f + 0.65f * amp).coerceIn(0f, 1f))
            barPaint.strokeWidth = (2.2f + 2.4f * amp) * density
            canvas.drawLine(startX, startY, endX, endY, barPaint)

            // 峰值小圆点，让画面更有“律动”层次。
            val peak = (length + 6f * density) * (0.55f + 0.45f * peakPhase[i])
            dotPaint.color = barColor(
                i / barCount.toFloat(),
                (0.20f + 0.45f * amp).coerceIn(0f, 1f),
            )
            canvas.drawCircle(
                cx + cosA * (inner + peak),
                cy + sinA * (inner + peak),
                1.6f * density,
                dotPaint,
            )
        }

        // 底部播放进度弧：用一条细弧指示当前曲目位置。
        barPaint.color = adjustAlpha(
            ContextCompat.getColor(context, R.color.viz_bar_pink),
            0.45f,
        )
        barPaint.strokeWidth = 2f * density
        val arcRadius = inner - 9f * density
        val startAngle = -90f + progressRatio * 360f
        val arcRect = android.graphics.RectF(
            cx - arcRadius,
            cy - arcRadius,
            cx + arcRadius,
            cy + arcRadius,
        )
        canvas.drawArc(arcRect, startAngle, 66f, false, barPaint)
    }

    private fun barColor(t: Float, alphaScale: Float): Int {
        val clamped = t.coerceIn(0f, 1f)
        val color = if (clamped < 0.55f) {
            blend(colors[0], colors[1], clamped / 0.55f)
        } else {
            blend(colors[1], colors[2], (clamped - 0.55f) / 0.45f)
        }
        return adjustAlpha(color, alphaScale)
    }

    private fun blend(from: Int, to: Int, t: Float): Int {
        val ratio = t.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * ratio).toInt(),
            (Color.red(from) + (Color.red(to) - Color.red(from)) * ratio).toInt(),
            (Color.green(from) + (Color.green(to) - Color.green(from)) * ratio).toInt(),
            (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * ratio).toInt(),
        )
    }

    private fun adjustAlpha(color: Int, alpha: Float): Int = Color.argb(
        (255 * alpha.coerceIn(0f, 1f)).toInt(),
        Color.red(color),
        Color.green(color),
        Color.blue(color),
    )

    private companion object {
        const val BAR_COUNT = 64
        const val PI2 = (Math.PI * 2).toFloat()
    }
}