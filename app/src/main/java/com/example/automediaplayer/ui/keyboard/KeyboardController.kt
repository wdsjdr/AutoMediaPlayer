package com.example.automediaplayer.ui.keyboard

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import com.example.automediaplayer.data.PinyinComposition
import com.example.automediaplayer.data.PinyinDictionary

/**
 * v0.9.6 · 自绘键盘与搜索框之间的胶水层。
 *
 * 职责：
 * - 显示 / 收起浮层，并始终抑制系统输入法（`setShowSoftInputOnFocus(false)`
 *   + `hideSoftInputFromWindow`）；
 * - 文本插入 / 代理对安全退格 / 空格；
 * - 中文模式下按光标前连续字母实时查询候选，点候选替换该段字母；
 * - 行车中（[isInputAllowed] 返回 false）拒绝弹出，已弹出则由宿主主动 [hide]。
 *
 * 不持有 Activity 之外的引用，也不注册任何全局输入法服务。
 */
class KeyboardController(
    private val activity: Activity,
    private val host: View,
    private val keyboardView: CarKeyboardView,
    private val input: EditText,
    private val dictionaryProvider: () -> PinyinDictionary?,
    private val isInputAllowed: () -> Boolean = { true },
    private val onVisibilityChanged: (Boolean) -> Unit = {},
) : CarKeyboardView.Listener {

    /** 默认英文：字母直插；按「中」切到拼音候选模式。 */
    private var chineseMode = false

    init {
        input.setShowSoftInputOnFocus(false)
        keyboardView.listener = this
        keyboardView.setChinese(chineseMode)
        keyboardView.setCandidates(emptyList())
    }

    fun isVisible(): Boolean = host.visibility == View.VISIBLE

    /** 弹出键盘；行车限制 / 已经弹出时直接返回。 */
    fun show() {
        if (isVisible()) return
        if (!isInputAllowed()) return
        input.setShowSoftInputOnFocus(false)
        hideSystemIme()
        host.visibility = View.VISIBLE
        input.requestFocus()
        hideSystemIme()
        onVisibilityChanged(true)
        refreshCandidates()
    }

    /** 收起键盘并释放焦点 / 系统输入法。 */
    fun hide() {
        if (!isVisible()) return
        host.visibility = View.GONE
        input.clearFocus()
        hideSystemIme()
        keyboardView.setCandidates(emptyList())
        onVisibilityChanged(false)
    }

    /** 词典异步预热完成后刷新一次候选条。 */
    fun onDictionaryReady() {
        if (isVisible()) refreshCandidates()
    }

    /** 按光标位置重新计算候选；游标不在字母后时清空。 */
    fun refreshCandidates() {
        if (!chineseMode || !keyboardView.isLetterMode) {
            keyboardView.setCandidates(emptyList())
            return
        }
        val text = input.text ?: return
        val cursor = input.selectionStart.coerceIn(0, text.length)
        val letters = PinyinComposition.trailingLetters(text, cursor)
        if (letters.isEmpty()) {
            keyboardView.setCandidates(emptyList())
            return
        }
        val dictionary = dictionaryProvider()
        if (dictionary == null) {
            keyboardView.setCandidates(emptyList())
            return
        }
        keyboardView.setCandidates(dictionary.composedCandidates(letters, CANDIDATE_LIMIT))
    }

    // ------------------------------------------------------------------
    // CarKeyboardView.Listener
    // ------------------------------------------------------------------

    override fun onText(text: String) {
        val editable = input.text ?: return
        var start = input.selectionStart
        var end = input.selectionEnd
        if (start < 0) start = editable.length
        if (end < start) end = start
        editable.replace(start, end, text)
        input.setSelection(start + text.length)
        refreshCandidates()
    }

    override fun onBackspace() {
        val editable = input.text ?: return
        var start = input.selectionStart
        var end = input.selectionEnd
        if (start < 0) {
            start = editable.length
            end = editable.length
        }
        if (end > start) {
            editable.delete(start, end)
            input.setSelection(start)
        } else if (start > 0) {
            // 代理对安全：一次删除一个码点，不会留下孤立代理字符。
            val deleteFrom = Character.offsetByCodePoints(editable, start, -1)
            editable.delete(deleteFrom, start)
            input.setSelection(deleteFrom)
        }
        refreshCandidates()
    }

    override fun onSpace() {
        onText(" ")
    }

    override fun onSearch() {
        hide()
    }

    override fun onHide() {
        hide()
    }

    override fun onCandidate(text: String) {
        val editable = input.text ?: return
        val cursor = input.selectionStart.coerceIn(0, editable.length)
        val letters = PinyinComposition.trailingLetters(editable, cursor)
        if (letters.isEmpty()) return
        val start = cursor - letters.length
        editable.replace(start, cursor, text)
        input.setSelection(start + text.length)
        keyboardView.setCandidates(emptyList())
        refreshCandidates()
    }

    override fun onLanguageToggle() {
        chineseMode = !chineseMode
        keyboardView.setChinese(chineseMode)
        refreshCandidates()
    }

    override fun onModeChanged(letterMode: Boolean) {
        refreshCandidates()
    }

    private fun hideSystemIme() {
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(input.windowToken, 0)
    }

    private companion object {
        const val CANDIDATE_LIMIT = 30
    }
}
