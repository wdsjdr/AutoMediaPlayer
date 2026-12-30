package com.example.automediaplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PassengerUiLogicTest {

    // ---------------------------------------------------------------------
    // 歌姬：跟唱 / 互动
    // ---------------------------------------------------------------------

    @Test
    fun `shouldMascotSing requires playing and not loading`() {
        assertTrue(PassengerUiLogic.shouldMascotSing(isPlaying = true, isLoading = false))
        assertTrue(PassengerUiLogic.shouldMascotSing(isPlaying = true))
        assertFalse(PassengerUiLogic.shouldMascotSing(isPlaying = false, isLoading = false))
        assertFalse(PassengerUiLogic.shouldMascotSing(isPlaying = true, isLoading = true))
        assertFalse(PassengerUiLogic.shouldMascotSing(isPlaying = false, isLoading = true))
    }

    @Test
    fun `nextMascotReaction maps rolls to mood and bubble`() {
        val first = PassengerUiLogic.nextMascotReaction(null, -1, moodRoll = 0, bubbleRoll = 0)
        assertEquals(PassengerUiLogic.MascotReaction("happy", 0), first)
        assertEquals("shy", PassengerUiLogic.MASCOT_MOODS[1])
        assertEquals("surprised", PassengerUiLogic.MASCOT_MOODS[2])
        assertEquals(
            PassengerUiLogic.MascotReaction("surprised", 5),
            PassengerUiLogic.nextMascotReaction(null, -1, moodRoll = 2, bubbleRoll = 5),
        )
    }

    @Test
    fun `nextMascotReaction avoids repeating previous mood and bubble`() {
        // moodRoll=0 -> happy，与上一次相同 -> 顺延为 shy；bubbleRoll=2 与上一次相同 -> 顺延为 3
        val reaction = PassengerUiLogic.nextMascotReaction(
            prevMood = "happy",
            prevBubbleIndex = 2,
            moodRoll = 0,
            bubbleRoll = 2,
        )
        assertEquals("shy", reaction.mood)
        assertEquals(3, reaction.bubbleIndex)
    }

    @Test
    fun `nextMascotReaction wraps when the repeated mood is the last one`() {
        val reaction = PassengerUiLogic.nextMascotReaction(
            prevMood = "surprised",
            prevBubbleIndex = 5,
            moodRoll = 2,
            bubbleRoll = 5,
        )
        assertEquals("happy", reaction.mood)
        assertEquals(0, reaction.bubbleIndex)
    }

    @Test
    fun `nextMascotReaction normalizes negative and oversized rolls`() {
        assertEquals(
            PassengerUiLogic.MascotReaction("surprised", 5),
            PassengerUiLogic.nextMascotReaction(null, -1, moodRoll = -1, bubbleRoll = -1),
        )
        assertEquals(
            PassengerUiLogic.MascotReaction("shy", 4),
            PassengerUiLogic.nextMascotReaction(null, -1, moodRoll = 7, bubbleRoll = 10),
        )
    }

    @Test
    fun `nextMascotReaction ignores out-of-range previous bubble index`() {
        val reaction = PassengerUiLogic.nextMascotReaction(
            prevMood = null,
            prevBubbleIndex = 99,
            moodRoll = 0,
            bubbleRoll = 0,
        )
        assertEquals(0, reaction.bubbleIndex)
    }

    @Test
    fun `mascotBubbleResIndex stays within bubble count`() {
        assertEquals(0, PassengerUiLogic.mascotBubbleResIndex(0))
        assertEquals(5, PassengerUiLogic.mascotBubbleResIndex(5))
        assertEquals(0, PassengerUiLogic.mascotBubbleResIndex(6))
        assertEquals(5, PassengerUiLogic.mascotBubbleResIndex(-1))
        assertEquals(1, PassengerUiLogic.mascotBubbleResIndex(-5))
        assertEquals(1, PassengerUiLogic.mascotBubbleResIndex(Int.MAX_VALUE))
        assertEquals(4, PassengerUiLogic.mascotBubbleResIndex(Int.MIN_VALUE))
    }

    // ---------------------------------------------------------------------
    // 播放位置外推
    // ---------------------------------------------------------------------

    @Test
    fun `extrapolatePosition advances by elapsed time times speed`() {
        val pos = PassengerUiLogic.extrapolatePosition(
            anchorPos = 1_000L,
            anchorElapsed = 5_000L,
            nowElapsed = 7_000L,
            isPlaying = true,
            speed = 1.5f,
            durationMs = 10_000L,
        )
        assertEquals(4_000L, pos)
    }

    @Test
    fun `extrapolatePosition holds anchor while paused or before anchor time`() {
        assertEquals(
            1_000L,
            PassengerUiLogic.extrapolatePosition(1_000L, 5_000L, 9_000L, isPlaying = false, speed = 1f, durationMs = 10_000L),
        )
        assertEquals(
            1_000L,
            PassengerUiLogic.extrapolatePosition(1_000L, 5_000L, 5_000L, isPlaying = true, speed = 2f, durationMs = 10_000L),
        )
        assertEquals(
            1_000L,
            PassengerUiLogic.extrapolatePosition(1_000L, 5_000L, 4_000L, isPlaying = true, speed = 2f, durationMs = 10_000L),
        )
    }

    @Test
    fun `extrapolatePosition never returns negative positions`() {
        assertEquals(
            0L,
            PassengerUiLogic.extrapolatePosition(-500L, 1_000L, 2_000L, isPlaying = false, speed = 1f, durationMs = 0L),
        )
        assertEquals(
            0L,
            PassengerUiLogic.extrapolatePosition(-500L, 1_000L, 1_000L, isPlaying = true, speed = 1f, durationMs = 10_000L),
        )
    }

    @Test
    fun `extrapolatePosition clamps to positive duration`() {
        assertEquals(
            10_000L,
            PassengerUiLogic.extrapolatePosition(9_000L, 1_000L, 5_000L, isPlaying = true, speed = 1f, durationMs = 10_000L),
        )
        assertEquals(
            10_000L,
            PassengerUiLogic.extrapolatePosition(12_000L, 1_000L, 1_500L, isPlaying = false, speed = 1f, durationMs = 10_000L),
        )
    }

    @Test
    fun `extrapolatePosition leaves position uncapped when duration unknown`() {
        assertEquals(
            11_000L,
            PassengerUiLogic.extrapolatePosition(1_000L, 1_000L, 11_000L, isPlaying = true, speed = 1f, durationMs = 0L),
        )
        assertEquals(
            11_000L,
            PassengerUiLogic.extrapolatePosition(1_000L, 1_000L, 11_000L, isPlaying = true, speed = 1f, durationMs = -1L),
        )
    }

    @Test
    fun `extrapolatePosition falls back to 1x for invalid speeds`() {
        val invalidSpeeds = listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        invalidSpeeds.forEach { speed ->
            assertEquals(
                "speed=$speed",
                3_000L,
                PassengerUiLogic.extrapolatePosition(1_000L, 1_000L, 3_000L, isPlaying = true, speed = speed, durationMs = 60_000L),
            )
        }
    }

    @Test
    fun `extrapolatePosition survives huge elapsed times without overflow`() {
        assertEquals(
            Long.MAX_VALUE,
            PassengerUiLogic.extrapolatePosition(0L, 0L, Long.MAX_VALUE, isPlaying = true, speed = 1f, durationMs = 0L),
        )
        assertEquals(
            60_000L,
            PassengerUiLogic.extrapolatePosition(Long.MAX_VALUE, 0L, Long.MAX_VALUE, isPlaying = true, speed = 1f, durationMs = 60_000L),
        )
    }

    // ---------------------------------------------------------------------
    // 歌词浏览
    // ---------------------------------------------------------------------

    @Test
    fun `clampBrowseOffset limits offset to list bounds`() {
        assertEquals(2, PassengerUiLogic.clampBrowseOffset(10, currentIndex = 2, lineCount = 5))
        assertEquals(-2, PassengerUiLogic.clampBrowseOffset(-10, currentIndex = 2, lineCount = 5))
        assertEquals(1, PassengerUiLogic.clampBrowseOffset(1, currentIndex = 2, lineCount = 5))
        assertEquals(0, PassengerUiLogic.clampBrowseOffset(0, currentIndex = 0, lineCount = 5))
        assertEquals(4, PassengerUiLogic.clampBrowseOffset(4, currentIndex = 0, lineCount = 5))
    }

    @Test
    fun `clampBrowseOffset handles empty list and out-of-range current index`() {
        assertEquals(0, PassengerUiLogic.clampBrowseOffset(3, currentIndex = 2, lineCount = 0))
        assertEquals(0, PassengerUiLogic.clampBrowseOffset(3, currentIndex = 2, lineCount = -1))
        // currentIndex 越界时先夹到 4（最后一行），只能向上偏移最多 4
        assertEquals(-4, PassengerUiLogic.clampBrowseOffset(-10, currentIndex = 99, lineCount = 5))
        // currentIndex 为负先夹到 0，只能向下偏移最多 4
        assertEquals(4, PassengerUiLogic.clampBrowseOffset(10, currentIndex = -5, lineCount = 5))
    }

    @Test
    fun `focusIndex combines current line and clamped offset`() {
        assertEquals(3, PassengerUiLogic.focusIndex(currentIndex = 2, browseOffset = 1, lineCount = 5))
        assertEquals(1, PassengerUiLogic.focusIndex(currentIndex = 2, browseOffset = -1, lineCount = 5))
        assertEquals(4, PassengerUiLogic.focusIndex(currentIndex = 4, browseOffset = 3, lineCount = 5))
        assertEquals(0, PassengerUiLogic.focusIndex(currentIndex = 0, browseOffset = -2, lineCount = 5))
        assertEquals(0, PassengerUiLogic.focusIndex(currentIndex = -1, browseOffset = 0, lineCount = 5))
        assertEquals(-1, PassengerUiLogic.focusIndex(currentIndex = 0, browseOffset = 0, lineCount = 0))
    }

    @Test
    fun `shouldAutoReturn needs browsing idle and not dragging`() {
        assertTrue(
            PassengerUiLogic.shouldAutoReturn(
                browsing = true,
                isDragging = false,
                lastInteractionMs = 1_000L,
                nowMs = 2_500L,
            ),
        )
        assertFalse(
            PassengerUiLogic.shouldAutoReturn(
                browsing = true,
                isDragging = false,
                lastInteractionMs = 1_000L,
                nowMs = 2_499L,
            ),
        )
        assertFalse(
            PassengerUiLogic.shouldAutoReturn(
                browsing = true,
                isDragging = true,
                lastInteractionMs = 1_000L,
                nowMs = 9_000L,
            ),
        )
        assertFalse(
            PassengerUiLogic.shouldAutoReturn(
                browsing = false,
                isDragging = false,
                lastInteractionMs = 1_000L,
                nowMs = 9_000L,
            ),
        )
    }

    @Test
    fun `shouldAutoReturn honours custom timeout and backwards clock`() {
        assertTrue(
            PassengerUiLogic.shouldAutoReturn(
                browsing = true,
                isDragging = false,
                lastInteractionMs = 1_000L,
                nowMs = 1_500L,
                timeoutMs = 500L,
            ),
        )
        assertFalse(
            PassengerUiLogic.shouldAutoReturn(
                browsing = true,
                isDragging = false,
                lastInteractionMs = 2_000L,
                nowMs = 1_000L,
            ),
        )
    }

    @Test
    fun `dragSteps converts upward drag into positive steps`() {
        assertEquals(2, PassengerUiLogic.dragSteps(totalDyPx = -128f, stepPx = 64f))
        assertEquals(1, PassengerUiLogic.dragSteps(totalDyPx = -64f, stepPx = 64f))
        assertEquals(-1, PassengerUiLogic.dragSteps(totalDyPx = 64f, stepPx = 64f))
        assertEquals(-2, PassengerUiLogic.dragSteps(totalDyPx = 128f, stepPx = 64f))
        assertEquals(0, PassengerUiLogic.dragSteps(totalDyPx = -10f, stepPx = 64f))
    }

    @Test
    fun `dragSteps rounds to nearest step`() {
        // 上拖 100px / 64 ≈ 1.5625 -> 2 步
        assertEquals(2, PassengerUiLogic.dragSteps(totalDyPx = -100f, stepPx = 64f))
        // 0.5 向上取整为 1；-0.5 向正无穷取整为 0
        assertEquals(1, PassengerUiLogic.dragSteps(totalDyPx = -32f, stepPx = 64f))
        assertEquals(0, PassengerUiLogic.dragSteps(totalDyPx = 32f, stepPx = 64f))
        // 下拖 96px / 64 = -1.5 -> roundToInt(-1.5) = -1
        assertEquals(-1, PassengerUiLogic.dragSteps(totalDyPx = 96f, stepPx = 64f))
    }

    @Test
    fun `dragSteps rejects invalid step sizes and non-finite input`() {
        assertEquals(0, PassengerUiLogic.dragSteps(-128f, stepPx = 0f))
        assertEquals(0, PassengerUiLogic.dragSteps(-128f, stepPx = -64f))
        assertEquals(0, PassengerUiLogic.dragSteps(Float.NaN, stepPx = 64f))
        assertEquals(0, PassengerUiLogic.dragSteps(Float.NEGATIVE_INFINITY, stepPx = 64f))
        assertEquals(0, PassengerUiLogic.dragSteps(Float.POSITIVE_INFINITY, stepPx = 64f))
        assertEquals(0, PassengerUiLogic.dragSteps(-128f, stepPx = Float.NaN))
        assertEquals(0, PassengerUiLogic.dragSteps(-128f, stepPx = Float.POSITIVE_INFINITY))
    }

    // ---------------------------------------------------------------------
    // 空态判定与常量
    // ---------------------------------------------------------------------

    @Test
    fun `lyricEmptyKind resolves precedence`() {
        assertEquals(
            PassengerUiLogic.LyricEmptyKind.NO_SONG,
            PassengerUiLogic.lyricEmptyKind(hasSong = false, isLive = false, isLoading = false, hasLyrics = false),
        )
        assertEquals(
            PassengerUiLogic.LyricEmptyKind.NO_SONG,
            PassengerUiLogic.lyricEmptyKind(hasSong = false, isLive = true, isLoading = false, hasLyrics = true),
        )
        assertEquals(
            PassengerUiLogic.LyricEmptyKind.LIVE,
            PassengerUiLogic.lyricEmptyKind(hasSong = true, isLive = true, isLoading = true, hasLyrics = true),
        )
        assertEquals(
            PassengerUiLogic.LyricEmptyKind.NONE,
            PassengerUiLogic.lyricEmptyKind(hasSong = true, isLive = false, isLoading = false, hasLyrics = true),
        )
        assertEquals(
            PassengerUiLogic.LyricEmptyKind.NONE,
            PassengerUiLogic.lyricEmptyKind(hasSong = true, isLive = false, isLoading = true, hasLyrics = true),
        )
        assertEquals(
            PassengerUiLogic.LyricEmptyKind.LOADING,
            PassengerUiLogic.lyricEmptyKind(hasSong = true, isLive = false, isLoading = true, hasLyrics = false),
        )
        assertEquals(
            PassengerUiLogic.LyricEmptyKind.NO_LYRICS,
            PassengerUiLogic.lyricEmptyKind(hasSong = true, isLive = false, isLoading = false, hasLyrics = false),
        )
    }

    @Test
    fun `timing constants and mascot tables stay consistent`() {
        assertEquals(6, PassengerUiLogic.MASCOT_BUBBLE_COUNT)
        assertEquals(listOf("happy", "shy", "surprised"), PassengerUiLogic.MASCOT_MOODS)
        assertTrue(PassengerUiLogic.BUBBLE_FADE_MS > 0L)
        assertTrue(PassengerUiLogic.BUBBLE_FADE_MS < PassengerUiLogic.BUBBLE_VISIBLE_MS)
        assertTrue(PassengerUiLogic.AUTO_RETURN_MS > PassengerUiLogic.RETURN_ANIM_MS)
        assertEquals(320L, PassengerUiLogic.SCROLL_ANIM_MS)
        assertEquals(360L, PassengerUiLogic.RETURN_ANIM_MS)
        assertEquals(40L, PassengerUiLogic.TICK_MS)
    }
}
