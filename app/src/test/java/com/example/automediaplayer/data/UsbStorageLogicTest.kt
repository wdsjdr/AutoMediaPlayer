package com.example.automediaplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbStorageLogicTest {

    private data class FakeSong(val id: Long, val volumeName: String?, val filePath: String?)

    private val key: (FakeSong) -> Pair<String?, String?> = { it.volumeName to it.filePath }

    private fun primarySong(id: Long, path: String = "/storage/emulated/0/Music/a.mp3") =
        FakeSong(id, "external_primary", path)

    private fun usbSong(id: Long, volume: String = "1A2B-3C4D") =
        FakeSong(id, volume, "/storage/$volume/Music/song$id.mp3")

    // ---- volumeIdFromPath ----

    @Test
    fun `primary paths resolve to null`() {
        assertNull(UsbStorageLogic.volumeIdFromPath("/storage/emulated/0/Music/a.mp3"))
        assertNull(UsbStorageLogic.volumeIdFromPath("/storage/emulated"))
        assertNull(UsbStorageLogic.volumeIdFromPath("/storage/emulated/"))
        assertNull(UsbStorageLogic.volumeIdFromPath("/storage/self/primary/Music/a.mp3"))
        assertNull(UsbStorageLogic.volumeIdFromPath("/mnt/runtime/default/emulated/0/a.mp3"))
        assertNull(UsbStorageLogic.volumeIdFromPath("/mnt/user/0/emulated/0/a.mp3"))
        assertNull(UsbStorageLogic.volumeIdFromPath("/storage/external_primary/a.mp3"))
        assertNull(UsbStorageLogic.volumeIdFromPath("/storage/internal/a.mp3"))
        assertNull(UsbStorageLogic.volumeIdFromPath("/data/local/tmp/a.mp3"))
        assertNull(UsbStorageLogic.volumeIdFromPath("/system/media/a.mp3"))
    }

    @Test
    fun `primary prefix boundary does not swallow emulated prefixed volume names`() {
        assertNull(UsbStorageLogic.volumeIdFromPath("/storage/emulated"))
        assertNull(UsbStorageLogic.volumeIdFromPath("/storage/emulated/"))
        assertNull(UsbStorageLogic.volumeIdFromPath("/storage/emulated/0/Music/a.mp3"))
        assertNull(UsbStorageLogic.volumeIdFromPath("file:///storage/emulated/0/Music/a.mp3"))
        // `/storage/emulatedX` 不是主卷路径（前缀后不是 `/`）
        assertEquals("EMULATEDX", UsbStorageLogic.volumeIdFromPath("/storage/emulatedX"))
        assertEquals("EMULATEDX", UsbStorageLogic.volumeIdFromPath("/storage/emulatedX/Music/a.mp3"))
        assertEquals("EMULATED0", UsbStorageLogic.volumeIdFromPath("/storage/emulated0/a.mp3"))
        // `/database` 不是 `/data/` 主卷前缀，也不是可移除卷根目录
        assertNull(UsbStorageLogic.volumeIdFromPath("/database/a.mp3"))
    }

    @Test
    fun `storage uuid path resolves to uppercase volume id`() {
        assertEquals("1A2B-3C4D", UsbStorageLogic.volumeIdFromPath("/storage/1A2B-3C4D"))
        assertEquals("1A2B-3C4D", UsbStorageLogic.volumeIdFromPath("/storage/1a2b-3c4d/Music/song.mp3"))
        assertEquals("1A2B-3C4D", UsbStorageLogic.volumeIdFromPath("  /storage/1a2b-3c4d/  "))
    }

    @Test
    fun `media_rw usb and usb_storage roots resolve`() {
        assertEquals("ZZZZ-ZZZZ", UsbStorageLogic.volumeIdFromPath("/mnt/media_rw/ZZZZ-ZZZZ/Music/a.flac"))
        assertEquals("USB0", UsbStorageLogic.volumeIdFromPath("/mnt/usb/usb0/a.mp3"))
        assertEquals("DISK1", UsbStorageLogic.volumeIdFromPath("/mnt/usb_storage/disk1/Music/a.mp3"))
    }

    @Test
    fun `file scheme prefix and query are handled`() {
        assertEquals("ZZZZ-ZZZZ", UsbStorageLogic.volumeIdFromPath("file:///storage/ZZZZ-ZZZZ/Music/a.mp3"))
        assertEquals("ZZZZ-ZZZZ", UsbStorageLogic.volumeIdFromPath("file:/storage/ZZZZ-ZZZZ"))
        assertEquals("ZZZZ-ZZZZ", UsbStorageLogic.volumeIdFromPath("file:///storage/zzzz-zzzz/a.mp3?x=1#f"))
        assertNull(UsbStorageLogic.volumeIdFromPath("file:///storage/emulated/0/Music/a.mp3"))
    }

    @Test
    fun `blank null and unrelated paths resolve to null`() {
        assertNull(UsbStorageLogic.volumeIdFromPath(null))
        assertNull(UsbStorageLogic.volumeIdFromPath(""))
        assertNull(UsbStorageLogic.volumeIdFromPath("   "))
        assertNull(UsbStorageLogic.volumeIdFromPath("/storage/"))
        assertNull(UsbStorageLogic.volumeIdFromPath("/storage"))
        assertNull(UsbStorageLogic.volumeIdFromPath("http://example.com/a.mp3"))
        assertNull(UsbStorageLogic.volumeIdFromPath("content://media/external/audio/media/1"))
        assertNull(UsbStorageLogic.volumeIdFromPath("relative/path.mp3"))
    }

    // ---- isPrimaryPath ----

    @Test
    fun `isPrimaryPath requires exact match or slash after prefix`() {
        assertTrue(UsbStorageLogic.isPrimaryPath("/storage/emulated"))
        assertTrue(UsbStorageLogic.isPrimaryPath("/storage/emulated/"))
        assertTrue(UsbStorageLogic.isPrimaryPath("/storage/emulated/0/Music/a.mp3"))
        assertTrue(UsbStorageLogic.isPrimaryPath("file:///storage/self/primary"))
        assertTrue(UsbStorageLogic.isPrimaryPath("/storage/external_primary/"))
        assertTrue(UsbStorageLogic.isPrimaryPath("/mnt/runtime/default/emulated/0/a.mp3"))
        assertTrue(UsbStorageLogic.isPrimaryPath("/mnt/user/0/emulated/0/a.mp3"))
        assertTrue(UsbStorageLogic.isPrimaryPath("/data/local/tmp/a.mp3"))

        assertFalse(UsbStorageLogic.isPrimaryPath("/storage/emulatedX"))
        assertFalse(UsbStorageLogic.isPrimaryPath("/storage/emulatedX/Music/a.mp3"))
        assertFalse(UsbStorageLogic.isPrimaryPath("/storage/1A2B-3C4D"))
        assertFalse(UsbStorageLogic.isPrimaryPath("/database/a.mp3"))
        assertFalse(UsbStorageLogic.isPrimaryPath("/mnt/runtimeX/a.mp3"))
        assertFalse(UsbStorageLogic.isPrimaryPath(null))
        assertFalse(UsbStorageLogic.isPrimaryPath(""))
        assertFalse(UsbStorageLogic.isPrimaryPath("relative/path"))
    }

    // ---- resolveMountedVolumeId ----

    @Test
    fun `primary storage mount paths never resolve to removable volume`() {
        assertNull(UsbStorageLogic.resolveMountedVolumeId(null))
        assertNull(UsbStorageLogic.resolveMountedVolumeId(""))
        assertNull(UsbStorageLogic.resolveMountedVolumeId("/storage/emulated"))
        assertNull(UsbStorageLogic.resolveMountedVolumeId("/storage/emulated/"))
        assertNull(UsbStorageLogic.resolveMountedVolumeId("/storage/emulated/0"))
        assertNull(UsbStorageLogic.resolveMountedVolumeId("file:///storage/emulated/0/Music"))
        assertNull(UsbStorageLogic.resolveMountedVolumeId("/storage/self/primary"))
        assertNull(UsbStorageLogic.resolveMountedVolumeId("/storage/external_primary"))
        assertNull(UsbStorageLogic.resolveMountedVolumeId("/storage/internal"))
        assertNull(UsbStorageLogic.resolveMountedVolumeId("/mnt/runtime/default/emulated/0"))
        assertNull(UsbStorageLogic.resolveMountedVolumeId("/mnt/user/0/emulated/0"))
        assertNull(UsbStorageLogic.resolveMountedVolumeId("/mnt/expand/abc"))
        assertNull(UsbStorageLogic.resolveMountedVolumeId("/storage/0"))
        assertNull(UsbStorageLogic.resolveMountedVolumeId("relative/path"))
    }

    @Test
    fun `removable mount paths resolve to normalized uppercase id`() {
        assertEquals("1A2B-3C4D", UsbStorageLogic.resolveMountedVolumeId("/storage/1a2b-3c4d"))
        assertEquals("ZZZZ-ZZZZ", UsbStorageLogic.resolveMountedVolumeId("file:///storage/ZZZZ-ZZZZ/"))
        assertEquals("DISK1", UsbStorageLogic.resolveMountedVolumeId("/mnt/media_rw/disk1"))
        assertEquals("USB0", UsbStorageLogic.resolveMountedVolumeId("/mnt/usb/usb0/a.mp3"))
        // 前缀边界后的卷名按可移除卷处理
        assertEquals("EMULATEDX", UsbStorageLogic.resolveMountedVolumeId("/storage/emulatedX/Music/a.mp3"))
    }

    // ---- initialKnownMounted ----

    @Test
    fun `initialKnownMounted keeps only removable mounted volumes`() {
        val candidates = listOf(
            UsbStorageLogic.MountedVolumeCandidate(true, "mounted", "1a2b-3c4d"),
            UsbStorageLogic.MountedVolumeCandidate(true, "mounted", "/storage/zzzz-zzzz/"),
            UsbStorageLogic.MountedVolumeCandidate(false, "mounted", null),
            UsbStorageLogic.MountedVolumeCandidate(true, "unmounted", "AAAA-BBBB"),
            UsbStorageLogic.MountedVolumeCandidate(true, "mounted", null),
            UsbStorageLogic.MountedVolumeCandidate(true, "mounted", ""),
            UsbStorageLogic.MountedVolumeCandidate(true, "mounted", "*"),
            UsbStorageLogic.MountedVolumeCandidate(true, "MOUNTED", "1A2B-3C4D"),
            UsbStorageLogic.MountedVolumeCandidate(true, "removed", "CCCC-DDDD"),
        )
        assertEquals(
            setOf("1A2B-3C4D", "ZZZZ-ZZZZ"),
            UsbStorageLogic.initialKnownMounted(candidates),
        )
        assertTrue(UsbStorageLogic.initialKnownMounted(emptyList()).isEmpty())
        // 主卷路径 / 主卷名不能进入 knownMounted
        assertEquals(
            emptySet<String>(),
            UsbStorageLogic.initialKnownMounted(
                listOf(
                    UsbStorageLogic.MountedVolumeCandidate(true, "mounted", "/storage/emulated/0"),
                    UsbStorageLogic.MountedVolumeCandidate(true, "mounted", "external_primary"),
                ),
            ),
        )
    }

    // ---- resolveRemovedVolumeId ----

    @Test
    fun `resolveRemovedVolumeId parses path first and only guesses with single known volume`() {
        assertEquals(
            "1A2B-3C4D",
            UsbStorageLogic.resolveRemovedVolumeId("file:///storage/1a2b-3c4d", listOf("ZZZZ-ZZZZ")),
        )
        assertEquals(
            "ZZZZ-ZZZZ",
            UsbStorageLogic.resolveRemovedVolumeId(null, listOf("zzzz-zzzz")),
        )
        assertEquals(
            "ZZZZ-ZZZZ",
            UsbStorageLogic.resolveRemovedVolumeId("/storage/emulated/0", listOf("ZZZZ-ZZZZ")),
        )
        assertEquals(
            "1A2B-3C4D",
            UsbStorageLogic.resolveRemovedVolumeId(null, listOf("1A2B-3C4D", "1a2b-3c4d")),
        )

        assertNull(UsbStorageLogic.resolveRemovedVolumeId(null, emptyList()))
        assertNull(UsbStorageLogic.resolveRemovedVolumeId(null, listOf(UsbStorageLogic.ALL_REMOVABLE)))
        assertNull(UsbStorageLogic.resolveRemovedVolumeId(null, listOf("1A2B-3C4D", "ZZZZ-ZZZZ")))
        assertNull(
            UsbStorageLogic.resolveRemovedVolumeId(
                "/storage/emulated/0",
                listOf("1A2B-3C4D", "ZZZZ-ZZZZ"),
            ),
        )
    }

    // ---- blockedAfterMount ----

    @Test
    fun `blockedAfterMount expands wildcard to remaining known volumes`() {
        val blocked = setOf(UsbStorageLogic.ALL_REMOVABLE)
        val known = listOf("1a2b-3c4d", "ZZZZ-ZZZZ", "USB0")

        assertEquals(
            setOf("ZZZZ-ZZZZ", "USB0"),
            UsbStorageLogic.blockedAfterMount(blocked, "1a2b-3c4d", known),
        )
        // 本次挂载卷不在已知集合：其余已知卷全部显式屏蔽
        assertEquals(
            setOf("1A2B-3C4D", "ZZZZ-ZZZZ", "USB0"),
            UsbStorageLogic.blockedAfterMount(blocked, "NEW1-0000", known),
        )
        // 没有已知卷：清掉通配，不再屏蔽任何卷
        assertTrue(UsbStorageLogic.blockedAfterMount(blocked, "1A2B-3C4D", emptyList()).isEmpty())
        // 通配 + 具体条目合并：通配展开为其余已知卷，且保留其它具体卷
        assertEquals(
            setOf("1A2B-3C4D", "USB0"),
            UsbStorageLogic.blockedAfterMount(
                setOf("*", "ZZZZ-ZZZZ", "usb0"),
                "ZZZZ-ZZZZ",
                known,
            ),
        )
    }

    @Test
    fun `blockedAfterMount handles specific volumes and unresolvable mount`() {
        val blocked = setOf("1A2B-3C4D", "ZZZZ-ZZZZ")

        assertEquals(
            setOf("1A2B-3C4D"),
            UsbStorageLogic.blockedAfterMount(blocked, "zzzz-zzzz", emptyList()),
        )
        assertEquals(blocked, UsbStorageLogic.blockedAfterMount(blocked, "NEW1-0000", emptyList()))
        // 主卷名 / 路径 / null 不是可移除卷：不改变屏蔽集合
        assertEquals(blocked, UsbStorageLogic.blockedAfterMount(blocked, "external_primary", emptyList()))
        assertEquals(blocked, UsbStorageLogic.blockedAfterMount(blocked, null, emptyList()))
        assertEquals(blocked, UsbStorageLogic.blockedAfterMount(blocked, "/storage/emulated/0", emptyList()))
        // 无挂载 id 时保留通配
        assertEquals(
            setOf(UsbStorageLogic.ALL_REMOVABLE),
            UsbStorageLogic.blockedAfterMount(setOf("*"), null, listOf("1A2B-3C4D")),
        )
    }

    // ---- removableVolumeId priority ----

    @Test
    fun `volumeName takes priority over filePath`() {
        // 卷名为主卷：即使路径看起来像 U 盘，也判为主卷（不可移除）
        assertNull(
            UsbStorageLogic.removableVolumeId(
                "external_primary",
                "/storage/1A2B-3C4D/Music/a.mp3",
            ),
        )
        assertNull(UsbStorageLogic.removableVolumeId("internal", "/mnt/usb/USB0/a.mp3"))
        // 卷名是 U 盘：即使路径是主卷，也以卷名为准
        assertEquals(
            "1A2B-3C4D",
            UsbStorageLogic.removableVolumeId("1a2b-3c4d", "/storage/emulated/0/Music/a.mp3"),
        )
    }

    @Test
    fun `missing volumeName falls back to filePath and path-like volumeName is parsed`() {
        assertEquals(
            "ZZZZ-ZZZZ",
            UsbStorageLogic.removableVolumeId(null, "/storage/zzzz-zzzz/Music/a.mp3"),
        )
        assertEquals(
            "ZZZZ-ZZZZ",
            UsbStorageLogic.removableVolumeId("  ", "/mnt/media_rw/ZZZZ-ZZZZ/a.mp3"),
        )
        assertEquals(
            "ZZZZ-ZZZZ",
            UsbStorageLogic.removableVolumeId("/storage/zzzz-zzzz", "/storage/emulated/0/a.mp3"),
        )
        assertNull(UsbStorageLogic.removableVolumeId(null, "/storage/emulated/0/Music/a.mp3"))
        assertNull(UsbStorageLogic.removableVolumeId(null, null))
        assertNull(UsbStorageLogic.removableVolumeId("external_primary", null))
    }

    @Test
    fun `normalizeVolumeId normalizes and rejects primary names`() {
        assertEquals("1A2B-3C4D", UsbStorageLogic.normalizeVolumeId("1a2b-3c4d"))
        assertEquals("1A2B-3C4D", UsbStorageLogic.normalizeVolumeId(" 1a2b-3c4d/ "))
        assertEquals("ZZZZ-ZZZZ", UsbStorageLogic.normalizeVolumeId("file:///storage/zzzz-zzzz"))
        assertEquals(UsbStorageLogic.ALL_REMOVABLE, UsbStorageLogic.normalizeVolumeId("*"))
        assertNull(UsbStorageLogic.normalizeVolumeId("external_primary"))
        assertNull(UsbStorageLogic.normalizeVolumeId("INTERNAL"))
        assertNull(UsbStorageLogic.normalizeVolumeId("/storage/emulated/0"))
        assertNull(UsbStorageLogic.normalizeVolumeId(""))
        assertNull(UsbStorageLogic.normalizeVolumeId(null))
    }

    // ---- blocked judgment ----

    @Test
    fun `isOnBlockedVolume blocks matching usb and wildcard but never primary`() {
        val blocked = setOf("1A2B-3C4D")
        assertTrue(UsbStorageLogic.isOnBlockedVolume("1a2b-3c4d", null, blocked))
        assertTrue(UsbStorageLogic.isOnBlockedVolume(null, "/storage/1A2B-3C4D/a.mp3", blocked))
        assertFalse(UsbStorageLogic.isOnBlockedVolume("ZZZZ-ZZZZ", "/storage/ZZZZ-ZZZZ/a.mp3", blocked))
        assertFalse(UsbStorageLogic.isOnBlockedVolume("external_primary", null, blocked))
        assertFalse(UsbStorageLogic.isOnBlockedVolume(null, "/storage/emulated/0/a.mp3", setOf("*")))

        val all = setOf(UsbStorageLogic.ALL_REMOVABLE)
        assertTrue(UsbStorageLogic.isOnBlockedVolume("ZZZZ-ZZZZ", null, all))
        assertTrue(UsbStorageLogic.isOnBlockedVolume(null, "/mnt/media_rw/ZZZZ-ZZZZ/a.mp3", all))
        assertFalse(UsbStorageLogic.isOnBlockedVolume("external_primary", null, all))
        assertFalse(UsbStorageLogic.isOnBlockedVolume(null, "/storage/emulated/0/a.mp3", all))
        assertFalse(UsbStorageLogic.isOnBlockedVolume("1A2B-3C4D", null, emptySet()))
    }

    @Test
    fun `isSongOnBlockedVolume uses key extractor`() {
        val song = usbSong(1)
        assertTrue(
            UsbStorageLogic.isSongOnBlockedVolume(song, setOf("1A2B-3C4D"), key),
        )
        assertFalse(
            UsbStorageLogic.isSongOnBlockedVolume(song, setOf("OTHER"), key),
        )
        assertFalse(
            UsbStorageLogic.isSongOnBlockedVolume(primarySong(2), setOf("*"), key),
        )
    }

    // ---- filterSongs ----

    @Test
    fun `filterSongs with empty blocked set returns same list`() {
        val songs = listOf(primarySong(1), usbSong(2))
        val filtered = UsbStorageLogic.filterSongs(songs, emptySet(), key)
        assertEquals(songs, filtered)
        assertTrue(songs === filtered)
    }

    @Test
    fun `filterSongs removes only specified volume and keeps order`() {
        val songs = listOf(
            primarySong(1),
            usbSong(2, "1A2B-3C4D"),
            usbSong(3, "ZZZZ-ZZZZ"),
            primarySong(4, "/storage/emulated/0/Music/b.flac"),
            usbSong(5, "1a2b-3c4d"),
        )
        val filtered = UsbStorageLogic.filterSongs(songs, setOf("1A2B-3C4D"), key)
        assertEquals(listOf(1L, 3L, 4L), filtered.map { it.id })
    }

    @Test
    fun `filterSongs with ALL_REMOVABLE removes every removable but keeps primary`() {
        val songs = listOf(
            primarySong(1),
            usbSong(2, "1A2B-3C4D"),
            usbSong(3, "ZZZZ-ZZZZ"),
            FakeSong(4, null, "/mnt/usb/USB0/a.mp3"),
            primarySong(5),
        )
        val filtered = UsbStorageLogic.filterSongs(songs, setOf(UsbStorageLogic.ALL_REMOVABLE), key)
        assertEquals(listOf(1L, 5L), filtered.map { it.id })
    }

    @Test
    fun `filterSongs keeps non removable live radio entries`() {
        val radio = FakeSong(9, null, "https://example.com/live.mp3")
        val songs = listOf(primarySong(1), radio, usbSong(2))
        val filtered = UsbStorageLogic.filterSongs(songs, setOf("*"), key)
        assertEquals(listOf(1L, 9L), filtered.map { it.id })
    }

    @Test
    fun `filterSongs returns same instance when nothing blocked`() {
        val songs = listOf(primarySong(1), usbSong(2, "ZZZZ-ZZZZ"))
        val filtered = UsbStorageLogic.filterSongs(songs, setOf("1A2B-3C4D"), key)
        assertSame(songs, filtered)
    }

    @Test
    fun `filterSongs matches case insensitively for blocked ids and paths`() {
        val songs = listOf(FakeSong(1, null, "/storage/zzzz-zzzz/a.mp3"), primarySong(2))
        val filtered = UsbStorageLogic.filterSongs(songs, setOf("zzzz-zzzz"), key)
        assertEquals(listOf(2L), filtered.map { it.id })
    }

    @Test
    fun `filterSongs on empty list returns empty`() {
        val songs = emptyList<FakeSong>()
        val filtered = UsbStorageLogic.filterSongs(songs, setOf("*"), key)
        assertTrue(filtered.isEmpty())
    }

    // ---- removableVolumeIds ----

    @Test
    fun `removableVolumeIds collects canonical usb ids only`() {
        val songs = listOf(
            primarySong(1),
            usbSong(2, "1a2b-3c4d"),
            usbSong(3, "ZZZZ-ZZZZ"),
            usbSong(4, "1A2B-3C4D"),
            FakeSong(5, null, "/mnt/media_rw/USB0/a.mp3"),
        )
        assertEquals(
            setOf("1A2B-3C4D", "ZZZZ-ZZZZ", "USB0"),
            UsbStorageLogic.removableVolumeIds(songs, key),
        )
        assertTrue(UsbStorageLogic.removableVolumeIds(listOf(primarySong(1)), key).isEmpty())
    }

    // ---- 拔出暂停抑制状态机 ----

    @Test
    fun `usb removal pause guard prevents autoplay after late pause callback and refresh`() {
        val songs = listOf(
            primarySong(1),
            usbSong(2, "1A2B-3C4D"),
            primarySong(3, "/storage/emulated/0/Music/c.mp3"),
        )
        var blocked = setOf("1A2B-3C4D")
        var pauseGuard = false
        var playCalls = 0
        var pauseCalls = 0
        // 模拟 stateStore / Controller 中仍保存着已拔出曲目 id
        val storedSongId: Long? = 2L
        val controllerRestoreId: Long? = 2L
        // 旧播放态：暂停回调尚未到达，lastState 仍显示正在播放 U 盘歌曲 2
        var lastState = UsbStorageLogic.UsbPlaybackSnapshot(
            songId = 2L,
            index = 1,
            positionMs = 42_000L,
            isPlaying = true,
        )

        val filtered = UsbStorageLogic.filterSongs(songs, blocked, key)
        assertEquals(listOf(1L, 3L), filtered.map { it.id })

        fun applyRefresh(snapshot: UsbStorageLogic.UsbPlaybackSnapshot) {
            val restoreId = UsbStorageLogic.resolveRestoreSongId(
                snapshotSongId = snapshot.songId,
                stateStoreSongId = storedSongId,
                controllerSongId = controllerRestoreId,
                pauseGuardActive = pauseGuard,
            )
            val matched = restoreId != null && filtered.any { it.id == restoreId }
            if (UsbStorageLogic.shouldAutoPlay(snapshot.isPlaying, pauseGuard)) {
                playCalls++
            } else if (matched && snapshot.positionMs > 0L) {
                // 仅恢复暂停进度，不触发播放
            }
        }

        // 1) 拔出：当前曲就在被拔出卷上 → pause + 暂停抑制 + 以暂停快照重建队列
        val removalSnapshot = UsbStorageLogic.snapshotForRefresh(lastState, pauseGuard)
        assertTrue(removalSnapshot.isPlaying) // 抑制前仍捕获到旧播放态
        pauseGuard = true
        pauseCalls++
        val pausedSnapshot = removalSnapshot.copy(songId = null, positionMs = 0L, isPlaying = false)
        applyRefresh(pausedSnapshot)
        assertEquals(0, playCalls)

        // 2) 迟到的 pause 回调 / 乱序旧状态：lastState 再次呈现 isPlaying=true，
        //    600ms 与 2500ms 的刷新轮番重来，也绝不自动 playAt
        repeat(2) {
            lastState = lastState.copy(isPlaying = true, songId = 2L, index = 1, positionMs = 42_000L)
            val refreshSnapshot = UsbStorageLogic.snapshotForRefresh(lastState, pauseGuard)
            assertFalse(refreshSnapshot.isPlaying)
            assertNull(refreshSnapshot.songId)
            assertEquals(0L, refreshSnapshot.positionMs)
            assertEquals(1, refreshSnapshot.index)
            // stateStore / Controller 里的已拔出 songId 被忽略
            assertNull(
                UsbStorageLogic.resolveRestoreSongId(
                    snapshotSongId = refreshSnapshot.songId,
                    stateStoreSongId = storedSongId,
                    controllerSongId = controllerRestoreId,
                    pauseGuardActive = pauseGuard,
                ),
            )
            // 即使外部误传 isPlaying=true 的快照，抑制状态下也不得自播
            assertFalse(UsbStorageLogic.shouldAutoPlay(true, pauseGuard))
            applyRefresh(refreshSnapshot)
            applyRefresh(lastState.copy(songId = null))
        }
        assertEquals(0, playCalls)
        assertEquals(1, pauseCalls)

        // 3) 用户通过 UI 显式开始播放：清除抑制后恢复正常自动播放决策
        pauseGuard = false
        val userSnapshot = UsbStorageLogic.snapshotForRefresh(
            UsbStorageLogic.UsbPlaybackSnapshot(1L, 0, 5_000L, true),
            pauseGuard,
        )
        assertTrue(userSnapshot.isPlaying)
        assertEquals(1L, userSnapshot.songId)
        assertEquals(5_000L, userSnapshot.positionMs)
        assertTrue(UsbStorageLogic.shouldAutoPlay(userSnapshot.isPlaying, pauseGuard))
    }

    @Test
    fun `shouldPauseOnVanishedCurrent only triggers for removal refresh with playing vanished current`() {
        assertTrue(
            UsbStorageLogic.shouldPauseOnVanishedCurrent(
                snapshotSongId = 2L,
                snapshotIsPlaying = true,
                remainingIds = listOf(1L, 3L),
                suppressAutoPlay = true,
            ),
        )
        assertFalse(
            UsbStorageLogic.shouldPauseOnVanishedCurrent(2L, true, listOf(1L, 2L, 3L), true),
        )
        assertFalse(
            UsbStorageLogic.shouldPauseOnVanishedCurrent(2L, true, listOf(1L, 3L), false),
        )
        assertFalse(
            UsbStorageLogic.shouldPauseOnVanishedCurrent(2L, false, listOf(1L, 3L), true),
        )
        assertFalse(
            UsbStorageLogic.shouldPauseOnVanishedCurrent(null, true, listOf(1L, 3L), true),
        )
    }

    @Test
    fun `resolveRestoreSongId priority without pause guard`() {
        assertEquals(1L, UsbStorageLogic.resolveRestoreSongId(1L, 2L, 3L, false))
        assertEquals(2L, UsbStorageLogic.resolveRestoreSongId(null, 2L, 3L, false))
        assertEquals(3L, UsbStorageLogic.resolveRestoreSongId(null, null, 3L, false))
        assertNull(UsbStorageLogic.resolveRestoreSongId(null, null, null, false))
        // 抑制开启时只看本次快照，忽略 stateStore / Controller 中的旧恢复 id
        assertNull(UsbStorageLogic.resolveRestoreSongId(null, 2L, 3L, true))
        assertEquals(9L, UsbStorageLogic.resolveRestoreSongId(9L, 2L, 3L, true))
    }

    // ---- 模拟序列：插入 → 拔出 → 重新插入 ----

    @Test
    fun `simulated lifecycle mount remove reinsert`() {
        val internalSong = primarySong(1)
        val usbSongs = listOf(usbSong(2, "1A2B-3C4D"), usbSong(3, "1A2B-3C4D"))
        val libraryBeforeMount = listOf(internalSong)
        val libraryAfterMount = listOf(internalSong, usbSongs[0], usbSongs[1])

        // 插入后：曲库包含 U 盘条目
        var blocked = emptySet<String>()
        assertEquals(
            listOf(1L, 2L, 3L),
            UsbStorageLogic.filterSongs(libraryAfterMount, blocked, key).map { it.id },
        )

        // 拔出：仅 U 盘消失，内部条目保留
        blocked = blocked + "1A2B-3C4D"
        val afterRemove = UsbStorageLogic.filterSongs(libraryAfterMount, blocked, key)
        assertEquals(listOf(1L), afterRemove.map { it.id })
        // MediaStore 陈旧行仍存在时，再次刷新也会得到新的过滤列表并保持只含内部条目
        val afterRemoveAgain = UsbStorageLogic.filterSongs(libraryAfterMount, blocked, key)
        assertEquals(listOf(1L), afterRemoveAgain.map { it.id })
        assertNotSame(afterRemove, afterRemoveAgain)

        // 重新插入：移除屏蔽，曲库恢复 U 盘条目
        blocked = UsbStorageLogic.blockedAfterMount(
            blocked = blocked,
            mountedId = "1A2B-3C4D",
            knownRemovableIds = UsbStorageLogic.removableVolumeIds(libraryAfterMount, key),
        )
        assertTrue(blocked.isEmpty())
        val afterReinsert = UsbStorageLogic.filterSongs(libraryAfterMount, blocked, key)
        assertEquals(listOf(1L, 2L, 3L), afterReinsert.map { it.id })
        assertSame(libraryAfterMount, afterReinsert)
        assertEquals(listOf(1L), libraryBeforeMount.map { it.id })
    }

    @Test
    fun `simulated removal with wildcard then specific remount`() {
        val songs = listOf(
            primarySong(1),
            usbSong(2, "1A2B-3C4D"),
            usbSong(3, "ZZZZ-ZZZZ"),
        )
        val known = UsbStorageLogic.removableVolumeIds(songs, key)
        val blockedAfterRemoval = setOf(UsbStorageLogic.ALL_REMOVABLE)
        assertEquals(listOf(1L), UsbStorageLogic.filterSongs(songs, blockedAfterRemoval, key).map { it.id })

        // 重新插入其中之一：清掉通配并显式屏蔽其余已知卷，本次插入卷恢复可见
        val remounted = UsbStorageLogic.blockedAfterMount(blockedAfterRemoval, "1A2B-3C4D", known)
        assertEquals(setOf("ZZZZ-ZZZZ"), remounted)
        assertEquals(listOf(1L, 2L), UsbStorageLogic.filterSongs(songs, remounted, key).map { it.id })

        // 另一卷也重新挂载后屏蔽集合清空，全部条目恢复
        val afterSecondMount = UsbStorageLogic.blockedAfterMount(remounted, "ZZZZ-ZZZZ", known)
        assertTrue(afterSecondMount.isEmpty())
        assertEquals(
            listOf(1L, 2L, 3L),
            UsbStorageLogic.filterSongs(songs, afterSecondMount, key).map { it.id },
        )
    }

    // ---- v1.0.0：安装卷忽略 / 过滤 / 挂载去重 / 刷新计划 ----

    @Test
    fun `filterSongs with ignored installer volumes removes ignored and keeps order`() {
        val songs = listOf(
            primarySong(1),
            usbSong(2, "IGN-0001"),
            usbSong(3, "MUS-0002"),
            FakeSong(4, null, "/storage/ign-0001/Music/pathonly.mp3"),
            FakeSong(5, null, "/storage/IGN-0001/another.mp3"),
            FakeSong(6, null, "/storage/MUS-0002/other.flac"),
        )
        val filtered = UsbStorageLogic.filterSongs(
            songs,
            blockedVolumes = setOf("MUS-0002"),
            ignoredVolumes = setOf("ign-0001"),
            key = key,
        )
        // 安装卷（含仅路径命中）与已拔出屏蔽卷都被剔除，主卷与其余卷保持顺序
        assertEquals(listOf(1L), filtered.map { it.id })

        val onlyIgnored = UsbStorageLogic.filterSongs(
            songs,
            blockedVolumes = emptySet(),
            ignoredVolumes = setOf("IGN-0001"),
            key = key,
        )
        assertEquals(listOf(1L, 3L, 6L), onlyIgnored.map { it.id })

        // 没有任何条目命中时返回同一实例
        val untouched = listOf(primarySong(1), usbSong(2, "MUS-0002"))
        assertSame(
            untouched,
            UsbStorageLogic.filterSongs(untouched, emptySet(), setOf("IGN-0001"), key),
        )
        assertTrue(
            UsbStorageLogic.filterSongs(emptyList<FakeSong>(), setOf("IGN-0001"), emptySet(), key)
                .isEmpty(),
        )
    }

    @Test
    fun `mount dedup keeps volume order and allows remount after removal`() {
        val known = linkedSetOf<String>()
        assertEquals("1A2B-3C4D", UsbStorageLogic.markNewlyMounted(known, "1a2b-3c4d"))
        assertNull(UsbStorageLogic.markNewlyMounted(known, "1A2B-3C4D"))
        assertNull(UsbStorageLogic.markNewlyMounted(known, "/storage/1a2b-3c4d/"))
        assertEquals("ZZZZ-ZZZZ", UsbStorageLogic.markNewlyMounted(known, "/storage/zzzz-zzzz"))
        assertEquals("USB0", UsbStorageLogic.markNewlyMounted(known, "/mnt/usb/usb0"))
        assertEquals(listOf("1A2B-3C4D", "ZZZZ-ZZZZ", "USB0"), known.toList())
        // 主卷 / 通配 / 空不进入
        assertNull(UsbStorageLogic.markNewlyMounted(known, "external_primary"))
        assertNull(UsbStorageLogic.markNewlyMounted(known, UsbStorageLogic.ALL_REMOVABLE))
        assertNull(UsbStorageLogic.markNewlyMounted(known, null))
        assertNull(UsbStorageLogic.markNewlyMounted(known, ""))
        // 拔出后重新插入同卷要重新派发
        assertTrue(known.remove("1A2B-3C4D"))
        assertEquals("1A2B-3C4D", UsbStorageLogic.markNewlyMounted(known, "1a2b-3c4d"))
        assertEquals(listOf("ZZZZ-ZZZZ", "USB0", "1A2B-3C4D"), known.toList())
    }

    @Test
    fun `installer volumes never trigger mount refresh or scan finished refresh`() {
        assertFalse(UsbStorageLogic.shouldScheduleRefreshOnMount("1A2B-3C4D", isInstallerVolume = true))
        assertTrue(UsbStorageLogic.shouldScheduleRefreshOnMount("1A2B-3C4D", isInstallerVolume = false))
        assertFalse(UsbStorageLogic.shouldScheduleRefreshOnMount(null, isInstallerVolume = false))
        assertFalse(UsbStorageLogic.shouldScheduleRefreshOnMount("external_primary", false))
        assertFalse(UsbStorageLogic.shouldScheduleRefreshOnMount("*", false))

        val ignored = setOf("ign-0001")
        assertFalse(UsbStorageLogic.shouldRefreshOnScanFinished("IGN-0001", ignored))
        assertFalse(UsbStorageLogic.shouldRefreshOnScanFinished("ign-0001", ignored))
        assertTrue(UsbStorageLogic.shouldRefreshOnScanFinished("MUS-0002", ignored))
        assertFalse(UsbStorageLogic.shouldRefreshOnScanFinished(null, ignored))
        assertFalse(UsbStorageLogic.shouldRefreshOnScanFinished("external_primary", ignored))
        assertFalse(UsbStorageLogic.shouldRefreshOnScanFinished("*", ignored))
        assertFalse(UsbStorageLogic.shouldRefreshOnScanFinished("MUS-0002", setOf("*")))
    }

    @Test
    fun `simulated multipartition mount dedup and installer skip refresh plan`() {
        // 多分区 U 盘：一个 Windows 安装卷 + 一个 EFI 分区 + 一个普通音乐分区
        val known = linkedSetOf<String>()
        val mounted = mutableListOf<String>()
        val refreshTargets = mutableListOf<String>()
        val installerIds = mutableSetOf<String>()
        val mounts = listOf(
            "/storage/INSTALL-0001",
            "/storage/INSTALL-0001", // 重复 MOUNTED 广播
            "/storage/MUSIC-0002",
            "/mnt/media_rw/MUSIC-0002", // 不同根重复广播同卷
            "/storage/EFI-0003",
        )
        val evidence = mapOf(
            "INSTALL-0001" to "sources/install.wim",
            "EFI-0003" to "EFI/BOOT/BOOTX64.EFI",
            "MUSIC-0002" to "Music/song.mp3",
        )
        for (path in mounts) {
            val id = UsbStorageLogic.resolveMountedVolumeId(path) ?: continue
            val emitted = UsbStorageLogic.markNewlyMounted(known, id) ?: continue
            mounted += emitted
            val isInstaller = InstallerVolumeDetector.isInstallerMarker(evidence[emitted])
            if (isInstaller) installerIds += emitted
            if (UsbStorageLogic.shouldScheduleRefreshOnMount(emitted, isInstaller)) {
                refreshTargets += emitted
            }
        }
        assertEquals(listOf("INSTALL-0001", "MUSIC-0002", "EFI-0003"), mounted)
        assertEquals(listOf("MUSIC-0002"), refreshTargets)
        assertEquals(setOf("INSTALL-0001", "EFI-0003"), installerIds)
        assertTrue(UsbStorageLogic.shouldRefreshOnScanFinished("MUSIC-0002", installerIds))
        assertFalse(UsbStorageLogic.shouldRefreshOnScanFinished("INSTALL-0001", installerIds))
        assertFalse(UsbStorageLogic.shouldRefreshOnScanFinished("EFI-0003", installerIds))

        // 曲库过滤：即使 MediaStore 里残留安装卷音频行也只保留普通卷与主卷
        val library = listOf(
            primarySong(1),
            usbSong(2, "INSTALL-0001"),
            usbSong(3, "MUSIC-0002"),
            usbSong(4, "EFI-0003"),
        )
        val filtered = UsbStorageLogic.filterSongs(
            library,
            blockedVolumes = emptySet(),
            ignoredVolumes = installerIds,
            key = key,
        )
        assertEquals(listOf(1L, 3L), filtered.map { it.id })

        // 逐卷拔出：各卷从已知挂载 / ignored 中清理，进入 blocked 屏蔽陈旧行
        var blocked = emptySet<String>()
        var ignored: Set<String> = installerIds
        for (id in listOf("INSTALL-0001", "MUSIC-0002", "EFI-0003")) {
            assertNull(UsbStorageLogic.markNewlyMounted(known, id))
            assertTrue(known.remove(id))
            ignored = ignored - id
            blocked = blocked + id
        }
        assertTrue(known.isEmpty())
        assertTrue(ignored.isEmpty())
        // 三个可移除卷全部屏蔽后只剩主卷条目
        assertEquals(
            listOf(1L),
            UsbStorageLogic.filterSongs(library, blocked, emptySet(), key).map { it.id },
        )

        // 同一安装盘重新插入仍会被识别并跳过刷新
        val reinserted = UsbStorageLogic.markNewlyMounted(known, "/storage/INSTALL-0001")
        assertEquals("INSTALL-0001", reinserted)
        val reinsertIsInstaller = InstallerVolumeDetector.isInstallerMarker(evidence[reinserted])
        assertTrue(reinsertIsInstaller)
        assertFalse(UsbStorageLogic.shouldScheduleRefreshOnMount(reinserted, reinsertIsInstaller))
    }
}
