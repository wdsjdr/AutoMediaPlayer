package com.example.automediaplayer.data

import java.io.File
import java.util.Locale

/**
 * v1.0.0：系统安装盘 / 启动分区识别（纯 Kotlin / JVM 可测，不引用 Android 类）。
 *
 * 多分区 U 盘中可能包含 Windows 安装盘、Linux Live/安装盘或 EFI 系统分区，
 * 这些卷被 Android 挂载后媒体扫描器会长时间扫描 `install.wim` / `install.esd` 等
 * 大镜像文件，导致识别卡顿。这里只检查卷根目录下少量固定的「安装镜像 / 引导器核心
 * 标记」，**禁止递归遍历**；命中任一标记即视为安装卷并跳过刷新。
 *
 * 保守原则：普通音乐 U 盘上常见的 `autorun.inf`、`System Volume Information`
 * 与音频文件都不在标记列表内，不会被误判跳过。
 */
object InstallerVolumeDetector {

    /** Windows 安装盘 / 启动盘核心标记（相对卷根，小写、正斜杠）。 */
    private val WINDOWS_MARKERS = listOf(
        "sources/install.wim",
        "sources/install.esd",
        "sources/install.swm",
        "sources/boot.wim",
        "bootmgr",
        "bootmgr.efi",
    )

    /** Linux Live / 安装盘核心标记。 */
    private val LINUX_MARKERS = listOf(
        "casper/vmlinuz",
        "casper/initrd",
        "isolinux/isolinux.bin",
        "syslinux/syslinux.cfg",
        "live/vmlinuz",
        "images/install.img",
    )

    /** EFI 系统分区 / 安装引导核心标记。 */
    private val EFI_MARKERS = listOf(
        "efi/microsoft/boot/bcd",
        "efi/boot/bootx64.efi",
    )

    /**
     * Ventoy 启动盘 / VTOYEFI 分区核心标记（如 FAT 卷标 `VTOYEFI` 的 32MB EFI 分区）。
     * 仅这些文件命中才跳过；Ventoy 数据分区（exFAT，可能同时存放音乐与大 ISO）
     * 不含这些 EFI 分区标记，不会被一刀切跳过，大 ISO 只靠 MediaStore 音频查询忽略。
     */
    private val VENTOY_MARKERS = listOf(
        "ventoy/ventoy.cpio",
        "ventoy/ventoy_x64.efi",
        "ventoy/ventoy_aa64.efi",
        "ventoy/vtoyutil_x64.efi",
        "ventoy/ventoy_unix.cpio",
        "ventoy/ventoy_efiboot.img.xz",
        "grub/grub.cfg",
    )

    /** 全部安装介质标记（相对卷根，小写、正斜杠）。 */
    val MARKER_PATHS: List<String> = WINDOWS_MARKERS + LINUX_MARKERS + EFI_MARKERS + VENTOY_MARKERS

    private val MARKER_SET: Set<String> = MARKER_PATHS.toSet()

    /**
     * 真实文件系统上常见的原始大小写变体（EFI 分区通常为 `EFI/BOOT/BOOTX64.EFI`、
     * `EFI/Microsoft/Boot/BCD`）。注入式 [isInstallerVolume] 使用归一化小写路径，
     * 真实 IO 版本在大小写敏感文件系统上额外尝试这些原始写法。
     */
    private val ON_DISK_VARIANTS: Map<String, String> = mapOf(
        "efi/microsoft/boot/bcd" to "EFI/Microsoft/Boot/BCD",
        "efi/boot/bootx64.efi" to "EFI/BOOT/BOOTX64.EFI",
    )

    /** 可移除卷的常见挂载根前缀（与 [UsbStorageLogic] 保持一致）。 */
    private val ROOT_PREFIXES = listOf(
        "/storage/",
        "/mnt/media_rw/",
        "/mnt/usb/",
        "/mnt/usb_storage/",
    )

    /**
     * 归一化相对卷根的路径：`\` → `/`、合并重复 `/`、去掉前导 `./` 与 `/`、转小写。
     * 空 / 纯斜杠 / null 返回 `null`。
     */
    fun normalizeRelativePath(raw: String?): String? {
        var value = raw?.trim().orEmpty().replace('\\', '/')
        if (value.isEmpty()) return null
        while (value.contains("//")) value = value.replace("//", "/")
        value = value.trimStart('/')
        while (value.startsWith("./")) value = value.substring(2)
        if (value.isEmpty()) return null
        return value.lowercase(Locale.US)
    }

    /** 给定相对卷根的路径是否为安装介质核心标记（大小写不敏感、分隔符归一化）。 */
    fun isInstallerMarker(rawPath: String?): Boolean {
        val normalized = normalizeRelativePath(rawPath) ?: return false
        return normalized in MARKER_SET
    }

    /** 从一组相对卷根的路径中找出第一个命中的安装标记；未命中返回 `null`。 */
    fun findInstallerMarker(relativePaths: Iterable<String>?): String? {
        if (relativePaths == null) return null
        for (raw in relativePaths) {
            val normalized = normalizeRelativePath(raw) ?: continue
            if (normalized in MARKER_SET) return normalized
        }
        return null
    }

    /** 一组证据路径中是否包含安装介质标记。 */
    fun hasInstallerMarker(relativePaths: Iterable<String>?): Boolean =
        findInstallerMarker(relativePaths) != null

    /** 仅凭卷内文件名列表判定是否为安装卷（空 / null 不命中）。 */
    fun isInstallerVolume(rootEvidencePaths: Iterable<String>?): Boolean =
        hasInstallerMarker(rootEvidencePaths)

    /**
     * 生成某可移除卷的候选根目录：挂载广播给的根路径（仅当其属于可移除卷）+ 按卷 id
     * 拼接的 `/storage/<ID>`、`/mnt/media_rw/<ID>`、`/mnt/usb/<ID>`、`/mnt/usb_storage/<ID>`。
     * 去重并保持顺序。
     */
    fun candidateRoots(volumeId: String?, mountPath: String?): List<String> {
        val roots = LinkedHashSet<String>()
        val cleanedMount = cleanAbsolutePath(mountPath)
        if (cleanedMount != null && UsbStorageLogic.volumeIdFromPath(cleanedMount) != null) {
            val root = removableRootOf(cleanedMount)
            if (root != null) roots += root
        }
        val id = UsbStorageLogic.normalizeVolumeId(volumeId)
            ?.takeIf { it != UsbStorageLogic.ALL_REMOVABLE }
        if (id != null) {
            for (prefix in ROOT_PREFIXES) roots += "$prefix$id"
        }
        return roots.toList()
    }

    /**
     * 通过注入的 `exists` 判定卷根下是否存在任一安装标记（纯逻辑，可用于 JVM 单测）。
     * 调用次数最多为 候选根数 × [MARKER_PATHS].size，不会递归遍历。
     */
    fun isInstallerVolume(
        volumeId: String?,
        mountPath: String?,
        exists: (String) -> Boolean,
    ): Boolean {
        val roots = candidateRoots(volumeId, mountPath)
        if (roots.isEmpty()) return false
        for (root in roots) {
            for (marker in MARKER_PATHS) {
                val hit = runCatching { exists("$root/$marker") }.getOrDefault(false)
                if (hit) return true
            }
        }
        return false
    }

    /**
     * 实际文件系统探测：只在 IO 线程调用；每个候选根最多 [MARKER_PATHS].size（EFI 标记
     * 多一次原始大小写变体）次 `File.exists()`，不列目录、不递归。
     */
    fun isInstallerVolume(volumeId: String?, mountPath: String?): Boolean {
        for (root in candidateRoots(volumeId, mountPath)) {
            for (marker in MARKER_PATHS) {
                if (existsQuietly("$root/$marker")) return true
                val onDisk = ON_DISK_VARIANTS[marker]
                if (onDisk != null && existsQuietly("$root/$onDisk")) return true
            }
        }
        return false
    }

    private fun existsQuietly(absolutePath: String): Boolean =
        runCatching { File(absolutePath).exists() }.getOrDefault(false)

    private fun cleanAbsolutePath(path: String?): String? {
        var value = path?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (value.startsWith("file:", ignoreCase = true)) {
            value = value.substring("file:".length)
            while (value.startsWith("//")) value = value.substring(1)
        }
        value = value.substringBefore('?').substringBefore('#').trim().trimEnd('/')
        if (!value.startsWith("/")) return null
        if (value.isEmpty() || value == "/") return null
        return value
    }

    private fun removableRootOf(cleanedPath: String): String? {
        for (prefix in ROOT_PREFIXES) {
            if (!cleanedPath.startsWith(prefix, ignoreCase = true)) continue
            val segment = cleanedPath.substring(prefix.length).substringBefore('/').trim()
            if (segment.isEmpty()) return null
            if (segment.lowercase(Locale.US) in NON_VOLUME_SEGMENTS) return null
            return prefix + segment
        }
        return null
    }

    private val NON_VOLUME_SEGMENTS = setOf(
        "emulated", "self", "external_primary", "internal", "runtime", "user", "0",
    )
}
