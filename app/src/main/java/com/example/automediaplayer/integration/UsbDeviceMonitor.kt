package com.example.automediaplayer.integration

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.storage.StorageManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.automediaplayer.data.UsbStorageLogic
import java.util.Locale

/**
 * v1.0.0：USB / 可移除存储插拔事件。
 *
 * @property volumeId 规范化后的可移除卷 id（大写），无法识别时为 `null`
 * @property path 广播携带的存储路径（`file://` 的 path 部分），可为 `null`
 */
sealed class UsbStorageEvent {
    /** U 盘已挂载（`ACTION_MEDIA_MOUNTED`）。 */
    data class Mounted(val volumeId: String?, val path: String?) : UsbStorageEvent()

    /** U 盘已卸载 / 拔出 / 异常移除。 */
    data class Removed(val volumeId: String?, val path: String?) : UsbStorageEvent()

    /** 该可移除卷的媒体扫描已结束（`ACTION_MEDIA_SCANNER_FINISHED`）。 */
    data class ScanFinished(val volumeId: String?, val path: String?) : UsbStorageEvent()
}

/**
 * v1.0.0：USB U 盘插拔监听。
 *
 * 系统受保护广播（`MEDIA_MOUNTED` 等）无法通过静态 Manifest 接收，因此这里全部动态注册：
 * - `ACTION_MEDIA_MOUNTED`（`file` data scheme + 无 data 兜底两份 filter）→ [UsbStorageEvent.Mounted]
 * - `ACTION_MEDIA_UNMOUNTED` / `EJECT` / `REMOVED` / `BAD_REMOVAL`
 *   （`file` data scheme + 无 data 兜底两份 filter）→ [UsbStorageEvent.Removed]
 * - `ACTION_MEDIA_SCANNER_FINISHED`（`file` data scheme）→ 仅当路径可解析为可移除卷时
 *   发出 [UsbStorageEvent.ScanFinished]
 *
 * 同一 receiver 会按多份 filter 多次注册，[stop] 时按已注册标记逐一反注册。
 * 仅持有 `applicationContext`。回调在调用 [start] 的线程上派发（Activity 在 onResume 中
 * 启动，即主线程）。
 *
 * **调试注入（仅 debuggable 构建）**：额外动态注册自定义动作
 * `com.example.automediaplayer.DEBUG_USB`（exported），extras：
 * - `kind`：`mount` | `remove` | `scan`
 * - `path`：如 `/storage/ZZZZ-ZZZZ`
 * - `volume`（可选）：直接指定卷 id
 *
 * 示例：
 * ```
 * adb shell am broadcast -a com.example.automediaplayer.DEBUG_USB \
 *     --es kind mount --es path /storage/ZZZZ-ZZZZ
 * adb shell am broadcast -a com.example.automediaplayer.DEBUG_USB \
 *     --es kind remove --es path /storage/ZZZZ-ZZZZ
 * ```
 * Release（非 debuggable）构建不受理该动作。
 */
class UsbDeviceMonitor(
    context: Context,
    private val onEvent: (UsbStorageEvent) -> Unit,
) {
    private val appContext: Context = context.applicationContext
    private val knownMounted = LinkedHashSet<String>()
    private var receiver: BroadcastReceiver? = null
    private val registeredResults = mutableListOf<Boolean>()
    private var started = false

    /** 开始监听（幂等）。应在主线程调用。 */
    fun start() {
        if (started) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                intent ?: return
                handleIntent(intent)
            }
        }
        receiver = r
        started = true
        registeredResults.clear()
        // 切后台 / 重建后 start：从系统卷列表恢复已挂载的可移除卷，
        // 避免卸载事件 path 不可解析时丢失 knownMounted 上下文。
        loadKnownMounted()

        // AOSP 卸载广播常带 file:// data URI：file scheme 与无 data 兜底各注册一份，
        // 兼容带 / 不带 data URI 的广播（两者互斥匹配，不会重复派发）。
        register(r, IntentFilter(Intent.ACTION_MEDIA_MOUNTED).apply { addDataScheme("file") })
        register(r, IntentFilter(Intent.ACTION_MEDIA_MOUNTED))

        register(r, removedIntentFilter().apply { addDataScheme("file") })
        register(r, removedIntentFilter())

        register(
            r,
            IntentFilter(Intent.ACTION_MEDIA_SCANNER_FINISHED).apply { addDataScheme("file") },
        )

        if (isDebuggable()) {
            register(r, IntentFilter(ACTION_DEBUG_USB))
        }
    }

    /** 停止监听并清空状态（幂等）。可重复 start / stop。 */
    fun stop() {
        val r = receiver
        val results = registeredResults.toList()
        receiver = null
        started = false
        registeredResults.clear()
        knownMounted.clear()
        if (r != null) {
            for (registered in results) {
                if (!registered) continue
                try {
                    appContext.unregisterReceiver(r)
                } catch (e: IllegalArgumentException) {
                    Log.w(TAG, "unregisterReceiver skipped: ${e.message}")
                } catch (e: SecurityException) {
                    Log.w(TAG, "unregisterReceiver denied: ${e.message}")
                }
            }
        }
    }

    private fun removedIntentFilter(): IntentFilter = IntentFilter().apply {
        addAction(Intent.ACTION_MEDIA_UNMOUNTED)
        addAction(Intent.ACTION_MEDIA_EJECT)
        addAction(Intent.ACTION_MEDIA_REMOVED)
        addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
    }

    private fun loadKnownMounted() {
        knownMounted.clear()
        val manager = appContext.getSystemService(Context.STORAGE_SERVICE) as? StorageManager ?: return
        val candidates = runCatching {
            manager.storageVolumes.map { volume ->
                val rawId = volume.uuid?.takeIf { it.isNotBlank() }
                    ?: runCatching { volume.directory?.name }.getOrNull()
                UsbStorageLogic.MountedVolumeCandidate(
                    isRemovable = volume.isRemovable,
                    state = volume.state,
                    id = rawId,
                )
            }
        }.getOrDefault(emptyList())
        knownMounted.addAll(UsbStorageLogic.initialKnownMounted(candidates))
    }

    private fun register(r: BroadcastReceiver, filter: IntentFilter) {
        val registered = try {
            ContextCompat.registerReceiver(
                appContext,
                r,
                filter,
                ContextCompat.RECEIVER_EXPORTED,
            )
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "registerReceiver denied for ${filter.describe()}: ${e.message}")
            false
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "registerReceiver invalid for ${filter.describe()}: ${e.message}")
            false
        }
        registeredResults.add(registered)
    }

    private fun IntentFilter.describe(): String {
        val actions = mutableListOf<String>()
        val iterator = actionsIterator()
        while (iterator.hasNext()) actions += iterator.next()
        return actions.joinToString(",")
    }

    private fun isDebuggable(): Boolean =
        (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun handleIntent(intent: Intent) {
        val action = intent.action ?: return
        val path = intent.data?.path?.takeIf { it.isNotBlank() }
            ?: intent.getStringExtra(EXTRA_PATH)?.trim()?.takeIf { it.isNotEmpty() }
        when (action) {
            Intent.ACTION_MEDIA_MOUNTED -> handleMounted(path)
            Intent.ACTION_MEDIA_UNMOUNTED,
            Intent.ACTION_MEDIA_EJECT,
            Intent.ACTION_MEDIA_REMOVED,
            Intent.ACTION_MEDIA_BAD_REMOVAL,
            -> handleRemoved(path)
            Intent.ACTION_MEDIA_SCANNER_FINISHED -> {
                val id = UsbStorageLogic.removableVolumeId(null, path) ?: return
                onEvent(UsbStorageEvent.ScanFinished(id, path))
            }
            ACTION_DEBUG_USB -> {
                // 双保险：即便被其它方式触发，Release 也不受理
                if (isDebuggable()) handleDebugBroadcast(intent, path)
            }
        }
    }

    private fun handleMounted(path: String?) {
        // 主卷路径或无法解析时不派发挂载事件（不提示、不刷新）
        val id = UsbStorageLogic.resolveMountedVolumeId(path) ?: return
        // v1.0.0：同一卷重复 MOUNTED（多 filter 重复派发 / 系统重复广播）去重，
        // 已在 knownMounted 中的卷不再重复 emit，避免重复触发刷新计划。
        val newlyMounted = UsbStorageLogic.markNewlyMounted(knownMounted, id) ?: return
        onEvent(UsbStorageEvent.Mounted(newlyMounted, path))
    }

    private fun handleRemoved(path: String?) {
        val id = UsbStorageLogic.resolveRemovedVolumeId(path, knownMounted)
        if (id != null) knownMounted.remove(id)
        onEvent(UsbStorageEvent.Removed(id, path))
    }

    private fun handleDebugBroadcast(intent: Intent, path: String?) {
        val volume = intent.getStringExtra(EXTRA_VOLUME)?.trim()?.takeIf { it.isNotEmpty() }
        val kind = intent.getStringExtra(EXTRA_KIND)?.trim()?.lowercase(Locale.US).orEmpty()
        when (kind) {
            KIND_MOUNT -> {
                val id = UsbStorageLogic.normalizeVolumeId(volume)
                    ?: UsbStorageLogic.resolveMountedVolumeId(path)
                    ?: return
                if (id == UsbStorageLogic.ALL_REMOVABLE) return
                val newlyMounted = UsbStorageLogic.markNewlyMounted(knownMounted, id) ?: return
                onEvent(UsbStorageEvent.Mounted(newlyMounted, path))
            }
            KIND_REMOVE -> {
                val explicit = UsbStorageLogic.normalizeVolumeId(volume)
                    ?.takeIf { it != UsbStorageLogic.ALL_REMOVABLE }
                val id = explicit ?: UsbStorageLogic.resolveRemovedVolumeId(path, knownMounted)
                if (id != null) knownMounted.remove(id)
                onEvent(UsbStorageEvent.Removed(id, path))
            }
            KIND_SCAN -> {
                val id = UsbStorageLogic.normalizeVolumeId(volume)
                    ?: UsbStorageLogic.removableVolumeId(null, path)
                onEvent(UsbStorageEvent.ScanFinished(id, path))
            }
        }
    }

    companion object {
        private const val TAG = "UsbDeviceMonitor"

        /** 仅 debuggable 构建受理的调试注入动作。 */
        const val ACTION_DEBUG_USB = "com.example.automediaplayer.DEBUG_USB"
        const val EXTRA_KIND = "kind"
        const val EXTRA_PATH = "path"
        const val EXTRA_VOLUME = "volume"
        const val KIND_MOUNT = "mount"
        const val KIND_REMOVE = "remove"
        const val KIND_SCAN = "scan"
    }
}
