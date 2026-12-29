package com.wycstudios.runner.android.terminal

import com.wycstudios.runner.android.models.companion.ControlMode
import com.wycstudios.runner.android.models.companion.Controller
import com.wycstudios.runner.android.models.companion.TERMINAL_CHUNK_SIZE
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.connection.OutboundWriteStatus
import com.wycstudios.runner.android.services.connection.monotonicTimeMs
import com.wycstudios.runner.android.stores.HostStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class TerminalController(
    private val store: HostStore,
    val session: String,
    private val scope: CoroutineScope,
    internal val maxInFlightWheelRequests: Int = DEFAULT_MAX_IN_FLIGHT_WHEEL_REQUESTS,
    internal val maxPendingWheelSteps: Int = DEFAULT_MAX_PENDING_WHEEL_STEPS,
    internal val maxPendingWheelAgeMs: Long = DEFAULT_MAX_PENDING_WHEEL_AGE_MS,
    private val clockMs: () -> Long = ::monotonicTimeMs,
) {
    private sealed class PendingInput {
        class Discrete(
            val bytes: ByteArray,
            val draft: String?,
            val expectedConnectionId: Long,
            val inputGen: Long,
        ) : PendingInput()

        class Wheel(
            val context: TerminalScrollContext,
            val expectedConnectionId: Long,
            var up: Boolean,
            var steps: Int,
            var lastUpdatedAtMs: Long,
        ) : PendingInput()
    }

    private class InFlightWheel(
        val id: Long,
        val connectionId: Long,
        val revoked: AtomicBoolean = AtomicBoolean(false),
    )

    val engine = TerminalEngine()
    val error = MutableStateFlow<String?>(null)
    val revision = MutableStateFlow(0L)
    private val _scrollCancellation = MutableStateFlow(0L)
    val scrollCancellation: StateFlow<Long> = _scrollCancellation.asStateFlow()

    private val inputLock = Any()
    private val inputQueue = ArrayDeque<PendingInput>()
    private val inFlightWheelReplies = HashSet<InFlightWheel>()
    private val inFlightWheelWrites = HashSet<InFlightWheel>()
    private var nextWheelDispatchId = 1L
    private var discreteInFlight = false
    private var pumping = false
    private var scrollCancelGen = 0L
    private val discreteInputGen = AtomicLong(0L)
    private var wheelExpiryJob: Job? = null
    private var wheelExpiryDeadlineMs: Long = Long.MAX_VALUE

    private var grid: Grid? = null
    @Volatile private var requested = false
    @Volatile private var disposed = false

    val interactive: Boolean
        get() {
            val state = store.terminals.value[session] ?: return false
            return !disposed && state.attached && !state.snapshotInProgress &&
                state.controller == Controller.You && state.closedReason == null &&
                store.connectionState.value is HostConnectionState.Connected
        }

    internal val pendingWheelStepsCount: Int
        get() = synchronized(inputLock) {
            expireStaleWheelsLocked(clockMs())
            inputQueue.sumOf { (it as? PendingInput.Wheel)?.steps ?: 0 }
        }

    internal val inFlightWheelRequestCount: Int
        get() {
            val connId = store.activeConnectionId()
            return synchronized(inputLock) {
                inFlightWheelReplies.count { it.connectionId == connId }
            }
        }

    fun viewport(next: Grid) {
        if (disposed || next == grid) return
        grid = next
        if (requested) store.scheduleViewportResize(session, next.cols, next.rows, next.cellWidth, next.cellHeight)
    }

    fun attach() {
        val size = grid ?: return
        if (disposed || requested || store.connectionState.value !is HostConnectionState.Connected) return
        requested = true
        error.value = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            store.attachTerminal(
                sessionId = session,
                cols = size.cols,
                rows = size.rows,
                cellWidth = size.cellWidth,
                cellHeight = size.cellHeight,
                control = ControlMode.Take,
            )
                .onFailure {
                    requested = false
                    error.value = it.message
                }
                .onSuccess { store.markViewed(session) }
        }
    }

    internal fun onAttachmentRestored() {
        if (disposed) return
        requested = true
        error.value = null
    }

    internal fun onAttachmentFailed(message: String?) {
        if (disposed) return
        requested = false
        error.value = message
    }

    fun closed() {
        requested = false
        cancelScrolling(dropQueuedDiscrete = true)
    }

    suspend fun takeControl(): Result<Unit> {
        val size = grid ?: return Result.failure(IllegalStateException("Waiting for terminal size"))
        return store.takeControl(session, size.cols, size.rows, size.cellWidth, size.cellHeight)
    }

    suspend fun resume(): Result<Unit> {
        val result = store.resumeSession(session, grid?.cols ?: 80, grid?.rows ?: 24)
        if (result.isSuccess) {
            requested = false
            attach()
        }
        return result
    }

    fun resolveScrollContext(col: Float, row: Float): TerminalScrollContext? {
        if (disposed) return null
        return engine.resolveScrollContext(interactive = interactive, col = col, row = row)
    }

    fun enqueueScroll(context: TerminalScrollContext, up: Boolean, steps: Int) {
        if (disposed || steps <= 0) return
        if (context.destination == TerminalScrollDestination.LocalHistory) return
        val connId = store.activeConnectionId()
        if (connId == 0L || !interactive || !engine.matchesScrollContext(context, interactive = true)) {
            cancelScrolling(dropQueuedDiscrete = false)
            return
        }
        if (engine.snapToBottomIfScrolled()) {
            revision.update { it + 1 }
        }
        val nowMs = clockMs()
        synchronized(inputLock) {
            expireStaleWheelsLocked(nowMs)
            val clamped = steps.coerceAtMost(maxPendingWheelSteps)
            val last = inputQueue.lastOrNull()
            if (last is PendingInput.Wheel) {
                if (last.expectedConnectionId == connId &&
                    last.context.matchesEnvironment(context) &&
                    last.up == up
                ) {
                    last.steps = (last.steps + clamped).coerceAtMost(maxPendingWheelSteps)
                    last.lastUpdatedAtMs = nowMs
                } else {
                    inputQueue.removeLast()
                    inputQueue.addLast(
                        PendingInput.Wheel(
                            context = context,
                            expectedConnectionId = connId,
                            up = up,
                            steps = clamped,
                            lastUpdatedAtMs = nowMs,
                        ),
                    )
                }
            } else {
                inputQueue.addLast(
                    PendingInput.Wheel(
                        context = context,
                        expectedConnectionId = connId,
                        up = up,
                        steps = clamped,
                        lastUpdatedAtMs = nowMs,
                    ),
                )
            }
            enforceGlobalPendingWheelCapLocked()
        }
        pumpInputQueue()
    }

    fun discardPendingWheel() {
        synchronized(inputLock) {
            revokeUnwrittenWheelsLocked()
            removePendingWheelsLocked()
            cancelWheelExpiryLocked()
        }
        pumpInputQueue()
    }

    fun cancelScrolling(dropQueuedDiscrete: Boolean = false) {
        val nextGen = synchronized(inputLock) {
            revokeUnwrittenWheelsLocked()
            if (dropQueuedDiscrete) {
                discreteInputGen.incrementAndGet()
                inputQueue.clear()
            } else {
                removePendingWheelsLocked()
            }
            cancelWheelExpiryLocked()
            ++scrollCancelGen
        }
        _scrollCancellation.value = nextGen
        if (!dropQueuedDiscrete) {
            pumpInputQueue()
        }
    }

    fun send(bytes: ByteArray, draft: String? = null) {
        if (bytes.isEmpty() || !interactive) return
        val connId = store.activeConnectionId()
        if (connId == 0L) return
        engine.scroll(0)
        revision.update { it + 1 }
        val nowMs = clockMs()
        // Stop any active view-side coast without dropping valid wheel steps already queued ahead of this input.
        val nextGen = synchronized(inputLock) {
            expireStaleWheelsLocked(nowMs)
            inputQueue.addLast(PendingInput.Discrete(bytes.copyOf(), draft, connId, discreteInputGen.get()))
            ++scrollCancelGen
        }
        _scrollCancellation.value = nextGen
        pumpInputQueue()
    }

    fun dispose() {
        disposed = true
        cancelScrolling(dropQueuedDiscrete = true)
        if (requested) scope.launch(start = CoroutineStart.UNDISPATCHED) { store.detachTerminal(session) }
        engine.close()
    }

    private fun revokeUnwrittenWheelsLocked() {
        for (inFlight in inFlightWheelWrites) {
            inFlight.revoked.set(true)
        }
    }

    private fun removePendingWheelsLocked() {
        if (inputQueue.isEmpty()) return
        val kept = ArrayList<PendingInput>(inputQueue.size)
        for (item in inputQueue) {
            if (item !is PendingInput.Wheel) kept.add(item)
        }
        inputQueue.clear()
        for (item in kept) inputQueue.addLast(item)
    }

    private fun expireStaleWheelsLocked(nowMs: Long) {
        if (inputQueue.isEmpty()) return
        var changed = false
        val kept = ArrayList<PendingInput>(inputQueue.size)
        for (item in inputQueue) {
            if (item is PendingInput.Wheel && (nowMs - item.lastUpdatedAtMs) > maxPendingWheelAgeMs) {
                changed = true
                continue
            }
            kept.add(item)
        }
        if (changed) {
            inputQueue.clear()
            for (item in kept) inputQueue.addLast(item)
        }
    }

    private fun enforceGlobalPendingWheelCapLocked() {
        var totalSteps = 0
        for (item in inputQueue) {
            if (item is PendingInput.Wheel) totalSteps += item.steps
        }
        var overflow = totalSteps - maxPendingWheelSteps
        if (overflow <= 0) return
        val kept = ArrayList<PendingInput>(inputQueue.size)
        for (item in inputQueue) {
            if (overflow > 0 && item is PendingInput.Wheel) {
                if (item.steps <= overflow) {
                    overflow -= item.steps
                    continue
                } else {
                    item.steps -= overflow
                    overflow = 0
                }
            }
            kept.add(item)
        }
        inputQueue.clear()
        for (item in kept) inputQueue.addLast(item)
    }

    private fun cancelWheelExpiryLocked() {
        wheelExpiryJob?.cancel()
        wheelExpiryJob = null
        wheelExpiryDeadlineMs = Long.MAX_VALUE
    }

    private fun scheduleWheelExpiryLocked(nowMs: Long) {
        var earliestDeadline = Long.MAX_VALUE
        for (item in inputQueue) {
            if (item is PendingInput.Wheel) {
                val deadline = item.lastUpdatedAtMs + maxPendingWheelAgeMs + 1L
                if (deadline < earliestDeadline) earliestDeadline = deadline
            }
        }
        if (earliestDeadline == Long.MAX_VALUE) {
            cancelWheelExpiryLocked()
            return
        }
        if (wheelExpiryJob?.isActive == true && wheelExpiryDeadlineMs <= earliestDeadline) {
            return
        }
        wheelExpiryJob?.cancel()
        wheelExpiryDeadlineMs = earliestDeadline
        val delayMs = (earliestDeadline - nowMs).coerceAtLeast(1L)
        wheelExpiryJob = scope.launch {
            delay(delayMs)
            synchronized(inputLock) {
                wheelExpiryDeadlineMs = Long.MAX_VALUE
            }
            pumpInputQueue()
        }
    }

    private fun pumpInputQueue() {
        synchronized(inputLock) {
            if (pumping) return
            pumping = true
        }
        var active = true
        try {
            while (active) {
                val activeConnId = store.activeConnectionId()
                val nowMs = clockMs()
                var wheelTracking: InFlightWheel? = null
                val nextToDispatch: PendingInput? = synchronized(inputLock) {
                    expireStaleWheelsLocked(nowMs)
                    if (disposed || discreteInFlight) {
                        if (!disposed) scheduleWheelExpiryLocked(nowMs) else cancelWheelExpiryLocked()
                        pumping = false
                        active = false
                        return@synchronized null
                    }
                    // Prune stale in-flight counters from previous connections so reconnect never stalls.
                    inFlightWheelReplies.retainAll { it.connectionId == activeConnId && activeConnId != 0L }
                    inFlightWheelWrites.retainAll { it.connectionId == activeConnId && activeConnId != 0L }
                    val head = inputQueue.firstOrNull()
                    val picked = when (head) {
                        null -> null
                        is PendingInput.Discrete -> {
                            discreteInFlight = true
                            inputQueue.removeFirst()
                        }
                        is PendingInput.Wheel -> {
                            if (inFlightWheelReplies.size >= maxInFlightWheelRequests || inFlightWheelWrites.isNotEmpty()) {
                                null
                            } else {
                                val tracking = InFlightWheel(nextWheelDispatchId++, head.expectedConnectionId)
                                inFlightWheelReplies.add(tracking)
                                inFlightWheelWrites.add(tracking)
                                wheelTracking = tracking
                                inputQueue.removeFirst()
                            }
                        }
                    }
                    scheduleWheelExpiryLocked(nowMs)
                    if (picked == null) {
                        pumping = false
                        active = false
                    }
                    picked
                }
                if (nextToDispatch == null) return

                when (nextToDispatch) {
                    is PendingInput.Discrete -> {
                        val stillEligible: () -> Boolean = {
                            !disposed && discreteInputGen.get() == nextToDispatch.inputGen
                        }
                        // Enter must not overtake a multiframe paste, even on a high-latency route.
                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            try {
                                if (stillEligible() &&
                                    interactive &&
                                    store.canDispatchTerminalInput(session, nextToDispatch.expectedConnectionId)
                                ) {
                                    store.sendTerminalInput(
                                        sessionId = session,
                                        bytes = nextToDispatch.bytes,
                                        expectedConnectionId = nextToDispatch.expectedConnectionId,
                                        shouldDispatch = stillEligible,
                                    )
                                        .onFailure { err ->
                                            if (err !is CancellationException) {
                                                error.value = err.message
                                            }
                                        }
                                        .onSuccess {
                                            val draft = nextToDispatch.draft
                                            if (draft != null &&
                                                stillEligible() &&
                                                store.terminals.value[session]?.draftText == draft
                                            ) {
                                                store.clearDraft(session)
                                            }
                                        }
                                }
                            } finally {
                                synchronized(inputLock) {
                                    discreteInFlight = false
                                }
                                pumpInputQueue()
                            }
                        }
                    }
                    is PendingInput.Wheel -> {
                        val tracking = wheelTracking!!
                        val dispatched = dispatchWheelBatch(nextToDispatch, tracking)
                        if (dispatched == null) {
                            synchronized(inputLock) {
                                inFlightWheelReplies.remove(tracking)
                                inFlightWheelWrites.remove(tracking)
                            }
                            if (!tracking.revoked.get()) {
                                cancelScrolling(dropQueuedDiscrete = false)
                            }
                            continue
                        }
                        dispatched.written.invokeOnCompletion {
                            @OptIn(ExperimentalCoroutinesApi::class)
                            val status = if (dispatched.written.isCancelled) {
                                OutboundWriteStatus.Cancelled
                            } else {
                                dispatched.written.getCompleted()
                            }
                            synchronized(inputLock) {
                                inFlightWheelWrites.remove(tracking)
                                if (status == OutboundWriteStatus.Cancelled) {
                                    inFlightWheelReplies.remove(tracking)
                                }
                            }
                            when (status) {
                                OutboundWriteStatus.Written,
                                OutboundWriteStatus.Cancelled,
                                -> pumpInputQueue()
                                OutboundWriteStatus.Failed -> cancelScrolling(dropQueuedDiscrete = false)
                            }
                        }
                        dispatched.response.invokeOnCompletion {
                            @OptIn(ExperimentalCoroutinesApi::class)
                            val result = if (dispatched.response.isCancelled) null else dispatched.response.getCompleted()
                            val wasCancelled = result?.exceptionOrNull() is CancellationException
                            synchronized(inputLock) {
                                inFlightWheelReplies.remove(tracking)
                            }
                            if (result != null && result.isFailure && !wasCancelled && !tracking.revoked.get()) {
                                cancelScrolling(dropQueuedDiscrete = false)
                            } else {
                                pumpInputQueue()
                            }
                        }
                    }
                }
            }
        } catch (err: Throwable) {
            synchronized(inputLock) {
                if (active) pumping = false
            }
            throw err
        }
    }

    private fun dispatchWheelBatch(
        batch: PendingInput.Wheel,
        tracking: InFlightWheel,
    ): HostStore.EnqueuedTerminalInput? {
        val guard: () -> Boolean = {
            !tracking.revoked.get() &&
                !disposed &&
                interactive &&
                (clockMs() - batch.lastUpdatedAtMs) <= maxPendingWheelAgeMs &&
                engine.matchesScrollContext(batch.context, interactive = true)
        }
        if (!guard()) return null
        val unit = if (batch.up) batch.context.upSequence else batch.context.downSequence
        if (unit == null || unit.isEmpty()) return null
        val maxStepsForChunk = (TERMINAL_CHUNK_SIZE / unit.size).coerceAtLeast(1)
        val clampedSteps = batch.steps.coerceIn(1, maxStepsForChunk)
        val bytes = batch.context.encodeSteps(batch.up, clampedSteps)
        if (bytes.isEmpty()) return null
        return store.enqueueTerminalWheelInput(
            sessionId = session,
            bytes = bytes,
            expectedConnectionId = batch.expectedConnectionId,
            shouldDispatch = guard,
        )
    }

    companion object {
        const val DEFAULT_MAX_IN_FLIGHT_WHEEL_REQUESTS: Int = 3
        const val DEFAULT_MAX_PENDING_WHEEL_STEPS: Int = 64
        const val DEFAULT_MAX_PENDING_WHEEL_AGE_MS: Long = 500L
    }
}
