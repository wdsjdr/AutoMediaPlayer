package com.example.automediaplayer.data

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * v0.9.6 · 拼音词典的 Android 侧加载器（本组文件中唯一依赖 Context 的）。
 *
 * 首次调用 [get] 时才从 assets 流式加载，不做 Application.onCreate 预加载：
 * 用户不碰搜索框就不会付出 43k 词表的解析成本。
 *
 * 加载失败（assets 缺失、IO 异常、数据损坏）时返回空词典并记一条 warn，
 * 让搜索退化为「原文匹配」而不是崩溃。
 */
object PinyinDictionaryProvider {

    private const val TAG = "PinyinDictionary"
    private const val WORDS_ASSET = "pinyin/pinyin_words.tsv"
    private const val CHARS_ASSET = "pinyin/pinyin_chars.tsv"

    @Volatile
    private var cached: PinyinDictionary? = null

    private val lock = Any()

    /** 取词典；线程安全的双重检查懒加载。 */
    fun get(context: Context): PinyinDictionary {
        cached?.let { return it }
        synchronized(lock) {
            cached?.let { return it }
            val loaded = try {
                load(context.applicationContext)
            } catch (t: Throwable) {
                Log.w(TAG, "拼音词典加载失败，降级为空词典", t)
                PinyinDictionary.parse("", "")
            }
            cached = loaded
            return loaded
        }
    }

    /** 仅供单测 / 诊断：清掉缓存，下次 [get] 重新加载。 */
    internal fun resetForTest() {
        synchronized(lock) {
            cached = null
        }
    }

    private fun load(context: Context): PinyinDictionary {
        val assets = context.assets
        assets.open(WORDS_ASSET).use { wordsStream ->
            assets.open(CHARS_ASSET).use { charsStream ->
                val words = BufferedReader(InputStreamReader(wordsStream, StandardCharsets.UTF_8))
                val chars = BufferedReader(InputStreamReader(charsStream, StandardCharsets.UTF_8))
                return PinyinDictionary.parse(words, chars)
            }
        }
    }
}
