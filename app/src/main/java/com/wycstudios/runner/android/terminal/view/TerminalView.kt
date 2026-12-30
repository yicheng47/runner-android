package com.wycstudios.runner.android.terminal.view

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RenderNode
import android.graphics.Typeface
import android.net.Uri
import android.os.SystemClock
import android.view.ActionMode
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import androidx.core.content.getSystemService
import androidx.core.graphics.withTranslation
import com.wycstudios.runner.android.services.photos.PhotoInput
import com.wycstudios.runner.android.stores.AppPreferences
import com.wycstudios.runner.android.terminal.TerminalController
import com.wycstudios.runner.android.terminal.TerminalKey
import com.wycstudios.runner.android.terminal.TerminalScrollFlingDriver
import com.wycstudios.runner.android.terminal.TerminalScrollGestureMachine
import com.wycstudios.runner.android.ui.components.extractImageInputsFromClipboard
import com.wycstudios.runner.android.ui.theme.RunnerThemeSpec
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class TerminalCanvasTapAction {
    DismissSelection,
    OpenLink,
    SendMouseClick,
    None,
}

internal fun resolveTerminalCanvasTap(
    hasSelectionActions: Boolean,
    hasEligibleLink: Boolean,
    interactive: Boolean,
    capturesMouse: Boolean,
): TerminalCanvasTapAction = when {
    hasSelectionActions -> TerminalCanvasTapAction.DismissSelection
    hasEligibleLink -> TerminalCanvasTapAction.OpenLink
    interactive && capturesMouse -> TerminalCanvasTapAction.SendMouseClick
    else -> TerminalCanvasTapAction.None
}

// Constructed by AndroidView with its retained session, never inflated from XML.
@SuppressLint("ViewConstructor")
internal class TerminalView(context: Context, private val controller: TerminalController) : View(context) {
    private val engine = controller.engine
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val horizontalInset = TerminalViewportLayout.horizontalInsetPx(resources.displayMetrics.density)
    private val verticalInset = TerminalViewportLayout.verticalInsetPx(resources.displayMetrics.density)
    private var cellWidth = 1f
    private var cellHeight = 1f
    private var baseline = 0f
    private var scale = 1f
    private var originX = horizontalInset
    private var originY = verticalInset
    private var visibleRows = IntRange.EMPTY
    private var cols = 0
    private var rows = arrayOfNulls<TerminalRow>(0)
    private var nodes = emptyArray<RenderNode>()
    private var header = intArrayOf()
    private var force = true
    private var pending = true
    private var prefs: AppPreferences? = null
    private lateinit var theme: RunnerThemeSpec
    private val bundled by lazy {
        listOf("Regular", "Bold", "Italic", "BoldItalic").map {
            Typeface.createFromAsset(context.assets, "fonts/JetBrainsMonoNerdFontMono-$it.ttf")
        }
    }
    private lateinit var faces: List<Typeface>
    private var selection: IntRange? = null
        set(value) {
            field = value
            if (value != null) scrollGesture.cancel(discardPendingRemote = true)
            invalidate()
        }
    private var anchor = 0
    private var actions: ActionMode? = null
    private var ignorePointersUntilUp = false
    private val flingDriver = object : TerminalScrollFlingDriver {
        private val scroller = OverScroller(context)
        override val isFinished: Boolean get() = scroller.isFinished
        override val currentY: Int get() = scroller.currY
        override fun fling(velocityY: Int) {
            scroller.forceFinished(true)
            scroller.fling(0, 0, 0, velocityY, 0, 0, Int.MIN_VALUE, Int.MAX_VALUE)
        }
        override fun computeScrollOffset(nowMs: Long): Boolean = scroller.computeScrollOffset()
        override fun forceFinished() = scroller.forceFinished(true)
    }
    private val scrollGesture = TerminalScrollGestureMachine(
        flingDriver = flingDriver,
        minFlingVelocityPxPerSec = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat(),
        resolveContext = { col, row -> controller.resolveScrollContext(col, row) },
        currentCancelToken = { controller.scrollCancellation.value },
        onLocalScroll = { delta ->
            engine.scroll(delta)
            refresh()
        },
        onRemoteScroll = { ctx, up, steps -> controller.enqueueScroll(ctx, up, steps) },
        onDiscardPendingRemote = { controller.discardPendingWheel() },
        onScheduleNextFrame = { postInvalidateOnAnimation() },
    )
    private var activeInput: TerminalInput? = null
    var live = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) activeInput = null
            if (isAttachedToWindow && hasFocus()) context.getSystemService<InputMethodManager>()?.restartInput(this)
        }
    var inputPaused = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                actions?.finish()
                selection = null
                scrollGesture.cancel(discardPendingRemote = true)
            }
        }
    var canAttach = false
    var clipboardLabel: String = "Terminal"
    var copyLabel: String = "Copy"
    var pasteLabel: String = "Paste"
    var onText: (String, Int) -> Unit = { _, _ -> }
    var onKey: (TerminalKey, Int) -> Unit = { _, _ -> }
    var onPasteText: ((String) -> Unit)? = null
    var onPastePhotos: ((List<PhotoInput>) -> Unit)? = null
    var onCommitImage: ((Uri, () -> Unit) -> Boolean)? = null

    init {
        isFocusableInTouchMode = true
        contentDescription = "Terminal"
    }

    fun configure(next: AppPreferences, spec: RunnerThemeSpec) {
        if (prefs == next && theme == spec) return
        prefs = next
        theme = spec
        keepScreenOn = next.terminalKeepAwake
        faces = if (next.terminalFontName == AppPreferences.DEFAULT_TERMINAL_FONT) bundled
            else List(4) { Typeface.create(Typeface.MONOSPACE, it) }
        paint.typeface = faces.first()
        paint.textSize = next.terminalFontSizeSp * resources.displayMetrics.density * resources.configuration.fontScale
        cellWidth = paint.measureText("M")
        cellHeight = (paint.textSize * next.terminalLineHeight).roundToInt().toFloat()
        baseline = (cellHeight - paint.ascent() - paint.descent()) / 2f
        scrollGesture.cancel(discardPendingRemote = true)
        engine.theme(spec, next.terminalCursorStyle, next.terminalCursorBlink)
        viewport()
        force = true
        refresh()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w != oldw || h != oldh) scrollGesture.cancel(discardPendingRemote = true)
        viewport()
    }

    fun viewport() {
        if (prefs == null) return
        val grid = TerminalViewportLayout.desiredGrid(
            viewWidth = width,
            viewHeight = height,
            horizontalInset = horizontalInset,
            verticalInset = verticalInset,
            cellWidth = cellWidth,
            cellHeight = cellHeight,
        ) ?: return
        controller.viewport(grid)
        if (canAttach) controller.attach()
    }

    fun refresh() {
        pending = true
        postInvalidateOnAnimation()
    }

    private fun updateRows() {
        if (!pending) return
        if (!TerminalViewportLayout.hasValidCellMetrics(cellWidth, cellHeight)) return
        pending = false
        val frame = engine.frame(force) ?: return
        header = frame[0]!!
        if (cols != header[0] || rows.size != frame.size - 1) {
            scrollGesture.cancel(discardPendingRemote = true)
            actions?.finish()
            selection = null
            cols = header[0]
            rows = arrayOfNulls(frame.size - 1)
            nodes = Array(rows.size) { RenderNode("Terminal row") }
        }
        for (y in rows.indices) {
            val data = frame[y + 1] ?: continue
            val row = TerminalRow(data, cols)
            rows[y] = row
            val node = nodes[y]
            node.setPosition(0, 0, (cols * cellWidth).toInt() + 1, cellHeight.toInt())
            drawRow(node.beginRecording(), row)
            node.endRecording()
        }
        force = false
    }

    private fun drawRow(canvas: Canvas, row: TerminalRow) {
        for (x in 0 until cols) {
            val bg = row.background(x)
            if (bg != header[1]) {
                paint.color = bg
                canvas.drawRect(x * cellWidth, 0f, (x + 1) * cellWidth, cellHeight, paint)
            }
        }
        for (x in 0 until cols) drawGlyph(canvas, row, x, row.foreground(x))
    }

    private fun drawGlyph(canvas: Canvas, row: TerminalRow, x: Int, color: Int) {
        val flags = row.flags(x)
        if (flags and 32 != 0 || row.width(x) >= 2) return
        val text = row.glyphs[x]
        if (text == " " && flags and 0x740 == 0) return
        paint.typeface = faces[flags and 3]
        paint.isStrikeThruText = flags and 64 != 0
        paint.isUnderlineText = flags and 0x700 != 0
        paint.color = color
        if (flags and 4 != 0) paint.alpha = 145
        val span = if (row.width(x) == 1) 2 else 1
        val left = x * cellWidth
        val available = cellWidth * span
        paint.textScaleX = min(1f, available / paint.measureText(text).coerceAtLeast(1f))
        canvas.drawText(text, left, baseline, paint)
        paint.textScaleX = 1f
    }

    override fun onDraw(canvas: Canvas) {
        updateRows()
        if (rows.isEmpty()) return
        // AndroidView can share its Canvas clip with the Compose header.
        paint.color = header[1]
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        val transform = TerminalViewportLayout.renderTransform(
            viewWidth = width,
            viewHeight = height,
            horizontalInset = horizontalInset,
            verticalInset = verticalInset,
            cols = cols,
            totalRows = rows.size,
            cursorRow = header[3],
            cellWidth = cellWidth,
            cellHeight = cellHeight,
        ) ?: return
        if (scrollGesture.hasActiveGesture && (visibleRows != transform.visibleRows || scale != transform.scale)) {
            scrollGesture.cancel(discardPendingRemote = true)
        }
        visibleRows = transform.visibleRows
        scale = transform.scale
        originX = transform.originX
        originY = transform.originY
        canvas.withTranslation(x = originX, y = originY) {
            canvas.scale(scale, scale)
            for (y in visibleRows) {
                val row = rows[y] ?: continue
                canvas.withTranslation(y = (y - visibleRows.first) * cellHeight) {
                    if (canvas.isHardwareAccelerated && nodes[y].hasDisplayList()) canvas.drawRenderNode(nodes[y])
                    else drawRow(canvas, row)
                    selection?.let { range ->
                        val start = (range.first - y * cols).coerceAtLeast(0)
                        val end = (range.last - y * cols + 1).coerceAtMost(cols)
                        if (end > start) {
                            paint.color = theme.terminal.selection.toInt()
                            paint.alpha = 190
                            canvas.drawRect(start * cellWidth, 0f, end * cellWidth, cellHeight, paint)
                            for (x in start until end) drawGlyph(canvas, row, x, theme.terminal.foreground.toInt())
                        }
                    }
                    if (header[3] == y && header[2] in 0 until cols) drawCursor(canvas, row, header[2])
                }
            }
        }
    }

    private fun drawCursor(canvas: Canvas, row: TerminalRow, x: Int) {
        if (header[5] != 0) {
            val now = SystemClock.uptimeMillis()
            postInvalidateDelayed(550 - now % 550)
            if (now / 550 % 2 == 1L) return
        }
        val left = x * cellWidth
        val right = left + cellWidth * if (row.width(x) == 1) 2 else 1
        val edge = resources.displayMetrics.density * 1.5f
        paint.color = header[6]
        when (header[4]) {
            0 -> canvas.drawRect(left, 0f, left + edge, cellHeight, paint)
            2 -> canvas.drawRect(left, cellHeight - edge, right, cellHeight, paint)
            3 -> {
                paint.style = Paint.Style.STROKE
                canvas.drawRect(left, 0f, right, cellHeight, paint)
                paint.style = Paint.Style.FILL
            }
            else -> {
                canvas.drawRect(left, 0f, right, cellHeight, paint)
                drawGlyph(canvas, row, x, theme.terminal.cursorAccent.toInt())
            }
        }
    }

    fun keyboard(show: Boolean) {
        val ime = context.getSystemService<InputMethodManager>() ?: return
        if (show && live) {
            if (!hasFocus()) requestFocus()
            if (!ime.isActive(this)) ime.restartInput(this)
            ime.showSoftInput(this, 0)
        } else {
            ime.hideSoftInputFromWindow(windowToken, 0)
        }
    }

    fun flushComposing() {
        activeInput?.flushComposing()
    }

    fun clearComposing() {
        activeInput?.clearComposing()
    }

    override fun onCheckIsTextEditor() = live

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        if (!live) {
            activeInput = null
            return null
        }
        return TerminalInput(
            view = this,
            info = outAttrs,
            text = onText,
            key = onKey,
            isPaused = { inputPaused },
            onCommitImage = onCommitImage,
        ).also { activeInput = it }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (inputPaused) return true
        if (live) {
            if (keyCode == KeyEvent.KEYCODE_PASTE) {
                val clipboard = context.getSystemService<ClipboardManager>()
                val images = extractImageInputsFromClipboard(context, clipboard)
                if (images.isNotEmpty()) {
                    onPastePhotos?.invoke(images)
                    return true
                }
                clipboard?.readText(context)?.takeIf { it.isNotEmpty() }?.let {
                    val customPaste = onPasteText
                    if (customPaste != null) {
                        customPaste(it)
                    } else {
                        activeInput?.flushComposing()
                        controller.send(engine.paste(it))
                    }
                    return true
                }
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_DEL && activeInput?.hasComposingText == true) {
                activeInput?.deleteSurroundingTextInCodePoints(1, 0)
                return true
            }
            val key = event.terminalKey()
            if (key != null) {
                activeInput?.flushComposing()
                onKey(key, event.terminalMods())
                return true
            }
            val cp = event.getUnicodeChar(event.metaState and (KeyEvent.META_SHIFT_ON or KeyEvent.META_CAPS_LOCK_ON))
            if (cp >= 32) {
                activeInput?.flushComposing()
                onText(String(Character.toChars(cp)), event.terminalMods())
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun MotionEvent.col() = TerminalViewportLayout.colAt(x, originX, scale, cellWidth, cols)
    private fun MotionEvent.row() = TerminalViewportLayout.rowAt(y, originY, scale, cellHeight, visibleRows)
    private fun MotionEvent.cell() = row().toInt() * cols + col().toInt()

    fun onControllerScrollCancelled(cancelToken: Long) {
        scrollGesture.onControllerCancelled(cancelToken)
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (scrollGesture.shouldSuppressTapOrSelection()) return true
            val x = e.col().toInt()
            val y = e.row().toInt()
            val uri = if (actions == null) {
                (engine.link(x, y) ?: rows.linkAt(x, y))?.let(Uri::parse)
                    ?.takeIf { it.scheme?.lowercase() in setOf("https", "http") && !it.host.isNullOrEmpty() }
            } else {
                null
            }
            return when (
                resolveTerminalCanvasTap(
                    hasSelectionActions = actions != null,
                    hasEligibleLink = uri != null,
                    interactive = controller.interactive,
                    capturesMouse = engine.capturesMouse(),
                )
            ) {
                TerminalCanvasTapAction.DismissSelection -> {
                    actions?.finish()
                    true
                }
                TerminalCanvasTapAction.OpenLink -> {
                    if (uri != null) runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    true
                }
                TerminalCanvasTapAction.SendMouseClick -> {
                    controller.send(engine.click(e.col(), e.row()))
                    this@TerminalView.performClick()
                }
                TerminalCanvasTapAction.None -> this@TerminalView.performClick()
            }
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (selection != null) return true
            scrollGesture.onDrag(
                distanceY = distanceY,
                fallbackCol = e1?.col() ?: e2.col(),
                fallbackRow = e1?.row() ?: e2.row(),
                scaledCellHeight = scale * cellHeight,
                eventTimeMs = e2.eventTime,
            )
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (selection != null) return false
            val visibleCount = if (visibleRows.isEmpty()) 0 else visibleRows.last - visibleRows.first + 1
            return scrollGesture.onFling(
                velocityY = velocityY,
                fallbackCol = e1?.col() ?: e2.col(),
                fallbackRow = e1?.row() ?: e2.row(),
                scaledCellHeight = scale * cellHeight,
                visibleRowCount = visibleCount,
                eventTimeMs = e2.eventTime,
                coastNowMs = SystemClock.uptimeMillis(),
            )
        }

        override fun onLongPress(e: MotionEvent) {
            if (scrollGesture.shouldSuppressTapOrSelection()) return
            scrollGesture.cancel(discardPendingRemote = true)
            val y = e.row().toInt()
            val row = rows[y] ?: return
            val x = e.col().toInt()
            var first = x
            var last = x
            while (first > 0 && row.glyphs[first - 1] != " ") first--
            while (last + 1 < cols && row.glyphs[last + 1] != " ") last++
            anchor = y * cols + first
            selection = anchor..(y * cols + last)
        }
    })

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    // GestureDetector calls performClick only for taps, after link and selection handling.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (inputPaused) return true
        if (cols == 0 || rows.isEmpty() || visibleRows.isEmpty() || scale <= 0f ||
            !TerminalViewportLayout.hasValidCellMetrics(cellWidth, cellHeight)
        ) return false
        if (selection != null && actions == null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val end = event.cell()
                    selection = minOf(anchor, end)..maxOf(anchor, end)
                }
                MotionEvent.ACTION_UP -> {
                    actions = startActionMode(selectionActions, ActionMode.TYPE_FLOATING)
                    if (actions == null) selection = null
                }
                MotionEvent.ACTION_CANCEL -> selection = null
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                ignorePointersUntilUp = false
                scrollGesture.onTouchDown(event.col(), event.row())
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!ignorePointersUntilUp) {
                    ignorePointersUntilUp = true
                    scrollGesture.onMultiTouchCancel()
                    val cancelEvent = MotionEvent.obtain(event)
                    cancelEvent.action = MotionEvent.ACTION_CANCEL
                    gestures.onTouchEvent(cancelEvent)
                    cancelEvent.recycle()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (ignorePointersUntilUp) {
                    ignorePointersUntilUp = false
                    scrollGesture.onTouchUpOrCancel(isCancel = true)
                    return true
                }
                val handled = gestures.onTouchEvent(event)
                scrollGesture.onTouchUpOrCancel(isCancel = false)
                return handled
            }
            MotionEvent.ACTION_CANCEL -> {
                ignorePointersUntilUp = false
                scrollGesture.onTouchUpOrCancel(isCancel = true)
                return gestures.onTouchEvent(event)
            }
            else -> {
                if (event.pointerCount > 1 && !ignorePointersUntilUp) {
                    ignorePointersUntilUp = true
                    scrollGesture.onMultiTouchCancel()
                    val cancelEvent = MotionEvent.obtain(event)
                    cancelEvent.action = MotionEvent.ACTION_CANCEL
                    gestures.onTouchEvent(cancelEvent)
                    cancelEvent.recycle()
                    return true
                }
                if (ignorePointersUntilUp) return true
            }
        }
        return gestures.onTouchEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (inputPaused) return true
        if (event.action == MotionEvent.ACTION_SCROLL && rows.isNotEmpty()) {
            if (selection != null) return true
            scrollGesture.onDiscreteWheel(
                distanceY = -event.getAxisValue(MotionEvent.AXIS_VSCROLL) * cellHeight * scale,
                col = event.col(),
                row = event.row(),
                scaledCellHeight = scale * cellHeight,
            )
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) scrollGesture.cancel(discardPendingRemote = true)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) scrollGesture.cancel(discardPendingRemote = true)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) scrollGesture.cancel(discardPendingRemote = true)
    }

    override fun onDetachedFromWindow() {
        actions?.finish()
        scrollGesture.cancel(discardPendingRemote = true)
        super.onDetachedFromWindow()
    }

    override fun computeScroll() {
        scrollGesture.onCoastTick(SystemClock.uptimeMillis(), scale * cellHeight)
    }

    private val selectionActions = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.add(0, 1, 0, copyLabel)
            if (controller.interactive) menu.add(0, 2, 1, pasteLabel)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val clipboard = context.getSystemService<ClipboardManager>() ?: return false
            if (item.itemId == 1) {
                selection?.let { range ->
                    clipboard.setPrimaryClip(ClipData.newPlainText(clipboardLabel, rows.selectedText(cols, range)))
                }
            } else if (!inputPaused) {
                val images = extractImageInputsFromClipboard(context, clipboard)
                if (images.isNotEmpty()) {
                    onPastePhotos?.invoke(images)
                } else {
                    clipboard.readText(context)?.takeIf { it.isNotEmpty() }?.let { text ->
                        val customPaste = onPasteText
                        if (customPaste != null) {
                            customPaste(text)
                        } else {
                            controller.send(engine.paste(text))
                        }
                    }
                }
            }
            mode.finish()
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            selection = null
            actions = null
        }
    }
}
