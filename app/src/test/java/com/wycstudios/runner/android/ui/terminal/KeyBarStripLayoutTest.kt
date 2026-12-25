package com.wycstudios.runner.android.ui.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyBarStripLayoutTest {
    @Test
    fun defaultMainRowFitsEvenlyAcrossCompactPhoneAndWideViewports() {
        // 360 dp floating bar: 360 - 20 outer - 10 inner - 38 Draft - 38 Keyboard = 254 dp for 6 keys + "...".
        val compactFloating = KeyBarStripLayout.resolve(availableWidthDp = 254f, itemCount = 7, scrollable = true)
        assertFalse(compactFloating.overflowScroll)
        assertFalse(compactFloating.useEqualWeights)
        assertEquals(35f, compactFloating.slotWidthDp, 0.001f)
        assertEquals(35f, compactFloating.moreIndicatorSizeDp, 0.001f)
        assertEquals(0f, compactFloating.edgePaddingDp, 0.001f)
        assertEquals(KeyBarStripLayout.COMPACT_KEY_HORIZONTAL_PADDING_DP, compactFloating.keyHorizontalPaddingDp, 0.001f)
        assertTrue(7 * compactFloating.slotWidthDp < 254f)

        // 360 dp docked (274 dp), 412 dp floating (306 dp) / docked (326 dp), unfolded (494 dp), landscape (810 dp).
        for (width in listOf(274f, 306f, 326f, 494f, 810f)) {
            val layout = KeyBarStripLayout.resolve(availableWidthDp = width, itemCount = 7, scrollable = true)
            assertFalse("width=$width should not scroll", layout.overflowScroll)
            assertFalse("width=$width should use SpaceEvenly slots", layout.useEqualWeights)
            assertEquals(KeyBarStripLayout.IDEAL_SLOT_WIDTH_DP, layout.slotWidthDp, 0.001f)
            assertEquals(KeyBarStripLayout.MAX_MORE_INDICATOR_SIZE_DP, layout.moreIndicatorSizeDp, 0.001f)
            assertEquals(0f, layout.edgePaddingDp, 0.001f)
            assertEquals(KeyBarStripLayout.DEFAULT_KEY_HORIZONTAL_PADDING_DP, layout.keyHorizontalPaddingDp, 0.001f)
            val gap = (width - 7 * layout.slotWidthDp) / 8f
            assertTrue("width=$width must leave positive symmetric gaps", gap > 0f)
        }
    }

    @Test
    fun expandedMoreRowMaintainsClearSeparationFromKeyboardAcrossAllWidths() {
        // 360 dp floating (254 dp), 360 dp docked (274 dp), 412 dp floating (306 dp), 412 dp docked (326 dp).
        val compactFloating = KeyBarStripLayout.resolve(availableWidthDp = 254f, itemCount = 8, scrollable = false)
        assertTrue(compactFloating.useEqualWeights)
        assertFalse(compactFloating.overflowScroll)
        assertEquals(KeyBarStripLayout.COMPACT_EXPANDED_EDGE_PADDING_DP, compactFloating.edgePaddingDp, 0.001f)
        assertEquals(31f, compactFloating.slotWidthDp, 0.001f)
        assertEquals(28f, compactFloating.moreIndicatorSizeDp, 0.001f)
        assertEquals(4.5f, compactFloating.trailingHighlightGapDp(254f, 8), 0.001f)

        val compactDocked = KeyBarStripLayout.resolve(availableWidthDp = 274f, itemCount = 8, scrollable = false)
        assertTrue(compactDocked.useEqualWeights)
        assertEquals(33.5f, compactDocked.slotWidthDp, 0.001f)
        assertEquals(30.5f, compactDocked.moreIndicatorSizeDp, 0.001f)
        assertEquals(4.5f, compactDocked.trailingHighlightGapDp(274f, 8), 0.001f)

        val phoneFloating = KeyBarStripLayout.resolve(availableWidthDp = 306f, itemCount = 8, scrollable = false)
        assertTrue(phoneFloating.useEqualWeights)
        assertEquals(37.5f, phoneFloating.slotWidthDp, 0.001f)
        assertEquals(34.5f, phoneFloating.moreIndicatorSizeDp, 0.001f)
        assertEquals(4.5f, phoneFloating.trailingHighlightGapDp(306f, 8), 0.001f)

        val phoneDocked = KeyBarStripLayout.resolve(availableWidthDp = 326f, itemCount = 8, scrollable = false)
        assertTrue(phoneDocked.useEqualWeights)
        assertEquals(40f, phoneDocked.slotWidthDp, 0.001f)
        assertEquals(KeyBarStripLayout.MAX_MORE_INDICATOR_SIZE_DP, phoneDocked.moreIndicatorSizeDp, 0.001f)
        assertEquals(5f, phoneDocked.trailingHighlightGapDp(326f, 8), 0.001f)

        // Threshold (331 dp), unfolded (494 dp), and landscape (810 dp) use SpaceEvenly with a compact 36 dp circle.
        for (width in listOf(331f, 494f, 810f)) {
            val wide = KeyBarStripLayout.resolve(availableWidthDp = width, itemCount = 8, scrollable = false)
            assertFalse("width=$width should use SpaceEvenly slots", wide.useEqualWeights)
            assertFalse(wide.overflowScroll)
            assertEquals(0f, wide.edgePaddingDp, 0.001f)
            assertEquals(KeyBarStripLayout.IDEAL_SLOT_WIDTH_DP, wide.slotWidthDp, 0.001f)
            assertEquals(KeyBarStripLayout.MAX_MORE_INDICATOR_SIZE_DP, wide.moreIndicatorSizeDp, 0.001f)
            assertEquals(0f, wide.keyHorizontalPaddingDp, 0.001f)
            assertTrue(
                "width=$width must keep >= 4 dp gap between expanded '...' and Keyboard",
                wide.trailingHighlightGapDp(width, 8) >= 4f,
            )
        }

        // Sweep every integer width from compact 360 dp phone to wide landscape: clearance never dips below 4 dp.
        for (width in 254..900 step 2) {
            val layout = KeyBarStripLayout.resolve(availableWidthDp = width.toFloat(), itemCount = 8, scrollable = false)
            val gap = layout.trailingHighlightGapDp(width.toFloat(), 8)
            assertTrue("width=$width gap=$gap dipped below 4 dp", gap >= 4f)
            assertTrue("width=$width indicator must stay inside slot", layout.moreIndicatorSizeDp < layout.slotWidthDp)
        }
    }

    @Test
    fun overflowingCustomMainRowEnablesHorizontalScrollWithoutCramping() {
        for (width in listOf(254f, 306f)) {
            val overflowing = KeyBarStripLayout.resolve(availableWidthDp = width, itemCount = 13, scrollable = true)
            assertTrue("width=$width with 13 items should overflow-scroll", overflowing.overflowScroll)
            assertFalse(overflowing.useEqualWeights)
            assertEquals(KeyBarStripLayout.OVERFLOW_SLOT_WIDTH_DP, overflowing.slotWidthDp, 0.001f)
            assertEquals(KeyBarStripLayout.MAX_MORE_INDICATOR_SIZE_DP, overflowing.moreIndicatorSizeDp, 0.001f)
            assertEquals(KeyBarStripLayout.OVERFLOW_EDGE_PADDING_DP, overflowing.edgePaddingDp, 0.001f)
        }

        // The same 13-item customized row fits evenly without scrolling on wide landscape widths.
        val wideLandscape = KeyBarStripLayout.resolve(availableWidthDp = 694f, itemCount = 13, scrollable = true)
        assertFalse(wideLandscape.overflowScroll)
        assertFalse(wideLandscape.useEqualWeights)
        assertEquals(KeyBarStripLayout.IDEAL_SLOT_WIDTH_DP, wideLandscape.slotWidthDp, 0.001f)
    }

    @Test
    fun needsYouRowOmitsMoreToggleAndStaysEvenlySpaced() {
        for (width in listOf(254f, 306f, 810f)) {
            val needsYou = KeyBarStripLayout.resolve(availableWidthDp = width, itemCount = 4, scrollable = true)
            assertFalse(needsYou.overflowScroll)
            assertFalse(needsYou.useEqualWeights)
            assertEquals(KeyBarStripLayout.IDEAL_SLOT_WIDTH_DP, needsYou.slotWidthDp, 0.001f)
            assertEquals(0f, needsYou.edgePaddingDp, 0.001f)
        }
    }

    @Test
    fun guardsNonPositiveAndNonFiniteStripInputs() {
        for (badWidth in listOf(0f, -10f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val fallback = KeyBarStripLayout.resolve(availableWidthDp = badWidth, itemCount = 7, scrollable = true)
            assertFalse(fallback.overflowScroll)
            assertFalse(fallback.useEqualWeights)
            assertEquals(KeyBarStripLayout.IDEAL_SLOT_WIDTH_DP, fallback.slotWidthDp, 0.001f)
            assertEquals(0f, fallback.trailingHighlightGapDp(badWidth, 7), 0.001f)
        }
        val empty = KeyBarStripLayout.resolve(availableWidthDp = 306f, itemCount = 0, scrollable = true)
        assertEquals(KeyBarStripLayout.IDEAL_SLOT_WIDTH_DP, empty.slotWidthDp, 0.001f)

        // Ultra-narrow split-screen expanded bar never lets the indicator exceed its slot width.
        val ultraNarrow = KeyBarStripLayout.resolve(availableWidthDp = 160f, itemCount = 8, scrollable = false)
        assertTrue(ultraNarrow.useEqualWeights)
        assertTrue(ultraNarrow.moreIndicatorSizeDp < ultraNarrow.slotWidthDp)
        assertTrue(ultraNarrow.trailingHighlightGapDp(160f, 8) >= 4f)
    }
}
