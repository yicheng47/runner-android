package com.wycstudios.runner.android.terminal

import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.Fingerprint
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.Closed
import com.wycstudios.runner.android.models.companion.ClosedReason
import com.wycstudios.runner.android.models.companion.CompanionJson
import com.wycstudios.runner.android.models.companion.Controller
import com.wycstudios.runner.android.models.companion.HostMessage
import com.wycstudios.runner.android.models.companion.InputRequest
import com.wycstudios.runner.android.models.companion.Output
import com.wycstudios.runner.android.models.companion.Resized
import com.wycstudios.runner.android.models.companion.ResultMessage
import com.wycstudios.runner.android.models.companion.Snapshot
import com.wycstudios.runner.android.models.companion.TERMINAL_CHUNK_SIZE
import com.wycstudios.runner.android.models.companion.TerminalBytes
import com.wycstudios.runner.android.models.companion.Welcome
import com.wycstudios.runner.android.services.channel.HostConnect
import com.wycstudios.runner.android.services.channel.NoiseKeys
import com.wycstudios.runner.android.services.channel.Records
import com.wycstudios.runner.android.services.channel.X25519KeyPair
import com.wycstudios.runner.android.services.connection.HostClient
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.connection.OutboundWriteStatus
import com.wycstudios.runner.android.services.connection.RouteTarget
import com.wycstudios.runner.android.services.connection.TransportFrame
import com.wycstudios.runner.android.services.connection.WebSocketConnection
import com.wycstudios.runner.android.services.connection.WebSocketDialRequest
import com.wycstudios.runner.android.services.connection.WebSocketDialResult
import com.wycstudios.runner.android.services.connection.WebSocketDialer
import com.wycstudios.runner.android.services.keystore.PairedHostKeys
import com.wycstudios.runner.android.stores.HostStore
import com.wycstudios.runner.android.terminal.view.TerminalRow
import com.wycstudios.runner.android.testsupport.FakeRunnerHost
import com.wycstudios.runner.android.testsupport.FakeWebSocketPair
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sign

@OptIn(ExperimentalCoroutinesApi::class)
class TerminalScrollTest {

    private data class RecordedInput(
        val id: Long,
        val receivedAtMs: Long,
        val bytes: ByteArray,
    )

    private class SplineTestFlingDriver(
        private val ppi: Float = 420f,
        private val friction: Float = 0.015f,
    ) : TerminalScrollFlingDriver {
        private var startMs: Long = 0L
        private var durationMs: Long = 0L
        private var finalY: Int = 0
        override var isFinished: Boolean = true
            private set
        override var currentY: Int = 0
            private set

        private var activeNowMs: Long = 0L

        fun setClock(nowMs: Long) {
            activeNowMs = nowMs
        }

        override fun fling(velocityY: Int) {
            if (velocityY == 0) {
                forceFinished()
                return
            }
            val physicalCoeff = 9.80665 * 39.37 * ppi * 0.84
            val decelerationRate = ln(0.78) / ln(0.9)
            val l = ln(0.35 * abs(velocityY).toDouble() / (friction * physicalCoeff))
            val decelMinusOne = decelerationRate - 1.0
            val totalDistance = friction * physicalCoeff * exp((decelerationRate / decelMinusOne) * l)
            val totalDuration = (1000.0 * exp(l / decelMinusOne)).roundToInt().coerceAtLeast(1)
            startMs = activeNowMs
            durationMs = totalDuration.toLong()
            finalY = (totalDistance * sign(velocityY.toDouble())).roundToInt()
            currentY = 0
            isFinished = false
        }

        override fun computeScrollOffset(nowMs: Long): Boolean {
            activeNowMs = nowMs
            if (isFinished) return false
            val elapsed = (nowMs - startMs).coerceAtLeast(0L)
            if (elapsed >= durationMs) {
                currentY = finalY
                isFinished = true
                return false
            }
            // Smooth cubic deceleration matching native OverScroller's front-loaded curve.
            val t = elapsed.toDouble() / durationMs.toDouble()
            val eased = 1.0 - (1.0 - t) * (1.0 - t) * (1.0 - t)
            currentY = (finalY * eased).roundToInt()
            return true
        }

        override fun forceFinished() {
            isFinished = true
        }
    }

    private class ScrollHarness(
        val scope: TestScope,
        val host: FakeRunnerHost,
        val client: HostClient,
        val store: HostStore,
        val controller: TerminalController,
        val keys: PairedHostKeys,
        val routes: List<RouteTarget>,
        val flingDriver: SplineTestFlingDriver,
        val gesture: TerminalScrollGestureMachine,
        val inputs: CopyOnWriteArrayList<RecordedInput>,
        val replyTimes: CopyOnWriteArrayList<Long>,
        val visibleUpdateTimes: CopyOnWriteArrayList<Long>,
        var nextHostSeq: Long,
        var replyDelayMs: Long,
        var stallReplies: Boolean,
        var emitOutputOnInput: Boolean,
        val stalledReplies: MutableList<suspend () -> Unit>,
        var scheduleFrameCount: Int = 0,
    ) {
        val server: FakeRunnerHost.ActiveHostSession
            get() = host.activeServerSessions.last()

        fun sendHostSnapshot(
            text: String,
            cols: Int = 44,
            rows: Int = 36,
            cellWidth: Int = 22,
            cellHeight: Int = 44,
            controllerOwner: Controller = Controller.You,
        ) {
            val seq = nextHostSeq++
            scope.backgroundScope.launch {
                server.sendMessage(
                    HostMessage.SnapshotPush(
                        Snapshot(
                            session = SESSION_ID,
                            seq = seq,
                            cols = cols,
                            rows = rows,
                            cellWidth = cellWidth,
                            cellHeight = cellHeight,
                            data = TerminalBytes(text.encodeToByteArray()),
                            more = false,
                        ),
                    ),
                )
                server.sendMessage(
                    HostMessage.ResizedPush(
                        Resized(
                            session = SESSION_ID,
                            seq = seq,
                            cols = cols,
                            rows = rows,
                            cellWidth = cellWidth,
                            cellHeight = cellHeight,
                            controller = controllerOwner,
                        ),
                    ),
                )
            }
            scope.runCurrent()
        }

        fun sendHostOutput(text: String) {
            val seq = nextHostSeq++
            scope.backgroundScope.launch {
                server.sendMessage(
                    HostMessage.OutputPush(
                        Output(
                            session = SESSION_ID,
                            seq = seq,
                            data = TerminalBytes(text.encodeToByteArray()),
                        ),
                    ),
                )
            }
            scope.runCurrent()
        }

        fun sendHostResize(
            cols: Int,
            rows: Int,
            cellWidth: Int = 22,
            cellHeight: Int = 44,
            controllerOwner: Controller = Controller.You,
        ) {
            val seq = nextHostSeq++
            scope.backgroundScope.launch {
                server.sendMessage(
                    HostMessage.ResizedPush(
                        Resized(
                            session = SESSION_ID,
                            seq = seq,
                            cols = cols,
                            rows = rows,
                            cellWidth = cellWidth,
                            cellHeight = cellHeight,
                            controller = controllerOwner,
                        ),
                    ),
                )
            }
            scope.runCurrent()
        }

        fun renderedLines(): List<String> {
            val frame = controller.engine.frame(true) ?: return emptyList()
            val cols = frame[0]!![0]
            return (1 until frame.size).map { idx ->
                TerminalRow(frame[idx]!!, cols).glyphs.joinToString("").trimEnd()
            }
        }

        fun close() {
            store.releaseTerminal(SESSION_ID)
            client.close()
        }
    }

    private fun TestScope.createHarness(
        replyDelayMs: Long = 5L,
        stallReplies: Boolean = false,
        emitOutputOnInput: Boolean = false,
        wrapClientSocket: ((WebSocketConnection) -> WebSocketConnection)? = null,
    ): ScrollHarness {
        val inputs = CopyOnWriteArrayList<RecordedInput>()
        val replyTimes = CopyOnWriteArrayList<Long>()
        val visibleUpdateTimes = CopyOnWriteArrayList<Long>()
        val stalledReplies = ArrayList<suspend () -> Unit>()
        lateinit var harness: ScrollHarness

        val host = FakeRunnerHost(
            onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Attach -> reply(
                        HostMessage.Result(
                            ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}""")),
                        ),
                    )
                    is ClientMessage.Input -> {
                        val receivedAt = testScheduler.currentTime
                        val bytes = msg.request.data.bytes.copyOf()
                        inputs.add(RecordedInput(msg.request.id, receivedAt, bytes))
                        val activeServer = harness.server
                        val completeReply: suspend () -> Unit = {
                            if (harness.replyDelayMs > 0L) {
                                delay(harness.replyDelayMs)
                            }
                            if (harness.emitOutputOnInput) {
                                val seq = harness.nextHostSeq++
                                activeServer.sendMessage(
                                    HostMessage.OutputPush(
                                        Output(
                                            session = SESSION_ID,
                                            seq = seq,
                                            data = TerminalBytes(".".encodeToByteArray()),
                                        ),
                                    ),
                                )
                            }
                            replyTimes.add(testScheduler.currentTime)
                            activeServer.sendMessage(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                        }
                        if (harness.stallReplies) {
                            stalledReplies.add(completeReply)
                        } else {
                            backgroundScope.launch { completeReply() }
                        }
                    }
                    else -> msg.requestId()?.let { id ->
                        reply(HostMessage.Result(ResultMessage(id, JsonNull)))
                    }
                }
            },
        )
        val clientPair = X25519KeyPair.generate()
        host.allowedClientKeys.add(Fingerprint.encodeKey(clientPair.publicKeyCopy()))
        val keys = PairedHostKeys.fromRaw(
            fingerprint = host.fingerprint,
            clientPrivateKey = clientPair.privateKeyCopy(),
            hostPublicKey = host.hostKeyPair.publicKeyCopy(),
            pairedAt = "2026-12-29T00:00:00Z",
        )
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                val base = host.acceptConnection(backgroundScope)
                return WebSocketDialResult.Connected(wrapClientSocket?.invoke(base) ?: base)
            }
        }
        val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
        val client = HostClient(
            fingerprint = host.fingerprint,
            dialer = dialer,
            parentScope = backgroundScope,
            clockMs = { testScheduler.currentTime },
            closeSettleTimeoutMs = 20L,
            detachFlushTimeoutMs = 20L,
            monotonicMs = { testScheduler.currentTime },
        )
        val store = HostStore(
            fingerprint = host.fingerprint,
            scope = backgroundScope,
            viewportDebounceMs = 40L,
            monotonicMs = { testScheduler.currentTime },
        )
        store.bindClient(client)
        backgroundScope.launch { client.connect(routes, keys).getOrThrow() }
        runCurrent()
        assertTrue(store.connectionState.value is HostConnectionState.Connected)

        val controller = store.openTerminal(SESSION_ID)
        controller.viewport(Grid(cols = 44, rows = 36, cellWidth = 22, cellHeight = 44))
        controller.attach()
        runCurrent()

        val flingDriver = SplineTestFlingDriver()
        lateinit var gesture: TerminalScrollGestureMachine
        gesture = TerminalScrollGestureMachine(
            flingDriver = flingDriver,
            minFlingVelocityPxPerSec = 150f,
            resolveContext = { col, row -> controller.resolveScrollContext(col, row) },
            currentCancelToken = { controller.scrollCancellation.value },
            onLocalScroll = { delta ->
                controller.engine.scroll(delta)
                controller.revision.value += 1L
            },
            onRemoteScroll = { ctx, up, steps -> controller.enqueueScroll(ctx, up, steps) },
            onDiscardPendingRemote = { controller.discardPendingWheel() },
            onScheduleNextFrame = { harness.scheduleFrameCount++ },
        )

        harness = ScrollHarness(
            scope = this,
            host = host,
            client = client,
            store = store,
            controller = controller,
            keys = keys,
            routes = routes,
            flingDriver = flingDriver,
            gesture = gesture,
            inputs = inputs,
            replyTimes = replyTimes,
            visibleUpdateTimes = visibleUpdateTimes,
            nextHostSeq = 1L,
            replyDelayMs = replyDelayMs,
            stallReplies = stallReplies,
            emitOutputOnInput = emitOutputOnInput,
            stalledReplies = stalledReplies,
        )

        var sawInitialRevision = false
        backgroundScope.launch {
            controller.revision.collect {
                if (sawInitialRevision) {
                    visibleUpdateTimes.add(testScheduler.currentTime)
                } else {
                    sawInitialRevision = true
                }
            }
        }
        backgroundScope.launch {
            controller.scrollCancellation.collect { token ->
                if (token > 0L) gesture.onControllerCancelled(token)
            }
        }
        runCurrent()
        return harness
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var idx = 0
        while (true) {
            val found = haystack.indexOf(needle, idx)
            if (found < 0) return count
            count++
            idx = found + needle.length
        }
    }

    private fun countWheelReports(inputs: List<RecordedInput>, sequence: String): Int =
        inputs.sumOf { countOccurrences(it.bytes.decodeToString(), sequence) }

    @Test
    fun shellDragFlingCatchReadingDuringOutputAndReadOnlySendZeroInput() = runTest {
        val harness = createHarness(replyDelayMs = 100L)
        try {
            val lines = (1..120).joinToString("\r\n") { "LINE_%03d".format(it) }
            harness.sendHostSnapshot(lines, cols = 40, rows = 20, cellWidth = 20, cellHeight = 40)
            val bottomBefore = harness.renderedLines()
            assertEquals("LINE_101", bottomBefore.first())
            assertEquals("LINE_120", bottomBefore.last())

            // Drag 12 displayed rows away from the bottom without flinging (even under 100 ms reply delay).
            val scaledCellHeight = 40f
            harness.gesture.onTouchDown(10f, 10f)
            repeat(12) { idx ->
                harness.gesture.onDrag(-scaledCellHeight, 10f, 10f, scaledCellHeight, idx * 16L)
            }
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            runCurrent()

            val afterDrag = harness.renderedLines()
            assertEquals("LINE_089", afterDrag.first())
            assertEquals("LINE_108", afterDrag.last())
            assertEquals(0, harness.inputs.size)

            // Live shell output (including zsh prompt DECCKM toggle) preserves reading position!
            harness.sendHostOutput("\u001b[?1h\u001b[?1l\r\nLINE_121\r\nLINE_122\r\nLINE_123")
            val whileReading = harness.renderedLines()
            assertEquals("LINE_089", whileReading.first())
            assertEquals("LINE_108", whileReading.last())

            // Native fling scrolls further into scrollback, and touching down catches it without tap/selection.
            harness.flingDriver.setClock(testScheduler.currentTime)
            harness.gesture.onTouchDown(10f, 10f)
            harness.gesture.onDrag(-2f * scaledCellHeight, 10f, 10f, scaledCellHeight, 16L)
            assertTrue(
                harness.gesture.onFling(
                    velocityY = 6_000f,
                    fallbackCol = 10f,
                    fallbackRow = 10f,
                    scaledCellHeight = scaledCellHeight,
                    visibleRowCount = 20,
                    eventTimeMs = 16L,
                    coastNowMs = testScheduler.currentTime,
                ),
            )
            repeat(5) {
                advanceTimeBy(16L)
                harness.gesture.onCoastTick(testScheduler.currentTime, scaledCellHeight)
            }
            val midFlingTop = harness.renderedLines().first()
            assertTrue("Expected native fling to advance further up, got $midFlingTop", midFlingTop < "LINE_087")
            assertTrue(harness.gesture.isCoasting)

            // Touch catch stops momentum immediately and suppresses tap/click/link/selection.
            assertTrue(harness.gesture.onTouchDown(10f, 10f))
            assertFalse(harness.gesture.isCoasting)
            assertTrue(harness.gesture.shouldSuppressTapOrSelection())
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            assertFalse(harness.gesture.shouldSuppressTapOrSelection())

            // Scroll back to live bottom and confirm follow-at-bottom resumes.
            harness.gesture.onTouchDown(10f, 10f)
            harness.gesture.onDrag(120f * scaledCellHeight, 10f, 10f, scaledCellHeight, 100L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            assertEquals("LINE_123", harness.renderedLines().last())
            harness.sendHostOutput("\r\nLINE_124")
            assertEquals("LINE_124", harness.renderedLines().last())
            assertEquals(0, harness.inputs.size)

            // Read-only mode with mouse reporting enabled still uses local scrollback and sends zero input.
            harness.sendHostSnapshot(
                "\u001b[?1002;1006h" + lines,
                cols = 40,
                rows = 20,
                cellWidth = 20,
                cellHeight = 40,
                controllerOwner = Controller.Desktop,
            )
            harness.gesture.onTouchDown(10f, 10f)
            harness.gesture.onDrag(-12f * scaledCellHeight, 10f, 10f, scaledCellHeight, 200L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            runCurrent()
            assertEquals("LINE_089", harness.renderedLines().first())
            assertEquals(0, harness.inputs.size)
            assertEquals(Controller.Desktop, harness.store.terminals.value[SESSION_ID]?.controller)
        } finally {
            harness.close()
        }
    }

    @Test
    fun mouseReportingOneRowDragsLockedPositionAndMonotonic12_24_48RowsAcrossCadences() = runTest {
        val harness = createHarness(replyDelayMs = 5L)
        try {
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            val scaledCellHeight = 44f
            val lockedCol = 10f
            val lockedRow = 8f
            val wheelUp = "\u001b[<64;11;9M"
            val wheelDown = "\u001b[<65;11;9M"

            // Slow one-row drag with fractional carry in both directions, finger crossing into composer row 35.
            harness.gesture.onTouchDown(lockedCol, lockedRow)
            harness.gesture.onDrag(-0.4f * scaledCellHeight, lockedCol, 20f, scaledCellHeight, 0L)
            harness.gesture.onDrag(-0.4f * scaledCellHeight, lockedCol, 30f, scaledCellHeight, 16L)
            harness.gesture.onDrag(-0.4f * scaledCellHeight, lockedCol, 35f, scaledCellHeight, 32L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(20L)
            assertEquals(1, countWheelReports(harness.inputs, wheelUp))
            assertEquals(0, countWheelReports(harness.inputs, wheelDown))
            assertTrue(harness.inputs.all { it.bytes.decodeToString() == wheelUp })

            harness.inputs.clear()
            harness.gesture.onTouchDown(lockedCol, lockedRow)
            harness.gesture.onDrag(scaledCellHeight, lockedCol, 35f, scaledCellHeight, 48L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(20L)
            assertEquals(1, countWheelReports(harness.inputs, wheelDown))
            assertTrue(harness.inputs.all { it.bytes.decodeToString() == wheelDown })

            // Replay 12 callbacks @ 16 ms (0..176 ms), compare 12 / 24 / 48 rows in each direction at 192 ms.
            for (up in listOf(true, false)) {
                val expectedSeq = if (up) wheelUp else wheelDown
                val signDir = if (up) -1f else 1f
                val reportsAt192 = mutableListOf<Int>()
                for (totalRows in listOf(12, 24, 48)) {
                    harness.inputs.clear()
                    val startMs = testScheduler.currentTime
                    val rowsPerCb = totalRows / 12f
                    harness.gesture.onTouchDown(lockedCol, lockedRow)
                    for (cb in 0 until 12) {
                        val movingRow = (lockedRow + cb * 2.5f).coerceAtMost(35.9f)
                        harness.gesture.onDrag(
                            distanceY = signDir * rowsPerCb * scaledCellHeight,
                            fallbackCol = lockedCol,
                            fallbackRow = movingRow,
                            scaledCellHeight = scaledCellHeight,
                            eventTimeMs = cb * 16L,
                        )
                        runCurrent()
                        if (cb < 11) advanceTimeBy(16L)
                    }
                    advanceTimeBy(16L) // t = 192 ms release (before any coast)
                    harness.gesture.onTouchUpOrCancel(isCancel = false)
                    runCurrent()

                    assertEquals(192L, testScheduler.currentTime - startMs)
                    val at192 = harness.inputs.filter { it.receivedAtMs <= startMs + 192L }
                    val reportCount = countWheelReports(at192, expectedSeq)
                    val requestCount = at192.size
                    assertEquals(totalRows, reportCount)
                    assertTrue(requestCount in 1..12)
                    reportsAt192.add(reportCount)

                    // Advance past reply settle and confirm alternate sampling cadences deliver identical totals.
                    advanceTimeBy(30L)
                    for (cadenceCallbacks in listOf(1, 4, 6, 24)) {
                        harness.inputs.clear()
                        harness.gesture.onTouchDown(lockedCol, lockedRow)
                        val stepRows = totalRows.toFloat() / cadenceCallbacks.toFloat()
                        val intervalMs = (192 / cadenceCallbacks).toLong().coerceAtLeast(1L)
                        for (i in 0 until cadenceCallbacks) {
                            harness.gesture.onDrag(
                                distanceY = signDir * stepRows * scaledCellHeight,
                                fallbackCol = lockedCol,
                                fallbackRow = 35f,
                                scaledCellHeight = scaledCellHeight,
                                eventTimeMs = i * intervalMs,
                            )
                            runCurrent()
                            advanceTimeBy(intervalMs)
                        }
                        harness.gesture.onTouchUpOrCancel(isCancel = false)
                        advanceTimeBy(30L)
                        assertEquals(
                            "Cadence $cadenceCallbacks should preserve $totalRows rows (up=$up)",
                            totalRows,
                            countWheelReports(harness.inputs, expectedSeq),
                        )
                    }
                }
                assertTrue(
                    "Expected strictly increasing reports at 192 ms for 12/24/48 rows (up=$up): $reportsAt192",
                    reportsAt192[0] < reportsAt192[1] && reportsAt192[1] < reportsAt192[2],
                )
            }
        } finally {
            harness.close()
        }
    }

    @Test
    fun delayedReplies5_50_100MsPipelineBeforeRepliesBatchAndFinishWithinUpperBound() = runTest {
        for (replyDelay in listOf(5L, 50L, 100L)) {
            val harness = createHarness(replyDelayMs = replyDelay, emitOutputOnInput = true)
            try {
                harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
                harness.inputs.clear()
                harness.replyTimes.clear()
                harness.visibleUpdateTimes.clear()

                val scaledCellHeight = 44f
                val wheelDown = "\u001b[<65;11;9M"
                val startMs = testScheduler.currentTime
                harness.gesture.onTouchDown(10f, 8f)
                for (cb in 0 until 12) {
                    harness.gesture.onDrag(2f * scaledCellHeight, 10f, 35f, scaledCellHeight, cb * 16L)
                    runCurrent()
                    if (cb < 11) advanceTimeBy(16L)
                }
                advanceTimeBy(16L) // t = 192 ms release (no coast)
                harness.gesture.onTouchUpOrCancel(isCancel = false)
                runCurrent()

                val requestsAt192 = harness.inputs.filter { it.receivedAtMs <= startMs + 192L }
                val reportsAt192 = countWheelReports(requestsAt192, wheelDown)
                assertTrue("Expected reports dispatched by 192 ms for RTT=$replyDelay", reportsAt192 >= 16)

                // Wait for final batch + final visible output to settle.
                advanceTimeBy(replyDelay * 3 + 50L)

                val totalReports = countWheelReports(harness.inputs, wheelDown)
                val totalRequests = harness.inputs.size
                assertEquals("All 24 wheel reports must be delivered for RTT=$replyDelay", 24, totalReports)

                val firstDispatchMs = harness.inputs.first().receivedAtMs - startMs
                val secondDispatchMs = harness.inputs[1].receivedAtMs - startMs
                val lastDispatchMs = harness.inputs.last().receivedAtMs - startMs
                val firstReplyMs = harness.replyTimes.first() - startMs
                val firstVisibleUpdateMs = harness.visibleUpdateTimes.first() - startMs
                val finalStopMs = harness.visibleUpdateTimes.last() - startMs

                assertEquals("First dispatch must be immediate for RTT=$replyDelay", 0L, firstDispatchMs)
                if (replyDelay >= 50L) {
                    assertTrue(
                        "Second batch ($secondDispatchMs ms) must leave before first reply ($firstReplyMs ms) for RTT=$replyDelay",
                        secondDispatchMs < firstReplyMs,
                    )
                }
                if (replyDelay == 100L) {
                    assertTrue(
                        "Adjacent wheel reports must batch under 100 ms RTT (requests=$totalRequests < 12 callbacks)",
                        totalRequests < 12,
                    )
                }
                val upperBoundMs = 192L + replyDelay + 16L
                assertTrue(
                    "Final dispatch ($lastDispatchMs ms) must finish within 192 + $replyDelay + 16 = $upperBoundMs ms",
                    lastDispatchMs <= upperBoundMs,
                )
                assertTrue(
                    "First visible update ($firstVisibleUpdateMs ms) must follow first dispatch ($firstDispatchMs ms)",
                    firstVisibleUpdateMs >= firstDispatchMs + replyDelay,
                )
                assertTrue(
                    "Final stop ($finalStopMs ms) must follow last dispatch ($lastDispatchMs ms)",
                    finalStopMs >= lastDispatchMs + replyDelay,
                )

                // Confirm zero further dispatches after settling.
                val settledCount = harness.inputs.size
                advanceTimeBy(500L)
                assertEquals(settledCount, harness.inputs.size)
            } finally {
                harness.close()
            }
        }
    }

    @Test
    fun stalledRepliesKeepBoundedInFlightAndPendingQueueAndCancelCleanly() = runTest {
        val harness = createHarness(replyDelayMs = 0L, stallReplies = true)
        try {
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()

            val scaledCellHeight = 44f
            harness.gesture.onTouchDown(10f, 8f)
            repeat(50) { i ->
                harness.gesture.onDrag(4f * scaledCellHeight, 10f, 8f, scaledCellHeight, i * 16L)
                runCurrent()
            }

            // Strictly finite in-flight requests and strictly finite pending steps!
            assertEquals(TerminalController.DEFAULT_MAX_IN_FLIGHT_WHEEL_REQUESTS, harness.inputs.size)
            assertEquals(TerminalController.DEFAULT_MAX_IN_FLIGHT_WHEEL_REQUESTS, harness.controller.inFlightWheelRequestCount)
            assertEquals(TerminalController.DEFAULT_MAX_PENDING_WHEEL_STEPS, harness.controller.pendingWheelStepsCount)

            // Cancel mid-swipe and unblock replies: zero further dispatches from the cancelled gesture.
            harness.gesture.cancel(discardPendingRemote = true)
            assertEquals(0, harness.controller.pendingWheelStepsCount)
            val dispatchedBeforeUnblock = harness.inputs.size
            harness.stallReplies = false
            val toComplete = harness.stalledReplies.toList()
            harness.stalledReplies.clear()
            for (fn in toComplete) {
                backgroundScope.launch { fn() }
            }
            advanceTimeBy(200L)
            assertEquals(dispatchedBeforeUnblock, harness.inputs.size)
            assertEquals(0, harness.controller.inFlightWheelRequestCount)
        } finally {
            harness.close()
        }
    }

    @Test
    fun blockedSocketWriteHoldsSubsequentWheelBatchOutOfHostClientQueueUntilWritten() = runTest {
        var blockWrites = false
        val writeGate = CompletableDeferred<Unit>()
        val harness = createHarness(
            replyDelayMs = 100L,
            wrapClientSocket = { delegate ->
                object : WebSocketConnection {
                    override val incoming: ReceiveChannel<TransportFrame> = delegate.incoming
                    override suspend fun send(bytes: ByteArray): Boolean {
                        if (blockWrites) writeGate.await()
                        return delegate.send(bytes)
                    }
                    override fun close(code: Int, reason: String) = delegate.close(code, reason)
                    override fun cancel() = delegate.cancel()
                }
            },
        )
        try {
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()

            val scaledCellHeight = 44f
            blockWrites = true
            harness.gesture.onTouchDown(10f, 8f)
            // First batch enters HostClient and suspends on WebSocketConnection.send.
            harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, 0L)
            runCurrent()
            // Subsequent callbacks while first write is not yet written coalesce in TerminalController,
            // NOT piling up into HostClient.outboundQueue.
            harness.gesture.onDrag(3f * scaledCellHeight, 10f, 8f, scaledCellHeight, 16L)
            harness.gesture.onDrag(4f * scaledCellHeight, 10f, 8f, scaledCellHeight, 32L)
            runCurrent()
            assertEquals(0, harness.inputs.size)
            assertEquals(7, harness.controller.pendingWheelStepsCount)

            // Cancelling before write unblocks drops the 7 pending steps cleanly.
            harness.gesture.cancel(discardPendingRemote = true)
            assertEquals(0, harness.controller.pendingWheelStepsCount)

            blockWrites = false
            writeGate.complete(Unit)
            advanceTimeBy(150L)
            // Only the 1st batch (2 steps) that was already being written reached host; the cancelled 7 never did.
            assertEquals(1, harness.inputs.size)
            assertEquals(2, countWheelReports(harness.inputs, "\u001b[<65;11;9M"))
        } finally {
            harness.close()
        }
    }

    @Test
    fun mouseWheelCoastHonorsCalibrationFadeBoundsHeldReleaseAndTouchCatch() = runTest {
        val harness = createHarness(replyDelayMs = 5L)
        try {
            val visibleRows = 36
            val scaledCellHeight = 44f
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = visibleRows, cellWidth = 22, cellHeight = 44)
            val wheelDown = "\u001b[<65;11;9M"

            // Verify coastFadeFactor exact frame-rate invariance (60 Hz vs 120 Hz).
            assertEquals(1f, coastFadeFactor(0L, 16L), 0.0001f)
            assertEquals(1f, coastFadeFactor(424L, 440L), 0.0001f)
            assertEquals(0.5f, coastFadeFactor(440L, 600L), 0.0001f)
            assertEquals(0f, coastFadeFactor(600L, 616L), 0.0001f)
            var sum60 = 0.0
            for (t in 440L until 600L step 16L) sum60 += coastFadeFactor(t, t + 16L) * 16.0
            var sum120 = 0.0
            for (t in 440L until 600L step 8L) sum120 += coastFadeFactor(t, t + 8L) * 8.0
            assertEquals(80.0, sum60, 0.01)
            assertEquals(80.0, sum120, 0.01)

            // 1. Slow drag (~1 viewport = 36 rows) with no fling -> exactly 36 reports.
            harness.inputs.clear()
            harness.gesture.onTouchDown(10f, 8f)
            repeat(12) { cb ->
                harness.gesture.onDrag(3f * scaledCellHeight, 10f, 35f, scaledCellHeight, cb * 80L)
                advanceTimeBy(80L)
            }
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(50L)
            val slowDragReports = countWheelReports(harness.inputs, wheelDown)
            assertEquals(36, slowDragReports)

            // 2. Held release (>= 80 ms since last wheel step) -> NO fresh coast even with residual velocity.
            harness.inputs.clear()
            harness.flingDriver.setClock(testScheduler.currentTime)
            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(6f * scaledCellHeight, 10f, 8f, scaledCellHeight, 100L)
            assertFalse(
                harness.gesture.onFling(
                    velocityY = -7_000f,
                    fallbackCol = 10f,
                    fallbackRow = 8f,
                    scaledCellHeight = scaledCellHeight,
                    visibleRowCount = visibleRows,
                    eventTimeMs = 180L, // exactly 80 ms since last wheel step -> held release!
                    coastNowMs = testScheduler.currentTime,
                ),
            )
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(50L)
            assertEquals(6, countWheelReports(harness.inputs, wheelDown))

            // 3. Spurious opposite-direction lift velocity -> NO coast.
            harness.inputs.clear()
            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(6f * scaledCellHeight, 10f, 8f, scaledCellHeight, 100L)
            assertFalse(
                harness.gesture.onFling(
                    velocityY = 5_000f, // opposite to drag down!
                    fallbackCol = 10f,
                    fallbackRow = 8f,
                    scaledCellHeight = scaledCellHeight,
                    visibleRowCount = visibleRows,
                    eventTimeMs = 116L,
                    coastNowMs = testScheduler.currentTime,
                ),
            )
            harness.gesture.onTouchUpOrCancel(isCancel = false)

            // 4. Brisk fast flick of similar 1-screen drag -> covers appreciably more (~2-3 screens total),
            // tapers over final 160 ms, stops by 600 ms, stays locked at (10, 8), and caps at +2 viewports.
            harness.inputs.clear()
            harness.flingDriver.setClock(testScheduler.currentTime)
            harness.gesture.onTouchDown(10f, 8f)
            repeat(12) { cb ->
                harness.gesture.onDrag(3f * scaledCellHeight, 10f, 35f, scaledCellHeight, cb * 16L)
                advanceTimeBy(16L)
            }
            val coastStart = testScheduler.currentTime
            harness.flingDriver.setClock(coastStart)
            assertTrue(
                harness.gesture.onFling(
                    velocityY = -7_500f,
                    fallbackCol = 10f,
                    fallbackRow = 35f,
                    scaledCellHeight = scaledCellHeight,
                    visibleRowCount = visibleRows,
                    eventTimeMs = 192L, // 16 ms after last step at 176 ms (< 80 ms)
                    coastNowMs = coastStart,
                ),
            )
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            var coastStopElapsed = 0L
            while (harness.gesture.isCoasting && testScheduler.currentTime - coastStart <= 1_000L) {
                advanceTimeBy(16L)
                harness.gesture.onCoastTick(testScheduler.currentTime, scaledCellHeight)
                coastStopElapsed = testScheduler.currentTime - coastStart
            }
            advanceTimeBy(50L)
            assertFalse("Coast must stop within 600 ms", harness.gesture.isCoasting)
            assertTrue("Coast elapsed ($coastStopElapsed ms) must not exceed 616 ms", coastStopElapsed <= 616L)
            val fastFlickReports = countWheelReports(harness.inputs, wheelDown)
            val coastReports = fastFlickReports - 36
            assertTrue("Fast flick ($fastFlickReports) must exceed slow drag ($slowDragReports)", fastFlickReports > slowDragReports + 20)
            assertTrue("Coast ($coastReports) must cap at 2 viewports (${visibleRows * 2})", coastReports <= visibleRows * 2)
            assertTrue(
                "All drag and coast wheel reports must stay at locked initial position",
                harness.inputs.all { it.bytes.decodeToString().replace(wheelDown, "").isEmpty() },
            )

            // 5. Extreme velocity still caps strictly at 2 viewports of coast.
            harness.inputs.clear()
            harness.flingDriver.setClock(testScheduler.currentTime)
            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(4f * scaledCellHeight, 10f, 8f, scaledCellHeight, 0L)
            assertTrue(
                harness.gesture.onFling(
                    velocityY = -30_000f,
                    fallbackCol = 10f,
                    fallbackRow = 8f,
                    scaledCellHeight = scaledCellHeight,
                    visibleRowCount = visibleRows,
                    eventTimeMs = 16L,
                    coastNowMs = testScheduler.currentTime,
                ),
            )
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            repeat(50) {
                advanceTimeBy(16L)
                harness.gesture.onCoastTick(testScheduler.currentTime, scaledCellHeight)
            }
            advanceTimeBy(50L)
            assertFalse(harness.gesture.isCoasting)
            assertEquals(4 + visibleRows * 2, countWheelReports(harness.inputs, wheelDown))

            // 6. Catching active mouse-wheel coast stops motion immediately and suppresses tap/selection.
            harness.inputs.clear()
            harness.flingDriver.setClock(testScheduler.currentTime)
            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(4f * scaledCellHeight, 10f, 8f, scaledCellHeight, 0L)
            assertTrue(
                harness.gesture.onFling(
                    velocityY = -8_000f,
                    fallbackCol = 10f,
                    fallbackRow = 8f,
                    scaledCellHeight = scaledCellHeight,
                    visibleRowCount = visibleRows,
                    eventTimeMs = 16L,
                    coastNowMs = testScheduler.currentTime,
                ),
            )
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(32L)
            harness.gesture.onCoastTick(testScheduler.currentTime, scaledCellHeight)
            assertTrue(harness.gesture.isCoasting)

            assertTrue(harness.gesture.onTouchDown(10f, 8f))
            assertFalse(harness.gesture.isCoasting)
            assertTrue(harness.gesture.shouldSuppressTapOrSelection())
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(20L)
            val afterCatchCount = harness.inputs.size
            advanceTimeBy(300L)
            assertEquals(afterCatchCount, harness.inputs.size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun reversalClearsFractionalCarryAndDiscardsUnsentOldDirectionMotion() = runTest {
        val harness = createHarness(replyDelayMs = 100L)
        try {
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()
            val scaledCellHeight = 44f
            val wheelUp = "\u001b[<64;11;9M"
            val wheelDown = "\u001b[<65;11;9M"

            // Fill all 3 in-flight slots with DOWN wheel steps, then queue pending DOWN steps + 0.7 fractional carry.
            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, 0L)
            runCurrent()
            advanceTimeBy(16L)
            harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, 16L)
            runCurrent()
            advanceTimeBy(16L)
            harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, 32L)
            runCurrent()
            assertEquals(3, harness.inputs.size)

            // Queue 6 more DOWN steps (coalesced into pending) + 0.7 DOWN fractional carry.
            advanceTimeBy(16L)
            harness.gesture.onDrag(6.7f * scaledCellHeight, 10f, 8f, scaledCellHeight, 48L)
            runCurrent()
            assertEquals(6, harness.controller.pendingWheelStepsCount)

            // Reverse UP by 0.5 then 0.6 rows (= -1.1 rows): old +0.7 carry AND old 6 pending DOWN steps MUST be cleared!
            advanceTimeBy(16L)
            harness.gesture.onDrag(-0.5f * scaledCellHeight, 10f, 8f, scaledCellHeight, 64L)
            assertEquals(0, harness.controller.pendingWheelStepsCount)
            harness.gesture.onDrag(-0.6f * scaledCellHeight, 10f, 8f, scaledCellHeight, 80L)
            assertEquals(1, harness.controller.pendingWheelStepsCount)

            // Let all in-flight replies return; the pending UP step dispatches, and ZERO old pending DOWN steps ever leave!
            advanceTimeBy(250L)
            assertEquals(6, countWheelReports(harness.inputs, wheelDown)) // only the 3 already in-flight batches (2+2+2)
            assertEquals(1, countWheelReports(harness.inputs, wheelUp))
        } finally {
            harness.close()
        }
    }

    @Test
    fun alternateMode1007PreservesNormalAndApplicationCursorKeysWithoutFling() = runTest {
        val harness = createHarness(replyDelayMs = 5L)
        try {
            val scaledCellHeight = 44f
            // Alternate screen + mode 1007, normal cursor keys (mode 1 off).
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1007h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()

            harness.gesture.onTouchDown(5f, 5f)
            harness.gesture.onDrag(-2f * scaledCellHeight, 5f, 5f, scaledCellHeight, 0L)
            assertFalse(
                "Mode 1007 must never fling",
                harness.gesture.onFling(
                    velocityY = 6_000f,
                    fallbackCol = 5f,
                    fallbackRow = 5f,
                    scaledCellHeight = scaledCellHeight,
                    visibleRowCount = 36,
                    eventTimeMs = 16L,
                    coastNowMs = testScheduler.currentTime,
                ),
            )
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(30L)
            assertEquals("\u001b[A\u001b[A", harness.inputs.joinToString("") { it.bytes.decodeToString() })

            // Enable DECCKM (mode 1) -> application cursor keys (\x1bOA / \x1bOB), still no fling.
            harness.inputs.clear()
            harness.sendHostOutput("\u001b[?1h")
            harness.gesture.onTouchDown(5f, 5f)
            harness.gesture.onDrag(2f * scaledCellHeight, 5f, 5f, scaledCellHeight, 40L)
            assertFalse(
                harness.gesture.onFling(
                    velocityY = -6_000f,
                    fallbackCol = 5f,
                    fallbackRow = 5f,
                    scaledCellHeight = scaledCellHeight,
                    visibleRowCount = 36,
                    eventTimeMs = 56L,
                    coastNowMs = testScheduler.currentTime,
                ),
            )
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(30L)
            assertEquals("\u001bOB\u001bOB", harness.inputs.joinToString("") { it.bytes.decodeToString() })

            // Alternate screen with mode 1007 OFF sends zero input.
            harness.inputs.clear()
            harness.sendHostOutput("\u001b[?1007l")
            harness.gesture.onTouchDown(5f, 5f)
            harness.gesture.onDrag(-3f * scaledCellHeight, 5f, 5f, scaledCellHeight, 80L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(30L)
            assertEquals(0, harness.inputs.size)

            // X10 mouse mode (?9h) cannot encode wheel in Ghostty -> falls through cleanly to 1007 / local without empty sends.
            harness.sendHostOutput("\u001b[?9h\u001b[?1007h")
            val ctx = harness.controller.resolveScrollContext(5f, 5f)
            assertNotNull(ctx)
            assertEquals(TerminalScrollDestination.AlternateCursorKeys, ctx!!.destination)
        } finally {
            harness.close()
        }
    }

    @Test
    fun cancellationStopsGesturesAcrossMultiTouchModesGridControlDetachBackgroundAndReconnect() = runTest {
        val harness = createHarness(replyDelayMs = 100L)
        try {
            val scaledCellHeight = 44f
            fun seedSaturatedGesture(): Int {
                harness.inputs.clear()
                harness.flingDriver.setClock(testScheduler.currentTime)
                harness.gesture.onTouchDown(10f, 8f)
                repeat(4) { i ->
                    harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, i * 16L)
                    runCurrent()
                    advanceTimeBy(16L)
                }
                assertTrue(harness.controller.pendingWheelStepsCount > 0)
                return harness.inputs.size
            }

            // 1. Multi-touch cancels drag & pending wheel and blocks further drag events in the same gesture.
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            val beforeMulti = seedSaturatedGesture()
            harness.gesture.onMultiTouchCancel()
            assertTrue(harness.gesture.shouldSuppressTapOrSelection())
            harness.gesture.onDrag(4f * scaledCellHeight, 10f, 8f, scaledCellHeight, 100L)
            harness.gesture.onTouchUpOrCancel(isCancel = true)
            advanceTimeBy(250L)
            assertEquals(beforeMulti, harness.inputs.size)

            // 2. Terminal mode change (?1002l) cancels active gesture & pending wheel; never redirects to 1007/local.
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006;1007h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            val beforeMode = seedSaturatedGesture()
            harness.sendHostOutput("\u001b[?1002l")
            harness.gesture.onDrag(4f * scaledCellHeight, 10f, 8f, scaledCellHeight, 100L)
            advanceTimeBy(250L)
            assertEquals(beforeMode, harness.inputs.size)
            assertFalse(harness.gesture.hasActiveGesture)

            // 3. Grid geometry change cancels active gesture & pending wheel.
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            val beforeGrid = seedSaturatedGesture()
            harness.sendHostResize(cols = 60, rows = 36)
            advanceTimeBy(250L)
            assertEquals(beforeGrid, harness.inputs.size)
            assertFalse(harness.gesture.hasActiveGesture)

            // 4. Control loss cancels active gesture & pending wheel.
            val beforeLoss = seedSaturatedGesture()
            harness.sendHostResize(cols = 60, rows = 36, controllerOwner = Controller.Desktop)
            advanceTimeBy(250L)
            assertEquals(beforeLoss, harness.inputs.size)
            assertFalse(harness.gesture.hasActiveGesture)

            // 5. Background suspend (Keep-alive ON) cancels & drops pending wheel.
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            val beforeBg = seedSaturatedGesture()
            harness.store.suspendTerminalsForBackground()
            runCurrent()
            advanceTimeBy(250L)
            assertEquals(beforeBg, harness.inputs.size)
            assertEquals(0, harness.controller.pendingWheelStepsCount)

            // Resume foreground and re-establish control for disconnect/reconnect check.
            harness.store.resumeBackgroundSuspendedTerminals()
            runCurrent()
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)

            // 6. Disconnect + reconnect: zero replay of old pending wheel, and fresh scroll works on new connection!
            val beforeDisconnect = seedSaturatedGesture()
            backgroundScope.launch { harness.client.disconnect() }
            advanceTimeBy(100L)
            assertEquals(0, harness.controller.pendingWheelStepsCount)
            assertEquals(beforeDisconnect, harness.inputs.size)

            harness.inputs.clear()
            backgroundScope.launch { harness.client.connect(harness.routes, harness.keys).getOrThrow() }
            runCurrent()
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            advanceTimeBy(250L)
            assertEquals("No pre-disconnect wheel batch may replay on reconnect", 0, harness.inputs.size)

            // Fresh scroll on reconnected transport works immediately.
            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, 0L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(150L)
            assertEquals(2, countWheelReports(harness.inputs, "\u001b[<65;11;9M"))

            // 7. Keep-alive OFF background control clear cancels pending wheel.
            val beforeClear = seedSaturatedGesture()
            harness.store.clearControlForBackgroundSuspend()
            runCurrent()
            advanceTimeBy(250L)
            assertEquals(beforeClear, harness.inputs.size)

            // 8. Host switch (retire) / pane switch (releaseTerminal) cancels & drops pending wheel.
            val beforeRetire = seedSaturatedGesture()
            harness.store.retire()
            runCurrent()
            advanceTimeBy(250L)
            assertEquals(beforeRetire, harness.inputs.size)
            assertEquals(0, harness.controller.pendingWheelStepsCount)
        } finally {
            harness.close()
        }
    }

    @Test
    fun inputOrderKeepsKeysClicksContiguousMultiChunkPasteAndReturnOrderedWithWheel() = runTest {
        val harness = createHarness(replyDelayMs = 50L)
        try {
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006;2004h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()

            val scaledCellHeight = 44f
            val wheelDown = "\u001b[<65;11;9M"
            val wheelUp = "\u001b[<64;11;9M"
            val bigText = "P".repeat(TERMINAL_CHUNK_SIZE * 2 + 1024)
            val pasteBytes = harness.controller.engine.paste(bigText)
            val keyA = harness.controller.engine.text("a")
            val clickBytes = harness.controller.engine.click(4f, 5f)
            val returnBytes = harness.controller.engine.key(TerminalKey.Enter)

            // 1. Start wheel scroll (fills 1 in-flight slot), then send key, click, multi-chunk paste, and Return.
            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, 0L)
            runCurrent()
            harness.controller.send(keyA)
            harness.controller.send(clickBytes)
            harness.controller.send(pasteBytes)
            harness.controller.send(returnBytes)
            runCurrent()

            // 2. While the multi-chunk paste is mid-flight, trigger another wheel scroll (must NOT interleave paste chunks!).
            advanceTimeBy(16L)
            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(-2f * scaledCellHeight, 10f, 8f, scaledCellHeight, 16L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            runCurrent()

            advanceTimeBy(1_000L)

            val combined = harness.inputs.joinToString("") { it.bytes.decodeToString() }
            val expected = wheelDown + wheelDown +
                keyA.decodeToString() +
                clickBytes.decodeToString() +
                pasteBytes.decodeToString() +
                returnBytes.decodeToString() +
                wheelUp + wheelUp
            assertEquals(expected, combined)

            // Explicitly verify multi-chunk paste arrived in 3 contiguous InputRequests with nothing between them.
            val pasteStartIdx = harness.inputs.indexOfFirst { it.bytes.decodeToString().startsWith("\u001b[200~") }
            val pasteEndIdx = harness.inputs.indexOfLast { it.bytes.decodeToString().endsWith("\u001b[201~") }
            assertTrue("Paste must span multiple chunks ($pasteStartIdx..$pasteEndIdx)", pasteEndIdx - pasteStartIdx >= 2)
            val reassembledPaste = harness.inputs.subList(pasteStartIdx, pasteEndIdx + 1)
                .joinToString("") { it.bytes.decodeToString() }
            assertEquals(pasteBytes.decodeToString(), reassembledPaste)
            assertEquals(returnBytes.decodeToString(), harness.inputs[pasteEndIdx + 1].bytes.decodeToString())
            assertEquals(wheelUp + wheelUp, harness.inputs[pasteEndIdx + 2].bytes.decodeToString())
        } finally {
            harness.close()
        }
    }

    @Test
    fun routeUpgradeCancelsPendingWheelAndNeverReplaysOnNewRoute() = runTest {
        val harness = createHarness(replyDelayMs = 100L)
        try {
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()

            val scaledCellHeight = 44f
            // Connect initially on Relay, saturate wheel queue, then upgrade to LAN.
            val relayRoutes = listOf(RouteTarget.Direct(RouteKind.Tailscale, DirectEndpoint("100.64.0.1", 41920)))
            backgroundScope.launch { harness.client.connect(relayRoutes, harness.keys).getOrThrow() }
            runCurrent()
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()

            harness.gesture.onTouchDown(10f, 8f)
            repeat(4) { i ->
                harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, i * 16L)
                runCurrent()
                advanceTimeBy(16L)
            }
            assertTrue(harness.controller.pendingWheelStepsCount > 0)
            val beforeUpgradeCount = harness.inputs.size

            // Upgrade Tailscale -> LAN.
            val ordered = listOf(
                RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)),
                RouteTarget.Direct(RouteKind.Tailscale, DirectEndpoint("100.64.0.1", 41920)),
            )
            var upgraded: RouteKind? = null
            backgroundScope.launch {
                upgraded = harness.client.probeHigherPriorityRoutes(ordered, harness.keys)
            }
            advanceTimeBy(200L)
            assertEquals(RouteKind.Lan, upgraded)
            assertEquals(0, harness.controller.pendingWheelStepsCount)
            assertEquals(beforeUpgradeCount, harness.inputs.size)

            // Re-establish snapshot on upgraded route -> zero stale wheel replayed, fresh scroll works!
            harness.inputs.clear()
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            advanceTimeBy(150L)
            assertEquals(0, harness.inputs.size)

            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(-2f * scaledCellHeight, 10f, 8f, scaledCellHeight, 0L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(150L)
            assertEquals(2, countWheelReports(harness.inputs, "\u001b[<64;11;9M"))
        } finally {
            harness.close()
        }
    }

    @Test
    fun delayed12_24_48RowsDeliverStrictlyMoreReportsAt192MsUnder50And100MsReplies() = runTest {
        for (replyDelay in listOf(50L, 100L)) {
            val harness = createHarness(replyDelayMs = replyDelay)
            try {
                harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
                val scaledCellHeight = 44f
                val wheelUp = "\u001b[<64;11;9M"
                val reportsAt192 = mutableListOf<Int>()

                for (totalRows in listOf(12, 24, 48)) {
                    harness.inputs.clear()
                    val startMs = testScheduler.currentTime
                    val rowsPerCb = totalRows / 12f
                    harness.gesture.onTouchDown(10f, 8f)
                    for (cb in 0 until 12) {
                        harness.gesture.onDrag(-rowsPerCb * scaledCellHeight, 10f, 35f, scaledCellHeight, cb * 16L)
                        runCurrent()
                        if (cb < 11) advanceTimeBy(16L)
                    }
                    advanceTimeBy(16L)
                    harness.gesture.onTouchUpOrCancel(isCancel = false)
                    runCurrent()

                    val at192 = harness.inputs.filter { it.receivedAtMs <= startMs + 192L }
                    val reportCount = countWheelReports(at192, wheelUp)
                    reportsAt192.add(reportCount)

                    advanceTimeBy(replyDelay * 3 + 50L)
                    assertEquals(totalRows, countWheelReports(harness.inputs, wheelUp))
                }
                assertTrue(
                    "Expected monotonic wheel reports at 192 ms for RTT=$replyDelay: $reportsAt192",
                    reportsAt192[0] < reportsAt192[1] && reportsAt192[1] < reportsAt192[2],
                )
            } finally {
                harness.close()
            }
        }
    }

    @Test
    fun sgrPixelsLockedPositionFormatSwitchDecckmFlipDetachCloseReleaseAndDraftClear() = runTest {
        val harness = createHarness(replyDelayMs = 100L)
        try {
            val scaledCellHeight = 44f

            // 1. SGR-Pixels (?1002;1016h): locked initial position (col=2, row=3 with 22x44 cells -> 44;132) holds through drag & coast.
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1016h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()
            val expectedPixelUp = "\u001b[<64;44;132M"
            harness.flingDriver.setClock(testScheduler.currentTime)
            harness.gesture.onTouchDown(2f, 3f)
            harness.gesture.onDrag(-2f * scaledCellHeight, 20f, 34f, scaledCellHeight, 0L)
            assertTrue(
                harness.gesture.onFling(
                    velocityY = 4_000f,
                    fallbackCol = 20f,
                    fallbackRow = 34f,
                    scaledCellHeight = scaledCellHeight,
                    visibleRowCount = 36,
                    eventTimeMs = 16L,
                    coastNowMs = testScheduler.currentTime,
                ),
            )
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            repeat(10) {
                advanceTimeBy(16L)
                harness.gesture.onCoastTick(testScheduler.currentTime, scaledCellHeight)
            }
            harness.gesture.cancel(discardPendingRemote = true)
            advanceTimeBy(250L)
            assertTrue(harness.inputs.isNotEmpty())
            assertTrue(
                harness.inputs.all { it.bytes.decodeToString().replace(expectedPixelUp, "").isEmpty() },
            )

            // 2. Mouse format switch (?1016l reverts to X10 format) & Ghostty mode desync (?1002h ?1000h ?1000l) cancel cleanly.
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1016h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()
            harness.gesture.onTouchDown(2f, 3f)
            repeat(4) { i ->
                harness.gesture.onDrag(2f * scaledCellHeight, 2f, 3f, scaledCellHeight, i * 16L)
                runCurrent()
                advanceTimeBy(16L)
            }
            val beforeFormatFlip = harness.inputs.size
            harness.sendHostOutput("\u001b[?1016l")
            harness.gesture.onDrag(2f * scaledCellHeight, 2f, 3f, scaledCellHeight, 80L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(250L)
            assertEquals(beforeFormatFlip, harness.inputs.size)

            harness.sendHostOutput("\u001b[?1002h\u001b[?1000h\u001b[?1000l")
            assertEquals(
                TerminalScrollDestination.AlternateCursorKeys,
                harness.controller.resolveScrollContext(2f, 3f)!!.destination,
            )
            harness.sendHostOutput("\u001b[?1007l")
            assertEquals(
                TerminalScrollDestination.LocalHistory,
                harness.controller.resolveScrollContext(2f, 3f)!!.destination,
            )

            // 3. DECCKM (?1h) flip mid-drag in mode 1007 cancels pending arrows without mixing normal and application arrows.
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1007h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()
            harness.gesture.onTouchDown(5f, 5f)
            repeat(4) { i ->
                harness.gesture.onDrag(-2f * scaledCellHeight, 5f, 5f, scaledCellHeight, i * 16L)
                runCurrent()
                advanceTimeBy(16L)
            }
            val beforeDecckm = harness.inputs.size
            harness.sendHostOutput("\u001b[?1h")
            harness.gesture.onDrag(-2f * scaledCellHeight, 5f, 5f, scaledCellHeight, 80L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(250L)
            assertEquals(beforeDecckm, harness.inputs.size)
            assertFalse(harness.inputs.any { it.bytes.decodeToString().contains("\u001bOA") })

            // 4. LocalHistory shell fling cancels cleanly when entering alternate screen (?1049h ?1007h) and never redirects.
            val lines = (1..80).joinToString("\r\n") { "ROW_%03d".format(it) }
            harness.sendHostSnapshot(lines, cols = 40, rows = 20, cellWidth = 20, cellHeight = 40)
            harness.inputs.clear()
            harness.flingDriver.setClock(testScheduler.currentTime)
            harness.gesture.onTouchDown(5f, 5f)
            harness.gesture.onDrag(-2f * 40f, 5f, 5f, 40f, 0L)
            assertTrue(
                harness.gesture.onFling(
                    velocityY = 6_000f,
                    fallbackCol = 5f,
                    fallbackRow = 5f,
                    scaledCellHeight = 40f,
                    visibleRowCount = 20,
                    eventTimeMs = 16L,
                    coastNowMs = testScheduler.currentTime,
                ),
            )
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            assertTrue(harness.gesture.isCoasting)
            harness.sendHostOutput("\u001b[?1049h\u001b[?1007h")
            assertFalse(harness.gesture.isCoasting)
            advanceTimeBy(100L)
            assertEquals(0, harness.inputs.size)

            // 5. Draft send (paste + Enter) clears draftText cleanly while ordered with wheel.
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006;2004h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()
            val draftText = "hello draft"
            harness.store.updateDraft(SESSION_ID, draftText)
            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(scaledCellHeight, 10f, 8f, scaledCellHeight, 0L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            val draftPayload = harness.controller.engine.paste(draftText) + harness.controller.engine.key(TerminalKey.Enter)
            harness.controller.send(draftPayload, draft = draftText)
            advanceTimeBy(300L)
            assertEquals("", harness.store.terminals.value[SESSION_ID]?.draftText)
            assertEquals(
                "\u001b[<65;11;9M\u001b[200~hello draft\u001b[201~\r",
                harness.inputs.joinToString("") { it.bytes.decodeToString() },
            )

            // 6. Explicit detachTerminal cancels pending wheel immediately.
            harness.inputs.clear()
            harness.gesture.onTouchDown(10f, 8f)
            repeat(4) { i ->
                harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, i * 16L)
                runCurrent()
                advanceTimeBy(16L)
            }
            val beforeDetach = harness.inputs.size
            backgroundScope.launch { harness.store.detachTerminal(SESSION_ID) }
            runCurrent()
            advanceTimeBy(250L)
            assertEquals(beforeDetach, harness.inputs.size)
            assertEquals(0, harness.controller.pendingWheelStepsCount)

            // 7. Re-attach, then ClosedPush cancels pending wheel; then releaseTerminal (pane switch) cancels cleanly.
            harness.controller.closed()
            harness.controller.attach()
            runCurrent()
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()
            harness.gesture.onTouchDown(10f, 8f)
            repeat(4) { i ->
                harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, i * 16L)
                runCurrent()
                advanceTimeBy(16L)
            }
            val beforeClose = harness.inputs.size
            backgroundScope.launch {
                harness.server.sendMessage(HostMessage.ClosedPush(Closed(SESSION_ID, ClosedReason.Stopped)))
            }
            runCurrent()
            advanceTimeBy(250L)
            assertEquals(beforeClose, harness.inputs.size)
            assertEquals(0, harness.controller.pendingWheelStepsCount)

            // Re-open on a fresh snapshot and verify releaseTerminal (pane switch) cancels pending wheel.
            harness.controller.attach()
            runCurrent()
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()
            harness.gesture.onTouchDown(10f, 8f)
            repeat(4) { i ->
                harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, i * 16L)
                runCurrent()
                advanceTimeBy(16L)
            }
            val beforeRelease = harness.inputs.size
            harness.store.releaseTerminal(SESSION_ID)
            runCurrent()
            advanceTimeBy(250L)
            assertEquals(beforeRelease, harness.inputs.size)
            assertEquals(0, harness.controller.pendingWheelStepsCount)
        } finally {
            harness.close()
        }
    }

    @Test
    fun controlLossAndBackgroundSuspendDropQueuedDiscreteAndDraftInputWithoutClearingDraft() = runTest {
        val harness = createHarness(replyDelayMs = 0L, stallReplies = true)
        try {
            val scaledCellHeight = 44f
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()

            // Finding 1A: Stall replies, drag 2 rows four times with runCurrent after each, lift, send X, then lose control.
            harness.gesture.onTouchDown(10f, 8f)
            repeat(4) { i ->
                harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, i * 16L)
                runCurrent()
            }
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            assertEquals(3, harness.inputs.size)
            assertEquals(2, harness.controller.pendingWheelStepsCount)

            harness.controller.send("X".encodeToByteArray())
            runCurrent()
            assertEquals(3, harness.inputs.size)

            harness.sendHostResize(cols = 44, rows = 36, controllerOwner = Controller.Desktop)
            runCurrent()
            assertEquals(3, harness.inputs.size)
            assertFalse(harness.inputs.any { it.bytes.decodeToString().contains("X") })

            // Unblock stalled replies and even regain Controller.You later -> dropped X must NEVER send!
            harness.stallReplies = false
            val stalled1 = harness.stalledReplies.toList()
            harness.stalledReplies.clear()
            for (fn in stalled1) backgroundScope.launch { fn() }
            runCurrent()
            harness.sendHostResize(cols = 44, rows = 36, controllerOwner = Controller.You)
            advanceTimeBy(100L)
            assertEquals(3, harness.inputs.size)
            assertFalse(harness.inputs.any { it.bytes.decodeToString().contains("X") })

            // Finding 1B: Same trace with queued draft + Return and suspendTerminalsForBackground -> never sent, draft kept!
            harness.stallReplies = true
            harness.inputs.clear()
            val draftText = "unsent background draft"
            harness.store.updateDraft(SESSION_ID, draftText)
            harness.gesture.onTouchDown(10f, 8f)
            repeat(4) { i ->
                harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, i * 16L)
                runCurrent()
            }
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            val draftBytes = harness.controller.engine.paste(draftText) + harness.controller.engine.key(TerminalKey.Enter)
            harness.controller.send(draftBytes, draft = draftText)
            runCurrent()

            harness.store.suspendTerminalsForBackground()
            runCurrent()
            assertEquals(3, harness.inputs.size)
            assertEquals(draftText, harness.store.terminals.value[SESSION_ID]?.draftText)
            assertFalse(harness.inputs.any { it.bytes.decodeToString().contains(draftText) })

            // Resume foreground and regain You -> dropped draft must NOT replay, draftText remains intact!
            harness.stallReplies = false
            val stalled2 = harness.stalledReplies.toList()
            harness.stalledReplies.clear()
            for (fn in stalled2) backgroundScope.launch { fn() }
            harness.store.resumeBackgroundSuspendedTerminals()
            runCurrent()
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            advanceTimeBy(100L)
            assertEquals(3, harness.inputs.size)
            assertEquals(draftText, harness.store.terminals.value[SESSION_ID]?.draftText)
        } finally {
            harness.close()
        }
    }

    @Test
    fun actorRevocableGuardDropsCancelledAndReversedUnsentBatchesBeforeCommit() = runTest {
        val harness = createHarness(replyDelayMs = 5L)
        try {
            val scaledCellHeight = 44f
            val wheelUp = "\u001b[<64;11;9M"
            val wheelDown = "\u001b[<65;11;9M"
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()

            // Finding 2A: onDrag(+2 rows), cancel(true), THEN runCurrent -> ZERO reports delivered!
            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, 0L)
            harness.gesture.cancel(discardPendingRemote = true)
            harness.gesture.onTouchUpOrCancel(isCancel = true)
            runCurrent()
            advanceTimeBy(50L)
            assertEquals(0, harness.inputs.size)

            // Finding 2B: onDrag(+2 rows), reverse -1 row BEFORE runCurrent -> ONLY -1 reaches host!
            harness.inputs.clear()
            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, 100L)
            harness.gesture.onDrag(-1f * scaledCellHeight, 10f, 8f, scaledCellHeight, 116L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            runCurrent()
            advanceTimeBy(50L)
            assertEquals(0, countWheelReports(harness.inputs, wheelDown))
            assertEquals(1, countWheelReports(harness.inputs, wheelUp))

            // Finding 2C: Wheel command carrying stale connectionId queued into HostClient actor after route upgrade is dropped!
            val staleConnId = harness.store.activeConnectionId()
            assertTrue(staleConnId > 0L)
            val tailscaleRoutes = listOf(RouteTarget.Direct(RouteKind.Tailscale, DirectEndpoint("100.64.0.1", 41920)))
            backgroundScope.launch { harness.client.connect(tailscaleRoutes, harness.keys).getOrThrow() }
            runCurrent()
            val upgradedConnId = harness.store.activeConnectionId()
            assertTrue(upgradedConnId != staleConnId)
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()

            val written = CompletableDeferred<OutboundWriteStatus>()
            val response = harness.client.enqueueRequest(
                written = written,
                expectedConnectionId = staleConnId,
                shouldDispatch = { true },
            ) { id ->
                ClientMessage.Input(
                    InputRequest(
                        id = id,
                        session = SESSION_ID,
                        data = TerminalBytes(wheelDown.encodeToByteArray()),
                    ),
                )
            }
            runCurrent()
            assertEquals(OutboundWriteStatus.Cancelled, written.await())
            assertTrue(response.await().isFailure)
            assertEquals(0, harness.inputs.size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun hostClientPrunesRevokedWheelMessageWhileWaitingForSendCredit() = runTest {
        val hostKeys = X25519KeyPair.generate()
        val clientKeys = X25519KeyPair.generate()
        val fp = Fingerprint.derive(hostKeys.publicKeyCopy())
        val keys = PairedHostKeys.fromRaw(
            fingerprint = fp,
            clientPrivateKey = clientKeys.privateKeyCopy(),
            hostPublicKey = hostKeys.publicKeyCopy(),
            pairedAt = "2026-12-29T00:00:00Z",
        )
        val pair = FakeWebSocketPair()
        val receivedInputs = CopyOnWriteArrayList<String>()
        val releaseCredit = CompletableDeferred<Unit>()

        backgroundScope.launch {
            val server = pair.server
            val connectFrame = server.incoming.receive() as TransportFrame.Binary
            val accepted = HostConnect.accept(NoiseKeys(hostKeys.privateKeyCopy()), connectFrame.bytes) { true }
            server.send(accepted.acceptFrame)
            val records = Records(accepted.transport)
            suspend fun flush() {
                while (true) {
                    val out = records.nextFrame() ?: break
                    if (!server.send(out)) break
                }
            }
            var holdCredit = false
            var unhandledCount = 0
            var running = true
            while (running) {
                select<Unit> {
                    if (holdCredit) {
                        releaseCredit.onAwait {
                            holdCredit = false
                            repeat(unhandledCount) { records.handled() }
                            unhandledCount = 0
                            flush()
                        }
                    }
                    server.incoming.onReceiveCatching { received ->
                        val frame = received.getOrNull()
                        if (frame !is TransportFrame.Binary) {
                            running = false
                        } else {
                            val payload = records.receive(frame.bytes, allowReadAhead = holdCredit)
                            if (payload != null) {
                                val msg = ClientMessage.decode(payload).getOrNull()
                                if (msg is ClientMessage.HelloMessage) {
                                    records.handled()
                                    records.queue(
                                        HostMessage.encodeToBytes(
                                            HostMessage.WelcomeMessage(Welcome(1, "Studio", "0.22.3", "macos")),
                                        ),
                                    )
                                    flush()
                                    holdCredit = true
                                } else if (msg is ClientMessage.Input) {
                                    receivedInputs.add(msg.request.data.bytes.decodeToString())
                                    if (holdCredit) {
                                        unhandledCount++
                                    } else {
                                        records.handled()
                                        flush()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest) = WebSocketDialResult.Connected(pair.client)
        }
        val client = HostClient(
            fingerprint = fp,
            dialer = dialer,
            parentScope = backgroundScope,
            clockMs = { testScheduler.currentTime },
            monotonicMs = { testScheduler.currentTime },
        )
        try {
            val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
            backgroundScope.launch { client.connect(routes, keys).getOrThrow() }
            runCurrent()
            assertTrue(client.state.value is HostConnectionState.Connected)

            // Exhaust the 512 KiB sendCredit window with 12 x 44 KiB raw payloads while server holds credit.
            val filler = ByteArray(44 * 1024) { 'F'.code.toByte() }
            repeat(12) {
                client.enqueueRequest { id ->
                    ClientMessage.Input(InputRequest(id, SESSION_ID, TerminalBytes(filler)))
                }
            }
            runCurrent()

            // Enqueue a revocable wheel batch while sendCredit is exhausted (cannot start sending yet).
            var allowWheel = true
            val wheelWritten = CompletableDeferred<OutboundWriteStatus>()
            val wheelResponse = client.enqueueRequest(
                written = wheelWritten,
                shouldDispatch = { allowWheel },
            ) { id ->
                ClientMessage.Input(InputRequest(id, SESSION_ID, TerminalBytes("REVOKED_WHEEL".encodeToByteArray())))
            }
            runCurrent()
            assertFalse("Wheel must remain uncommitted while waiting for sendCredit", wheelWritten.isCompleted)

            // Revoke the wheel batch BEFORE credit returns, then enqueue a fresh allowed batch.
            allowWheel = false
            val freshWritten = CompletableDeferred<OutboundWriteStatus>()
            client.enqueueRequest(
                written = freshWritten,
                shouldDispatch = { true },
            ) { id ->
                ClientMessage.Input(InputRequest(id, SESSION_ID, TerminalBytes("FRESH_WHEEL".encodeToByteArray())))
            }
            releaseCredit.complete(Unit)
            runCurrent()

            assertEquals(OutboundWriteStatus.Cancelled, wheelWritten.await())
            assertTrue(wheelResponse.await().isFailure)
            assertEquals(OutboundWriteStatus.Written, freshWritten.await())
            assertFalse(receivedInputs.contains("REVOKED_WHEEL"))
            assertTrue(receivedInputs.contains("FRESH_WHEEL"))
        } finally {
            client.close()
        }
    }

    @Test
    fun globalPendingWheelBudgetBoundsAcrossDiscreteBarriersAndExpiresStaleBacklog() = runTest {
        // Finding 3A: 3 stalled requests + ten alternating 64-row drag/key pairs stay globally bounded <= 64 and preserve key order.
        run {
            val harness = createHarness(replyDelayMs = 0L, stallReplies = true)
            try {
                val scaledCellHeight = 44f
                harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
                harness.inputs.clear()

                // Fill 3 stalled in-flight wheel requests.
                harness.gesture.onTouchDown(10f, 8f)
                repeat(3) { i ->
                    harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, i * 16L)
                    runCurrent()
                }
                assertEquals(3, harness.inputs.size)

                // Ten 64-row drag / key pairs while stalled.
                repeat(10) { idx ->
                    harness.gesture.onTouchDown(10f, 8f)
                    harness.gesture.onDrag(64f * scaledCellHeight, 10f, 8f, scaledCellHeight, idx * 10L)
                    harness.gesture.onTouchUpOrCancel(isCancel = false)
                    harness.controller.send("K$idx;".encodeToByteArray())
                    runCurrent()
                    assertTrue(
                        "Pending wheel steps (${harness.controller.pendingWheelStepsCount}) must never exceed 64",
                        harness.controller.pendingWheelStepsCount <= TerminalController.DEFAULT_MAX_PENDING_WHEEL_STEPS,
                    )
                }

                // Unblock replies and verify all 10 keys arrived in exact order.
                harness.stallReplies = false
                val stalled = harness.stalledReplies.toList()
                harness.stalledReplies.clear()
                for (fn in stalled) backgroundScope.launch { fn() }
                advanceTimeBy(100L)
                val allKeys = harness.inputs
                    .map { it.bytes.decodeToString() }
                    .filter { it.startsWith("K") }
                    .joinToString("")
                assertEquals("K0;K1;K2;K3;K4;K5;K6;K7;K8;K9;", allKeys)
            } finally {
                harness.close()
            }
        }

        // Finding 3B: With 2,200 ms replies, 25 four-row callbacks @ 16 ms and lift at 400 ms -> ZERO stale reports sent at 2,200 ms.
        run {
            val harness = createHarness(replyDelayMs = 2_200L)
            try {
                val scaledCellHeight = 44f
                harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
                harness.inputs.clear()

                harness.gesture.onTouchDown(10f, 8f)
                for (cb in 0 until 25) {
                    harness.gesture.onDrag(4f * scaledCellHeight, 10f, 8f, scaledCellHeight, cb * 16L)
                    runCurrent()
                    advanceTimeBy(16L)
                }
                // Lift at 400 ms.
                harness.gesture.onTouchUpOrCancel(isCancel = false)
                runCurrent()
                assertEquals(3, harness.inputs.size)
                assertEquals(TerminalController.DEFAULT_MAX_PENDING_WHEEL_STEPS, harness.controller.pendingWheelStepsCount)

                // Advance past the 2,200 ms reply interval -> pending backlog expired well before 2,200 ms, so ZERO stale reports fire!
                advanceTimeBy(2_500L)
                assertEquals(0, harness.controller.pendingWheelStepsCount)
                assertEquals(3, harness.inputs.size)
            } finally {
                harness.close()
            }
        }
    }

    @Test
    fun preSlopModeChangeBetweenDownAndFirstDragCancelsInsteadOfRedirecting() = runTest {
        val harness = createHarness(replyDelayMs = 5L)
        try {
            val scaledCellHeight = 40f
            val lines = (1..80).joinToString("\r\n") { "LINE_%03d".format(it) }
            harness.sendHostSnapshot(lines, cols = 40, rows = 20, cellWidth = 20, cellHeight = 40)
            harness.inputs.clear()

            // Finding 4: Touch DOWN in plain shell, then host enables mouse reporting BEFORE first drag/fling!
            harness.gesture.onTouchDown(10f, 8f)
            harness.sendHostOutput("\u001b[?1049h\u001b[?1002;1006h")

            // First drag & fling in that same touch must NOT emit wheel events into the new mode!
            harness.gesture.onDrag(-3f * scaledCellHeight, 10f, 8f, scaledCellHeight, 16L)
            assertFalse(
                harness.gesture.onFling(
                    velocityY = 6_000f,
                    fallbackCol = 10f,
                    fallbackRow = 8f,
                    scaledCellHeight = scaledCellHeight,
                    visibleRowCount = 20,
                    eventTimeMs = 32L,
                    coastNowMs = testScheduler.currentTime,
                ),
            )
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(50L)
            assertEquals(0, harness.inputs.size)

            // A fresh touch DOWN after lifting works normally in the new mouse-reporting mode.
            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(-2f * scaledCellHeight, 10f, 8f, scaledCellHeight, 100L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(50L)
            assertEquals(2, countWheelReports(harness.inputs, "\u001b[<64;11;9M"))
        } finally {
            harness.close()
        }
    }

    @Test
    fun primaryScreenMouseReportingSnapsBackToBottomAfterRegainingControl() = runTest {
        val harness = createHarness(replyDelayMs = 5L)
        try {
            val scaledCellHeight = 40f
            val lines = (1..120).joinToString("\r\n") { "LINE_%03d".format(it) }
            harness.sendHostSnapshot(
                "\u001b[?1002;1006h" + lines,
                cols = 40,
                rows = 20,
                cellWidth = 20,
                cellHeight = 40,
                controllerOwner = Controller.Desktop,
            )
            harness.inputs.clear()

            // Finding 5: Read-only scroll back 12 rows -> bottom is LINE_108.
            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(-12f * scaledCellHeight, 10f, 8f, scaledCellHeight, 0L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            assertEquals("LINE_108", harness.renderedLines().last())
            assertEquals(0, harness.inputs.size)

            // Regain control, send wheel input, and append LINE_121 -> visible bottom snaps to bottom and follows LINE_121!
            harness.sendHostResize(cols = 40, rows = 20, cellWidth = 20, cellHeight = 40, controllerOwner = Controller.You)
            harness.gesture.onTouchDown(10f, 8f)
            harness.gesture.onDrag(2f * scaledCellHeight, 10f, 8f, scaledCellHeight, 32L)
            harness.gesture.onTouchUpOrCancel(isCancel = false)
            advanceTimeBy(30L)
            assertEquals(2, countWheelReports(harness.inputs, "\u001b[<65;11;9M"))

            harness.sendHostOutput("\r\nLINE_121")
            assertEquals("LINE_121", harness.renderedLines().last())
        } finally {
            harness.close()
        }
    }

    @Test
    fun genericWheelCarriesFractionsClearsOnReversalAndContextChangeWithoutFling() = runTest {
        val harness = createHarness(replyDelayMs = 5L)
        try {
            val scaledCellHeight = 44f
            val wheelDown = "\u001b[<65;11;9M"
            val wheelUp = "\u001b[<64;11;9M"
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()

            // Finding 6: Four 0.25-axis events produce exactly 1 report (not 4), with no fling.
            repeat(3) {
                harness.gesture.onDiscreteWheel(0.25f * scaledCellHeight, 10f, 8f, scaledCellHeight)
            }
            advanceTimeBy(20L)
            assertEquals(0, harness.inputs.size)
            harness.gesture.onDiscreteWheel(0.25f * scaledCellHeight, 10f, 8f, scaledCellHeight)
            advanceTimeBy(20L)
            assertEquals(1, countWheelReports(harness.inputs, wheelDown))
            assertFalse(harness.gesture.isCoasting)

            // Reversal clears fractional carry (+0.75 then -0.5 + -0.5 -> 1 UP report!).
            harness.inputs.clear()
            repeat(3) {
                harness.gesture.onDiscreteWheel(0.25f * scaledCellHeight, 10f, 8f, scaledCellHeight)
            }
            harness.gesture.onDiscreteWheel(-0.5f * scaledCellHeight, 10f, 8f, scaledCellHeight)
            harness.gesture.onDiscreteWheel(-0.5f * scaledCellHeight, 10f, 8f, scaledCellHeight)
            advanceTimeBy(20L)
            assertEquals(0, countWheelReports(harness.inputs, wheelDown))
            assertEquals(1, countWheelReports(harness.inputs, wheelUp))

            // Context change clears fractional carry (+0.75 at cell (10,8), switch to (2,3) +0.5 -> 0 reports!).
            harness.inputs.clear()
            repeat(3) {
                harness.gesture.onDiscreteWheel(0.25f * scaledCellHeight, 10f, 8f, scaledCellHeight)
            }
            harness.gesture.onDiscreteWheel(0.5f * scaledCellHeight, 2f, 3f, scaledCellHeight)
            advanceTimeBy(20L)
            assertEquals(0, harness.inputs.size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun discreteInputGenerationInvalidatesInFlightPasteAndUnsentKeyAcrossSameConnectionReattach() = runTest {
        val harness = createHarness(replyDelayMs = 100L)
        try {
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            harness.inputs.clear()

            // A. Multi-chunk draft paste interrupted by releaseTerminal + same-session reattach before chunk 1 reply.
            val draftA = "W".repeat(TERMINAL_CHUNK_SIZE) + "end"
            harness.store.updateDraft(SESSION_ID, draftA)
            harness.controller.send((draftA + "\r").encodeToByteArray(), draft = draftA)
            runCurrent()
            assertEquals(1, harness.inputs.size)
            assertEquals("W".repeat(TERMINAL_CHUNK_SIZE), harness.inputs[0].bytes.decodeToString())

            harness.store.releaseTerminal(SESSION_ID)
            val replacement = harness.store.openTerminal(SESSION_ID)
            replacement.viewport(Grid(cols = 44, rows = 36, cellWidth = 22, cellHeight = 44))
            replacement.attach()
            runCurrent()
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            replacement.send("new!".encodeToByteArray())
            advanceTimeBy(250L)

            val receivedA = harness.inputs.map { it.bytes.decodeToString() }
            assertEquals(listOf("W".repeat(TERMINAL_CHUNK_SIZE), "new!"), receivedA)
            assertEquals(draftA, harness.store.terminals.value[SESSION_ID]?.draftText)

            // B. Multi-chunk draft paste interrupted by quick background suspend/resume before chunk 1 reply.
            harness.inputs.clear()
            val draftB = "B".repeat(TERMINAL_CHUNK_SIZE) + "tail"
            harness.store.updateDraft(SESSION_ID, draftB)
            replacement.send((draftB + "\r").encodeToByteArray(), draft = draftB)
            runCurrent()
            assertEquals(1, harness.inputs.size)

            harness.store.suspendTerminalsForBackground()
            runCurrent()
            harness.store.resumeBackgroundSuspendedTerminals()
            runCurrent()
            harness.sendHostSnapshot("\u001b[?1049h\u001b[?1002;1006h", cols = 44, rows = 36, cellWidth = 22, cellHeight = 44)
            advanceTimeBy(250L)

            assertEquals(1, harness.inputs.size)
            assertFalse(harness.inputs.any { it.bytes.decodeToString().contains("tail") })
            assertEquals(draftB, harness.store.terminals.value[SESSION_ID]?.draftText)

            // C. Multi-chunk paste & unsent single key invalidated by Desktop -> You round trip before reply/actor dispatch.
            harness.inputs.clear()
            val draftC = "C".repeat(TERMINAL_CHUNK_SIZE) + "drop"
            harness.store.updateDraft(SESSION_ID, draftC)
            replacement.send((draftC + "\r").encodeToByteArray(), draft = draftC)
            runCurrent()
            assertEquals(1, harness.inputs.size)
            harness.sendHostResize(cols = 44, rows = 36, controllerOwner = Controller.Desktop)
            harness.sendHostResize(cols = 44, rows = 36, controllerOwner = Controller.You)
            advanceTimeBy(250L)
            assertEquals(1, harness.inputs.size)
            assertFalse(harness.inputs.any { it.bytes.decodeToString().contains("drop") })
            assertEquals(draftC, harness.store.terminals.value[SESSION_ID]?.draftText)

            // Unsent single key queued into HostClient actor before Desktop -> You round trip does NOT revive!
            harness.inputs.clear()
            replacement.send("Z".encodeToByteArray()) // NOT runCurrent yet!
            harness.store.applyHostMessage(
                HostMessage.ResizedPush(
                    Resized(SESSION_ID, seq = harness.nextHostSeq++, cols = 44, rows = 36, cellWidth = 22, cellHeight = 44, controller = Controller.Desktop),
                ),
            )
            harness.store.applyHostMessage(
                HostMessage.ResizedPush(
                    Resized(SESSION_ID, seq = harness.nextHostSeq++, cols = 44, rows = 36, cellWidth = 22, cellHeight = 44, controller = Controller.You),
                ),
            )
            runCurrent()
            advanceTimeBy(250L)
            assertEquals(0, harness.inputs.size)

            // D. Ordinary scroll cancellation + later keystrokes do NOT interrupt a valid multi-chunk paste + draft clear.
            harness.inputs.clear()
            val draftD = "D".repeat(TERMINAL_CHUNK_SIZE) + "ok"
            harness.store.updateDraft(SESSION_ID, draftD)
            replacement.send((draftD + "\r").encodeToByteArray(), draft = draftD)
            runCurrent()
            assertEquals(1, harness.inputs.size)
            replacement.cancelScrolling(dropQueuedDiscrete = false)
            replacement.send("!".encodeToByteArray())
            advanceTimeBy(400L)

            assertEquals(
                listOf("D".repeat(TERMINAL_CHUNK_SIZE), "ok\r", "!"),
                harness.inputs.map { it.bytes.decodeToString() },
            )
            assertEquals("", harness.store.terminals.value[SESSION_ID]?.draftText)
        } finally {
            harness.close()
        }
    }

    companion object {
        private const val SESSION_ID = "scroll-s1"
    }
}
