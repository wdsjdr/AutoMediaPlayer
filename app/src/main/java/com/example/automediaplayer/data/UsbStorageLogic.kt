package com.example.automediaplayer.data

import com.example.automediaplayer.model.MusicData
import java.util.Locale

/**
 * v1.0.0：USB（可移除）存储的卷识别、拔出屏蔽与拔出暂停抑制逻辑。
 *
 * 纯 Kotlin / 纯 JVM 可测，不引用任何 Android 类。核心概念：
 * - **主卷**（内部共享存储）：`external_primary` / `internal` 或路径位于
 *   `/storage/emulated/...`、`/storage/self/...`、`/mnt/runtime/...`、`/mnt/user/...`
 *   等，永远不可移除，返回值恒为 `null`。
 * - **可移除卷 id**：从卷名或路径规范化得到的大写标识（如 `1A2B-3C4D`）。
 * - **屏蔽集合** `blockedVolumes`：存放已拔出的 id；[ALL_REMOVABLE]（`*`）表示
 *   广播未携带可解析路径，屏蔽所有可移除卷（主卷不受影响）。
 */
object UsbStorageLogic {

    /** 屏蔽所有可移除卷的通配标识。 */
    const val ALL_REMOVABLE = "*"

    /** `StorageVolume.state` / `Environment.MEDIA_MOUNTED` 的取值（纯 JVM 常量）。 */
    const val MOUNTED_STATE = "mounted"

    private const val STORAGE_ROOT = "/storage/"
    private const val MEDIA_RW_ROOT = "/mnt/media_rw/"
    private const val MNT_USB_ROOT = "/mnt/usb/"
    private const val MNT_USB_STORAGE_ROOT = "/mnt/usb_storage/"

    private val REMOVABLE_ROOTS = listOf(
        STORAGE_ROOT,
        MEDIA_RW_ROOT,
        MNT_USB_ROOT,
        MNT_USB_STORAGE_ROOT,
    )

    /** 主卷 / 不可移除卷的卷名（小写）。 */
    private val PRIMARY_VOLUME_NAMES = setOf(
        "external_primary",
        "internal",
        "emulated",
        "self",
    )

    /** 主卷 / 不可移除卷的路径前缀（小写）。匹配时要求精确相等或紧跟 `/`。 */
    private val PRIMARY_PATH_PREFIXES = listOf(
        "/storage/emulated",
        "/storage/self",
        "/storage/external_primary",
        "/mnt/runtime",
        "/mnt/user",
        "/mnt/expand",
        "/data/",
        "/system/",
    )

    /** 路径中用于判定主卷的标记（前缀，要求精确相等或后接 `/`）。 */
    private val PRIMARY_PATH_MARKERS = listOf(
        "/storage/emulated",
        "/storage/self",
        "/storage/external_primary",
        "/mnt/runtime",
        "/mnt/user",
        "/mnt/expand",
    )

    /** 不可作为卷 id 的路径段（小写）。 */
    private val NON_VOLUME_SEGMENTS = setOf(
        "emulated", "self", "external_primary", "internal", "runtime", "user", "0",
    )

    /** 挂载路径最后一段不接受的主卷名称（小写）。 */
    private val PRIMARY_SEGMENTS = NON_VOLUME_SEGMENTS

    /** 常见卷 id：UUID 形如 `1A2B-3C4D`，或纯字母数字卷名。 */
    private val VOLUME_SEGMENT_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{2,31}$")

    /**
     * 从路径解析可移除卷 id（统一大写 canonical）。无法解析或属于主卷时返回 `null`。
     *
     * 支持：
     * - `/storage/<ID>/...`
     * - `/mnt/media_rw/<ID>/...`
     * - `/mnt/usb/<ID>/...`
     * - `/mnt/usb_storage/<ID>/...`
     * 以及 `file://` 前缀与 query / fragment（会被剥离）。
     */
    fun volumeIdFromPath(path: String?): String? {
        val cleaned = cleanPath(path) ?: return null
        if (isPrimaryCleanedPath(cleaned)) return null
        for (root in REMOVABLE_ROOTS) {
            if (!cleaned.startsWith(root, ignoreCase = true)) continue
            val rest = cleaned.substring(root.length)
            val segment = rest.substringBefore('/').trim()
            if (segment.isEmpty()) return null
            if (segment.lowercase(Locale.US) in NON_VOLUME_SEGMENTS) return null
            return segment.uppercase(Locale.US)
        }
        return null
    }

    /**
     * 规范化卷标识：
     * - `*` → `*`
     * - 像路径（含 `/` 或 `file:` 前缀）→ 走 [volumeIdFromPath]
     * - 主卷名 → `null`
     * - 其他非空卷名 → 去空白后大写
     */
    fun normalizeVolumeId(raw: String?): String? {
        val trimmed = raw?.trim()?.trimEnd('/')?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed == ALL_REMOVABLE) return ALL_REMOVABLE
        if (trimmed.contains('/') || trimmed.startsWith("file:", ignoreCase = true)) {
            return volumeIdFromPath(trimmed)
        }
        val lower = trimmed.lowercase(Locale.US)
        if (lower in PRIMARY_VOLUME_NAMES) return null
        return trimmed.uppercase(Locale.US)
    }

    /**
     * 解析曲目所在的“可移除卷 id”。
     *
     * 优先使用 MediaStore 的 `volumeName`：主卷名直接判定为不可移除（返回 `null`，
     * 不再看路径）；有效的可移除卷名返回规范化 id；若卷名本身像路径则按路径解析；
     * 卷名为空时才回退解析 `filePath`。
     */
    fun removableVolumeId(volumeName: String?, filePath: String?): String? {
        val name = volumeName?.trim().orEmpty()
        if (name.isNotEmpty()) {
            if (name.contains('/') || name.startsWith("file:", ignoreCase = true)) {
                return volumeIdFromPath(name)
            }
            if (name.lowercase(Locale.US) in PRIMARY_VOLUME_NAMES) return null
            return name.uppercase(Locale.US)
        }
        return volumeIdFromPath(filePath)
    }

    /**
     * 是否为明确的主卷 / 内部存储路径（`/storage/emulated`、`/storage/self`、
     * `/storage/external_primary` 等）。
     *
     * 前缀匹配要求精确相等或后接 `/`，因此 `/storage/emulatedX` 不会被误判为主卷。
     */
    fun isPrimaryPath(path: String?): Boolean {
        val cleaned = cleanPath(path) ?: return false
        return isPrimaryCleanedPath(cleaned)
    }

    /**
     * 从 `ACTION_MEDIA_MOUNTED` 广播路径解析被挂载的可移除卷 id；主卷或无法解析返回 `null`。
     *
     * 与 [volumeIdFromPath] 相比，额外支持常见只带卷目录名（如 `/mnt/media_rw/1A2B-3C4D`）
     * 或非标准根路径的挂载广播；但绝不把主卷路径当成可移除卷。
     */
    fun resolveMountedVolumeId(path: String?): String? {
        val cleaned = cleanPath(path) ?: return null
        if (isPrimaryCleanedPath(cleaned)) return null
        volumeIdFromPath(cleaned)?.let { return it }
        val lower = cleaned.lowercase(Locale.US)
        if (PRIMARY_PATH_MARKERS.any { pathHasPrefix(lower, it) }) return null
        val segment = cleaned.trimEnd('/').substringAfterLast('/').trim()
        if (segment.isEmpty()) return null
        val segLower = segment.lowercase(Locale.US)
        if (segLower in NON_VOLUME_SEGMENTS || segLower in PRIMARY_SEGMENTS) return null
        if (!VOLUME_SEGMENT_PATTERN.matches(segment)) return null
        return normalizeVolumeId(segment)
    }

    /**
     * 记录一次挂载事件：若该卷尚未在 [knownMounted] 中，规范化后加入并返回卷 id；
     * 已在集合中（同一卷重复 MOUNTED 广播）/ 无法解析 / 通配 / 主卷时返回 `null`，
     * 调用方据此去重、不重复派发挂载事件。
     */
    fun markNewlyMounted(knownMounted: MutableSet<String>, rawId: String?): String? {
        val id = normalizeVolumeId(rawId)?.takeIf { it != ALL_REMOVABLE } ?: return null
        if (knownMounted.any { normalizeVolumeId(it) == id }) return null
        knownMounted.add(id)
        return id
    }

    /**
     * 挂载事件是否应触发刷新计划：解析出可移除卷 id 且不是系统安装卷。
     * 安装卷只忽略、不调度刷新（不弹「正在刷新」、不进入曲库）。
     */
    fun shouldScheduleRefreshOnMount(resolvedVolumeId: String?, isInstallerVolume: Boolean): Boolean {
        val id = normalizeVolumeId(resolvedVolumeId)?.takeIf { it != ALL_REMOVABLE } ?: return false
        return !isInstallerVolume
    }

    /**
     * `MEDIA_SCANNER_FINISHED` 是否应触发静默刷新：卷 id 可解析、不是安装卷（ignored），
     * 也不是通配 / 主卷。多分区 U 盘上安装卷的长扫描完成事件在此被忽略。
     */
    fun shouldRefreshOnScanFinished(
        volumeId: String?,
        installerIgnoredVolumes: Set<String>,
    ): Boolean {
        val id = normalizeVolumeId(volumeId)?.takeIf { it != ALL_REMOVABLE } ?: return false
        val ignored = installerIgnoredVolumes.any { entry ->
            val normalized = normalizeVolumeId(entry)
            normalized == ALL_REMOVABLE || normalized == id
        }
        return !ignored
    }

    /** 系统卷列表快照项，用于 [initialKnownMounted] 的纯 JVM 测试。 */
    data class MountedVolumeCandidate(
        val isRemovable: Boolean,
        val state: String?,
        val id: String?,
    )

    /**
     * `UsbDeviceMonitor.start()` 的已挂载卷初始化：只收 `isRemovable` 且状态为
     * [MOUNTED_STATE] 的卷；id 经 [normalizeVolumeId] 规范化，去重并按插入顺序返回。
     */
    fun initialKnownMounted(candidates: List<MountedVolumeCandidate>): Set<String> {
        val result = LinkedHashSet<String>()
        for (candidate in candidates) {
            if (!candidate.isRemovable) continue
            if (candidate.state?.trim()?.lowercase(Locale.US) != MOUNTED_STATE) continue
            val id = normalizeVolumeId(candidate.id) ?: continue
            if (id == ALL_REMOVABLE) continue
            result += id
        }
        return result
    }

    /**
     * 卸载 / 拔出 / 异常移除事件解析卷 id：
     * - 广播路径可解析 → 直接用该 id；
     * - 路径不可解析且已知已挂载卷只剩 1 个 → 用该卷；
     * - 其余（无已知卷 / 多卷无法区分）→ `null`，绝不猜测。
     */
    fun resolveRemovedVolumeId(path: String?, knownMounted: Collection<String>): String? {
        removableVolumeId(null, path)?.let { return it }
        val unique = LinkedHashSet<String>()
        for (raw in knownMounted) {
            val id = normalizeVolumeId(raw) ?: continue
            if (id != ALL_REMOVABLE) unique += id
        }
        return if (unique.size == 1) unique.first() else null
    }

    /**
     * 某可移除卷重新挂载后合并屏蔽集合：
     * - 始终移除本次挂载的 [mountedId]；
     * - 若原集合含 [ALL_REMOVABLE] 通配屏蔽，清掉 `*`，改为显式屏蔽其余已知卷
     *   （[knownRemovableIds] 中除 [mountedId] 之外的卷）；
     * - 其余具体卷的屏蔽保持不变；[mountedId] 为 null / 不可规范化时原样规范化返回。
     */
    fun blockedAfterMount(
        blocked: Set<String>,
        mountedId: String?,
        knownRemovableIds: Collection<String>,
    ): Set<String> {
        val mounted = normalizeVolumeId(mountedId)?.takeIf { it != ALL_REMOVABLE }
        val normalizedKnown = LinkedHashSet<String>()
        for (raw in knownRemovableIds) {
            val id = normalizeVolumeId(raw) ?: continue
            if (id != ALL_REMOVABLE) normalizedKnown += id
        }
        val result = LinkedHashSet<String>()
        for (raw in blocked) {
            val id = normalizeVolumeId(raw) ?: continue
            when {
                id == ALL_REMOVABLE -> {
                    if (mounted != null) {
                        for (known in normalizedKnown) {
                            if (known != mounted) result += known
                        }
                    } else {
                        result += ALL_REMOVABLE
                    }
                }
                mounted == null || id != mounted -> result += id
            }
        }
        if (mounted != null) result.remove(mounted)
        return result
    }

    /** 曲目 / 卷是否被屏蔽。主卷永远返回 `false`。 */
    fun isOnBlockedVolume(
        volumeName: String?,
        filePath: String?,
        blockedVolumes: Set<String>,
    ): Boolean {
        if (blockedVolumes.isEmpty()) return false
        val id = removableVolumeId(volumeName, filePath) ?: return false
        return blockedVolumes.any { entry ->
            val normalized = entry.trim()
            normalized == ALL_REMOVABLE || normalized.uppercase(Locale.US) == id
        }
    }

    /**
     * 过滤掉位于被屏蔽 / 排除可移除卷上的条目；保留主卷与未被排除的 U 盘条目，保持原顺序。
     * 没有条目被过滤时原样返回同一列表实例（便于调用方用引用判断是否需要刷新）。
     *
     * `ignoredVolumes` 用于系统安装盘等「不进入曲库」的可移除卷（与拔出屏蔽集合分开管理，
     * 但复用同一套 `volumeName` / `filePath` 判定，路径在 `/storage/<ID>/` 时同样命中）。
     */
    fun <T> filterSongs(
        songs: List<T>,
        blockedVolumes: Set<String>,
        ignoredVolumes: Set<String>,
        key: (T) -> Pair<String?, String?>,
    ): List<T> {
        if (songs.isEmpty()) return songs
        if (ignoredVolumes.isEmpty()) return filterSongs(songs, blockedVolumes, key)
        if (blockedVolumes.isEmpty()) return filterSongs(songs, ignoredVolumes, key)
        val excluded = HashSet<String>(blockedVolumes.size + ignoredVolumes.size)
        excluded.addAll(blockedVolumes)
        excluded.addAll(ignoredVolumes)
        return filterSongs(songs, excluded, key)
    }

    /**
     * 过滤掉位于被屏蔽可移除卷上的条目；保留主卷与未被屏蔽的 U 盘条目，保持原顺序。
     * 没有条目被过滤时原样返回同一列表实例（便于调用方用引用判断是否需要刷新）。
     */
    fun <T> filterSongs(
        songs: List<T>,
        blockedVolumes: Set<String>,
        key: (T) -> Pair<String?, String?>,
    ): List<T> {
        if (blockedVolumes.isEmpty() || songs.isEmpty()) return songs
        val filtered = songs.filter { !isSongOnBlockedVolume(it, blockedVolumes, key) }
        return if (filtered.size == songs.size) songs else filtered
    }

    /** 当前曲库中出现过的全部可移除卷 id（不含主卷）。 */
    fun <T> removableVolumeIds(
        songs: List<T>,
        key: (T) -> Pair<String?, String?>,
    ): Set<String> {
        val ids = LinkedHashSet<String>()
        for (song in songs) {
            val (volumeName, filePath) = key(song)
            removableVolumeId(volumeName, filePath)?.let { ids += it }
        }
        return ids
    }

    /** 单条曲目是否命中屏蔽集合。 */
    fun <T> isSongOnBlockedVolume(
        song: T,
        blockedVolumes: Set<String>,
        key: (T) -> Pair<String?, String?>,
    ): Boolean {
        val (volumeName, filePath) = key(song)
        return isOnBlockedVolume(volumeName, filePath, blockedVolumes)
    }

    /** `MusicData` 便捷扩展：只读取 `volumeName` / `filePath` 字段，不触碰 Uri。 */
    fun isBlocked(song: MusicData, blockedVolumes: Set<String>): Boolean =
        isOnBlockedVolume(song.volumeName, song.filePath, blockedVolumes)

    /** `MusicData` 便捷扩展：过滤被屏蔽卷曲目。 */
    fun filterBlocked(songs: List<MusicData>, blockedVolumes: Set<String>): List<MusicData> =
        filterSongs(songs, blockedVolumes) { it.volumeName to it.filePath }

    /** `MusicData` 便捷扩展：同时剔除拔出屏蔽卷与安装卷（ignored）曲目。 */
    fun filterBlocked(
        songs: List<MusicData>,
        blockedVolumes: Set<String>,
        ignoredVolumes: Set<String>,
    ): List<MusicData> =
        filterSongs(songs, blockedVolumes, ignoredVolumes) { it.volumeName to it.filePath }

    /** `MusicData` 便捷扩展：曲库中出现过的可移除卷 id 集合。 */
    fun removableVolumeIds(songs: List<MusicData>): Set<String> =
        removableVolumeIds(songs) { it.volumeName to it.filePath }

    /** 当前曲目是否已被移除（按 id 判断）；`current` 为 null 视为未移除。 */
    fun isCurrentSongRemoved(current: MusicData?, remaining: List<MusicData>): Boolean {
        if (current == null) return false
        return remaining.none { it.id == current.id }
    }

    // ---------------------------------------------------------------------
    // 拔出暂停抑制（纯 JVM 可测的决策函数）
    // ---------------------------------------------------------------------

    /** 刷新前采集的播放快照（与 UI 层 PlaybackSnapshot 同构）。 */
    data class UsbPlaybackSnapshot(
        val songId: Long?,
        val index: Int,
        val positionMs: Long,
        val isPlaying: Boolean,
    )

    /**
     * 采集用于库刷新的快照。若处于 USB 拔出暂停抑制状态，强制返回
     * `songId = null / positionMs = 0 / isPlaying = false`，避免迟到的 pause 回调
     * 把 `isPlaying = true` 带进后续 600ms / 2500ms 刷新而自动播下一首。
     */
    fun snapshotForRefresh(
        input: UsbPlaybackSnapshot,
        pauseGuardActive: Boolean,
    ): UsbPlaybackSnapshot = if (pauseGuardActive) {
        UsbPlaybackSnapshot(
            songId = null,
            index = input.index.coerceAtLeast(0),
            positionMs = 0L,
            isPlaying = false,
        )
    } else {
        input.copy(index = input.index.coerceAtLeast(0))
    }

    /**
     * 刷新后恢复的目标曲目 id：
     * - 暂停抑制开启时只信任本次快照（抑制快照的 songId 为 null），忽略 stateStore /
     *   Controller 中可能仍指向已拔出曲目的恢复 id；
     * - 否则沿用原有优先级：快照 → stateStore → Controller。
     */
    fun resolveRestoreSongId(
        snapshotSongId: Long?,
        stateStoreSongId: Long?,
        controllerSongId: Long?,
        pauseGuardActive: Boolean,
    ): Long? = if (pauseGuardActive) {
        snapshotSongId
    } else {
        snapshotSongId ?: stateStoreSongId ?: controllerSongId
    }

    /** 刷新后是否允许自动 `playAt`；暂停抑制开启时绝不自播。 */
    fun shouldAutoPlay(
        snapshotIsPlaying: Boolean,
        pauseGuardActive: Boolean,
    ): Boolean = snapshotIsPlaying && !pauseGuardActive

    /**
     * 拔出触发的刷新中，原先正在播放的当前曲目从曲库消失时，应暂停并进入抑制，
     * 而不是沿用既有“当前曲被删 → 自动播下一首”的恢复逻辑。
     */
    fun shouldPauseOnVanishedCurrent(
        snapshotSongId: Long?,
        snapshotIsPlaying: Boolean,
        remainingIds: Collection<Long>,
        suppressAutoPlay: Boolean,
    ): Boolean = suppressAutoPlay &&
        snapshotSongId != null &&
        snapshotIsPlaying &&
        snapshotSongId !in remainingIds

    private fun isPrimaryCleanedPath(cleaned: String): Boolean {
        val lower = cleaned.lowercase(Locale.US)
        return PRIMARY_PATH_PREFIXES.any { prefix -> pathHasPrefix(lower, prefix) }
    }

    /** 前缀匹配：要求精确相等或后接 `/`，避免 `/storage/emulatedX` 被误判。 */
    private fun pathHasPrefix(lowerPath: String, prefix: String): Boolean {
        val normalized = prefix.trimEnd('/').lowercase(Locale.US)
        if (normalized.isEmpty() || !lowerPath.startsWith(normalized)) return false
        if (lowerPath.length == normalized.length) return true
        return lowerPath[normalized.length] == '/'
    }

    private fun cleanPath(path: String?): String? {
        var value = path?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (value.startsWith("file:", ignoreCase = true)) {
            value = value.substring("file:".length)
            while (value.startsWith("//")) value = value.substring(1)
            // file:/storage/x → /storage/x；file:///storage/x → /storage/x
        }
        value = value.substringBefore('?').substringBefore('#').trim()
        if (!value.startsWith("/")) return null
        return value
    }
}
