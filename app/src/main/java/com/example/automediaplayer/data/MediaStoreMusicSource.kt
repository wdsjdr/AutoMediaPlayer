package com.example.automediaplayer.data

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.util.Log
import com.example.automediaplayer.R
import com.example.automediaplayer.model.MusicData
import com.example.automediaplayer.ui.AppLanguageSettings
import java.util.Locale

/**
 * 媒体库排序方式：最近添加 / 标题 / 艺术家 / 时长。
 */
enum class SortMode {
    RECENT,
    TITLE,
    ARTIST,
    DURATION,
}

/**
 * MediaStore 本地音乐扫描源。
 *
 * 只做一次 MediaStore 游标查询（不逐文件 IO / MediaMetadataRetriever），保证快速扫描：
 * - 时长不短于 30 秒且体积有效；
 * - 主卷（内部共享存储）条目保持原有 `IS_MUSIC != 0` 过滤；
 * - 可移除卷（USB U 盘）条目放宽 `IS_MUSIC` 限制，任意目录下的受支持音频均可扫到；
 * - 音频格式判定统一走 [AudioFormatSupport]，MIME 为空 / 非常规时按扩展名兜底。
 *
 * v1.0.0 加固：
 * - 支持 [CancellationSignal]：取消 loadJob 时同步取消底层查询，避免安装镜像扫描期间排队堆积；
 * - 全部使用安全 `getColumnIndex`（缺失列返回 -1 时跳过 / 回退，不抛异常）；
 * - 游标行数上限 [MAX_ROWS]；游标异常收敛为返回已读取的部分结果，不拖垮 UI。
 */
class MediaStoreMusicSource(private val context: Context) {

    fun querySongs(
        sortMode: SortMode = SortMode.RECENT,
        cancellationSignal: CancellationSignal? = null,
    ): List<MusicData> {
        val collection: Uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.IS_MUSIC,
            MediaStore.Audio.Media.RELATIVE_PATH,
            MediaStore.Audio.Media.TRACK,
            // v1.0.0：卷名，用于区分主卷与可移除卷（API 29+ / minSdk 31 可用）。
            MediaStore.MediaColumns.VOLUME_NAME,
        )
        // v1.0.0：IS_MUSIC 过滤下沉到代码，U 盘条目不受其限制；SQL 只保留时长下限。
        val selection = "${MediaStore.Audio.Media.DURATION} >= ?"
        val selectionArgs = arrayOf(MIN_DURATION_MS.toString())
        val sortOrder = sortOrderFor(sortMode)

        if (cancellationSignal?.isCanceled == true) throw OperationCanceledException()

        val cursor = try {
            context.contentResolver.query(
                collection,
                projection,
                selection,
                selectionArgs,
                sortOrder,
                cancellationSignal,
            )
        } catch (e: OperationCanceledException) {
            throw e
        } catch (e: SecurityException) {
            throw e
        } catch (e: RuntimeException) {
            Log.w(TAG, "MediaStore query failed: ${e.message}")
            return emptyList()
        } ?: return emptyList()

        val result = ArrayList<MusicData>()
        try {
            cursor.use { c ->
                // v1.0.0：全部使用安全 getColumnIndex，缺失列不抛异常
                val idColumn = c.getColumnIndex(MediaStore.Audio.Media._ID)
                val titleColumn = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistColumn = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val albumColumn = c.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val durationColumn = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val dataColumn = c.getColumnIndex(MediaStore.Audio.Media.DATA)
                val mimeColumn = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val sizeColumn = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                // v0.9.1：有声书按目录识别，RELATIVE_PATH 只在 API 29+ 存在，按需探测
                val relativePathColumn =
                    c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                // v0.9.5：章节序号与所在目录，用于同书多章节归并
                val trackColumn = c.getColumnIndex(MediaStore.Audio.Media.TRACK)
                // v1.0.0：IS_MUSIC 与 VOLUME_NAME 容错探测（缺失时回退）
                val isMusicColumn = c.getColumnIndex(MediaStore.Audio.Media.IS_MUSIC)
                val volumeColumn = c.getColumnIndex(MediaStore.MediaColumns.VOLUME_NAME)

                if (idColumn < 0 || titleColumn < 0 || durationColumn < 0 || sizeColumn < 0) {
                    Log.w(TAG, "MediaStore cursor missing required columns")
                    return@use
                }

                var scannedRows = 0
                while (scannedRows < MAX_ROWS && c.moveToNext()) {
                    scannedRows++
                    if (cancellationSignal?.isCanceled == true) throw OperationCanceledException()

                    val id = c.getLong(idColumn)
                    if (id <= 0L) continue

                    val size = c.getLong(sizeColumn)
                    if (size <= 0L) continue

                    val title = c.getOptionalString(titleColumn)?.trim().orEmpty()
                    if (title.isEmpty()) continue

                    val duration = c.getLong(durationColumn)
                    if (duration < MIN_DURATION_MS) continue

                    val dataPath = c.getOptionalString(dataColumn)?.takeIf { it.isNotBlank() }
                    val volumeName = c.getOptionalString(volumeColumn)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                    val removable = UsbStorageLogic.removableVolumeId(
                        volumeName,
                        dataPath,
                    ) != null
                    if (!removable) {
                        val isMusic = if (isMusicColumn >= 0 && !c.isNull(isMusicColumn)) {
                            c.getInt(isMusicColumn) != 0
                        } else {
                            true
                        }
                        if (!isMusic) continue
                    }

                    val uri = ContentUris.withAppendedId(collection, id)
                    val filePath = dataPath ?: uri.toString()
                    val mime = c.getOptionalString(mimeColumn)
                        ?.lowercase(Locale.US)
                        ?.trim()
                        .orEmpty()
                    if (!AudioFormatSupport.isSupportedAudio(mime, filePath)) continue

                    val relativePath = c.getOptionalString(relativePathColumn)
                    // v0.9.5：优先 RELATIVE_PATH（相对卷根、跨设备稳定），缺失时回退 DATA 父目录。
                    val parentDir = relativePath?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() }
                        ?: filePath.substringBeforeLast('/', "").takeIf { it.isNotBlank() }
                    val trackNumber = c.getOptionalInt(trackColumn)?.takeIf { it > 0 }
                    val artist = c.getOptionalString(artistColumn)
                        .orUnknown(R.string.unknown_artist)
                    val album = c.getOptionalString(albumColumn)
                        .orUnknown(R.string.unknown_album)
                    // v0.9.1：目录优先、元数据兜底；识别出的条目单列为“有声书”页签。
                    val isAudiobook = AudiobookDetector.isAudiobook(
                        relativePath = relativePath,
                        filePath = filePath,
                        title = title,
                        album = album,
                    )

                    result += MusicData(
                        id = id,
                        title = title,
                        artist = artist,
                        album = album,
                        duration = duration,
                        uri = uri,
                        filePath = filePath,
                        isAudiobook = isAudiobook,
                        trackNumber = trackNumber,
                        parentDir = parentDir,
                        volumeName = volumeName,
                    )
                }
            }
        } catch (e: OperationCanceledException) {
            throw e
        } catch (e: SecurityException) {
            throw e
        } catch (e: RuntimeException) {
            // 游标读取异常（如系统媒体库仍在扫描安装镜像时的瞬态错误）：
            // 返回已读取到的部分结果，避免整次刷新失败或界面卡在扫描态。
            Log.w(TAG, "MediaStore cursor read interrupted: ${e.message}")
        }
        return result
    }

    private fun Cursor.getOptionalString(column: Int): String? =
        if (column >= 0 && !isNull(column)) getString(column) else null

    private fun Cursor.getOptionalInt(column: Int): Int? =
        if (column >= 0 && !isNull(column)) getInt(column) else null

    /**
     * MediaStore 对缺失元数据会写入字面量 `<unknown>`；它既不是空白也无法直接展示。
     * 统一折叠为带本地化的“未知歌手 / 未知专辑”。
     */
    private fun String?.orUnknown(resId: Int): String {
        val value = this?.trim().orEmpty()
        return if (value.isEmpty() || value.equals(UNKNOWN_TAG, ignoreCase = true)) {
            AppLanguageSettings.getString(context, resId)
        } else {
            value
        }
    }

    private fun sortOrderFor(sortMode: SortMode): String = when (sortMode) {
        SortMode.RECENT ->
            "${MediaStore.Audio.Media.DATE_ADDED} DESC, " +
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
        SortMode.TITLE ->
            "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
        SortMode.ARTIST ->
            "${MediaStore.Audio.Media.ARTIST} COLLATE NOCASE ASC, " +
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
        SortMode.DURATION ->
            "${MediaStore.Audio.Media.DURATION} ASC, " +
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
    }

    private companion object {
        const val TAG = "MediaStoreMusicSource"
        const val MIN_DURATION_MS = 30_000L

        /** 单次查询最多读取的游标行数，避免异常媒体库 / 大容量 U 盘导致主线程外长时间占用。 */
        const val MAX_ROWS = 20_000
        const val UNKNOWN_TAG = "<unknown>"
    }
}
