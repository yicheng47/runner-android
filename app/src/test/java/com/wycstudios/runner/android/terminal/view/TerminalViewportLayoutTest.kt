package com.wycstudios.runner.android.terminal.view

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalViewportLayoutTest {

    @Test
    fun desiredGridAppliesHorizontal8dpAndVertical4dpInsetsAndClampsBounds() {
        val density = 3f
        val hInset = TerminalViewportLayout.horizontalInsetPx(density)
        val vInset = TerminalViewportLayout.verticalInsetPx(density)
        assertEquals(24f, hInset, 0.001f)
        assertEquals(12f, vInset, 0.001f)

        // 1080x1600 px @ 3x -> inset area 1032x1576 px.
        val grid = TerminalViewportLayout.desiredGrid(
            viewWidth = 1080,
            viewHeight = 1600,
            horizontalInset = hInset,
            verticalInset = vInset,
            cellWidth = 22.5f,
            cellHeight = 45f,
        )
        assertNotNull(grid)
        // floor(1032 / 22.5) = 45, floor(1576 / 45) = 35 (vs 35.55 without vertical insets).
        assertEquals(45, grid!!.cols)
        assertEquals(35, grid.rows)
        assertEquals(23, grid.cellWidth)
        assertEquals(45, grid.cellHeight)

        // Exact boundary where vertical inset reduces row count by 1 vs un-inset height.
        // 10 rows * 45 px = 450 px: with 12 px top/bottom vertical inset, insetHeight = 426 px -> 9 rows.
        val reducedRows = TerminalViewportLayout.desiredGrid(
            viewWidth = 1080,
            viewHeight = 450,
            horizontalInset = hInset,
            verticalInset = vInset,
            cellWidth = 22.5f,
            cellHeight = 45f,
        )
        assertNotNull(reducedRows)
        assertEquals(9, reducedRows!!.rows)

        // Clamps to MIN_COLS / MIN_ROWS when inset area is positive but tiny.
        val clampedMin = TerminalViewportLayout.desiredGrid(
            viewWidth = 100,
            viewHeight = 100,
            horizontalInset = hInset,
            verticalInset = vInset,
            cellWidth = 22.5f,
            cellHeight = 45f,
        )
        assertNotNull(clampedMin)
        assertEquals(TerminalViewportLayout.MIN_COLS, clampedMin!!.cols)
        assertEquals(TerminalViewportLayout.MIN_ROWS, clampedMin.rows)

        // Returns null when inset width or inset height <= 0.
        assertNull(TerminalViewportLayout.desiredGrid(48, 1600, hInset, vInset, 22.5f, 45f))
        assertNull(TerminalViewportLayout.desiredGrid(1080, 24, hInset, vInset, 22.5f, 45f))
    }

    @Test
    fun renderTransformCentersFittedGridAndLeadingAnchorsWiderPassiveDesktopGrids() {
        val hInset = 24f
        val vInset = 12f

        // 1. Fitted mobile grid (45x35 inside 1032x1576 inset area): scale=1, leftover 19.5 px centered!
        val fitted = TerminalViewportLayout.renderTransform(
            viewWidth = 1080,
            viewHeight = 1600,
            horizontalInset = hInset,
            verticalInset = vInset,
            cols = 45,
            totalRows = 35,
            cursorRow = 34,
            cellWidth = 22.5f,
            cellHeight = 45f,
        )
        assertNotNull(fitted)
        assertEquals(1f, fitted!!.scale, 0.0001f)
        // renderedWidth = 45 * 22.5 = 1012.5, insetWidth = 1032, slack = 19.5 -> originX = 24 + 9.75 = 33.75
        assertEquals(33.75f, fitted.originX, 0.001f)
        assertEquals(vInset, fitted.originY, 0.001f)
        assertEquals(0 until 35, fitted.visibleRows)

        // 2. Width-limited passive desktop grid (120x40 on 1080x1600 phone): scaled down & leading-anchored at hInset.
        val widePassive = TerminalViewportLayout.renderTransform(
            viewWidth = 1080,
            viewHeight = 1600,
            horizontalInset = hInset,
            verticalInset = vInset,
            cols = 120,
            totalRows = 40,
            cursorRow = 10,
            cellWidth = 22.5f,
            cellHeight = 45f,
        )
        assertNotNull(widePassive)
        assertEquals(1032f / (120f * 22.5f), widePassive!!.scale, 0.0001f)
        assertEquals(hInset, widePassive.originX, 0.001f)
        assertTrue(widePassive.originX >= hInset)
        assertEquals(vInset, widePassive.originY, 0.001f)

        // 3. Height-limited wider passive desktop grid (80x50 with keyboard open leaving 700 px height):
        // unscaled width (1800) > insetWidth (1032), so remains leading-anchored at hInset (never centered or negative).
        val tallWidePassive = TerminalViewportLayout.renderTransform(
            viewWidth = 1080,
            viewHeight = 700,
            horizontalInset = hInset,
            verticalInset = vInset,
            cols = 80,
            totalRows = 50,
            cursorRow = 49,
            cellWidth = 22.5f,
            cellHeight = 45f,
        )
        assertNotNull(tallWidePassive)
        assertEquals(hInset, tallWidePassive!!.originX, 0.001f)
        assertEquals(vInset, tallWidePassive.originY, 0.001f)
    }

    @Test
    fun touchHitTestingRoundTripsCellExactAcrossFittedAndPassiveGrids() {
        val hInset = 24f
        val vInset = 12f
        val cellWidth = 22.5f
        val cellHeight = 45f

        // Fitted grid: verify center of every sampled cell maps back to the exact (col, row).
        val fitted = TerminalViewportLayout.renderTransform(
            viewWidth = 1080,
            viewHeight = 1600,
            horizontalInset = hInset,
            verticalInset = vInset,
            cols = 45,
            totalRows = 35,
            cursorRow = 10,
            cellWidth = cellWidth,
            cellHeight = cellHeight,
        )!!
        for (targetCol in listOf(0, 1, 22, 44)) {
            for (targetRow in listOf(0, 1, 17, 34)) {
                val touchX = fitted.originX + (targetCol + 0.5f) * cellWidth * fitted.scale
                val touchY = fitted.originY + (targetRow - fitted.visibleRows.first + 0.5f) * cellHeight * fitted.scale
                assertEquals(
                    targetCol,
                    TerminalViewportLayout.colAt(touchX, fitted.originX, fitted.scale, cellWidth, 45).toInt(),
                )
                assertEquals(
                    targetRow,
                    TerminalViewportLayout.rowAt(touchY, fitted.originY, fitted.scale, cellHeight, fitted.visibleRows).toInt(),
                )
            }
        }

        // Passive scaled grid with narrow landscape viewport where visibleRows is scrolled to follow cursor.
        val passive = TerminalViewportLayout.renderTransform(
            viewWidth = 1080,
            viewHeight = 180, // insetHeight = 156 -> capacity = 3 rows, totalRows = 40 -> visibleRows tracks cursorRow=30
            horizontalInset = hInset,
            verticalInset = vInset,
            cols = 120,
            totalRows = 40,
            cursorRow = 30,
            cellWidth = cellWidth,
            cellHeight = cellHeight,
        )!!
        assertEquals(28..30, passive.visibleRows)
        val col77X = passive.originX + (77 + 0.5f) * cellWidth * passive.scale
        val row29Y = passive.originY + (29 - passive.visibleRows.first + 0.5f) * cellHeight * passive.scale
        assertEquals(77, TerminalViewportLayout.colAt(col77X, passive.originX, passive.scale, cellWidth, 120).toInt())
        assertEquals(29, TerminalViewportLayout.rowAt(row29Y, passive.originY, passive.scale, cellHeight, passive.visibleRows).toInt())

        // Taps inside the top/left insets clamp cleanly to cell (0, visibleRows.first).
        assertEquals(0, TerminalViewportLayout.colAt(0f, fitted.originX, fitted.scale, cellWidth, 45).toInt())
        assertEquals(0, TerminalViewportLayout.rowAt(0f, fitted.originY, fitted.scale, cellHeight, fitted.visibleRows).toInt())
    }

    @Test
    fun guardsNonPositiveAndNonFiniteCellMetricsAndInsets() {
        val invalidValues = listOf(0f, -1f, -0.001f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (bad in invalidValues) {
            assertFalse(TerminalViewportLayout.hasValidCellMetrics(bad, 20f))
            assertFalse(TerminalViewportLayout.hasValidCellMetrics(10f, bad))
            assertNull(TerminalViewportLayout.desiredGrid(1080, 1600, 24f, 12f, bad, 20f))
            assertNull(TerminalViewportLayout.desiredGrid(1080, 1600, 24f, 12f, 10f, bad))
            assertNull(TerminalViewportLayout.renderTransform(1080, 1600, 24f, 12f, 40, 24, 0, bad, 20f))
            assertNull(TerminalViewportLayout.renderTransform(1080, 1600, 24f, 12f, 40, 24, 0, 10f, bad))
            assertEquals(0f, TerminalViewportLayout.colAt(100f, 24f, 1f, bad, 40), 0.0001f)
            assertEquals(0f, TerminalViewportLayout.rowAt(100f, 12f, 1f, bad, 0..23), 0.0001f)
        }
        assertNull(TerminalViewportLayout.renderTransform(1080, 1600, 24f, 12f, 0, 24, 0, 10f, 20f))
        assertNull(TerminalViewportLayout.renderTransform(1080, 1600, 24f, 12f, 40, 0, 0, 10f, 20f))
        assertEquals(0f, TerminalViewportLayout.colAt(100f, 24f, 0f, 10f, 40), 0.0001f)
        assertEquals(0f, TerminalViewportLayout.rowAt(100f, 12f, Float.NaN, 20f, 0..23), 0.0001f)
        assertEquals(0f, TerminalViewportLayout.rowAt(100f, 12f, 1f, 20f, IntRange.EMPTY), 0.0001f)
    }
}
