package com.example.automediaplayer.data

/**
 * v0.9.6 · 自绘键盘的拼音组合串纯逻辑（不依赖 Android，可直接单测）。
 *
 * 「组合串」指光标前连续的一段 `[a-z]`。中文模式下用户在字母键盘上敲
 * `yehang`，搜索框原文保留这段拼音（保证不打候选也能直接过滤曲库），
 * 候选条则以同一段字母作为前缀查询；点候选时把这段字母整体替换成汉字。
 *
 * 所有函数都对越界光标、空串、代理对安全：扫描只认 ASCII 小写字母，
 * 代理对 / 中文 / 标点一律作为边界。
 */
object PinyinComposition {

    /** 组合串最长长度：防止长按连打时退化成超长前缀查询。 */
    const val MAX_TRAILING_LETTERS = 32

    /**
     * 取光标前连续的 `a-z` 字母，最多 [MAX_TRAILING_LETTERS] 个。
     *
     * @param text 编辑框内容
     * @param cursor 光标位置；越界会被夹到 `0..text.length`
     * @return 组合串；光标前不是字母时为空串
     */
    fun trailingLetters(text: CharSequence, cursor: Int): String {
        if (text.isEmpty()) return ""
        val end = cursor.coerceIn(0, text.length)
        var start = end
        while (start > 0 && end - start < MAX_TRAILING_LETTERS) {
            val c = text[start - 1]
            if (c < 'a' || c > 'z') break
            start--
        }
        if (start == end) return ""
        return text.subSequence(start, end).toString()
    }

    /**
     * 把光标前那段连续字母替换为 [replacement]，返回新光标位置。
     *
     * 这是给单测用的纯函数版本；Android 侧对 `Editable` 做同样编辑（见
     * [com.example.automediaplayer.ui.keyboard.KeyboardController]）。
     *
     * @return 替换后应放置的光标位置 = 起点 + replacement.length
     */
    fun replaceTrailingLetters(
        text: StringBuilder,
        cursor: Int,
        replacement: String,
    ): Int {
        val end = cursor.coerceIn(0, text.length)
        val length = trailingLetters(text, end).length
        val start = end - length
        text.replace(start, end, replacement)
        return start + replacement.length
    }
}
