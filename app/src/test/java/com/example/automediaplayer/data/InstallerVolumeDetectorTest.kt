package com.example.automediaplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallerVolumeDetectorTest {

    // ---- 安装标记识别 ----

    @Test
    fun `windows installer markers are detected case insensitively with normalized separators`() {
        val markers = listOf(
            "sources/install.wim",
            "sources/install.esd",
            "sources/install.swm",
            "sources/boot.wim",
            "bootmgr",
            "bootmgr.efi",
        )
        for (marker in markers) {
            assertTrue("marker=$marker", InstallerVolumeDetector.isInstallerMarker(marker))
            assertTrue(
                "marker=$marker upper",
                InstallerVolumeDetector.isInstallerMarker(marker.uppercase()),
            )
            assertTrue(
                "marker=$marker backslash",
                InstallerVolumeDetector.isInstallerMarker(marker.replace('/', '\\')),
            )
        }
        assertEquals(
            "sources/install.wim",
            InstallerVolumeDetector.findInstallerMarker(
                listOf("autorun.inf", "SOURCES\\INSTALL.WIM", "Music/song.mp3"),
            ),
        )
        // Windows 安装盘的典型根目录证据
        assertTrue(
            InstallerVolumeDetector.isInstallerVolume(
                listOf(
                    "bootmgr",
                    "bootmgr.efi",
                    "sources/boot.wim",
                    "sources/install.esd",
                    "efi/microsoft/boot/bcd",
                ),
            ),
        )
    }

    @Test
    fun `linux live and installer markers are detected`() {
        val markers = listOf(
            "casper/vmlinuz",
            "casper/initrd",
            "isolinux/isolinux.bin",
            "syslinux/syslinux.cfg",
            "live/vmlinuz",
            "images/install.img",
        )
        for (marker in markers) {
            assertTrue("marker=$marker", InstallerVolumeDetector.isInstallerMarker(marker))
            assertTrue(
                "marker=$marker upper",
                InstallerVolumeDetector.isInstallerMarker(marker.uppercase()),
            )
            assertTrue(
                "marker=$marker backslash",
                InstallerVolumeDetector.isInstallerMarker(marker.replace('/', '\\')),
            )
        }
        assertTrue(
            InstallerVolumeDetector.isInstallerVolume(
                listOf("casper/vmlinuz", "casper/initrd", "README.txt"),
            ),
        )
    }

    @Test
    fun `pure efi system partition markers are detected`() {
        assertTrue(InstallerVolumeDetector.isInstallerMarker("EFI/Microsoft/Boot/BCD"))
        assertTrue(InstallerVolumeDetector.isInstallerMarker("efi\\microsoft\\boot\\bcd"))
        assertTrue(InstallerVolumeDetector.isInstallerMarker("EFI/BOOT/BOOTX64.EFI"))
        assertTrue(
            InstallerVolumeDetector.isInstallerVolume(
                listOf("EFI/BOOT/BOOTX64.EFI", "EFI/Microsoft/Boot/BCD"),
            ),
        )
        assertEquals(
            "efi/boot/bootx64.efi",
            InstallerVolumeDetector.findInstallerMarker(listOf("efi/boot/BOOTX64.EFI")),
        )
    }

    @Test
    fun `ventoy efi partition with VTOYEFI layout is detected`() {
        // 真实样本：Ventoy 32MB VTOYEFI 分区（FAT，MBR type 0xEF）
        val vtoyefiEvidence = listOf(
            "ventoy/ventoy.cpio",
            "ventoy/ventoy_x64.efi",
            "ventoy/ventoy_aa64.efi",
            "ventoy/ventoy_unix.cpio",
            "ventoy/vtoyutil_x64.efi",
            "ventoy/ventoy_efiboot.img.xz",
            "grub/grub.cfg",
            "EFI/BOOT/BOOTX64.EFI",
            "tool/readme.txt",
            "ENROLL_THIS_KEY_IN_MOKMANAGER.cer",
        )
        assertTrue(InstallerVolumeDetector.isInstallerVolume(vtoyefiEvidence))
        assertEquals(
            "ventoy/ventoy.cpio",
            InstallerVolumeDetector.findInstallerMarker(vtoyefiEvidence),
        )
        for (marker in listOf(
            "ventoy/ventoy.cpio",
            "ventoy/ventoy_x64.efi",
            "ventoy/ventoy_aa64.efi",
            "ventoy/vtoyutil_x64.efi",
            "ventoy/ventoy_unix.cpio",
            "ventoy/ventoy_efiboot.img.xz",
            "grub/grub.cfg",
        )) {
            assertTrue("marker=$marker", InstallerVolumeDetector.isInstallerMarker(marker))
            assertTrue(
                "marker=$marker upper backslash",
                InstallerVolumeDetector.isInstallerMarker(
                    marker.uppercase().replace('/', '\\'),
                ),
            )
        }
        // 只有单个 Ventoy 标记也足够命中（无需递归）
        assertTrue(InstallerVolumeDetector.isInstallerMarker("VENTOY/VENTOY_X64.EFI"))
        assertTrue(InstallerVolumeDetector.isInstallerMarker("Ventoy\\VtoyUtil_x64.efi"))
        assertTrue(InstallerVolumeDetector.isInstallerMarker("GRUB\\GRUB.CFG"))
        // 仅有 /ventoy/ 或 /tool/ 目录名、无核心文件时不误判
        assertFalse(
            InstallerVolumeDetector.isInstallerVolume(
                listOf("ventoy/", "grub/", "tool/", "EFI/BOOT/readme.txt"),
            ),
        )
    }

    @Test
    fun `ventoy data partition with isos and music is not skipped`() {
        // Ventoy 数据分区（F: exFAT / 用户说文件系统已损坏）：可能同时有音乐和大 ISO，
        // 没有 VTOYEFI 的 /ventoy/*.efi|cpio 与 /grub/grub.cfg 时不跳过。
        val dataPartitionEvidence = listOf(
            "Windows11_24H2.iso",
            "ubuntu-24.04-desktop-amd64.iso",
            "Music/song.mp3",
            "Music/Album/track.flac",
            "autorun.inf",
            "System Volume Information/IndexerVolumeGuid",
        )
        assertNull(InstallerVolumeDetector.findInstallerMarker(dataPartitionEvidence))
        assertFalse(InstallerVolumeDetector.isInstallerVolume(dataPartitionEvidence))
        assertFalse(
            InstallerVolumeDetector.isInstallerVolume(
                listOf("ventoy/ventoy.json", "ventoy/themes/theme.txt", "Music/a.mp3"),
            ),
        )

        val vtoyRoot = "/mnt/media_rw/VTOYEFI-01"
        val vtoyFiles = setOf(
            "$vtoyRoot/ventoy/ventoy.cpio",
            "$vtoyRoot/ventoy/ventoy_x64.efi",
            "$vtoyRoot/grub/grub.cfg",
            "$vtoyRoot/EFI/BOOT/BOOTX64.EFI",
        )
        assertTrue(
            InstallerVolumeDetector.isInstallerVolume("VTOYEFI-01", null) { it in vtoyFiles },
        )
        val vtoyDataRoot = "/storage/DATA-0002"
        val dataFiles = setOf(
            "$vtoyDataRoot/Windows11.iso",
            "$vtoyDataRoot/Music/song.mp3",
            "$vtoyDataRoot/ventoy/ventoy.json",
        )
        assertFalse(
            InstallerVolumeDetector.isInstallerVolume("DATA-0002", null) { it in dataFiles },
        )
    }

    @Test
    fun `ordinary bootable music drive with EFI directory but no efi core files is not skipped`() {
        // 普通可启动音乐盘：只有 EFI 目录 / 普通文件，没有 BOOTX64.EFI / BCD，不误判
        val evidence = listOf(
            "EFI/",
            "EFI/BOOT/readme.txt",
            "EFI/BOOT/bootia32.efi",
            "EFI/tools/shell.efi",
            "EFI/Microsoft/Boot/readme.txt",
            "Music/song.mp3",
            "autorun.inf",
        )
        assertNull(InstallerVolumeDetector.findInstallerMarker(evidence))
        assertFalse(InstallerVolumeDetector.isInstallerVolume(evidence))
        val musicRoot = "/storage/MUS-EFI-1"
        val musicFiles = setOf(
            "$musicRoot/EFI/BOOT/readme.txt",
            "$musicRoot/EFI/tools/shell.efi",
            "$musicRoot/Music/song.mp3",
        )
        assertFalse(
            InstallerVolumeDetector.isInstallerVolume("MUS-EFI-1", null) { it in musicFiles },
        )
        // 真实 EFI 核心文件存在时才命中（注入 exists 使用归一化小写路径）
        assertTrue(
            InstallerVolumeDetector.isInstallerVolume("MUS-EFI-1", null) {
                it in musicFiles || it == "$musicRoot/efi/boot/bootx64.efi"
            },
        )
    }

    @Test
    fun `ordinary music drive with autorun and system volume information is not skipped`() {
        val evidence = listOf(
            "autorun.inf",
            "System Volume Information/IndexerVolumeGuid",
            "System Volume Information/WPSettings.dat",
            "Music/song.mp3",
            "Music/Album/02 - Track.flac",
            "歌曲/周杰伦/七里香.m4a",
            "RECYCLER/desktop.ini",
            "README.txt",
            // 只是名字相近但不是核心标记
            "sources/readme.txt",
            "casper/readme.txt",
            "efi/boot/readme.txt",
            "install.wim",
            "install.esd",
        )
        assertNull(InstallerVolumeDetector.findInstallerMarker(evidence))
        assertFalse(InstallerVolumeDetector.hasInstallerMarker(evidence))
        assertFalse(InstallerVolumeDetector.isInstallerVolume(evidence))
        for (item in evidence) {
            assertFalse("should not match: $item", InstallerVolumeDetector.isInstallerMarker(item))
        }
    }

    @Test
    fun `blank null and malformed paths do not match`() {
        assertNull(InstallerVolumeDetector.normalizeRelativePath(null))
        assertNull(InstallerVolumeDetector.normalizeRelativePath(""))
        assertNull(InstallerVolumeDetector.normalizeRelativePath("   "))
        assertNull(InstallerVolumeDetector.normalizeRelativePath("/"))
        assertNull(InstallerVolumeDetector.normalizeRelativePath("\\"))
        assertNull(InstallerVolumeDetector.normalizeRelativePath("./"))
        assertFalse(InstallerVolumeDetector.isInstallerMarker(null))
        assertFalse(InstallerVolumeDetector.isInstallerMarker(""))
        assertFalse(InstallerVolumeDetector.isInstallerMarker("   "))
        assertFalse(InstallerVolumeDetector.hasInstallerMarker(null))
        assertFalse(InstallerVolumeDetector.hasInstallerMarker(emptyList()))
        assertFalse(InstallerVolumeDetector.isInstallerVolume(null))
        assertFalse(InstallerVolumeDetector.isInstallerVolume(emptyList()))
        assertNull(InstallerVolumeDetector.findInstallerMarker(listOf("", "  ", "/")))
    }

    @Test
    fun `relative path normalization collapses separators and leading dots`() {
        assertEquals(
            "sources/install.wim",
            InstallerVolumeDetector.normalizeRelativePath("  .//Sources\\\\Install.WIM  "),
        )
        assertEquals(
            "efi/boot/bootx64.efi",
            InstallerVolumeDetector.normalizeRelativePath("/EFI//BOOT/BOOTX64.EFI"),
        )
        assertTrue(InstallerVolumeDetector.isInstallerMarker("./sources/install.wim"))
        assertTrue(InstallerVolumeDetector.isInstallerMarker("/sources/install.wim"))
        assertTrue(InstallerVolumeDetector.isInstallerMarker("sources//install.wim"))
        // 完整绝对路径不是相对标记
        assertFalse(
            InstallerVolumeDetector.isInstallerMarker("/storage/1A2B-3C4D/sources/install.wim"),
        )
    }

    // ---- 候选根目录与注入式卷根探测 ----

    @Test
    fun `candidateRoots include given removable mount path and standard volume roots`() {
        assertEquals(
            listOf(
                "/storage/1A2B-3C4D",
                "/mnt/media_rw/1A2B-3C4D",
                "/mnt/usb/1A2B-3C4D",
                "/mnt/usb_storage/1A2B-3C4D",
            ),
            InstallerVolumeDetector.candidateRoots("1a2b-3c4d", null),
        )
        // 挂载广播路径属于可移除卷时优先加入（去重）
        assertEquals(
            listOf(
                "/storage/2C2D-3E4F",
                "/mnt/media_rw/2C2D-3E4F",
                "/mnt/usb/2C2D-3E4F",
                "/mnt/usb_storage/2C2D-3E4F",
            ),
            InstallerVolumeDetector.candidateRoots(
                "2c2d-3e4f",
                "file:///storage/2C2D-3E4F/",
            ),
        )
        // 非标准/子路径只保留根
        assertTrue(
            InstallerVolumeDetector.candidateRoots("USB0", "/mnt/media_rw/USB0/Music")
                .contains("/mnt/media_rw/USB0"),
        )
        // 主卷路径不加入候选，仅保留按卷 id 的标准根
        assertEquals(
            listOf(
                "/storage/1A2B-3C4D",
                "/mnt/media_rw/1A2B-3C4D",
                "/mnt/usb/1A2B-3C4D",
                "/mnt/usb_storage/1A2B-3C4D",
            ),
            InstallerVolumeDetector.candidateRoots("1A2B-3C4D", "/storage/emulated/0"),
        )
        assertTrue(InstallerVolumeDetector.candidateRoots(null, null).isEmpty())
        assertTrue(InstallerVolumeDetector.candidateRoots("*", "/storage/emulated/0").isEmpty())
        assertTrue(InstallerVolumeDetector.candidateRoots("external_primary", null).isEmpty())
    }

    @Test
    fun `injected volume root detection hits installer markers and ignores music only drive`() {
        val windowsRoot = "/storage/WIN-0001"
        val windowsFiles = setOf(
            "$windowsRoot/bootmgr",
            "$windowsRoot/sources/install.wim",
            "$windowsRoot/Music/song.mp3",
        )
        assertTrue(
            InstallerVolumeDetector.isInstallerVolume("WIN-0001", null) { it in windowsFiles },
        )

        val linuxRoot = "/mnt/media_rw/LIN-0002"
        val linuxFiles = setOf("$linuxRoot/casper/vmlinuz", "$linuxRoot/casper/initrd")
        assertTrue(
            InstallerVolumeDetector.isInstallerVolume("LIN-0002", "/storage/LIN-0002") {
                it in linuxFiles
            },
        )

        val efiRoot = "/mnt/usb/EFI-0003"
        val efiFiles = setOf("$efiRoot/efi/boot/bootx64.efi")
        assertTrue(
            InstallerVolumeDetector.isInstallerVolume(null, "/mnt/usb/EFI-0003") { it in efiFiles },
        )

        val musicRoot = "/storage/MUS-0004"
        val musicFiles = setOf(
            "$musicRoot/autorun.inf",
            "$musicRoot/System Volume Information/WPSettings.dat",
            "$musicRoot/Music/a.mp3",
            "$musicRoot/EFI/readme.txt",
        )
        assertFalse(
            InstallerVolumeDetector.isInstallerVolume("MUS-0004", null) { it in musicFiles },
        )

        // 探测异常按未命中处理，不影响正常挂载
        assertFalse(
            InstallerVolumeDetector.isInstallerVolume("ERR-0005", null) {
                throw SecurityException("denied")
            },
        )
    }

    @Test
    fun `volume root detection probes only fixed marker files and stops on first hit`() {
        val probed = mutableListOf<String>()
        val hit = "/mnt/media_rw/SCAN-0006/casper/vmlinuz"
        val found = InstallerVolumeDetector.isInstallerVolume(
            volumeId = "SCAN-0006",
            mountPath = null,
            exists = { path ->
                probed += path
                path == hit
            },
        )
        assertTrue(found)
        // 命中后立即停止，不再探测后续根 / 标记
        assertEquals(hit, probed.last())
        // 每个探测路径都必须是精确的「根 + 固定标记」，不是目录列举
        assertTrue(probed.all { path -> InstallerVolumeDetector.isInstallerMarker(path.substringAfter("/SCAN-0006/")) })
        assertTrue(probed.size <= InstallerVolumeDetector.candidateRoots("SCAN-0006", null).size * InstallerVolumeDetector.MARKER_PATHS.size)
    }

    @Test
    fun `marker list contains no ordinary autorun or system volume entries`() {
        val all = InstallerVolumeDetector.MARKER_PATHS.map { it.lowercase() }
        assertTrue(all.isNotEmpty())
        assertEquals(all.size, all.toSet().size)
        assertFalse(all.any { it.contains("autorun") })
        assertFalse(all.any { it.contains("system volume") })
        assertFalse(all.any { it.endsWith(".mp3") || it.endsWith(".flac") })
    }
}
