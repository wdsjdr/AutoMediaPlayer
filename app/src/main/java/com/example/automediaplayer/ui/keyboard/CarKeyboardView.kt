package com.example.automediaplayer.ui.keyboard

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.automediaplayer.R
import com.example.automediaplayer.data.PinyinCandidate

/**
 * v0.9.6 · 车机自绘键盘。
 *
 * 为什么不用 `InputMethodService`：
 * - 车机屏幕只有约 541dp 高，系统输入法会把内容顶走或挡住候选；
 * - 应用内自绘浮层可以复用主题色、控制 240dp 总高、与行车限制联动，
 *   且不需要用户改系统输入法设置。
 *
 * 结构（自上而下，总高约 230dp）：
 * 1. 候选条 40dp：`HorizontalScrollView` + 横向 `LinearLayout`；
 * 2. 字母页 3 排（10 / 9 / 7）或数字页 3 排；
 * 3. 功能行：中英切换 / 123 / 空格 / 退格 / 搜索 / 收起。
 *
 * 键帽高度固定 44dp，满足车机触控下限；背景使用带 ripple 的
 * `bg_keyboard_key`，按下有明确反馈。
 */
class CarKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    /** 键盘事件回调；由 [KeyboardController] 实现。 */
    interface Listener {
        fun onText(text: String)
        fun onBackspace()
        fun onSpace()
        fun onSearch()
        fun onHide()
        fun onCandidate(text: String)
        fun onLanguageToggle()
        fun onModeChanged(letterMode: Boolean)
    }

    var listener: Listener? = null

    /** 中文模式：候选条可见，点候选替换拼音。 */
    var isChinese: Boolean = false
        private set

    /** true = 字母页，false = 数字符号页。 */
    var isLetterMode: Boolean = true
        private set

    private lateinit var candidateScroll: HorizontalScrollView
    private lateinit var candidateRow: LinearLayout
    private val keyRows = ArrayList<View>()
    private var lastCandidates: List<PinyinCandidate> = emptyList()

    init {
        orientation = VERTICAL
        setPadding(dp(4), dp(3), dp(4), dp(3))
        buildCandidateBar()
        buildRows()
    }

    // ------------------------------------------------------------------
    // 对外 API
    // ------------------------------------------------------------------

    /** 更新候选条。字母页 + 中文模式时显示；其它模式自动隐藏。 */
    fun setCandidates(candidates: List<PinyinCandidate>) {
        lastCandidates = candidates
        renderCandidates()
    }

    /** 切换中英模式（由控制器持有状态）。 */
    fun setChinese(chinese: Boolean) {
        if (isChinese == chinese) return
        isChinese = chinese
        rebuildRows()
        renderCandidates()
    }

    private fun setLetterMode(letterMode: Boolean) {
        if (isLetterMode == letterMode) return
        isLetterMode = letterMode
        rebuildRows()
        renderCandidates()
        listener?.onModeChanged(letterMode)
    }

    // ------------------------------------------------------------------
    // 候选条
    // ------------------------------------------------------------------

    private fun buildCandidateBar() {
        candidateScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(CANDIDATE_BAR_HEIGHT_DP))
        }
        candidateRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT)
        }
        candidateScroll.addView(candidateRow)
        addView(candidateScroll)
    }

    private fun renderCandidates() {
        candidateRow.removeAllViews()
        if (!isChinese || !isLetterMode) {
            candidateScroll.visibility = View.GONE
            return
        }
        candidateScroll.visibility = View.VISIBLE
        if (lastCandidates.isEmpty()) {
            candidateRow.addView(
                TextView(context).apply {
                    text = context.getString(R.string.keyboard_candidates_empty)
                    textSize = 15f
                    gravity = Gravity.CENTER_VERTICAL
                    setTextColor(ContextCompat.getColor(context, R.color.text_tertiary))
                    setPadding(dp(12), 0, dp(12), 0)
                },
            )
            return
        }
        for (candidate in lastCandidates.take(30)) {
            candidateRow.addView(candidateChip(candidate.text))
        }
        candidateScroll.scrollTo(0, 0)
    }

    private fun candidateChip(label: String): TextView = TextView(context).apply {
        text = label
        textSize = 20f
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        setBackgroundResource(R.drawable.bg_candidate_chip)
        isClickable = true
        isFocusable = true
        minWidth = dp(44)
        setPadding(dp(14), 0, dp(14), 0)
        contentDescription = context.getString(R.string.keyboard_candidate_cd, label)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(CANDIDATE_CHIP_HEIGHT_DP)).apply {
            marginStart = dp(3)
            marginEnd = dp(3)
        }
        setOnClickListener { listener?.onCandidate(label) }
    }

    // ------------------------------------------------------------------
    // 键位
    // ------------------------------------------------------------------

    private fun rebuildRows() {
        for (row in keyRows) removeView(row)
        keyRows.clear()
        buildRows()
    }

    private fun buildRows() {
        if (isLetterMode) buildLetterRows() else buildNumberRows()
    }

    private fun buildLetterRows() {
        addLetterRow("qwertyuiop")
        addLetterRow("asdfghjkl")
        addLetterRow("zxcvbnm")
        addFunctionRow(letterMode = true)
    }

    private fun buildNumberRows() {
        addSymbolRow("1234567890")
        addSymbolRow("-_./:@#&")
        addSymbolRow("+=?!,()'")
        addFunctionRow(letterMode = false)
    }

    private fun addLetterRow(chars: String) {
        val row = newRow()
        for (c in chars) {
            row.addView(
                makeKey(
                    label = c.uppercaseChar().toString(),
                    weight = 1f,
                    textSize = 18f,
                ) { listener?.onText(c.toString()) },
            )
        }
        addRow(row)
    }

    private fun addSymbolRow(chars: String) {
        val row = newRow()
        for (c in chars) {
            row.addView(
                makeKey(label = c.toString(), weight = 1f, textSize = 18f) {
                    listener?.onText(c.toString())
                },
            )
        }
        addRow(row)
    }

    private fun addFunctionRow(letterMode: Boolean) {
        val row = newRow()
        row.addView(
            makeKey(
                label = context.getString(
                    if (isChinese) R.string.keyboard_language_en else R.string.keyboard_language_cn,
                ),
                weight = FUNC_LANGUAGE_WEIGHT,
                textSize = 16f,
                contentDescription = context.getString(R.string.keyboard_language_toggle),
            ) { listener?.onLanguageToggle() },
        )
        row.addView(
            makeKey(
                label = context.getString(
                    if (letterMode) R.string.keyboard_numbers else R.string.keyboard_letters,
                ),
                weight = FUNC_MODE_WEIGHT,
                textSize = 16f,
                contentDescription = context.getString(
                    if (letterMode) R.string.cd_keyboard_numbers else R.string.cd_keyboard_letters,
                ),
            ) { setLetterMode(!letterMode) },
        )
        row.addView(
            makeKey(
                label = context.getString(R.string.keyboard_space),
                weight = FUNC_SPACE_WEIGHT,
                textSize = 16f,
            ) { listener?.onSpace() },
        )
        row.addView(
            makeKey(
                label = "\u232B",
                weight = FUNC_BACKSPACE_WEIGHT,
                textSize = 20f,
                contentDescription = context.getString(R.string.keyboard_backspace),
            ) { listener?.onBackspace() },
        )
        row.addView(
            makeKey(
                label = context.getString(R.string.keyboard_search),
                weight = FUNC_SEARCH_WEIGHT,
                textSize = 16f,
                contentDescription = context.getString(R.string.keyboard_search),
            ) { listener?.onSearch() },
        )
        row.addView(
            makeKey(
                label = "\u2304",
                weight = FUNC_HIDE_WEIGHT,
                textSize = 20f,
                contentDescription = context.getString(R.string.keyboard_hide),
            ) { listener?.onHide() },
        )
        addRow(row)
    }

    private fun newRow(): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(KEY_HEIGHT_DP)).apply {
            topMargin = dp(1)
            bottomMargin = dp(1)
        }
    }

    private fun addRow(row: LinearLayout) {
        addView(row)
        keyRows.add(row)
    }

    private fun makeKey(
        label: String,
        weight: Float,
        textSize: Float,
        contentDescription: CharSequence? = null,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = label
        this.textSize = textSize
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        setBackgroundResource(R.drawable.bg_keyboard_key)
        isClickable = true
        isFocusable = true
        this.contentDescription = contentDescription ?: label
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight).apply {
            marginStart = dp(3)
            marginEnd = dp(3)
        }
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val KEY_HEIGHT_DP = 44
        const val CANDIDATE_BAR_HEIGHT_DP = 40
        const val CANDIDATE_CHIP_HEIGHT_DP = 34
        const val FUNC_LANGUAGE_WEIGHT = 1.2f
        const val FUNC_MODE_WEIGHT = 1.0f
        const val FUNC_SPACE_WEIGHT = 3.2f
        const val FUNC_BACKSPACE_WEIGHT = 1.2f
        const val FUNC_SEARCH_WEIGHT = 1.5f
        const val FUNC_HIDE_WEIGHT = 1.0f
    }
}
