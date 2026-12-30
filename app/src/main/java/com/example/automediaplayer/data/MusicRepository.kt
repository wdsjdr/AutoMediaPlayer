package com.example.automediaplayer.data

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.OperationCanceledException
import android.provider.MediaStore
import com.example.automediaplayer.R
import com.example.automediaplayer.model.MusicData
import com.example.automediaplayer.ui.AppLanguageSettings
import java.io.Closeable
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * 音乐数据仓库：在 IO 线程读取 MediaStore，并把异常收敛为 Result.failure。
 *
 * [registerObserver] 监听系统媒体库变化，在主线程做 800ms 防抖后回调，
 * 便于界面在文件增删后自动刷新。
 *
 * v1.0.0：`loadSongs` 在协程取消（loadJob 被新刷新替换 / Activity 销毁）时
 * 立即通过 [CancellationSignal] 取消底层 ContentResolver 查询，避免长时间扫描
 * 安装镜像期间查询排队堆积；取消以 [CancellationException] 向上传播，不进入
 * `Result.failure`。
 */
class MusicRepository(context: Context) {

    private val appContext: Context = context.applicationContext
    private val source = MediaStoreMusicSource(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())

    suspend fun loadSongs(sortMode: SortMode = SortMode.RECENT): Result<List<MusicData>> =
        withContext(Dispatchers.IO) {
            val signal = CancellationSignal()
            val result = suspendCancellableCoroutine<Result<List<MusicData>>> { cont ->
                // 取消回调在触发取消的线程上立即执行：直接 cancel 系统查询。
                cont.invokeOnCancellation {
                    runCatching { signal.cancel() }
                }
                val outcome: Result<List<MusicData>> = try {
                    Result.success(source.querySongs(sortMode, signal))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OperationCanceledException) {
                    Result.failure(e)
                } catch (e: SecurityException) {
                    Result.failure(
                        SecurityException(
                            AppLanguageSettings.getString(
                                appContext,
                                R.string.error_permission_required,
                            ),
                        ),
                    )
                } catch (e: Throwable) {
                    Result.failure(e)
                }
                if (cont.isActive) cont.resume(outcome)
            }
            coroutineContext.ensureActive()
            result
        }

    fun registerObserver(onChange: () -> Unit): Closeable {
        val notifyRunnable = Runnable { onChange() }
        val observer = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                mainHandler.removeCallbacks(notifyRunnable)
                mainHandler.postDelayed(notifyRunnable, OBSERVER_DEBOUNCE_MS)
            }
        }
        appContext.contentResolver.registerContentObserver(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            true,
            observer,
        )
        return Closeable {
            runCatching {
                appContext.contentResolver.unregisterContentObserver(observer)
            }
            mainHandler.removeCallbacks(notifyRunnable)
        }
    }

    private companion object {
        const val OBSERVER_DEBOUNCE_MS = 800L
    }
}
