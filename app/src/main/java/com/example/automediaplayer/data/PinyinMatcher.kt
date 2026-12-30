package com.example.automediaplayer.data

import java.util.Locale

/**
 * v0.9.6 · 标题拼音匹配（纯 JVM）。
 *
 * 供歌曲名 / 有声书书名 / 电台名共用：既能用中文直接搜，也能用全拼或首字母搜。
 *
 * 规则（[matches]）：
 * 1. 空 query → true（由调用方决定是否过滤）；
 * 2. query 含非 ASCII（中文、全角符号）→ 原文忽略大小写包含；
 * 3. query 为纯 ASCII 字母/数字 → 原文包含 ‖ 全拼包含 ‖ 首字母包含；
 * 4. query 含 ASCII 标点/空格 → 退化为原文包含，避免把 `ye hang` 误判成命中。
 *
 * 不做全局缓存：标题注音结果由调用方按需缓存（搜索结果集通常只有几十条）。
 */
object PinyinMatcher {

    /**
     * 标题分词时尝试的最长词长。
     *
     * 词表里还有 7–8 字的词（共 114 条），但占比极低；限制到 6 字可让每次
     * 分词的 substring 尝试次数有上界，同时与数据主体（2–4 字词占 99%）一致。
     */
    private const val MAX_WORD_LEN = 6

    /**
     * 标题是否命中 query。
     *
     * @param title 展示标题（中文、英文、数字混合均可）
     * @param query 用户输入；空串视为全部命中
     */
    fun matches(title: String, query: String, dict: PinyinDictionary): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        if (title.isEmpty()) return false
        // 含中文/全角字符：直接按原文匹配。
        if (q.any { it.code > 0x7F }) return title.contains(q, ignoreCase = true)

        val ascii = q.lowercase(Locale.ROOT)
        // 含 ASCII 标点或空格：原文匹配，避免与「去标点后的拼音串」错配。
        if (ascii.any { it !in 'a'..'z' && it !in '0'..'9' }) {
            return title.contains(q, ignoreCase = true)
        }
        if (title.contains(q, ignoreCase = true)) return true
        if (titleFullPinyin(title, dict).contains(ascii)) return true
        return titleInitials(title, dict).contains(ascii)
    }

    /**
     * 标题全拼串：最长词优先分段（词典 2–6 字词），未命中退回单字第一读音。
     *
     * 非汉字字符只保留字母与数字并转小写；空格、标点、符号一律丢弃，这样
     * `夜航 Vol.2` → `yehangvol2`，用户敲 `yehang2` 也能命中。
     */
    fun titleFullPinyin(title: String, dict: PinyinDictionary): String {
        if (title.isEmpty()) return ""
        val sb = StringBuilder(title.length * 2)
        var index = 0
        while (index < title.length) {
            val codePoint = title.codePointAt(index)
            val charCount = Character.charCount(codePoint)
            if (isCjk(codePoint)) {
                var wordLen = minOf(MAX_WORD_LEN, title.length - index)
                var matchedPinyin: String? = null
                var matchedLen = 0
                while (wordLen >= 2) {
                    val candidate = title.substring(index, index + wordLen)
                    if (candidate.all { isCjk(it.code) }) {
                        val pinyin = dict.wordPinyin(candidate)
                        if (pinyin != null) {
                            matchedPinyin = pinyin
                            matchedLen = wordLen
                            break
                        }
                    }
                    wordLen--
                }
                if (matchedPinyin != null) {
                    sb.append(matchedPinyin)
                    index += matchedLen
                } else {
                    sb.append(dict.readingsForCodePoint(codePoint).firstOrNull() ?: "")
                    index += charCount
                }
            } else {
                if (Character.isLetterOrDigit(codePoint)) {
                    sb.appendCodePoint(Character.toLowerCase(codePoint))
                }
                index += charCount
            }
        }
        return sb.toString()
    }

    /**
     * 标题首字母串：每个汉字取第一读音首字母，英文/数字原样转小写，其余丢弃。
     *
     * 例：「夜航」→ `yh`，「重庆 FM」→ `zqfm`（重取第一读音 zhong）。
     */
    fun titleInitials(title: String, dict: PinyinDictionary): String {
        if (title.isEmpty()) return ""
        val sb = StringBuilder(title.length)
        var index = 0
        while (index < title.length) {
            val codePoint = title.codePointAt(index)
            val charCount = Character.charCount(codePoint)
            if (isCjk(codePoint)) {
                val first = dict.readingsForCodePoint(codePoint).firstOrNull()
                if (!first.isNullOrEmpty()) sb.append(first[0])
            } else if (Character.isLetterOrDigit(codePoint)) {
                sb.appendCodePoint(Character.toLowerCase(codePoint))
            }
            index += charCount
        }
        return sb.toString()
    }

    /** 是否为汉字（含扩展 A/B 区、兼容区与「〇」）。 */
    private fun isCjk(codePoint: Int): Boolean = when (codePoint) {
        in 0x3400..0x4DBF -> true
        in 0x4E00..0x9FFF -> true
        in 0xF900..0xFAFF -> true
        in 0x20000..0x2FA1F -> true
        0x3007 -> true
        else -> false
    }
}
