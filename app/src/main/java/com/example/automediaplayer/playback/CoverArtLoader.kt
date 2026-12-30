package com.example.automediaplayer.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import com.example.automediaplayer.model.MusicData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 读取音频文件内嵌封面。
 *
 * 系统媒体中心 / 通知的 largeIcon 都要经过 Binder 传输，整张 1200x1200 ARGB 位图会接近
 * 6MB 并超出 Binder 事务上限，因此这里统一降采样到 [MAX_EDGE_PX] 并使用 RGB_565
 * （≤ 200KB），既保证显示清晰又避免 TransactionTooLargeException / RemoteException。
 *
 * 读取失败（无内嵌封面、文件损坏）返回 null，调用方继续使用首字占位。
 */
class CoverArtLoader(context: Context) {

    private val appContext: Context = context.applicationContext

    /** 以曲目 id 为键、按访问顺序淘汰的轻量缓存；只缓存成功结果。 */
    private val cache = object : LinkedHashMap<Long, Bitmap>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Bitmap>?): Boolean =
            size > CACHE_SIZE
    }
    private val lock = Any()

    suspend fun load(song: MusicData): Bitmap? = withContext(Dispatchers.IO) {
        synchronized(lock) { cache[song.id] }?.let { return@withContext it }

        val bitmap = runCatching { decodeEmbedded(song) }.getOrNull()
        if (bitmap != null) {
            synchronized(lock) { cache[song.id] = bitmap }
        }
        bitmap
    }

    private fun decodeEmbedded(song: MusicData): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, song.uri)
            val bytes = retriever.embeddedPicture ?: return null
            decodeSampled(bytes)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun decodeSampled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        var edge = maxOf(bounds.outWidth, bounds.outHeight)
        while (edge / 2 >= MAX_EDGE_PX) {
            sampleSize *= 2
            edge /= 2
        }

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val longest = maxOf(decoded.width, decoded.height)
        if (longest <= MAX_EDGE_PX) return decoded

        val scale = MAX_EDGE_PX.toFloat() / longest
        val width = (decoded.width * scale).toInt().coerceAtLeast(1)
        val height = (decoded.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(decoded, width, height, true)
            .also { if (it !== decoded) decoded.recycle() }
    }

    private companion object {
        const val MAX_EDGE_PX = 320
        const val CACHE_SIZE = 12
    }
}