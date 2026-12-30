package com.example.automediaplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeModeTest {

    @Test
    fun `missing preference falls back to dark`() {
        assertEquals(ThemeMode.DARK, ThemeMode.fromPref(null))
        assertEquals(ThemeMode.DARK, ThemeMode.fromPref(""))
        assertEquals(ThemeMode.DARK, ThemeMode.fromPref("   "))
    }

    @Test
    fun `stored values round-trip`() {
        ThemeMode.entries.forEach { mode ->
            assertEquals(mode, ThemeMode.fromPref(mode.prefValue))
        }
    }

    @Test
    fun `parsing is whitespace and case tolerant`() {
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromPref(" LIGHT "))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromPref("System"))
    }

    @Test
    fun `unknown values fall back to dark`() {
        assertEquals(ThemeMode.DARK, ThemeMode.fromPref("sepia"))
    }
}