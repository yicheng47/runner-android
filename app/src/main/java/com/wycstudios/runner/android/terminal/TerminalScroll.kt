package com.wycstudios.runner.android.terminal

import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class TerminalScrollDestination {
    LocalHistory,
    MouseWheel,
    AlternateCursorKeys,
}

internal data class TerminalScrollContext(
    val destination: TerminalScrollDestination,
    val interactive: Boolean,
    val cols: Int,
    val rows: Int,
    val cellWidth: Int,
    val cellHeight: Int,
    val alternateScreen: Boolean,
    val alternateScroll: Boolean,
    val mouseModeMask: Int,
    val resetGeneration: Long,
    val lockedCol: Float,
    val lockedRow: Float,
    val upSequence: ByteArray? = null,
    val downSequence: ByteArray? = null,
) {
    fun matchesEnvironment(other: TerminalScrollContext): Boolean =
        destination == other.destination &&
            interactive == other.interactive &&
            cols == other.cols &&
            rows == other.rows &&
            cellWidth == other.cellWidth &&
            cellHeight == other.cellHeight &&
            alternateScreen == other.alternateScreen &&
            alternateScroll == other.alternateScroll &&
            mouseModeMask == other.mouseModeMask &&
            resetGeneration == other.resetGeneration &&
            bytesEqual(upSequence, other.upSequence) &&
            bytesEqual(downSequence, other.downSequence)

    fun encodeSteps(up: Boolean, steps: Int): ByteArray {
        if (steps <= 0) return byteArrayOf()
        val unit = if (up) upSequence else downSequence
        if (unit == null || unit.isEmpty()) return byteArrayOf()
        if (steps == 1) return unit.copyOf()
        val out = ByteArray(unit.size * steps)
        for (i in 0 until steps) {
            System.arraycopy(unit, 0, out, i * unit.size, unit.size)
        }
        return out
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TerminalScrollContext) return false
        return matchesEnvironment(other) &&
            lockedCol == other.lockedCol &&
            lockedRow == other.lockedRow
    }

    override fun hashCode(): Int {
        var result = destination.hashCode()
        result = 31 * result + interactive.hashCode()
        result = 31 * result + cols
        result = 31 * result + rows
        result = 31 * result + cellWidth
        result = 31 * result + cellHeight
        result = 31 * result + alternateScreen.hashCode()
        result = 31 * result + alternateScroll.hashCode()
        result = 31 * result + mouseModeMask
        result = 31 * result + resetGeneration.hashCode()
        result = 31 * result + lockedCol.hashCode()
        result = 31 * result + lockedRow.hashCode()
        result = 31 * result + (upSequence?.contentHashCode() ?: 0)
        result = 31 * result + (downSequence?.contentHashCode() ?: 0)
        return result
    }

    private companion object {
        fun bytesEqual(a: ByteArray?, b: ByteArray?): Boolean = when {
            a === b -> true
            a == null || b == null -> false
            else -> a.contentEquals(b)
        }
    }
}

internal interface TerminalScrollFlingDriver {
    val isFinished: Boolean
    val currentY: Int
    fun fling(velocityY: Int)
    fun computeScrollOffset(nowMs: Long): Boolean
    fun forceFinished()
}

internal fun coastFadeFactor(
    prevElapsedMs: Long,
    currElapsedMs: Long,
    maxDurationMs: Long = TerminalScrollGestureMachine.COAST_MAX_DURATION_MS,
    fadeDurationMs: Long = TerminalScrollGestureMachine.COAST_FADE_DURATION_MS,
): Float {
    val start = prevElapsedMs.coerceAtLeast(0L)
    val end = currElapsedMs.coerceAtLeast(start)
    if (start >= maxDurationMs) return 0f
    val fadeStart = (maxDurationMs - fadeDurationMs).coerceAtLeast(0L)
    if (end == start) {
        return when {
            start <= fadeStart -> 1f
            fadeDurationMs <= 0L -> 0f
            else -> ((maxDurationMs - start).toFloat() / fadeDurationMs.toFloat()).coerceIn(0f, 1f)
        }
    }
    val span = (end - start).toFloat()
    val fullLen = (minOf(end, fadeStart) - start).coerceAtLeast(0L).toFloat()
    val fadeA = maxOf(start, fadeStart)
    val fadeB = minOf(end, maxDurationMs)
    val fadeLen = (fadeB - fadeA).coerceAtLeast(0L).toFloat()
    val fadeAvg = if (fadeLen > 0f && fadeDurationMs > 0L) {
        ((maxDurationMs - fadeA) + (maxDurationMs - fadeB)).toFloat() / (2f * fadeDurationMs.toFloat())
    } else {
        0f
    }
    return ((fullLen + fadeLen * fadeAvg) / span).coerceIn(0f, 1f)
}

internal class TerminalScrollGestureMachine(
    private val flingDriver: TerminalScrollFlingDriver,
    private val minFlingVelocityPxPerSec: Float,
    private val resolveContext: (col: Float, row: Float) -> TerminalScrollContext?,
    private val currentCancelToken: () -> Long,
    private val onLocalScroll: (deltaLines: Int) -> Unit,
    private val onRemoteScroll: (context: TerminalScrollContext, up: Boolean, steps: Int) -> Unit,
    private val onDiscardPendingRemote: () -> Unit,
    private val onScheduleNextFrame: () -> Unit,
) {
    private var downCol = 0f
    private var downRow = 0f
    private var hasDownPosition = false
    private var pointerDown = false
    private var gestureCancelled = false
    private var activeContext: TerminalScrollContext? = null
    private var activeCancelToken = -1L
    private var remainder = 0f
    private var activeDirection = 0
    private var lastWheelStepTimeMs = NO_TIME
    private var lastWheelStepDirection = 0
    private var coasting = false
    private var coastStartMs = NO_TIME
    private var coastLastTickMs = NO_TIME
    private var coastLastScrollerY = 0
    private var coastStepsSent = 0
    private var coastMaxSteps = 0
    private var caughtMomentumOnDown = false
    private var multiTouchCancelled = false
    private var discreteWheelRemainder = 0f
    private var discreteWheelDirection = 0
    private var discreteWheelContext: TerminalScrollContext? = null
    private var discreteWheelCancelToken = -1L

    val isCoasting: Boolean
        get() = coasting || !flingDriver.isFinished

    val hasActiveGesture: Boolean
        get() = activeContext != null || isCoasting

    fun shouldSuppressTapOrSelection(): Boolean = caughtMomentumOnDown || multiTouchCancelled

    fun onTouchDown(col: Float, row: Float): Boolean {
        pointerDown = true
        gestureCancelled = false
        multiTouchCancelled = false
        val wasMoving = isCoasting
        if (wasMoving) {
            flingDriver.forceFinished()
            coasting = false
            onDiscardPendingRemote()
        }
        clearMotionState()
        clearDiscreteWheelState()
        downCol = col
        downRow = row
        hasDownPosition = true
        caughtMomentumOnDown = wasMoving
        activeCancelToken = currentCancelToken()
        val initialContext = resolveContext(col, row)
        if (initialContext == null) {
            gestureCancelled = true
        } else {
            activeContext = initialContext
        }
        return wasMoving
    }

    fun onMultiTouchCancel() {
        multiTouchCancelled = true
        gestureCancelled = true
        cancel(discardPendingRemote = true)
    }

    fun onTouchUpOrCancel(isCancel: Boolean) {
        if (isCancel) {
            cancel(discardPendingRemote = true)
        } else if (!coasting && flingDriver.isFinished) {
            clearMotionState()
        }
        pointerDown = false
        gestureCancelled = false
        hasDownPosition = false
        caughtMomentumOnDown = false
        multiTouchCancelled = false
    }

    fun onDrag(
        distanceY: Float,
        fallbackCol: Float,
        fallbackRow: Float,
        scaledCellHeight: Float,
        eventTimeMs: Long,
    ) {
        if (gestureCancelled || multiTouchCancelled) return
        if (!scaledCellHeight.isFinite() || scaledCellHeight <= 0f || !distanceY.isFinite() || distanceY == 0f) return

        val ctx = activeContext
        val locked = if (ctx == null) {
            val initCol = if (hasDownPosition) downCol else fallbackCol
            val initRow = if (hasDownPosition) downRow else fallbackRow
            val resolved = resolveContext(initCol, initRow) ?: return
            activeContext = resolved
            activeCancelToken = currentCancelToken()
            resolved
        } else {
            if (!validateLockedContext(ctx)) {
                cancel(discardPendingRemote = true)
                return
            }
            ctx
        }

        val deltaRows = distanceY / scaledCellHeight
        val direction = if (deltaRows < 0f) -1 else 1
        if ((activeDirection != 0 && direction != activeDirection) || (remainder != 0f && remainder * deltaRows < 0f)) {
            remainder = 0f
            if (locked.destination != TerminalScrollDestination.LocalHistory) {
                onDiscardPendingRemote()
            }
            lastWheelStepTimeMs = NO_TIME
            lastWheelStepDirection = 0
        }
        activeDirection = direction

        remainder += deltaRows
        val steps = remainder.toInt()
        if (steps == 0) return
        remainder -= steps

        when (locked.destination) {
            TerminalScrollDestination.LocalHistory -> onLocalScroll(steps)
            TerminalScrollDestination.MouseWheel,
            TerminalScrollDestination.AlternateCursorKeys,
            -> {
                lastWheelStepTimeMs = eventTimeMs
                lastWheelStepDirection = if (steps < 0) -1 else 1
                onRemoteScroll(locked, steps < 0, abs(steps))
            }
        }
    }

    fun onFling(
        velocityY: Float,
        fallbackCol: Float,
        fallbackRow: Float,
        scaledCellHeight: Float,
        visibleRowCount: Int,
        eventTimeMs: Long,
        coastNowMs: Long,
    ): Boolean {
        if (gestureCancelled || multiTouchCancelled) return false
        if (!velocityY.isFinite() || !scaledCellHeight.isFinite() || scaledCellHeight <= 0f || visibleRowCount <= 0) {
            return false
        }
        if (abs(velocityY) < minFlingVelocityPxPerSec) return false

        val existing = activeContext
        val locked = if (existing != null) {
            if (!validateLockedContext(existing)) {
                cancel(discardPendingRemote = true)
                return false
            }
            existing
        } else {
            val initCol = if (hasDownPosition) downCol else fallbackCol
            val initRow = if (hasDownPosition) downRow else fallbackRow
            val resolved = resolveContext(initCol, initRow) ?: return false
            activeContext = resolved
            activeCancelToken = currentCancelToken()
            resolved
        }

        val scrollVelocity = -velocityY
        val flingDir = if (scrollVelocity < 0f) -1 else 1

        return when (locked.destination) {
            TerminalScrollDestination.AlternateCursorKeys -> false
            TerminalScrollDestination.LocalHistory -> {
                startCoast(
                    scrollVelocity = scrollVelocity,
                    coastNowMs = coastNowMs,
                    maxSteps = Int.MAX_VALUE,
                )
                true
            }
            TerminalScrollDestination.MouseWheel -> {
                if (lastWheelStepTimeMs == NO_TIME) return false
                if (eventTimeMs - lastWheelStepTimeMs >= HELD_RELEASE_THRESHOLD_MS) return false
                if (lastWheelStepDirection != 0 && flingDir != lastWheelStepDirection) return false
                val maxSteps = (visibleRowCount * COAST_MAX_VIEWPORTS).coerceAtLeast(1)
                startCoast(
                    scrollVelocity = scrollVelocity,
                    coastNowMs = coastNowMs,
                    maxSteps = maxSteps,
                )
                true
            }
        }
    }

    fun onCoastTick(nowMs: Long, scaledCellHeight: Float) {
        if (!coasting) return
        val locked = activeContext ?: run {
            cancel(discardPendingRemote = true)
            return
        }
        if (!validateLockedContext(locked)) {
            cancel(discardPendingRemote = true)
            return
        }
        if (!scaledCellHeight.isFinite() || scaledCellHeight <= 0f) {
            cancel(discardPendingRemote = true)
            return
        }

        val stillRunning = flingDriver.computeScrollOffset(nowMs)
        val currY = flingDriver.currentY
        val rawDeltaPx = (currY - coastLastScrollerY).toFloat()
        coastLastScrollerY = currY

        when (locked.destination) {
            TerminalScrollDestination.LocalHistory -> {
                if (rawDeltaPx != 0f) {
                    remainder += rawDeltaPx / scaledCellHeight
                    val delta = remainder.toInt()
                    if (delta != 0) {
                        remainder -= delta
                        onLocalScroll(delta)
                    }
                }
                if (stillRunning) {
                    onScheduleNextFrame()
                } else {
                    finishCoast()
                }
            }
            TerminalScrollDestination.MouseWheel -> {
                val prevElapsed = (coastLastTickMs - coastStartMs).coerceAtLeast(0L)
                val currElapsed = (nowMs - coastStartMs).coerceAtLeast(prevElapsed)
                coastLastTickMs = nowMs

                val factor = coastFadeFactor(prevElapsed, currElapsed)
                val effectivePx = rawDeltaPx * factor
                if (effectivePx != 0f) {
                    remainder += effectivePx / scaledCellHeight
                    val rawSteps = remainder.toInt()
                    if (rawSteps != 0) {
                        remainder -= rawSteps
                        val remainingBudget = (coastMaxSteps - coastStepsSent).coerceAtLeast(0)
                        val clamped = minOf(abs(rawSteps), remainingBudget)
                        if (clamped > 0) {
                            coastStepsSent += clamped
                            onRemoteScroll(locked, rawSteps < 0, clamped)
                        }
                    }
                }

                if (!stillRunning || currElapsed >= COAST_MAX_DURATION_MS || coastStepsSent >= coastMaxSteps) {
                    finishCoast()
                } else {
                    onScheduleNextFrame()
                }
            }
            TerminalScrollDestination.AlternateCursorKeys -> finishCoast()
        }
    }

    fun onDiscreteWheel(
        distanceY: Float,
        col: Float,
        row: Float,
        scaledCellHeight: Float,
    ) {
        if (!scaledCellHeight.isFinite() || scaledCellHeight <= 0f || !distanceY.isFinite() || distanceY == 0f) return
        if (coasting || !flingDriver.isFinished) {
            cancel(discardPendingRemote = false)
        }
        val ctx = resolveContext(col, row) ?: run {
            clearDiscreteWheelState()
            return
        }
        val cancelToken = currentCancelToken()
        val prevCtx = discreteWheelContext
        if (prevCtx == null ||
            discreteWheelCancelToken != cancelToken ||
            !prevCtx.matchesEnvironment(ctx)
        ) {
            discreteWheelRemainder = 0f
            discreteWheelDirection = 0
            discreteWheelContext = ctx
            discreteWheelCancelToken = cancelToken
        }

        val deltaRows = distanceY / scaledCellHeight
        val direction = if (deltaRows < 0f) -1 else 1
        if ((discreteWheelDirection != 0 && direction != discreteWheelDirection) ||
            (discreteWheelRemainder != 0f && discreteWheelRemainder * deltaRows < 0f)
        ) {
            discreteWheelRemainder = 0f
            if (ctx.destination != TerminalScrollDestination.LocalHistory) {
                onDiscardPendingRemote()
            }
        }
        discreteWheelDirection = direction

        discreteWheelRemainder += deltaRows
        val steps = discreteWheelRemainder.toInt()
        if (steps == 0) return
        discreteWheelRemainder -= steps

        when (ctx.destination) {
            TerminalScrollDestination.LocalHistory -> onLocalScroll(steps)
            TerminalScrollDestination.MouseWheel,
            TerminalScrollDestination.AlternateCursorKeys,
            -> onRemoteScroll(ctx, steps < 0, abs(steps))
        }
    }

    fun onControllerCancelled(cancelToken: Long) {
        if (discreteWheelContext != null && discreteWheelCancelToken < cancelToken) {
            clearDiscreteWheelState()
        }
        if ((pointerDown || activeContext != null || coasting || !flingDriver.isFinished) &&
            activeCancelToken < cancelToken
        ) {
            cancel(discardPendingRemote = false)
        }
    }

    fun cancel(discardPendingRemote: Boolean = true) {
        if (pointerDown) gestureCancelled = true
        flingDriver.forceFinished()
        coasting = false
        clearMotionState()
        clearDiscreteWheelState()
        if (discardPendingRemote) {
            onDiscardPendingRemote()
        }
    }

    private fun startCoast(scrollVelocity: Float, coastNowMs: Long, maxSteps: Int) {
        coasting = true
        coastStartMs = coastNowMs
        coastLastTickMs = coastNowMs
        coastLastScrollerY = 0
        coastStepsSent = 0
        coastMaxSteps = maxSteps
        flingDriver.fling(scrollVelocity.roundToInt())
        onScheduleNextFrame()
    }

    private fun finishCoast() {
        flingDriver.forceFinished()
        coasting = false
        clearMotionState()
    }

    private fun validateLockedContext(locked: TerminalScrollContext): Boolean {
        if (currentCancelToken() != activeCancelToken) return false
        val current = resolveContext(locked.lockedCol, locked.lockedRow) ?: return false
        return locked.matchesEnvironment(current)
    }

    private fun clearMotionState() {
        activeContext = null
        activeCancelToken = -1L
        remainder = 0f
        activeDirection = 0
        lastWheelStepTimeMs = NO_TIME
        lastWheelStepDirection = 0
        coastStartMs = NO_TIME
        coastLastTickMs = NO_TIME
        coastLastScrollerY = 0
        coastStepsSent = 0
        coastMaxSteps = 0
    }

    private fun clearDiscreteWheelState() {
        discreteWheelRemainder = 0f
        discreteWheelDirection = 0
        discreteWheelContext = null
        discreteWheelCancelToken = -1L
    }

    companion object {
        const val COAST_MAX_DURATION_MS: Long = 600L
        const val COAST_FADE_DURATION_MS: Long = 160L
        const val COAST_MAX_VIEWPORTS: Int = 2
        const val HELD_RELEASE_THRESHOLD_MS: Long = 80L
        private const val NO_TIME: Long = Long.MIN_VALUE
    }
}
