package com.example.automediaplayer.lyrics

import com.example.automediaplayer.model.MusicData
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * v0.9.2 · 解析完成的歌词。不可变，可跨线程共享。
 */
data class Lyrics(val lines: List<LrcLine>) {

    /** 当前播放位置对应的歌词行；还没到第一句时为 null。 */
    fun lineAt(positionMs: Long): LrcLine? =
        lines.getOrNull(LrcParser.findLineIndex(lines, positionMs))

    /** 下一句歌词，用于副驾屏预览。 */
    fun nextLineAt(positionMs: Long): LrcLine? {
        val index = LrcParser.findLineIndex(lines, positionMs)
        return lines.getOrNull(index + 1)
    }
}

/**
 * v0.9.2 · 本地 LRC 仓库。
 *
 * 规则：
 * - 只读音频文件同目录、同 basename 的 `.lrc`（大小写不敏感）；
 * - UTF-8 严格解码失败时回退 GBK；
 * - 后台 IO 读取，按 `song.id + 路径 + lastModified` 缓存，文件变更会重新解析；
 * - 文件缺失 / 解析失败 / 空歌词统一返回 null（UI 显示「暂无歌词」或留空），绝不抛异常。
 *
 * 无网络、无第三方依赖。
 */
class LyricsRepository {

    private data class CacheEntry(val lastModified: Long, val lyrics: Lyrics?)

    private val cache = LinkedHashMap<String, CacheEntry>()
    private val lock = Any()

    /**
     * 加载歌曲对应的歌词；没有同名 `.lrc` 或内容无效时返回 null。
     *
     * 必须在后台线程执行（内部已切到 [Dispatchers.IO]）。
     */
    suspend fun load(song: MusicData): Lyrics? = withContext(Dispatchers.IO) {
        loadBlocking(song)
    }

    private fun loadBlocking(song: MusicData): Lyrics? {
        if (song.filePath.isBlank()) return null
        val audio = File(song.filePath)
        val directory = audio.parentFile ?: return null
        val baseName = audio.nameWithoutExtension
        if (baseName.isBlank()) return null

        val lrcFile = findLrcFile(directory, baseName) ?: return null
        val lastModified = lrcFile.lastModified()
        val cacheKey = cacheKey(song.id, lrcFile.absolutePath)

        synchronized(lock) {
            val cached = cache[cacheKey]
            if (cached != null && cached.lastModified == lastModified) {
                return cached.lyrics
            }
        }

        val lyrics = runCatching { readLyrics(lrcFile) }.getOrNull()

        synchronized(lock) {
            if (cache.size >= MAX_CACHE_ENTRIES) {
                val eldest = cache.keys.firstOrNull()
                if (eldest != null) cache.remove(eldest)
            }
            cache[cacheKey] = CacheEntry(lastModified, lyrics)
        }
        return lyrics
    }

    private fun findLrcFile(directory: File, baseName: String): File? {
        val expected = lrcFileName(baseName)
        return directory.listFiles { file ->
            file.isFile && file.name.equals(expected, ignoreCase = true)
        }?.firstOrNull()
    }

    private fun readLyrics(file: File): Lyrics? {
        val raw = decode(file.readBytes()) ?: return null
        val lines = LrcParser.parse(raw)
        return if (lines.isEmpty()) null else Lyrics(lines)
    }

    /** 先按 UTF-8 严格解码；出现非法字节时回退 GBK（旧中文 LRC 常见编码）。 */
    private fun decode(bytes: ByteArray): String? =
        decodeStrict(bytes, Charsets.UTF_8) ?: decodeStrict(bytes, GBK)

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = try {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

    companion object {
        private const val MAX_CACHE_ENTRIES = 8
        private val GBK: Charset = Charset.forName("GBK")

        /** 与音频同 basename 的歌词文件名；独立成函数便于单测。 */
        internal fun lrcFileName(baseName: String): String = "$baseName.lrc"

        /** 缓存键：曲目 id + 歌词绝对路径（lastModified 单独比对）。 */
        internal fun cacheKey(songId: Long, absolutePath: String): String =
            "$songId|$absolutePath"
    }
}