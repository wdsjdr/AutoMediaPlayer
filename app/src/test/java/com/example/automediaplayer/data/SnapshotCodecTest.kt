package com.example.automediaplayer.data

import com.example.automediaplayer.model.PlayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotCodecTest {

    private val sample = PlaybackSnapshot(
        songId = 1024L,
        positionMs = 20_500L,
        playMode = PlayMode.SHUFFLE,
        sortMode = SortMode.ARTIST,
        savedAt = 1_700_000_000_000L,
    )

    // ---- round-trip ----

    @Test
    fun `round trip keeps all fields`() {
        assertEquals(sample, SnapshotCodec.decode(SnapshotCodec.encode(sample)))
    }

    @Test
    fun `round trip supports every play and sort mode`() {
        for (playMode in PlayMode.entries) {
            for (sortMode in SortMode.entries) {
                val snapshot = sample.copy(playMode = playMode, sortMode = sortMode)
                assertEquals(snapshot, SnapshotCodec.decode(SnapshotCodec.encode(snapshot)))
            }
        }
    }

    @Test
    fun `round trip keeps repeat one mode by name`() {
        val snapshot = sample.copy(playMode = PlayMode.REPEAT_ONE)
        val encoded = SnapshotCodec.encode(snapshot)
        assertTrue(encoded.contains("|REPEAT_ONE|"))
        assertEquals(snapshot, SnapshotCodec.decode(encoded))
    }

    @Test
    fun `round trip supports snapshot without song`() {
        val empty = sample.copy(songId = null, positionMs = 0L)
        assertEquals(empty, SnapshotCodec.decode(SnapshotCodec.encode(empty)))
    }

    // ---- corrupt input ----

    @Test
    fun `null or blank input decodes to null`() {
        assertNull(SnapshotCodec.decode(null))
        assertNull(SnapshotCodec.decode(""))
        assertNull(SnapshotCodec.decode("   "))
    }

    @Test
    fun `garbage string decodes to null`() {
        assertNull(SnapshotCodec.decode("not-a-snapshot"))
        assertNull(SnapshotCodec.decode("{}"))
        assertNull(SnapshotCodec.decode("v1|1|not-a-number|SHUFFLE|TITLE|0|extra"))
    }

    @Test
    fun `missing fields decode to null`() {
        assertNull(SnapshotCodec.decode("v1|1024|20500"))
        assertNull(SnapshotCodec.decode("v1|1024|20500|SHUFFLE|TITLE"))
    }

    @Test
    fun `unknown version decodes to null`() {
        assertNull(SnapshotCodec.decode("v2|1024|20500|SHUFFLE|TITLE|0"))
    }

    // ---- tolerant field parsing ----

    @Test
    fun `unknown enum names fall back to safe defaults`() {
        val decoded = SnapshotCodec.decode("v1|7|1000|LOOP_ONE|RANDOM|123")
        assertEquals(
            PlaybackSnapshot(
                songId = 7L,
                positionMs = 1_000L,
                playMode = PlayMode.LOOP_ALL,
                sortMode = SortMode.RECENT,
                savedAt = 123L,
            ),
            decoded,
        )
    }

    @Test
    fun `negative position is clamped to zero`() {
        assertEquals(0L, SnapshotCodec.decode("v1|7|-500|SEQUENCE|TITLE|1")?.positionMs)
    }

    @Test
    fun `non numeric position falls back to zero`() {
        assertEquals(0L, SnapshotCodec.decode("v1|7|abc|SEQUENCE|TITLE|1")?.positionMs)
    }

    @Test
    fun `invalid song id is treated as no song`() {
        assertNull(SnapshotCodec.decode("v1||1000|SEQUENCE|TITLE|1")?.songId)
        assertNull(SnapshotCodec.decode("v1|abc||SEQUENCE|TITLE|1")?.songId)
    }

    @Test
    fun `surrounding whitespace in enum is tolerated`() {
        val decoded = SnapshotCodec.decode("v1|7|1000| SHUFFLE | DURATION |1")
        assertEquals(PlayMode.SHUFFLE, decoded?.playMode)
        assertEquals(SortMode.DURATION, decoded?.sortMode)
    }

    // ---- restore target ----

    @Test
    fun `restore finds saved song index`() {
        assertEquals(2, PlaybackRestore.resolveIndex(30L, listOf(10L, 20L, 30L)))
    }

    @Test
    fun `restore falls back to first track when saved song is gone`() {
        assertEquals(0, PlaybackRestore.resolveIndex(99L, listOf(10L, 20L, 30L)))
    }

    @Test
    fun `restore without saved song starts at first track`() {
        assertEquals(0, PlaybackRestore.resolveIndex(null, listOf(10L, 20L)))
    }

    @Test
    fun `restore into empty queue returns minus one`() {
        assertEquals(-1, PlaybackRestore.resolveIndex(10L, emptyList()))
    }

    @Test
    fun `restore keeps position for existing song`() {
        assertEquals(20_500L, PlaybackRestore.resolvePosition(10L, 20_500L, listOf(10L, 20L)))
    }

    @Test
    fun `restore drops position when saved song is gone`() {
        assertEquals(0L, PlaybackRestore.resolvePosition(99L, 20_500L, listOf(10L, 20L)))
    }

    @Test
    fun `restore drops position without saved song or queue`() {
        assertEquals(0L, PlaybackRestore.resolvePosition(null, 20_500L, listOf(10L)))
        assertEquals(0L, PlaybackRestore.resolvePosition(10L, 20_500L, emptyList()))
    }

    @Test
    fun `restore clamps negative position`() {
        assertEquals(0L, PlaybackRestore.resolvePosition(10L, -5L, listOf(10L)))
    }
}