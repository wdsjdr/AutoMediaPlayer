package com.example.automediaplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.9.8 · 直播地址校验：只接受 http/https。 */
class RadioUrlValidatorTest {

    @Test
    fun `http and https are accepted`() {
        assertEquals(
            "http://example.com/live.mp3",
            RadioUrlValidator.validate("http://example.com/live.mp3"),
        )
        assertEquals(
            "https://lhttp.qtfm.cn/live/15318317/64k.mp3",
            RadioUrlValidator.validate("https://lhttp.qtfm.cn/live/15318317/64k.mp3"),
        )
        assertTrue(RadioUrlValidator.isValid("HTTPS://example.com/a"))
    }

    @Test
    fun `whitespace is trimmed before validation`() {
        assertEquals(
            "http://example.com/a.mp3",
            RadioUrlValidator.validate("  http://example.com/a.mp3  "),
        )
    }

    @Test
    fun `other schemes and empty input are rejected`() {
        assertNull(RadioUrlValidator.validate(null))
        assertNull(RadioUrlValidator.validate(""))
        assertNull(RadioUrlValidator.validate("   "))
        assertNull(RadioUrlValidator.validate("ftp://example.com/a.mp3"))
        assertNull(RadioUrlValidator.validate("javascript:alert(1)"))
        assertNull(RadioUrlValidator.validate("file:///sdcard/a.mp3"))
        assertNull(RadioUrlValidator.validate("example.com/a.mp3"))
    }

    @Test
    fun `internal whitespace and missing host are rejected`() {
        assertNull(RadioUrlValidator.validate("http://exa mple.com/a.mp3"))
        assertNull(RadioUrlValidator.validate("http://"))
        assertNull(RadioUrlValidator.validate("http:///path/a.mp3"))
        assertFalse(RadioUrlValidator.isValid("http://"))
    }
}
