package com.example.automediaplayer.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import com.example.automediaplayer.R
import com.example.automediaplayer.lyrics.LrcLine
import com.example.automediaplayer.lyrics.LrcParser
import com.example.automediaplayer.lyrics.LyricProgress
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * v0.10.0 · 副驾自绘歌词视图。
 *
 * 能力：
 * - 以当前行（30sp 中等字重）居中，上下各显示最多 2 行邻行（17sp），当前行下方显示翻译（16sp）；
 * - 当前行按 [LyricProgress.lineProgress] 做卡拉 OK 式填充：先画底色（text_primary 约 40% 透明度），
 *   再按已播放比例裁剪并覆盖 accent 色；
 * - [setPlayback] 用 `SystemClock.uptimeMillis` 记录锚点，40ms 定时器按
 *   [PassengerUiLogic.extrapolatePosition] 外推播放位置，切行时 320ms ease-out 平滑滚动；
 * - 上下拖动浏览歌词（每 64dp 换一行，不改变播放进度），停止交互 1.5s 后 360ms 平滑回到当前行并清浏览态；
 * - 未拖动时轻触某一行触发 [onSeek]，并重置浏览态；
 * - 无歌词时居中绘制 [setEmptyText] 文案；浏览时底部显示拖动提示。
 *
 * 所有绘制均用 [invalidate] 驱动，不依赖动画结束回调；离开窗口时移除定时器与触摸状态。
 */
class PassengerLyricsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    /** 轻触某一行歌词时回调该行起始时间（毫秒）；拖动浏览不触发。 */
    var onSeek: ((Long) -> Unit)? = null

    private val density = resources.displayMetrics.density

    private val handler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val dragStepPx = dp(64f)
    private val paddingH = dpInt(8f)
    private val rowGapPx = dp(18f)
    private val translationGapPx = dpInt(6f)

    private val textPrimary = ContextCompat.getColor(context, R.color.text_primary)
    private val textSecondary = ContextCompat.getColor(context, R.color.text_secondary)
    private val textTertiary = ContextCompat.getColor(context, R.color.text_tertiary)
    private val accentColor = ContextCompat.getColor(context, R.color.accent)

    private val currentBaseColor = withAlpha(textPrimary, 0x66)
    private val neighborNearColor = withAlpha(textPrimary, (255 * 0.62f).roundToInt())
    private val neighborFarColor = withAlpha(textPrimary, (255 * 0.34f).roundToInt())
    private val translationBaseColor = withAlpha(textSecondary, 0xCC)
    private val dragHintText: String = context.getString(R.string.passenger_lyrics_drag_hint)

    private val mediumTypeface: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val regularTypeface: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

    private val currentPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(30f)
        typeface = mediumTypeface
        color = currentBaseColor
    }
    private val neighborPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(17f)
        typeface = regularTypeface
        color = neighborNearColor
    }
    private val translationPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(16f)
        typeface = regularTypeface
        color = translationBaseColor
    }
    private val emptyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(18f)
        typeface = regularTypeface
        color = textSecondary
        textAlign = Paint.Align.LEFT
    }
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(12f)
        typeface = regularTypeface
        color = textTertiary
        textAlign = Paint.Align.LEFT
    }

    // ---- 歌词数据与播放锚点 ----
    private var lines: List<LrcLine> = emptyList()
    private var emptyText: String = ""
    private var songDurationMs: Long = 0L
    private var currentIndex: Int = UNKNOWN_INDEX

    private var positionAnchorMs: Long = 0L
    private var anchorElapsedMs: Long = 0L
    private var isPlaying: Boolean = false
    private var playbackSpeed: Float = 1f

    // ---- 浏览 / 拖动 / 聚焦 ----
    private var isBrowsing: Boolean = false
    private var isDragging: Boolean = false
    private var browseOffset: Int = 0
    private var lastInteractionMs: Long = 0L

    private var pointerActive: Boolean = false
    private var downY: Float = 0f
    private var appliedDragSteps: Int = 0
    private var tappedRow: Int = -1

    // ---- 布局缓存 ----
    private var layoutWidthPx: Int = 0
    private var cacheWidth: Int = -1
    private var neighborLayouts: Array<StaticLayout?> = emptyArray()
    private var currentLayout: StaticLayout? = null
    private var translationLayout: StaticLayout? = null
    private var layoutFocusIndex: Int = -1
    private var prefixTop: IntArray = IntArray(0)

    // ---- 滚动 ----
    private var hasPositioned: Boolean = false
    private var scrollY: Float = 0f
    private var animating: Boolean = false
    private var animFromY: Float = 0f
    private var animToY: Float = 0f
    private var animStartMs: Long = 0L
    private var animDurationMs: Long = 0L

    // ---- 定时刷新 ----
    private var attached: Boolean = false
    private var ticking: Boolean = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            ticking = false
            if (!attached) return
            val now = SystemClock.uptimeMillis()
            if (lines.isEmpty()) {
                invalidate()
                return
            }
            updateCurrentLine(now)
            if (
                PassengerUiLogic.shouldAutoReturn(
                    browsing = isBrowsing,
                    isDragging = isDragging,
                    lastInteractionMs = lastInteractionMs,
                    nowMs = now,
                    timeoutMs = PassengerUiLogic.AUTO_RETURN_MS,
                )
            ) {
                autoReturn(now)
            }
            if (animating) stepAnimation(now)
            invalidate()
            if (needsTicker()) scheduleTick()
        }
    }

    /**
     * 设置歌词行与歌曲时长。
     *
     * 传入新的歌曲 / 歌词时调用：会重置浏览、滚动与布局缓存，并按当前锚点定位到对应行。
     */
    fun setLyrics(lines: List<LrcLine>, durationMs: Long) {
        val now = SystemClock.uptimeMillis()
        this.lines = lines
        songDurationMs = durationMs.coerceAtLeast(0L)
        currentIndex = UNKNOWN_INDEX
        isBrowsing = false
        isDragging = false
        browseOffset = 0
        pointerActive = false
        tappedRow = -1
        appliedDragSteps = 0
        animating = false
        hasPositioned = false
        cacheWidth = -1
        layoutWidthPx = 0
        neighborLayouts = arrayOfNulls(lines.size)
        currentLayout = null
        translationLayout = null
        layoutFocusIndex = -1
        prefixTop = IntArray(0)
        if (lines.isNotEmpty()) updateCurrentLine(now)
        invalidate()
        ensureTicker()
    }

    /**
     * 上报播放状态锚点（毫秒 / 是否播放 / 倍速）。
     *
     * 之后由定时器用 [PassengerUiLogic.extrapolatePosition] 外推平滑位置；暂停时不再外推。
     */
    fun setPlayback(positionMs: Long, isPlaying: Boolean, speed: Float) {
        val now = SystemClock.uptimeMillis()
        positionAnchorMs = positionMs.coerceAtLeast(0L)
        anchorElapsedMs = now
        this.isPlaying = isPlaying
        playbackSpeed = speed
        if (lines.isNotEmpty()) updateCurrentLine(now)
        invalidate()
        ensureTicker()
    }

    /** 无歌词时居中显示的占位文案；空字符串表示不显示。 */
    fun setEmptyText(text: String) {
        if (emptyText == text) return
        emptyText = text
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        if (lines.isNotEmpty()) updateCurrentLine(SystemClock.uptimeMillis())
        invalidate()
        ensureTicker()
    }

    override fun onDetachedFromWindow() {
        attached = false
        ticking = false
        handler.removeCallbacks(tickRunnable)
        animating = false
        isDragging = false
        pointerActive = false
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cacheWidth = -1
        layoutWidthPx = 0
        layoutFocusIndex = -1
        neighborLayouts = arrayOfNulls(lines.size)
        currentLayout = null
        translationLayout = null
        prefixTop = IntArray(0)
        hasPositioned = false
        animating = false
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        if (lines.isEmpty()) {
            drawEmptyText(canvas)
            return
        }
        if (width <= 0 || height <= 0) return
        updateCurrentLine(now)
        val focus = focusDisplayIndex()
        if (focus < 0) {
            drawEmptyText(canvas)
            return
        }
        ensureLayoutCache(focus)
        if (!hasPositioned) {
            scrollY = scrollTarget(focus)
            hasPositioned = true
            animating = false
        }
        if (animating) stepAnimation(now)
        drawLyrics(canvas, focus, now)
        drawDragHint(canvas)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (lines.isEmpty() || width <= 0 || height <= 0) return false
        val now = SystemClock.uptimeMillis()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                prepareForTouch()
                pointerActive = true
                downY = event.y
                appliedDragSteps = 0
                isDragging = false
                tappedRow = hitRowAt(event.y)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!pointerActive) return false
                val dy = event.y - downY
                if (!isDragging && abs(dy) > touchSlop) {
                    startDrag(now)
                }
                if (isDragging) {
                    val steps = PassengerUiLogic.dragSteps(dy, dragStepPx)
                    val delta = steps - appliedDragSteps
                    appliedDragSteps = steps
                    if (delta != 0) {
                        applyBrowseDelta(delta, now)
                    } else {
                        lastInteractionMs = now
                    }
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!pointerActive) return false
                pointerActive = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (isDragging) {
                    isDragging = false
                    lastInteractionMs = now
                    ensureTicker()
                    invalidate()
                } else {
                    val row = hitRowAt(event.y).let { if (it >= 0) it else tappedRow }
                    if (row in lines.indices) {
                        performClick()
                        resetBrowseForTap(now)
                        onSeek?.invoke(lines[row].timeMs)
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (!pointerActive) return false
                pointerActive = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (isDragging || isBrowsing) {
                    isDragging = false
                    lastInteractionMs = now
                    ensureTicker()
                    invalidate()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    // ---------------------------------------------------------------------
    // 播放推进与切行
    // ---------------------------------------------------------------------

    private fun displayPositionMs(now: Long): Long = PassengerUiLogic.extrapolatePosition(
        anchorPos = positionAnchorMs,
        anchorElapsed = anchorElapsedMs,
        nowElapsed = now,
        isPlaying = isPlaying,
        speed = playbackSpeed,
        durationMs = songDurationMs,
    )

    private fun anchorDisplayIndex(): Int {
        if (lines.isEmpty()) return -1
        return currentIndex.coerceIn(0, lines.lastIndex)
    }

    private fun focusDisplayIndex(): Int {
        if (lines.isEmpty()) return -1
        val anchor = anchorDisplayIndex()
        if (!isBrowsing) return anchor
        return PassengerUiLogic.focusIndex(anchor, browseOffset, lines.size)
    }

    private fun updateCurrentLine(now: Long) {
        if (lines.isEmpty()) {
            currentIndex = -1
            return
        }
        val newIndex = LrcParser.findLineIndex(lines, displayPositionMs(now))
        if (newIndex == currentIndex) return
        val unknownBefore = currentIndex == UNKNOWN_INDEX
        val oldAnchor = if (unknownBefore) 0 else currentIndex.coerceIn(0, lines.lastIndex)
        currentIndex = newIndex
        val newAnchor = anchorDisplayIndex()
        if (width <= 0 || height <= 0) {
            hasPositioned = false
            layoutFocusIndex = -1
            return
        }
        if (isBrowsing || isDragging) {
            // 浏览 / 拖动中播放行前进：保持绝对聚焦行不变，仅调整相对偏移。
            val absoluteFocus = PassengerUiLogic.focusIndex(oldAnchor, browseOffset, lines.size)
            browseOffset = PassengerUiLogic.clampBrowseOffset(
                absoluteFocus - newAnchor,
                newAnchor,
                lines.size,
            )
            val focus = focusDisplayIndex()
            val focusChanged = focus != layoutFocusIndex
            ensureLayoutCache(focus)
            if (focusChanged && hasPositioned) {
                scrollY = scrollTarget(focus)
                animating = false
            }
        } else {
            val focus = newAnchor
            ensureLayoutCache(focus)
            val jump = unknownBefore || abs(newAnchor - oldAnchor) > 1
            if (!hasPositioned || jump) {
                scrollY = scrollTarget(focus)
                hasPositioned = true
                animating = false
            } else {
                startScrollTo(scrollTarget(focus), PassengerUiLogic.SCROLL_ANIM_MS, now)
            }
        }
        invalidate()
    }

    // ---------------------------------------------------------------------
    // 定时器与滚动动画
    // ---------------------------------------------------------------------

    private fun needsTicker(): Boolean = attached && lines.isNotEmpty() &&
        (isPlaying || animating || isBrowsing || isDragging)

    private fun ensureTicker() {
        if (ticking || !needsTicker()) return
        scheduleTick()
    }

    private fun scheduleTick() {
        ticking = true
        handler.removeCallbacks(tickRunnable)
        handler.postDelayed(tickRunnable, PassengerUiLogic.TICK_MS)
    }

    private fun startScrollTo(targetY: Float, durationMs: Long, now: Long) {
        if (!targetY.isFinite()) return
        if (durationMs <= 0L || !hasPositioned || abs(targetY - scrollY) < 0.5f) {
            scrollY = targetY
            animating = false
            return
        }
        animFromY = scrollY
        animToY = targetY
        animStartMs = now
        animDurationMs = durationMs
        animating = true
    }

    private fun stepAnimation(now: Long) {
        if (!animating) return
        val elapsed = (now - animStartMs).coerceAtLeast(0L)
        val raw = if (animDurationMs <= 0L) 1f else elapsed.toFloat() / animDurationMs.toFloat()
        val t = raw.coerceIn(0f, 1f)
        val inv = 1f - t
        // ease-out cubic：开始快、落位柔和
        val eased = 1f - inv * inv * inv
        scrollY = animFromY + (animToY - animFromY) * eased
        if (t >= 1f) {
            animating = false
            scrollY = animToY
        }
    }

    private fun autoReturn(now: Long) {
        isBrowsing = false
        isDragging = false
        browseOffset = 0
        if (lines.isNotEmpty() && width > 0 && height > 0) {
            val focus = focusDisplayIndex()
            ensureLayoutCache(focus)
            hasPositioned = true
            startScrollTo(scrollTarget(focus), PassengerUiLogic.RETURN_ANIM_MS, now)
        }
        ensureTicker()
        invalidate()
    }

    // ---------------------------------------------------------------------
    // 触摸：拖动浏览 / 轻触跳转
    // ---------------------------------------------------------------------

    private fun prepareForTouch() {
        if (lines.isEmpty() || width <= 0 || height <= 0) return
        val focus = focusDisplayIndex()
        if (focus < 0) return
        ensureLayoutCache(focus)
        if (!hasPositioned) {
            scrollY = scrollTarget(focus)
            hasPositioned = true
            animating = false
        }
    }

    private fun startDrag(now: Long) {
        isDragging = true
        isBrowsing = true
        animating = false
        lastInteractionMs = now
        appliedDragSteps = 0
        val anchor = anchorDisplayIndex()
        browseOffset = PassengerUiLogic.clampBrowseOffset(browseOffset, anchor, lines.size)
        val focus = focusDisplayIndex()
        ensureLayoutCache(focus)
        scrollY = scrollTarget(focus)
        hasPositioned = true
        ensureTicker()
    }

    private fun applyBrowseDelta(deltaSteps: Int, now: Long) {
        if (deltaSteps == 0 || lines.isEmpty()) return
        val anchor = anchorDisplayIndex()
        val next = PassengerUiLogic.clampBrowseOffset(browseOffset + deltaSteps, anchor, lines.size)
        lastInteractionMs = now
        if (next == browseOffset) return
        browseOffset = next
        val focus = focusDisplayIndex()
        if (width > 0 && height > 0) {
            ensureLayoutCache(focus)
            scrollY = scrollTarget(focus)
            hasPositioned = true
            animating = false
        }
        invalidate()
    }

    private fun resetBrowseForTap(now: Long) {
        val wasBrowsing = isBrowsing || browseOffset != 0
        isBrowsing = false
        isDragging = false
        browseOffset = 0
        lastInteractionMs = now
        if (wasBrowsing && lines.isNotEmpty() && width > 0 && height > 0) {
            val focus = focusDisplayIndex()
            ensureLayoutCache(focus)
            hasPositioned = true
            startScrollTo(scrollTarget(focus), PassengerUiLogic.RETURN_ANIM_MS, now)
        }
        ensureTicker()
        invalidate()
    }

    private fun hitRowAt(y: Float): Int {
        if (lines.isEmpty() || prefixTop.size != lines.size) return -1
        val focus = layoutFocusIndex
        if (focus !in lines.indices) return -1
        val window = LyricProgress.visibleWindow(lines, focus, VISIBLE_RADIUS)
        for (i in window.fromIndex..window.toIndex) {
            val rowHeight = if (i == focus) focusBlockHeight() else neighborLayoutAt(i).height
            val top = prefixTop[i] - scrollY
            val bottom = top + rowHeight
            if (y >= top - rowGapPx / 2f && y <= bottom + rowGapPx / 2f) return i
        }
        return -1
    }

    // ---------------------------------------------------------------------
    // 布局缓存（StaticLayout 按宽度 / 歌词 / 聚焦行缓存）
    // ---------------------------------------------------------------------

    private fun ensureLayoutCache(focus: Int) {
        val available = (width - paddingH * 2).coerceAtLeast(1)
        if (available != cacheWidth || neighborLayouts.size != lines.size) {
            cacheWidth = available
            layoutWidthPx = available
            neighborLayouts = arrayOfNulls(lines.size)
            layoutFocusIndex = -1
            currentLayout = null
            translationLayout = null
        }
        if (focus !in lines.indices) {
            layoutFocusIndex = -1
            currentLayout = null
            translationLayout = null
            prefixTop = IntArray(0)
            return
        }
        if (focus == layoutFocusIndex && currentLayout != null) return
        layoutFocusIndex = focus
        val line = lines[focus]
        currentLayout = buildLayout(line.text, currentPaint, MAX_LINES_CURRENT)
        val translation = line.translation?.takeIf { it.isNotBlank() }
        translationLayout = if (translation != null) {
            buildLayout(translation, translationPaint, MAX_LINES_TRANSLATION)
        } else {
            null
        }
        val focusHeight = focusBlockHeight()
        val prefix = IntArray(lines.size)
        var y = 0
        for (i in lines.indices) {
            prefix[i] = y
            val rowHeight = if (i == focus) focusHeight else neighborLayoutAt(i).height
            y += rowHeight + rowGapPx.roundToInt()
        }
        prefixTop = prefix
    }

    private fun neighborLayoutAt(index: Int): StaticLayout {
        neighborLayouts.getOrNull(index)?.let { return it }
        val layout = buildLayout(lines[index].text, neighborPaint, MAX_LINES_NEIGHBOR)
        if (index in neighborLayouts.indices) neighborLayouts[index] = layout
        return layout
    }

    private fun buildLayout(text: String, paint: TextPaint, maxLines: Int): StaticLayout {
        val safeWidth = layoutWidthPx.coerceAtLeast(1)
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, safeWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .setLineSpacing(0f, 1f)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setEllipsizedWidth(safeWidth)
            .setMaxLines(maxLines)
            .build()
    }

    private fun focusBlockHeight(): Int {
        val main = currentLayout?.height ?: 0
        val translation = translationLayout?.let { translationGapPx + it.height } ?: 0
        return main + translation
    }

    private fun scrollTarget(focus: Int): Float {
        val top = prefixTop.getOrNull(focus) ?: 0
        return top + focusBlockHeight() / 2f - height / 2f
    }

    // ---------------------------------------------------------------------
    // 绘制
    // ---------------------------------------------------------------------

    private fun drawLyrics(canvas: Canvas, focus: Int, now: Long) {
        val current = currentLayout ?: return
        val translation = translationLayout
        val window = LyricProgress.visibleWindow(lines, focus, VISIBLE_RADIUS)
        val left = paddingH.toFloat()

        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())

        for (i in window.fromIndex..window.toIndex) {
            val layout = if (i == focus) current else neighborLayoutAt(i)
            val top = prefixTop[i] - scrollY
            if (top + layout.height < 0f || top > height.toFloat()) continue
            val distance = abs(i - focus)
            if (i == focus) {
                currentPaint.color = currentBaseColor
            } else {
                neighborPaint.color = if (distance <= 1) neighborNearColor else neighborFarColor
            }
            val paint = if (i == focus) currentPaint else neighborPaint
            paint.color = if (i == focus) currentBaseColor else paint.color
            canvas.save()
            canvas.translate(left, top)
            layout.draw(canvas)
            canvas.restore()
            if (i == focus && translation != null) {
                translationPaint.color = translationBaseColor
                canvas.save()
                canvas.translate(left, top + current.height + translationGapPx)
                translation.draw(canvas)
                canvas.restore()
            }
        }

        // 仅聚焦（当前）行做填充：先整段底色，再按视觉行宽裁剪覆盖 accent。
        val progress = LyricProgress.lineProgress(
            positionMs = displayPositionMs(now),
            line = lines[focus],
            nextLineTimeMs = lines.getOrNull(focus + 1)?.timeMs,
        ).coerceIn(0f, 1f)
        if (progress > 0f) {
            val top = prefixTop[focus] - scrollY
            drawFilledLayout(canvas, current, currentPaint, left, top, progress)
            if (translation != null) {
                drawFilledLayout(
                    canvas,
                    translation,
                    translationPaint,
                    left,
                    top + current.height + translationGapPx,
                    progress,
                )
            }
        }

        canvas.restore()
    }

    /**
     * 按进度给居中排版的（多行）歌词做从左到右的填充。
     * 必须按每行实际文本左右边界裁剪：StaticLayout 为 ALIGN_CENTER，
     * 若用整块 layoutWidthPx 计算进度，短句前半段填充会落在文本左侧空白区而不可见。
     */
    private fun drawFilledLayout(
        canvas: Canvas,
        layout: StaticLayout,
        paint: TextPaint,
        left: Float,
        top: Float,
        progress: Float,
    ) {
        val clamped = progress.coerceIn(0f, 1f)
        if (clamped <= 0f) return
        var totalWidth = 0f
        for (i in 0 until layout.lineCount) {
            totalWidth += (layout.getLineRight(i) - layout.getLineLeft(i)).coerceAtLeast(0f)
        }
        if (totalWidth <= 0f) return
        var remaining = totalWidth * clamped
        canvas.save()
        canvas.translate(left, top)
        paint.color = accentColor
        for (i in 0 until layout.lineCount) {
            if (remaining <= 0f) break
            val lineLeft = layout.getLineLeft(i)
            val lineRight = layout.getLineRight(i)
            val lineWidth = (lineRight - lineLeft).coerceAtLeast(0f)
            if (lineWidth <= 0f) continue
            val drawWidth = minOf(remaining, lineWidth)
            canvas.save()
            canvas.clipRect(
                lineLeft,
                layout.getLineTop(i).toFloat(),
                lineLeft + drawWidth,
                layout.getLineBottom(i).toFloat(),
            )
            layout.draw(canvas)
            canvas.restore()
            remaining -= drawWidth
        }
        canvas.restore()
    }

    private fun drawEmptyText(canvas: Canvas) {
        if (emptyText.isEmpty() || width <= 0 || height <= 0) return
        val cx = width / 2f
        val cy = height / 2f
        val textWidth = emptyPaint.measureText(emptyText)
        val baseline = cy - (emptyPaint.ascent() + emptyPaint.descent()) / 2f
        canvas.drawText(emptyText, cx - textWidth / 2f, baseline, emptyPaint)
    }

    private fun drawDragHint(canvas: Canvas) {
        if (!isBrowsing || dragHintText.isEmpty()) return
        val cx = width / 2f
        val textWidth = hintPaint.measureText(dragHintText)
        val baseline = height - dp(8f) - hintPaint.descent()
        canvas.drawText(dragHintText, cx - textWidth / 2f, baseline, hintPaint)
    }

    private fun dp(value: Float): Float = value * density

    private fun dpInt(value: Float): Int = (value * density).roundToInt()

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private companion object {
        const val UNKNOWN_INDEX = Int.MIN_VALUE
        const val VISIBLE_RADIUS = 2
        const val MAX_LINES_CURRENT = 2
        const val MAX_LINES_NEIGHBOR = 2
        const val MAX_LINES_TRANSLATION = 2

        fun withAlpha(color: Int, alpha: Int): Int = Color.argb(
            alpha.coerceIn(0, 255),
            Color.red(color),
            Color.green(color),
            Color.blue(color),
        )
    }
}
