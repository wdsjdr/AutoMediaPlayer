package com.example.automediaplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFormatSupportTest {

    // ---- extensionOf ----

    @Test
    fun `extensionOf extracts lowercase extension`() {
        assertEquals("mp3", AudioFormatSupport.extensionOf("/storage/emulated/0/Music/Song.MP3"))
        assertEquals("flac", AudioFormatSupport.extensionOf("a.b.FLAC"))
        assertEquals("opus", AudioFormatSupport.extensionOf("file:///storage/1A2B-3C4D/track.opus"))
        assertEquals("m4a", AudioFormatSupport.extensionOf("/music/a.m4a?x=1#frag"))
        assertEquals("", AudioFormatSupport.extensionOf(null))
        assertEquals("", AudioFormatSupport.extensionOf(""))
        assertEquals("", AudioFormatSupport.extensionOf("/music/noext"))
        assertEquals("", AudioFormatSupport.extensionOf("/music/.hidden"))
        assertEquals("", AudioFormatSupport.extensionOf("/music/trailing."))
    }

    // ---- 扩展名识别（MIME 为空 / 非常规） ----

    @Test
    fun `supported extensions accepted even with empty mime`() {
        val extensions = listOf(
            "mp3", "flac", "wav", "m4a", "m4b", "aac", "ogg", "oga", "opus",
            "amr", "mka", "mid", "midi", "xmf", "mxmf", "rtttl", "imy", "ota",
        )
        for (ext in extensions) {
            assertTrue("ext=$ext lower", AudioFormatSupport.isSupportedAudio(null, "/usb/a.$ext"))
            assertTrue("ext=$ext upper", AudioFormatSupport.isSupportedAudio("", "/usb/A.${ext.uppercase()}"))
            assertTrue(
                "ext=$ext octet-stream",
                AudioFormatSupport.isSupportedAudio("application/octet-stream", "/usb/a.$ext"),
            )
        }
    }

    @Test
    fun `video and text files rejected`() {
        assertFalse(AudioFormatSupport.isSupportedAudio("video/mp4", "/usb/movie.mp4"))
        assertFalse(AudioFormatSupport.isSupportedAudio("video/mp4", "/usb/weird.mp3"))
        assertFalse(AudioFormatSupport.isSupportedAudio("video/x-matroska", "/usb/a.mkv"))
        assertFalse(AudioFormatSupport.isSupportedAudio("text/plain", "/usb/notes.txt"))
        assertFalse(AudioFormatSupport.isSupportedAudio("text/plain", null))
        assertFalse(AudioFormatSupport.isSupportedAudio(null, "/usb/image.jpg"))
        assertFalse(AudioFormatSupport.isSupportedAudio(null, null))
        assertFalse(AudioFormatSupport.isSupportedAudio("", "/usb/noext"))
        assertFalse(AudioFormatSupport.isSupportedAudio("application/pdf", "/usb/doc.pdf"))
    }

    @Test
    fun `audio mime accepted even without extension`() {
        assertTrue(AudioFormatSupport.isSupportedAudio("audio/mpeg", "/usb/track"))
        assertTrue(AudioFormatSupport.isSupportedAudio("audio/flac", null))
        assertTrue(AudioFormatSupport.isSupportedAudio("AUDIO/OGG; charset=utf-8", "blob"))
        assertTrue(AudioFormatSupport.isSupportedAudio("audio/x-wav", "content://media/external/audio/media/1"))
        assertTrue(AudioFormatSupport.isSupportedAudio("audio/mp4", "/storage/emulated/0/Music/a.m4b"))
    }

    @Test
    fun `extra non audio mime types accepted`() {
        assertTrue(AudioFormatSupport.isSupportedAudio("application/ogg", "/usb/a.ogg"))
        assertTrue(AudioFormatSupport.isSupportedAudio("application/ogg", "/usb/blob"))
        assertTrue(AudioFormatSupport.isSupportedAudio("application/x-flac", "/usb/blob"))
        assertTrue(AudioFormatSupport.isSupportedAudio("application/x-midi", "/usb/blob"))
        assertTrue(AudioFormatSupport.isSupportedAudio("APPLICATION/OGG", null))
    }

    @Test
    fun `audio mime with unknown extension still accepted`() {
        assertTrue(AudioFormatSupport.isSupportedAudio("audio/mpeg", "/usb/random.xyz"))
    }

    @Test
    fun `explicit non audio mime rejected even when extension looks like audio`() {
        assertFalse(AudioFormatSupport.isSupportedAudio("text/plain", "/usb/notes.mp3"))
        assertFalse(AudioFormatSupport.isSupportedAudio("image/png", "/usb/cover.mp3"))
        assertFalse(AudioFormatSupport.isSupportedAudio("video/mp4", "/usb/track.mp3"))
        assertFalse(AudioFormatSupport.isSupportedAudio("application/octet-stream", "/usb/install.wim"))
        assertFalse(AudioFormatSupport.isSupportedAudio("application/octet-stream", "/usb/install.esd"))
        assertFalse(AudioFormatSupport.isSupportedAudio(null, "/usb/install.swm"))
        assertFalse(AudioFormatSupport.isSupportedAudio("application/octet-stream", "/usb/bootx64.efi"))
        // audio/* 无扩展名 / content:// 无扩展名仍依赖 MIME 接受
        assertTrue(AudioFormatSupport.isSupportedAudio("audio/mpeg", "content://media/external/audio/media/1"))
        assertTrue(AudioFormatSupport.isSupportedAudio("audio/flac", "/storage/1A2B-3C4D/Music/noext"))
    }

    // ---- formatLabel ----

    @Test
    fun `formatLabel returns uppercase labels`() {
        assertEquals("MP3", AudioFormatSupport.formatLabel("audio/mpeg", "/music/a.mp3"))
        assertEquals("FLAC", AudioFormatSupport.formatLabel(null, "/music/a.FLAC"))
        assertEquals("WAV", AudioFormatSupport.formatLabel("audio/x-wav", "/music/a.wav"))
        assertEquals("M4A", AudioFormatSupport.formatLabel("audio/mp4", "/music/a.m4b"))
        assertEquals("AAC", AudioFormatSupport.formatLabel(null, "/music/a.aac"))
        assertEquals("OGG", AudioFormatSupport.formatLabel(null, "/music/a.ogg"))
        assertEquals("OGG", AudioFormatSupport.formatLabel(null, "/music/a.oga"))
        assertEquals("OPUS", AudioFormatSupport.formatLabel(null, "/music/a.opus"))
        assertEquals("AMR", AudioFormatSupport.formatLabel(null, "/music/a.amr"))
        assertEquals("MKA", AudioFormatSupport.formatLabel(null, "/music/a.mka"))
        assertEquals("MIDI", AudioFormatSupport.formatLabel(null, "/music/a.mid"))
        assertEquals("MIDI", AudioFormatSupport.formatLabel("audio/midi", "/music/a.midi"))
        assertEquals("MIDI", AudioFormatSupport.formatLabel(null, "/music/ring.imy"))
        assertEquals("MP3", AudioFormatSupport.formatLabel("audio/mpeg", "/music/noext"))
        assertEquals("未知", AudioFormatSupport.formatLabel(null, "/music/notes.txt"))
        assertEquals("未知", AudioFormatSupport.formatLabel(null, null))
    }
}
