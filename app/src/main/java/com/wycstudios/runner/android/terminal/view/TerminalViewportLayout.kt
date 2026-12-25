package com.wycstudios.runner.android.terminal.view

import com.wycstudios.runner.android.terminal.Grid
import kotlin.math.min
import kotlin.math.roundToInt

internal data class TerminalRenderTransform(
    val scale: Float,
    val originX: Float,
    val originY: Float,
    val visibleRows: IntRange,
)

internal object TerminalViewportLayout {
    const val HORIZONTAL_INSET_DP: Float = 8f
    const val VERTICAL_INSET_DP: Float = 4f
    const val MIN_COLS: Int = 20
    const val MAX_COLS: Int = 512
    const val MIN_ROWS: Int = 8
    const val MAX_ROWS: Int = 256

    fun hasValidCellMetrics(cellWidth: Float, cellHeight: Float): Boolean =
        cellWidth.isFinite() && cellHeight.isFinite() && cellWidth > 0f && cellHeight > 0f

    fun horizontalInsetPx(density: Float): Float =
        if (density.isFinite() && density > 0f) HORIZONTAL_INSET_DP * density else 0f

    fun verticalInsetPx(density: Float): Float =
        if (density.isFinite() && density > 0f) VERTICAL_INSET_DP * density else 0f

    fun desiredGrid(
        viewWidth: Int,
        viewHeight: Int,
        horizontalInset: Float,
        verticalInset: Float,
        cellWidth: Float,
        cellHeight: Float,
    ): Grid? {
        if (!hasValidCellMetrics(cellWidth, cellHeight)) return null
        if (!horizontalInset.isFinite() || !verticalInset.isFinite() || horizontalInset < 0f || verticalInset < 0f) {
            return null
        }
        val insetWidth = viewWidth - horizontalInset * 2f
        val insetHeight = viewHeight - verticalInset * 2f
        if (insetWidth <= 0f || insetHeight <= 0f) return null
        val cols = (insetWidth / cellWidth).toInt().coerceIn(MIN_COLS, MAX_COLS)
        val rows = (insetHeight / cellHeight).toInt().coerceIn(MIN_ROWS, MAX_ROWS)
        return Grid(
            cols = cols,
            rows = rows,
            cellWidth = cellWidth.roundToInt().coerceAtLeast(1),
            cellHeight = cellHeight.roundToInt().coerceAtLeast(1),
        )
    }

    fun renderTransform(
        viewWidth: Int,
        viewHeight: Int,
        horizontalInset: Float,
        verticalInset: Float,
        cols: Int,
        totalRows: Int,
        cursorRow: Int,
        cellWidth: Float,
        cellHeight: Float,
    ): TerminalRenderTransform? {
        if (cols <= 0 || totalRows <= 0) return null
        if (!hasValidCellMetrics(cellWidth, cellHeight)) return null
        if (!horizontalInset.isFinite() || !verticalInset.isFinite() || horizontalInset < 0f || verticalInset < 0f) {
            return null
        }
        val insetWidth = viewWidth - horizontalInset * 2f
        val insetHeight = viewHeight - verticalInset * 2f
        if (insetWidth <= 0f || insetHeight <= 0f) return null

        val visibleRows = visibleTerminalRows(totalRows, cursorRow, (insetHeight / cellHeight).toInt())
        val rowCount = visibleRows.last - visibleRows.first + 1
        if (rowCount <= 0) return null

        val gridWidth = cols * cellWidth
        val gridHeight = rowCount * cellHeight
        if (!gridWidth.isFinite() || !gridHeight.isFinite() || gridWidth <= 0f || gridHeight <= 0f) return null

        val scale = min(1f, min(insetWidth / gridWidth, insetHeight / gridHeight))
        if (!scale.isFinite() || scale <= 0f) return null

        val renderedWidth = gridWidth * scale
        // Center leftover horizontal slack for fitted grids; keep wider passive desktop grids leading-anchored.
        val originX = if (gridWidth <= insetWidth && renderedWidth <= insetWidth) {
            horizontalInset + (insetWidth - renderedWidth) / 2f
        } else {
            horizontalInset
        }
        return TerminalRenderTransform(
            scale = scale,
            originX = originX,
            originY = verticalInset,
            visibleRows = visibleRows,
        )
    }

    fun colAt(
        touchX: Float,
        originX: Float,
        scale: Float,
        cellWidth: Float,
        cols: Int,
    ): Float {
        if (cols <= 0 || !scale.isFinite() || scale <= 0f || !cellWidth.isFinite() || cellWidth <= 0f) return 0f
        return ((touchX - originX) / (scale * cellWidth)).coerceIn(0f, cols - 0.01f)
    }

    fun rowAt(
        touchY: Float,
        originY: Float,
        scale: Float,
        cellHeight: Float,
        visibleRows: IntRange,
    ): Float {
        if (visibleRows.isEmpty() || !scale.isFinite() || scale <= 0f || !cellHeight.isFinite() || cellHeight <= 0f) {
            return 0f
        }
        return (visibleRows.first + (touchY - originY) / (scale * cellHeight))
            .coerceIn(visibleRows.first.toFloat(), visibleRows.last + 0.99f)
    }
}
