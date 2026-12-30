package com.wycstudios.runner.android.services.connection

import com.wycstudios.runner.android.BuildConfig
import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.DirectEndpointTestResult
import com.wycstudios.runner.android.models.DirectProbeFailureKind
import com.wycstudios.runner.android.models.Fingerprint
import com.wycstudios.runner.android.models.OriginValidator
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.Secret
import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.ClosingReason
import com.wycstudios.runner.android.models.companion.CompanionErrorException
import com.wycstudios.runner.android.models.companion.ErrorCode
import com.wycstudios.runner.android.models.companion.ErrorMessage
import com.wycstudios.runner.android.models.companion.HostMessage
import com.wycstudios.runner.android.models.companion.PROTOCOL_VERSION
import com.wycstudios.runner.android.models.companion.PingRequest
import com.wycstudios.runner.android.models.companion.SessionRequest
import com.wycstudios.runner.android.models.companion.Welcome
import com.wycstudios.runner.android.models.companion.androidHello
import com.wycstudios.runner.android.services.channel.ChannelEvent
import com.wycstudios.runner.android.services.channel.ChannelException
import com.wycstudios.runner.android.services.channel.ChannelReject
import com.wycstudios.runner.android.services.channel.HostFingerprintMismatchException
import com.wycstudios.runner.android.services.channel.NoiseKeys
import com.wycstudios.runner.android.services.channel.PairMode
import com.wycstudios.runner.android.services.channel.SecureChannel
import com.wycstudios.runner.android.services.channel.X25519KeyPair
import com.wycstudios.runner.android.services.keystore.PairedHostKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal fun monotonicTimeMs(): Long = System.nanoTime() / 1_000_000L

internal enum class OutboundWriteStatus {
    Written,
    Cancelled,
    Failed,
}

class ChannelReplacedException(
    message: String = "Connection changed before dispatch.",
) : IllegalStateException(message)

class PhotoRequestTimeoutException(
    message: String = "The computer did not answer in time.",
) : IllegalStateException(message)

class DispatchedPhotoRequest internal constructor(
    internal val written: CompletableDeferred<OutboundWriteStatus>,
    val response: CompletableDeferred<Result<JsonElement>>,
) {
    val wasWritten: Boolean
        get() = written.isCompleted && !written.isCancelled &&
            runCatching {
                @OptIn(ExperimentalCoroutinesApi::class)
                written.getCompleted() != OutboundWriteStatus.Cancelled
            }.getOrDefault(false)
}

interface PhotoChannel {
    fun submitPhoto(
        connectionId: Long,
        timeoutMs: Long? = null,
        shouldDispatch: (() -> Boolean)? = null,
        build: (Long) -> ClientMessage,
    ): DispatchedPhotoRequest
}

private fun elapsedRttMs(sentAtMs: Long, receivedAtMs: Long): Int =
    (receivedAtMs - sentAtMs).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

/**
 * Tracks per-origin Relay `Retry-After` cooldown windows across reconnects and probes without
 * blocking direct LAN/Tailscale routes.
 */
class RelayCooldownTracker(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val cooldownUntilMs = ConcurrentHashMap<String, Long>()

    fun recordRateLimit(origin: String, retryAfterSeconds: Long) {
        val key = OriginValidator.canonicalOrigin(origin).getOrDefault(origin)
        val seconds = retryAfterSeconds.coerceAtLeast(1L)
        val until = clockMs() + seconds * 1_000L
        cooldownUntilMs.merge(key, until, ::maxOf)
    }

    fun remainingSeconds(origin: String): Long? {
        val key = OriginValidator.canonicalOrigin(origin).getOrDefault(origin)
        val until = cooldownUntilMs[key] ?: return null
        val remainingMs = until - clockMs()
        if (remainingMs <= 0L) {
            cooldownUntilMs.remove(key, until)
            return null
        }
        return (remainingMs + 999L) / 1_000L
    }

    fun clear(origin: String? = null) {
        if (origin == null) {
            cooldownUntilMs.clear()
        } else {
            val key = OriginValidator.canonicalOrigin(origin).getOrDefault(origin)
            cooldownUntilMs.remove(key)
        }
    }
}

sealed class RouteTarget {
    abstract val kind: RouteKind

    data class Direct(
        override val kind: RouteKind,
        val endpoint: DirectEndpoint,
    ) : RouteTarget() {
        init {
            require(kind != RouteKind.Relay) { "Direct target must be Lan or Tailscale." }
        }
    }

    data class Relay(
        val origin: String,
        val relayHostId: String,
        val credential: Secret,
    ) : RouteTarget() {
        override val kind: RouteKind = RouteKind.Relay
        override fun toString(): String = "RouteTarget.Relay(origin=$origin, relayHostId=$relayHostId)"
    }
}

sealed class HostConnectionState {
    data object Disconnected : HostConnectionState()
    data object Connecting : HostConnectionState()
    data class Connected(
        val route: RouteKind,
        val welcome: Welcome,
        val rttMs: Int? = null,
    ) : HostConnectionState()

    data class Paused(val reason: ClosingReason) : HostConnectionState()
    data class RouteDisabled(val route: RouteKind) : HostConnectionState()
    data class Revoked(val rawReason: String = ChannelReject.UnknownDevice.reason) : HostConnectionState()
    data class RelaySignedOut(val closeCode: RelayCloseCode = RelayCloseCode.Unauthenticated) : HostConnectionState()
    data class Error(
        val message: String,
        val retryAfterSeconds: Long? = null,
        val relayCloseCode: RelayCloseCode? = null,
        val directFailureKind: DirectProbeFailureKind? = null,
    ) : HostConnectionState()
}

/**
 * Identifies a specific deferred terminal frame on a specific live connection so stale or
 * cross-session acknowledgements can never prematurely release credit for a newer frame.
 */
data class ReceiptToken(
    val connectionId: Long,
    val sessionId: String,
    val seq: Long,
    val frameId: Long,
)

sealed class HostEvent {
    data class Connected(
        val connectionId: Long,
        val route: RouteKind,
        val welcome: Welcome,
    ) : HostEvent()

    data class Message(
        val message: HostMessage,
        val receipt: ReceiptToken? = null,
    ) : HostEvent()

    data class RouteUpgraded(
        val connectionId: Long,
        val from: RouteKind,
        val to: RouteKind,
        val welcome: Welcome,
    ) : HostEvent()

    data class ClosingReceived(val reason: ClosingReason) : HostEvent()
    data class Detached(val connectionId: Long, val sessionId: String) : HostEvent()
    data class Disconnected(val state: HostConnectionState) : HostEvent()
}

data class PairSessionResult(
    val hostPublicKey: ByteArray,
    val hostFingerprint: String,
    val welcome: Welcome,
    val route: RouteKind,
) {
    override fun toString(): String =
        "PairSessionResult(hostFingerprint=$hostFingerprint, route=$route, [redacted])"
}

/**
 * Ordered coroutine owner for a single active host connection.
 *
 * Serializes outbound requests/pings, incoming channel events (via an unbounded ordered
 * [eventChannel] so bursts never drop), frame-bound terminal credit receipts, route upgrades,
 * closing notices, Relay cooldowns, and clean close settle.
 */
class HostClient(
    val fingerprint: String,
    private val dialer: WebSocketDialer,
    parentScope: CoroutineScope,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val handshakeTimeoutMs: Long = DEFAULT_RELAY_CONNECT_TIMEOUT_MS,
    private val lanConnectTimeoutMs: Long = minOf(handshakeTimeoutMs, DEFAULT_LAN_CONNECT_TIMEOUT_MS),
    private val tailscaleConnectTimeoutMs: Long = minOf(handshakeTimeoutMs, DEFAULT_TAILSCALE_CONNECT_TIMEOUT_MS),
    private val directHeadStartMs: Long = DEFAULT_DIRECT_HEAD_START_MS,
    private val closeSettleTimeoutMs: Long = 250L,
    private val detachFlushTimeoutMs: Long = 250L,
    private val photoRequestTimeoutMs: Long = DEFAULT_PHOTO_REQUEST_TIMEOUT_MS,
    private val helloBuild: String = BuildConfig.VERSION_NAME,
    private val deferTerminalHandled: Boolean = true,
    private val relayCooldown: RelayCooldownTracker = RelayCooldownTracker(clockMs),
    private val onRelayUnauthenticated: ((origin: String, credential: Secret) -> Unit)? = null,
    private val isRelayCredentialValid: ((origin: String, credential: Secret) -> Boolean)? = null,
    private val monotonicMs: () -> Long = ::monotonicTimeMs,
) : PhotoChannel {
    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))
    private val nextRequestId = AtomicLong(1L)

    private val _state = MutableStateFlow<HostConnectionState>(HostConnectionState.Disconnected)
    val state: StateFlow<HostConnectionState> = _state.asStateFlow()

    private val _eventChannel = Channel<HostEvent>(capacity = Channel.UNLIMITED)
    val eventChannel: ReceiveChannel<HostEvent> get() = _eventChannel

    private sealed class ActorCmd {
        data class SendRequest(
            val id: Long,
            val message: ClientMessage,
            val response: CompletableDeferred<Result<JsonElement>>,
            val written: CompletableDeferred<OutboundWriteStatus>? = null,
            val expectedConnectionId: Long? = null,
            val shouldDispatch: (() -> Boolean)? = null,
            val timeoutMs: Long? = null,
            val rejectOnReplacedChannel: Boolean = false,
        ) : ActorCmd()

        data class ExpireRequest(
            val id: Long,
            val connectionId: Long,
        ) : ActorCmd()

        data class SendPing(
            val id: Long,
            val response: CompletableDeferred<Result<Int>>,
        ) : ActorCmd() {
            var sentAtMs: Long? = null
        }

        data class CancelPing(val id: Long) : ActorCmd()

        data class AckReceipt(
            val token: ReceiptToken,
        ) : ActorCmd()

        data class UpgradeSession(
            val session: LiveSession,
            val isStillAllowed: () -> Boolean,
            val ack: CompletableDeferred<Boolean>,
        ) : ActorCmd()

        data class Disconnect(
            val detaching: List<String>,
            val flushPendingDetaches: Boolean,
            val settleClose: Boolean,
            val ack: CompletableDeferred<Unit>,
        ) : ActorCmd()
    }

    private class LiveSession(
        val connectionId: Long,
        val route: RouteKind,
        val connection: WebSocketConnection,
        val channel: SecureChannel,
        val welcome: Welcome,
        val relayAuth: Pair<String, Secret>? = null,
    )

    private class OutboundMessage(
        val bytes: ByteArray,
        val ping: ActorCmd.SendPing? = null,
        val requestId: Long? = null,
        val expectedConnectionId: Long? = null,
        val shouldDispatch: (() -> Boolean)? = null,
        val written: CompletableDeferred<OutboundWriteStatus>? = null,
        val response: CompletableDeferred<Result<JsonElement>>? = null,
        val rejectOnReplacedChannel: Boolean = false,
    )

    private class ActorHandle(
        val commands: Channel<ActorCmd>,
        val job: Job,
    )

    private val actorLock = Any()
    private var activeActor: ActorHandle? = null
    @Volatile
    private var currentRoute: RouteKind? = null

    /**
     * Pairs sequentially across [routes] in priority order so a one-time pairing secret or PIN
     * is never raced across multiple routes simultaneously.
     */
    suspend fun pair(
        routes: List<RouteTarget>,
        keys: X25519KeyPair,
        mode: PairMode,
        secret: Secret,
        deviceName: String,
        expectedHostFingerprint: String? = if (mode == PairMode.Link) fingerprint else null,
    ): Result<PairSessionResult> {
        if (mode == PairMode.Link && (expectedHostFingerprint == null || !Fingerprint.isValid(expectedHostFingerprint))) {
            val err = ChannelException(
                ChannelReject.BadHandshake,
                message = "PairMode.Link requires a valid expected host fingerprint.",
            )
            _state.value = HostConnectionState.Error(err.message ?: "Invalid fingerprint.")
            return Result.failure(err)
        }
        if (routes.isEmpty()) {
            val err = IllegalStateException("No pairing routes available.")
            _state.value = HostConnectionState.Error(err.message ?: "No pairing routes.")
            return Result.failure(err)
        }
        disconnect()
        _state.value = HostConnectionState.Connecting

        var lastError: Throwable = IllegalStateException("Could not reach host on any pairing route.")
        for (target in routes) {
            val attempt = dialAndPairSingle(target, keys, mode, secret, deviceName, expectedHostFingerprint)
            attempt.onSuccess { (session, hostPub) ->
                if (!isSessionRelayStillValid(session)) {
                    closeSessionQuietly(session)
                    val err = RouteDialException(
                        RouteDialFailure.RelayHttpRefused(401, null, "unauthenticated"),
                    )
                    updateTerminalErrorState(err)
                    return Result.failure(err)
                }
                val hostFp = Fingerprint.derive(hostPub)
                startActor(session)
                return Result.success(
                    PairSessionResult(
                        hostPublicKey = hostPub,
                        hostFingerprint = hostFp,
                        welcome = session.welcome,
                        route = session.route,
                    ),
                )
            }.onFailure { err ->
                lastError = err
                if (err is HostFingerprintMismatchException || err is ChannelException || err is RelayCloseException) {
                    updateTerminalErrorState(err)
                    return Result.failure(err)
                }
            }
        }
        updateTerminalErrorState(lastError)
        return Result.failure(lastError)
    }

    /**
     * Reconnects across enabled [routes], giving higher-priority direct routes (LAN / Tailscale)
     * a short [directHeadStartMs] head-start before dialing Relay when direct routes precede Relay
     * in ordered priority. If all higher-priority direct routes fail earlier, Relay starts
     * immediately; if Relay is ordered first, it dials immediately with zero head-start. The first
     * route to complete Noise_IK + hello/welcome (v1) wins and all losing dials are cancelled cleanly.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun connect(
        routes: List<RouteTarget>,
        keys: PairedHostKeys,
    ): Result<Welcome> {
        if (routes.isEmpty()) {
            val err = IllegalStateException("No enabled routes available.")
            _state.value = HostConnectionState.Error(err.message ?: "No enabled routes.")
            return Result.failure(err)
        }
        disconnect()
        _state.value = HostConnectionState.Connecting

        val relayIndex = routes.indexOfFirst { it.kind == RouteKind.Relay }
        val applyDirectHeadStart = directHeadStartMs > 0L &&
            relayIndex > 0 &&
            routes.subList(0, relayIndex).any { it.kind != RouteKind.Relay }
        val immediateTargets = if (applyDirectHeadStart) routes.subList(0, relayIndex) else routes
        var deferredTargets = if (applyDirectHeadStart) routes.subList(relayIndex, routes.size) else emptyList()

        val raceScope = CoroutineScope(scope.coroutineContext + SupervisorJob())
        val pending = immediateTargets.map { target ->
            target to raceScope.async {
                dialAndConnectSingle(target, keys)
            }
        }.toMutableList()
        val headStartGate = if (deferredTargets.isNotEmpty()) {
            raceScope.async { delay(directHeadStartMs) }
        } else {
            null
        }
        var headStartArmed = headStartGate != null

        fun startDeferredTargets() {
            if (deferredTargets.isEmpty()) return
            headStartArmed = false
            headStartGate?.cancel()
            for (target in deferredTargets) {
                pending.add(target to raceScope.async { dialAndConnectSingle(target, keys) })
            }
            deferredTargets = emptyList()
        }

        try {
            var lastFailure: Throwable = IllegalStateException("All routes failed.")
            var rateLimitFailure: Throwable? = null
            var winner: LiveSession? = null

            while ((pending.isNotEmpty() || deferredTargets.isNotEmpty()) && winner == null) {
                if (pending.isEmpty()) {
                    startDeferredTargets()
                }
                val completed = select<Pair<RouteTarget, Result<LiveSession>>?> {
                    for ((target, deferred) in pending) {
                        deferred.onAwait { res -> target to res }
                    }
                    if (headStartArmed && headStartGate != null) {
                        headStartGate.onAwait { null }
                    }
                }
                if (completed == null) {
                    startDeferredTargets()
                    continue
                }
                val (completedTarget, result) = completed
                pending.removeAll { it.first == completedTarget }
                result.onSuccess { session ->
                    if (isSessionRelayStillValid(session)) {
                        winner = session
                    } else {
                        closeSessionQuietly(session)
                        lastFailure = RouteDialException(
                            RouteDialFailure.RelayHttpRefused(401, null, "unauthenticated"),
                        )
                    }
                }.onFailure { err ->
                    lastFailure = err
                    if (err is RouteDialException &&
                        err.failure is RouteDialFailure.RelayHttpRefused &&
                        err.failure.statusCode == 429
                    ) {
                        rateLimitFailure = err
                    }
                }
            }

            val winning = winner
            if (winning != null) {
                startActor(winning)
                return Result.success(winning.welcome)
            }
            val effectiveFailure = rateLimitFailure ?: lastFailure
            updateTerminalErrorState(effectiveFailure)
            return Result.failure(effectiveFailure)
        } finally {
            headStartGate?.cancel()
            for ((_, deferred) in pending) {
                deferred.cancel()
                deferred.invokeOnCompletion {
                    if (!deferred.isCancelled) {
                        deferred.getCompleted().getOrNull()?.let { closeSessionQuietly(it) }
                    }
                }
            }
            raceScope.cancel()
        }
    }

    /**
     * Probes routes strictly higher priority than the currently active route. If a higher-priority
     * route authenticates with Noise_IK + hello/welcome (v1), swaps it into the live actor cleanly.
     * If the actor disconnects while probing, closes the orphan probe socket and returns `null`.
     */
    suspend fun probeHigherPriorityRoutes(
        orderedRoutes: List<RouteTarget>,
        keys: PairedHostKeys,
        isRouteStillAllowed: (RouteTarget) -> Boolean = { true },
    ): RouteKind? {
        val active = currentRoute ?: return null
        val activeIndex = orderedRoutes.indexOfFirst { it.kind == active }
        if (activeIndex <= 0) return null
        val higherRoutes = orderedRoutes.subList(0, activeIndex)
        for (target in higherRoutes) {
            if (!isRouteStillAllowed(target)) continue
            val session = dialAndConnectSingle(target, keys).getOrNull() ?: continue
            val eligibilityCheck: () -> Boolean = {
                isRouteStillAllowed(target) && isSessionRelayStillValid(session)
            }
            if (!eligibilityCheck()) {
                closeSessionQuietly(session)
                continue
            }
            val ack = CompletableDeferred<Boolean>()
            val handle = synchronized(actorLock) { activeActor }
            if (handle == null || !handle.commands.trySend(ActorCmd.UpgradeSession(session, eligibilityCheck, ack)).isSuccess) {
                closeSessionQuietly(session)
                return null
            }
            val swapped = ack.await()
            if (swapped) {
                return session.route
            }
            // Actor closed the rejected/drained session, or close defensively.
            closeSessionQuietly(session)
            if (synchronized(actorLock) { activeActor } == null) return null
        }
        return null
    }

    override fun submitPhoto(
        connectionId: Long,
        timeoutMs: Long?,
        shouldDispatch: (() -> Boolean)?,
        build: (Long) -> ClientMessage,
    ): DispatchedPhotoRequest {
        val written = CompletableDeferred<OutboundWriteStatus>()
        val response = enqueueRequest(
            written = written,
            expectedConnectionId = connectionId,
            shouldDispatch = shouldDispatch,
            timeoutMs = timeoutMs ?: photoRequestTimeoutMs,
            rejectOnReplacedChannel = true,
            build = build,
        )
        return DispatchedPhotoRequest(written = written, response = response)
    }

    internal fun enqueueRequest(build: (Long) -> ClientMessage): CompletableDeferred<Result<JsonElement>> =
        enqueueRequest(written = null, expectedConnectionId = null, shouldDispatch = null, build = build)

    internal fun enqueueRequest(
        written: CompletableDeferred<OutboundWriteStatus>? = null,
        expectedConnectionId: Long? = null,
        shouldDispatch: (() -> Boolean)? = null,
        timeoutMs: Long? = null,
        rejectOnReplacedChannel: Boolean = false,
        build: (Long) -> ClientMessage,
    ): CompletableDeferred<Result<JsonElement>> {
        val deferred = CompletableDeferred<Result<JsonElement>>()
        if (shouldDispatch?.invoke() == false) {
            written?.complete(OutboundWriteStatus.Cancelled)
            deferred.complete(Result.failure(CancellationException("Request cancelled before dispatch.")))
            return deferred
        }
        val handle = synchronized(actorLock) { activeActor }
        if (handle == null) {
            written?.complete(if (rejectOnReplacedChannel) OutboundWriteStatus.Cancelled else OutboundWriteStatus.Failed)
            val err = if (rejectOnReplacedChannel) {
                ChannelReplacedException("Host is not connected.")
            } else {
                IllegalStateException("Host is not connected.")
            }
            deferred.complete(Result.failure(err))
            return deferred
        }
        val id = nextRequestId.getAndIncrement()
        val msg = build(id)
        if (!handle.commands.trySend(
                ActorCmd.SendRequest(
                    id = id,
                    message = msg,
                    response = deferred,
                    written = written,
                    expectedConnectionId = expectedConnectionId,
                    shouldDispatch = shouldDispatch,
                    timeoutMs = timeoutMs,
                    rejectOnReplacedChannel = rejectOnReplacedChannel,
                ),
            ).isSuccess
        ) {
            written?.complete(if (rejectOnReplacedChannel) OutboundWriteStatus.Cancelled else OutboundWriteStatus.Failed)
            val err = if (rejectOnReplacedChannel) {
                ChannelReplacedException("Host is not connected.")
            } else {
                IllegalStateException("Host is not connected.")
            }
            deferred.complete(Result.failure(err))
        }
        return deferred
    }

    suspend fun request(build: (Long) -> ClientMessage): Result<JsonElement> =
        enqueueRequest(build).await()

    suspend fun ping(): Result<Int> {
        val handle = synchronized(actorLock) { activeActor }
            ?: return Result.failure(IllegalStateException("Host is not connected."))
        val id = nextRequestId.getAndIncrement()
        val deferred = CompletableDeferred<Result<Int>>()
        if (!handle.commands.trySend(ActorCmd.SendPing(id, deferred)).isSuccess) {
            return Result.failure(IllegalStateException("Host is not connected."))
        }
        return try {
            deferred.await()
        } catch (cancelled: CancellationException) {
            deferred.cancel()
            handle.commands.trySend(ActorCmd.CancelPing(id))
            throw cancelled
        }
    }

    fun acknowledgeReceipt(token: ReceiptToken) {
        val handle = synchronized(actorLock) { activeActor } ?: return
        handle.commands.trySend(ActorCmd.AckReceipt(token))
    }

    suspend fun disconnect(
        detaching: Collection<String> = emptyList(),
        flushPendingDetaches: Boolean = detaching.isNotEmpty(),
        settleClose: Boolean = true,
    ) {
        val handle = synchronized(actorLock) { activeActor } ?: run {
            _state.value = HostConnectionState.Disconnected
            return
        }
        if (!handle.job.isCompleted) {
            val sessionsToDetach = detaching.distinct()
            val ack = CompletableDeferred<Unit>()
            if (handle.commands.trySend(
                    ActorCmd.Disconnect(sessionsToDetach, flushPendingDetaches, settleClose, ack),
                ).isSuccess
            ) {
                handle.job.start()
                val willFlush = flushPendingDetaches || sessionsToDetach.isNotEmpty()
                val timeoutMs = (if (settleClose) closeSettleTimeoutMs else 0L) +
                    (if (willFlush) detachFlushTimeoutMs else 0L) + 500L
                withTimeoutOrNull(timeoutMs) { ack.await() }
            }
            handle.job.join()
        }
        currentRoute = null
        _state.value = HostConnectionState.Disconnected
    }

    fun close() {
        val handle = synchronized(actorLock) {
            val cur = activeActor
            activeActor = null
            cur
        }
        handle?.commands?.close()
        handle?.job?.cancel()
        scope.cancel()
        _eventChannel.close()
    }

    private fun startActor(initialSession: LiveSession) {
        val cmdChannel = Channel<ActorCmd>(capacity = Channel.UNLIMITED)
        lateinit var handle: ActorHandle

        val job = scope.launch(start = CoroutineStart.LAZY) {
            var session = initialSession
            val pendingRequests = LinkedHashMap<Long, CompletableDeferred<Result<JsonElement>>>()
            val pendingTimeouts = LinkedHashMap<Long, Job>()
            val pendingDetachRequests = LinkedHashMap<Long, String>()
            val pendingPings = LinkedHashMap<Long, ActorCmd.SendPing>()
            val outboundQueue = ArrayDeque<OutboundMessage>()
            var writingPing: ActorCmd.SendPing? = null
            var writingAck: CompletableDeferred<OutboundWriteStatus>? = null
            val incomingMessages = ArrayDeque<HostMessage?>()
            var running = true
            var closingReason: ClosingReason? = null
            var terminalState: HostConnectionState = HostConnectionState.Disconnected
            var pendingReceipt: ReceiptToken? = null

            fun cancelOutboundMessage(msg: OutboundMessage) {
                if (msg.ping != null) {
                    pendingPings.remove(msg.ping.id)
                    return
                }
                msg.requestId?.let { reqId ->
                    pendingRequests.remove(reqId)
                    pendingTimeouts.remove(reqId)?.cancel()
                    pendingDetachRequests.remove(reqId)
                }
                msg.written?.complete(OutboundWriteStatus.Cancelled)
                val replaced = msg.rejectOnReplacedChannel &&
                    msg.expectedConnectionId != null &&
                    session.connectionId != msg.expectedConnectionId
                val err: Throwable = if (replaced) {
                    ChannelReplacedException()
                } else {
                    CancellationException("Request cancelled before dispatch.")
                }
                msg.response?.complete(Result.failure(err))
            }

            fun isOutboundCancelled(msg: OutboundMessage): Boolean =
                msg.ping?.response?.isCancelled == true ||
                    msg.response?.isCancelled == true ||
                    (msg.expectedConnectionId != null && session.connectionId != msg.expectedConnectionId) ||
                    msg.shouldDispatch?.invoke() == false

            suspend fun flushOutgoing() {
                while (true) {
                    if (session.channel.sending() || session.channel.hasPendingCredit()) {
                        val frame = session.channel.nextFrame(clockMs()) ?: break
                        // Credit records can precede a queued ping, and a ping can itself span a credit boundary.
                        val finishedMessage = !session.channel.sending()
                        val ping = writingPing?.takeIf { finishedMessage }
                        if (ping != null) {
                            writingPing = null
                            ping.sentAtMs = monotonicMs()
                        }
                        val writtenAck = writingAck?.takeIf { finishedMessage }
                        if (writtenAck != null) {
                            writingAck = null
                        }
                        if (!session.connection.send(frame)) {
                            writtenAck?.complete(OutboundWriteStatus.Failed)
                            writingAck?.complete(OutboundWriteStatus.Failed)
                            writingAck = null
                            if (ping != null) {
                                pendingPings.remove(ping.id)
                                ping.response.complete(Result.failure(IllegalStateException("Failed to send ping.")))
                            }
                            break
                        }
                        writtenAck?.complete(OutboundWriteStatus.Written)
                        continue
                    }

                    // Recheck revocable guards and connection ID at the last cancellable point, including after credit waits.
                    while (outboundQueue.isNotEmpty() && isOutboundCancelled(outboundQueue.first())) {
                        cancelOutboundMessage(outboundQueue.removeFirst())
                    }
                    val next = outboundQueue.firstOrNull() ?: break
                    if (!session.channel.canStartMessage(next.bytes.size)) break
                    outboundQueue.removeFirst()
                    session.channel.queueMessage(next.bytes)
                    writingPing = next.ping
                    writingAck = next.written
                }
            }

            fun completePing(id: Long, receivedAtMs: Long) {
                val ping = pendingPings[id] ?: return
                val sentAtMs = ping.sentAtMs ?: return
                pendingPings.remove(id)
                if (ping.response.isCancelled) return
                val rtt = elapsedRttMs(sentAtMs, receivedAtMs)
                val cur = _state.value
                if (cur is HostConnectionState.Connected) _state.value = cur.copy(rttMs = rtt)
                ping.response.complete(Result.success(rtt))
            }

            fun deferTerminal(msg: HostMessage, id: String, seq: Long) {
                val token = ReceiptToken(session.connectionId, id, seq, globalNextFrameId.getAndIncrement())
                pendingReceipt = token
                _eventChannel.trySend(HostEvent.Message(msg, receipt = token))
            }

            suspend fun deliverMessage(msg: HostMessage?) {
                if (deferTerminalHandled) {
                    when (msg) {
                        is HostMessage.SnapshotPush -> return deferTerminal(msg, msg.value.session, msg.value.seq)
                        is HostMessage.OutputPush -> return deferTerminal(msg, msg.value.session, msg.value.seq)
                        else -> Unit
                    }
                }

                session.channel.markHandled()
                flushOutgoing()
                when (msg) {
                    null, is HostMessage.PongMessage -> Unit
                    is HostMessage.Result -> {
                        pendingDetachRequests.remove(msg.value.id)?.let { sid ->
                            _eventChannel.trySend(HostEvent.Detached(session.connectionId, sid))
                        }
                        pendingTimeouts.remove(msg.value.id)?.cancel()
                        pendingRequests.remove(msg.value.id)?.complete(Result.success(msg.value.result))
                    }
                    is HostMessage.Error -> {
                        val reqId = msg.value.id
                        if (reqId != null) {
                            pendingDetachRequests.remove(reqId)?.let { sid ->
                                _eventChannel.trySend(HostEvent.Detached(session.connectionId, sid))
                            }
                            pendingTimeouts.remove(reqId)?.cancel()
                            pendingRequests.remove(reqId)?.complete(Result.failure(CompanionErrorException(msg.value)))
                        } else {
                            _eventChannel.trySend(HostEvent.Message(msg))
                        }
                    }
                    is HostMessage.ClosingNotice -> {
                        val reason = msg.value.reason.effective()
                        terminalState = when (reason) {
                            ClosingReason.Paused -> HostConnectionState.Paused(reason)
                            ClosingReason.RouteDisabled -> HostConnectionState.RouteDisabled(session.route)
                            else -> return
                        }
                        closingReason = reason
                        _eventChannel.trySend(HostEvent.ClosingReceived(reason))
                        settleClose(session.connection, session.channel)
                        running = false
                    }
                    else -> _eventChannel.trySend(HostEvent.Message(msg))
                }
            }

            fun failAllPending(reason: String) {
                val err = IllegalStateException(reason)
                for ((_, job) in pendingTimeouts) job.cancel()
                pendingTimeouts.clear()
                for ((_, d) in pendingRequests) d.complete(Result.failure(err))
                pendingRequests.clear()
                pendingDetachRequests.clear()
                for ((_, p) in pendingPings) p.response.complete(Result.failure(err))
                pendingPings.clear()
                writingPing = null
                writingAck?.complete(OutboundWriteStatus.Failed)
                writingAck = null
                for (msg in outboundQueue) {
                    val status = if (msg.rejectOnReplacedChannel || msg.shouldDispatch?.invoke() == false) {
                        OutboundWriteStatus.Cancelled
                    } else {
                        OutboundWriteStatus.Failed
                    }
                    msg.written?.complete(status)
                }
                outboundQueue.clear()
                incomingMessages.clear()
            }

            fun drainClosedCommands(reason: String) {
                val err = IllegalStateException(reason)
                while (true) {
                    val cmd = cmdChannel.tryReceive().getOrNull() ?: break
                    when (cmd) {
                        is ActorCmd.SendRequest -> {
                            val cancelled = cmd.shouldDispatch?.invoke() == false
                            cmd.written?.complete(
                                if (cancelled || cmd.rejectOnReplacedChannel) OutboundWriteStatus.Cancelled else OutboundWriteStatus.Failed,
                            )
                            cmd.response.complete(
                                Result.failure(
                                    when {
                                        cancelled -> CancellationException("Request cancelled before dispatch.")
                                        cmd.rejectOnReplacedChannel -> ChannelReplacedException(reason)
                                        else -> err
                                    },
                                ),
                            )
                        }
                        is ActorCmd.ExpireRequest -> Unit
                        is ActorCmd.SendPing -> cmd.response.complete(Result.failure(err))
                        is ActorCmd.UpgradeSession -> {
                            closeSessionQuietly(cmd.session)
                            cmd.ack.complete(false)
                        }
                        is ActorCmd.Disconnect -> cmd.ack.complete(Unit)
                        is ActorCmd.AckReceipt, is ActorCmd.CancelPing -> Unit
                    }
                }
            }

            try {
                while (running) {
                    if (pendingReceipt == null && incomingMessages.isNotEmpty()) {
                        deliverMessage(incomingMessages.removeFirst())
                        continue
                    }
                    select<Unit> {
                        cmdChannel.onReceiveCatching { received ->
                            when (val cmd = received.getOrNull()) {
                                null -> running = false
                                is ActorCmd.SendRequest -> {
                                    if (cmd.expectedConnectionId != null && session.connectionId != cmd.expectedConnectionId) {
                                        cmd.written?.complete(OutboundWriteStatus.Cancelled)
                                        val err: Throwable = if (cmd.rejectOnReplacedChannel) {
                                            ChannelReplacedException()
                                        } else {
                                            CancellationException("Request cancelled before dispatch.")
                                        }
                                        cmd.response.complete(Result.failure(err))
                                        return@onReceiveCatching
                                    }
                                    if (cmd.response.isCancelled || cmd.shouldDispatch?.invoke() == false) {
                                        cmd.written?.complete(OutboundWriteStatus.Cancelled)
                                        cmd.response.complete(
                                            Result.failure(CancellationException("Request cancelled before dispatch.")),
                                        )
                                        return@onReceiveCatching
                                    }
                                    val requiredFeatures = cmd.message.requiredDispatchFeatures()
                                    if (requiredFeatures != null && requiredFeatures.any { it !in session.welcome.features }) {
                                        cmd.written?.complete(OutboundWriteStatus.Cancelled)
                                        cmd.response.complete(
                                            Result.failure(
                                                CompanionErrorException(
                                                    ErrorMessage(
                                                        id = cmd.id,
                                                        code = ErrorCode.UnknownRequest,
                                                        message = "The computer does not serve ${cmd.message.wireType}.",
                                                    ),
                                                ),
                                            ),
                                        )
                                        return@onReceiveCatching
                                    }
                                    pendingRequests[cmd.id] = cmd.response
                                    if (cmd.message is ClientMessage.Detach) {
                                        pendingDetachRequests[cmd.id] = cmd.message.request.session
                                    }
                                    val effectiveTimeoutMs = cmd.timeoutMs
                                        ?: if (cmd.message.usesPhotoTimeout) photoRequestTimeoutMs else null
                                    if (effectiveTimeoutMs != null && effectiveTimeoutMs > 0L) {
                                        val reqConnId = session.connectionId
                                        pendingTimeouts[cmd.id] = scope.launch {
                                            delay(effectiveTimeoutMs)
                                            cmdChannel.trySend(ActorCmd.ExpireRequest(cmd.id, reqConnId))
                                        }
                                    }
                                    try {
                                        outboundQueue.addLast(
                                            OutboundMessage(
                                                bytes = ClientMessage.encodeToBytes(cmd.message),
                                                requestId = cmd.id,
                                                expectedConnectionId = cmd.expectedConnectionId,
                                                shouldDispatch = cmd.shouldDispatch,
                                                written = cmd.written,
                                                response = cmd.response,
                                                rejectOnReplacedChannel = cmd.rejectOnReplacedChannel,
                                            ),
                                        )
                                        flushOutgoing()
                                    } catch (err: Throwable) {
                                        pendingRequests.remove(cmd.id)
                                        pendingTimeouts.remove(cmd.id)?.cancel()
                                        pendingDetachRequests.remove(cmd.id)
                                        cmd.written?.complete(OutboundWriteStatus.Failed)
                                        cmd.response.complete(Result.failure(err))
                                    }
                                }
                                is ActorCmd.ExpireRequest -> {
                                    if (session.connectionId != cmd.connectionId) return@onReceiveCatching
                                    pendingTimeouts.remove(cmd.id)?.cancel()
                                    val queued = outboundQueue.firstOrNull { it.requestId == cmd.id }
                                    if (queued != null) {
                                        outboundQueue.remove(queued)
                                        queued.written?.complete(OutboundWriteStatus.Cancelled)
                                    }
                                    pendingDetachRequests.remove(cmd.id)
                                    pendingRequests.remove(cmd.id)?.complete(
                                        Result.failure(PhotoRequestTimeoutException()),
                                    )
                                }
                                is ActorCmd.SendPing -> {
                                    if (cmd.response.isCancelled) return@onReceiveCatching
                                    pendingPings[cmd.id] = cmd
                                    try {
                                        val bytes = ClientMessage.encodeToBytes(ClientMessage.Ping(PingRequest(cmd.id)))
                                        outboundQueue.addLast(OutboundMessage(bytes, cmd))
                                        flushOutgoing()
                                    } catch (err: Throwable) {
                                        pendingPings.remove(cmd.id)
                                        cmd.response.complete(Result.failure(err))
                                    }
                                }
                                is ActorCmd.CancelPing -> pendingPings.remove(cmd.id)
                                is ActorCmd.AckReceipt -> {
                                    if (pendingReceipt == cmd.token && session.connectionId == cmd.token.connectionId) {
                                        pendingReceipt = null
                                        session.channel.markHandled()
                                        flushOutgoing()
                                    }
                                }
                                is ActorCmd.UpgradeSession -> {
                                    if (!cmd.isStillAllowed()) {
                                        closeSessionQuietly(cmd.session)
                                        cmd.ack.complete(false)
                                    } else {
                                        val old = session
                                        session = cmd.session
                                        currentRoute = session.route
                                        pendingReceipt = null
                                        failAllPending("Upgraded route from ${old.route} to ${session.route}.")
                                        // Publish the adopted route BEFORE awaiting old-socket close so
                                        // concurrent reconciliation sees the new route immediately.
                                        _state.value = HostConnectionState.Connected(
                                            route = session.route,
                                            welcome = session.welcome,
                                        )
                                        settleClose(old.connection, old.channel)
                                        if (!cmd.isStillAllowed()) {
                                            closeSessionQuietly(session)
                                            terminalState = HostConnectionState.Disconnected
                                            cmd.ack.complete(false)
                                            running = false
                                        } else {
                                            _eventChannel.trySend(
                                                HostEvent.RouteUpgraded(
                                                    connectionId = session.connectionId,
                                                    from = old.route,
                                                    to = session.route,
                                                    welcome = session.welcome,
                                                ),
                                            )
                                            cmd.ack.complete(true)
                                        }
                                    }
                                }
                                is ActorCmd.Disconnect -> {
                                    val shouldFlush = cmd.flushPendingDetaches || cmd.detaching.isNotEmpty()
                                    if (shouldFlush) {
                                        val pendingDetachIds = HashSet<Long>()
                                        val alreadyDetachingSessions = HashSet<String>()
                                        if (cmd.flushPendingDetaches) {
                                            pendingDetachIds.addAll(pendingDetachRequests.keys)
                                            alreadyDetachingSessions.addAll(pendingDetachRequests.values)
                                        }
                                        for (sessionId in cmd.detaching) {
                                            if (!alreadyDetachingSessions.add(sessionId)) continue
                                            val reqId = nextRequestId.getAndIncrement()
                                            runCatching {
                                                ClientMessage.encodeToBytes(
                                                    ClientMessage.Detach(SessionRequest(reqId, sessionId)),
                                                )
                                            }.onSuccess { bytes ->
                                                pendingDetachIds.add(reqId)
                                                outboundQueue.addLast(OutboundMessage(bytes))
                                            }
                                        }
                                        if (pendingDetachIds.isNotEmpty()) {
                                            // Retire every unhandled receive slot (including read-ahead slots from
                                            // incomingMessages) before calling onFrame(..., allowReadAhead = false).
                                            if (pendingReceipt != null) {
                                                pendingReceipt = null
                                                session.channel.markHandled()
                                            }
                                            while (incomingMessages.isNotEmpty()) {
                                                val buffered = incomingMessages.removeFirst()
                                                when (buffered) {
                                                    is HostMessage.Result -> {
                                                        pendingDetachIds.remove(buffered.value.id)
                                                        pendingDetachRequests.remove(buffered.value.id)
                                                    }
                                                    is HostMessage.Error -> {
                                                        buffered.value.id?.let { id ->
                                                            pendingDetachIds.remove(id)
                                                            pendingDetachRequests.remove(id)
                                                        }
                                                    }
                                                    else -> Unit
                                                }
                                                session.channel.markHandled()
                                            }
                                            flushOutgoing()
                                            withTimeoutOrNull(detachFlushTimeoutMs) {
                                                while (pendingDetachIds.isNotEmpty()) {
                                                    val frame = session.connection.incoming.receiveCatching().getOrNull() ?: break
                                                    when (frame) {
                                                        is TransportFrame.Binary -> {
                                                            val result = runCatching {
                                                                session.channel.onFrame(frame.bytes)
                                                            }
                                                            if (result.isFailure) break
                                                            when (val event = result.getOrNull()) {
                                                                is ChannelEvent.Message -> {
                                                                    session.channel.markHandled()
                                                                    when (val msg = HostMessage.decode(event.payload).getOrNull()) {
                                                                        is HostMessage.Result -> {
                                                                            pendingDetachIds.remove(msg.value.id)
                                                                            pendingDetachRequests.remove(msg.value.id)
                                                                        }
                                                                        is HostMessage.Error -> msg.value.id?.let { id ->
                                                                            pendingDetachIds.remove(id)
                                                                            pendingDetachRequests.remove(id)
                                                                        }
                                                                        else -> Unit
                                                                    }
                                                                }
                                                                is ChannelEvent.Rejected -> break
                                                                else -> Unit
                                                            }
                                                            flushOutgoing()
                                                        }
                                                        is TransportFrame.Closed, is TransportFrame.Failure -> break
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    if (cmd.settleClose) {
                                        settleClose(session.connection, session.channel)
                                    } else {
                                        closeSessionQuietly(session)
                                    }
                                    terminalState = HostConnectionState.Disconnected
                                    cmd.ack.complete(Unit)
                                    running = false
                                }
                            }
                        }

                        if (pendingReceipt == null ||
                            (pendingPings.isNotEmpty() && incomingMessages.lastOrNull() !is HostMessage.ClosingNotice)
                        ) {
                            session.connection.incoming.onReceiveCatching { received ->
                                val frame = received.getOrNull()
                                if (frame == null) {
                                    terminalState = closingReason?.let { HostConnectionState.Paused(it) }
                                        ?: HostConnectionState.Disconnected
                                    running = false
                                } else {
                                    when (frame) {
                                        is TransportFrame.Binary -> {
                                            val event = try {
                                                session.channel.onFrame(frame.bytes, allowReadAhead = pendingReceipt != null)
                                            } catch (err: Throwable) {
                                                terminalState = HostConnectionState.Error(err.message ?: "Channel error.")
                                                running = false
                                                null
                                            }
                                            when (event) {
                                                is ChannelEvent.Message -> {
                                                    val msg = HostMessage.decode(event.payload).getOrNull()
                                                    if (msg is HostMessage.PongMessage) {
                                                        completePing(msg.value.id, monotonicMs())
                                                    }
                                                    // Keep a FIFO credit slot even for a pong that completed out of order.
                                                    incomingMessages.addLast(msg)
                                                }
                                                is ChannelEvent.Rejected -> {
                                                    // Plaintext reject never wipes saved keys.
                                                    terminalState = if (event.reject == ChannelReject.UnknownDevice) {
                                                        HostConnectionState.Revoked(event.rawReason)
                                                    } else {
                                                        HostConnectionState.Error("Rejected: ${event.rawReason}")
                                                    }
                                                    running = false
                                                }
                                                else -> Unit
                                            }
                                            if (running) flushOutgoing()
                                        }
                                        is TransportFrame.Closed -> {
                                            terminalState = when {
                                                closingReason == ClosingReason.Paused -> HostConnectionState.Paused(ClosingReason.Paused)
                                                closingReason == ClosingReason.RouteDisabled -> HostConnectionState.RouteDisabled(session.route)
                                                session.route == RouteKind.Relay -> {
                                                    val st = classifyRelayCloseToState(frame.code)
                                                    if (st is HostConnectionState.RelaySignedOut) {
                                                        session.relayAuth?.let { (origin, cred) ->
                                                            onRelayUnauthenticated?.invoke(origin, cred)
                                                        }
                                                    }
                                                    st
                                                }
                                                else -> HostConnectionState.Disconnected
                                            }
                                            running = false
                                        }
                                        is TransportFrame.Failure -> {
                                            terminalState = closingReason?.let { HostConnectionState.Paused(it) }
                                                ?: HostConnectionState.Error(frame.cause.message ?: "Connection lost.")
                                            running = false
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                terminalState = HostConnectionState.Disconnected
            } finally {
                synchronized(actorLock) {
                    if (activeActor === handle) {
                        activeActor = null
                    }
                    cmdChannel.close()
                }
                failAllPending("Host connection closed.")
                drainClosedCommands("Host connection closed.")
                closeSessionQuietly(session)
                currentRoute = null
                _state.value = terminalState
                _eventChannel.trySend(HostEvent.Disconnected(terminalState))
            }
        }
        handle = ActorHandle(cmdChannel, job)
        synchronized(actorLock) {
            activeActor = handle
        }
        currentRoute = initialSession.route
        _state.value = HostConnectionState.Connected(
            route = initialSession.route,
            welcome = initialSession.welcome,
        )
        _eventChannel.trySend(
            HostEvent.Connected(
                connectionId = initialSession.connectionId,
                route = initialSession.route,
                welcome = initialSession.welcome,
            ),
        )
        job.start()
    }

    private suspend fun settleClose(connection: WebSocketConnection, channel: SecureChannel) {
        connection.close(1000, "Normal closure")
        withTimeoutOrNull(closeSettleTimeoutMs) {
            for (frame in connection.incoming) {
                if (frame is TransportFrame.Closed || frame is TransportFrame.Failure) break
            }
        }
        connection.cancel()
        channel.close()
    }

    private fun closeSessionQuietly(session: LiveSession) {
        try {
            session.connection.close(1000, "")
            session.connection.cancel()
        } catch (_: Throwable) {
        }
        session.channel.close()
    }

    private suspend fun dialAndPairSingle(
        target: RouteTarget,
        keys: X25519KeyPair,
        mode: PairMode,
        secret: Secret,
        deviceName: String,
        expectedHostFingerprint: String?,
    ): Result<Pair<LiveSession, ByteArray>> {
        val dialResult = dialTarget(target, handshakeTimeoutMs)
        val conn = when (dialResult) {
            is RouteDialResult.Connected -> dialResult.connection
            is RouteDialResult.Failed -> return Result.failure(RouteDialException(dialResult.failure))
        }
        val (channel, opener) = SecureChannel.startPair(
            keys = NoiseKeys(keys.privateKeyCopy()),
            mode = mode,
            secret = secret.value,
            deviceName = deviceName,
            expectedHostFingerprint = expectedHostFingerprint,
        )
        val relayAuth = (target as? RouteTarget.Relay)?.let { it.origin to it.credential }
        return try {
            if (!conn.send(opener)) {
                throw sendFailureOrRelayClose(conn, target.kind, relayAuth, "Failed to send pair opener.")
            }
            val replyBytes = receiveBinaryFrame(conn, target.kind, relayAuth, handshakeTimeoutMs)
            val event = channel.onFrame(replyBytes)
            val paired = when (event) {
                is ChannelEvent.Paired -> event
                is ChannelEvent.Rejected -> throw ChannelException(
                    reject = event.reject ?: ChannelReject.BadHandshake,
                    rawReason = event.rawReason,
                )
                else -> throw ChannelException(ChannelReject.BadHandshake)
            }
            if (!conn.send(paired.pairFinishFrame)) {
                throw sendFailureOrRelayClose(conn, target.kind, relayAuth, "Failed to send pair finish.")
            }
            val welcome = exchangeHelloWelcome(conn, channel, target.kind, relayAuth, handshakeTimeoutMs)
            Result.success(
                LiveSession(
                    connectionId = globalNextConnectionId.getAndIncrement(),
                    route = target.kind,
                    connection = conn,
                    channel = channel,
                    welcome = welcome,
                    relayAuth = relayAuth,
                ) to paired.hostPublicKey,
            )
        } catch (err: Throwable) {
            conn.cancel()
            channel.close()
            if (err is CancellationException) throw err
            Result.failure(err)
        }
    }

    private fun connectTimeoutFor(routeKind: RouteKind): Long = when (routeKind) {
        RouteKind.Lan -> lanConnectTimeoutMs
        RouteKind.Tailscale -> tailscaleConnectTimeoutMs
        RouteKind.Relay -> handshakeTimeoutMs
    }

    private suspend fun dialAndConnectSingle(
        target: RouteTarget,
        keys: PairedHostKeys,
    ): Result<LiveSession> {
        val timeoutMs = connectTimeoutFor(target.kind)
        return withTimeoutOrNull(timeoutMs) {
            val dialResult = dialTarget(target, timeoutMs)
            val conn = when (dialResult) {
                is RouteDialResult.Connected -> dialResult.connection
                is RouteDialResult.Failed -> return@withTimeoutOrNull Result.failure(RouteDialException(dialResult.failure))
            }
            val clientPair = keys.clientKeyPair()
            val (channel, connectFrame) = SecureChannel.startConnect(
                keys = NoiseKeys(clientPair.privateKeyCopy()),
                hostPublicKey = keys.hostPublicKey(),
            )
            clientPair.zeroize()
            val relayAuth = (target as? RouteTarget.Relay)?.let { it.origin to it.credential }
            try {
                if (!conn.send(connectFrame)) {
                    throw sendFailureOrRelayClose(conn, target.kind, relayAuth, "Failed to send connect frame.")
                }
                val acceptBytes = receiveBinaryFrame(conn, target.kind, relayAuth, timeoutMs)
                when (val event = channel.onFrame(acceptBytes)) {
                    ChannelEvent.Connected -> Unit
                    is ChannelEvent.Rejected -> throw ChannelException(
                        reject = event.reject ?: ChannelReject.BadHandshake,
                        rawReason = event.rawReason,
                    )
                    else -> throw ChannelException(ChannelReject.BadHandshake)
                }
                val welcome = exchangeHelloWelcome(conn, channel, target.kind, relayAuth, timeoutMs)
                Result.success(
                    LiveSession(
                        connectionId = globalNextConnectionId.getAndIncrement(),
                        route = target.kind,
                        connection = conn,
                        channel = channel,
                        welcome = welcome,
                        relayAuth = relayAuth,
                    ),
                )
            } catch (err: Throwable) {
                conn.cancel()
                channel.close()
                if (err is CancellationException) throw err
                Result.failure(err)
            }
        } ?: Result.failure(
            RouteDialException(
                RouteDialFailure.DirectFailure(DirectProbeFailureKind.TimedOut, "Connection timed out."),
            ),
        )
    }

    private suspend fun exchangeHelloWelcome(
        conn: WebSocketConnection,
        channel: SecureChannel,
        routeKind: RouteKind,
        relayAuth: Pair<String, Secret>?,
        timeoutMs: Long,
    ): Welcome {
        val hello = ClientMessage.HelloMessage(androidHello(helloBuild))
        channel.queueMessage(ClientMessage.encodeToBytes(hello))
        for (frame in channel.drainOutgoingFrames(clockMs())) {
            if (!conn.send(frame)) throw sendFailureOrRelayClose(conn, routeKind, relayAuth, "Failed to send hello.")
        }
        while (true) {
            val frameBytes = receiveBinaryFrame(conn, routeKind, relayAuth, timeoutMs)
            when (val event = channel.onFrame(frameBytes)) {
                null -> {
                    for (out in channel.drainOutgoingFrames(clockMs())) conn.send(out)
                }
                is ChannelEvent.Message -> {
                    channel.markHandled()
                    for (out in channel.drainOutgoingFrames(clockMs())) conn.send(out)
                    return when (val msg = HostMessage.decode(event.payload).getOrThrow()) {
                        is HostMessage.WelcomeMessage -> {
                            if (msg.value.version != PROTOCOL_VERSION) {
                                throw ChannelException(
                                    ChannelReject.BadHandshake,
                                    message = "Unsupported companion protocol version: ${msg.value.version}.",
                                )
                            }
                            msg.value
                        }
                        is HostMessage.Error -> throw CompanionErrorException(msg.value)
                        else -> throw ChannelException(ChannelReject.BadHandshake, message = "Expected welcome message.")
                    }
                }
                is ChannelEvent.Rejected -> throw ChannelException(
                    reject = event.reject ?: ChannelReject.BadHandshake,
                    rawReason = event.rawReason,
                )
                else -> throw ChannelException(ChannelReject.BadHandshake)
            }
        }
    }

    private fun isSessionRelayStillValid(session: LiveSession): Boolean {
        val auth = session.relayAuth ?: return true
        return isRelayCredentialValid?.invoke(auth.first, auth.second) != false
    }

    private suspend fun dialTarget(target: RouteTarget, timeoutMs: Long): RouteDialResult = when (target) {
        is RouteTarget.Direct -> DirectRoute.dial(dialer, target.kind, target.endpoint, timeoutMs)
        is RouteTarget.Relay -> {
            if (isRelayCredentialValid != null && !isRelayCredentialValid.invoke(target.origin, target.credential)) {
                RouteDialResult.Failed(
                    RouteKind.Relay,
                    RouteDialFailure.RelayHttpRefused(
                        statusCode = 401,
                        retryAfterSeconds = null,
                        code = "unauthenticated",
                    ),
                )
            } else {
                val remaining = relayCooldown.remainingSeconds(target.origin)
                if (remaining != null) {
                    RouteDialResult.Failed(
                        RouteKind.Relay,
                        RouteDialFailure.RelayHttpRefused(
                            statusCode = 429,
                            retryAfterSeconds = remaining,
                            code = "rate_limited",
                        ),
                    )
                } else {
                    val res = RelayRoute.dial(dialer, target.origin, target.relayHostId, target.credential, timeoutMs)
                    if (res is RouteDialResult.Failed && res.failure is RouteDialFailure.RelayHttpRefused) {
                        if (res.failure.statusCode == 429) {
                            relayCooldown.recordRateLimit(target.origin, res.failure.retryAfterSeconds ?: 60L)
                        } else if (res.failure.statusCode == 401) {
                            onRelayUnauthenticated?.invoke(target.origin, target.credential)
                        }
                    }
                    res
                }
            }
        }
    }

    private fun sendFailureOrRelayClose(
        conn: WebSocketConnection,
        routeKind: RouteKind,
        relayAuth: Pair<String, Secret>?,
        fallbackMessage: String,
    ): Throwable {
        if (routeKind == RouteKind.Relay) {
            while (true) {
                val queued = conn.incoming.tryReceive().getOrNull() ?: break
                if (queued is TransportFrame.Closed) {
                    val closeCode = RelayCloseCode.fromCode(queued.code)
                    if (closeCode == RelayCloseCode.Unauthenticated) {
                        relayAuth?.let { (origin, cred) -> onRelayUnauthenticated?.invoke(origin, cred) }
                    }
                    return RelayCloseException(closeCode)
                }
                if (queued is TransportFrame.Failure) {
                    return queued.cause
                }
            }
        }
        return IllegalStateException(fallbackMessage)
    }

    private suspend fun receiveBinaryFrame(
        conn: WebSocketConnection,
        routeKind: RouteKind,
        relayAuth: Pair<String, Secret>?,
        timeoutMs: Long,
    ): ByteArray {
        val frame = withTimeoutOrNull(timeoutMs) { conn.incoming.receiveCatching().getOrNull() }
            ?: throw RouteDialException(
                RouteDialFailure.DirectFailure(DirectProbeFailureKind.TimedOut, "Handshake timed out."),
            )
        return when (frame) {
            is TransportFrame.Binary -> frame.bytes
            is TransportFrame.Closed -> {
                if (routeKind == RouteKind.Relay) {
                    val closeCode = RelayCloseCode.fromCode(frame.code)
                    if (closeCode == RelayCloseCode.Unauthenticated) {
                        relayAuth?.let { (origin, cred) -> onRelayUnauthenticated?.invoke(origin, cred) }
                    }
                    throw RelayCloseException(closeCode)
                }
                throw IllegalStateException("Connection closed during handshake (${frame.code}).")
            }
            is TransportFrame.Failure -> throw frame.cause
        }
    }

    private fun updateTerminalErrorState(err: Throwable) {
        _state.value = when (err) {
            is ChannelException -> {
                if (err.reject == ChannelReject.UnknownDevice) {
                    HostConnectionState.Revoked(err.rawReason)
                } else {
                    HostConnectionState.Error(err.message ?: "Channel rejected: ${err.rawReason}")
                }
            }
            is RelayCloseException -> classifyRelayCloseToState(err.closeCode.code)
            is RouteDialException -> when (val f = err.failure) {
                is RouteDialFailure.RelayHttpRefused -> {
                    if (f.statusCode == 401) {
                        HostConnectionState.RelaySignedOut(RelayCloseCode.Unauthenticated)
                    } else {
                        HostConnectionState.Error(f.message, retryAfterSeconds = f.retryAfterSeconds)
                    }
                }
                is RouteDialFailure.RelayClosed -> classifyRelayCloseToState(f.closeCode.code)
                is RouteDialFailure.DirectFailure -> HostConnectionState.Error(
                    message = f.detail,
                    directFailureKind = f.kind,
                )
            }
            else -> HostConnectionState.Error(err.message ?: "Connection failed.")
        }
    }

    companion object {
        const val DEFAULT_DIRECT_HEAD_START_MS: Long = 500L
        const val DEFAULT_LAN_CONNECT_TIMEOUT_MS: Long = 2_000L
        const val DEFAULT_TAILSCALE_CONNECT_TIMEOUT_MS: Long = 3_000L
        const val DEFAULT_RELAY_CONNECT_TIMEOUT_MS: Long = 10_000L
        const val DEFAULT_PHOTO_REQUEST_TIMEOUT_MS: Long = 30_000L

        private val globalNextConnectionId = AtomicLong(1L)
        private val globalNextFrameId = AtomicLong(1L)

        internal fun classifyRelayCloseToState(code: Int): HostConnectionState =
            when (val relayCode = RelayCloseCode.fromCode(code)) {
                RelayCloseCode.Unauthenticated -> HostConnectionState.RelaySignedOut(relayCode)
                RelayCloseCode.Normal -> HostConnectionState.Disconnected
                else -> HostConnectionState.Error(
                    message = "Remote route closed: ${relayCode.reason} (${relayCode.code}).",
                    relayCloseCode = relayCode,
                )
            }

        /**
         * Ephemeral authenticated direct probe (`Noise_IK`, `hello`/`welcome` and `ping`/`pong` v1) used by both
         * standby reachability checks and verified **Test & Save** manual endpoint edits.
         */
        suspend fun probeDirectEndpoint(
            dialer: WebSocketDialer,
            routeKind: RouteKind,
            endpoint: DirectEndpoint,
            keys: PairedHostKeys,
            timeoutMs: Long = 5_000L,
            clockMs: () -> Long = System::currentTimeMillis,
            helloBuild: String = BuildConfig.VERSION_NAME,
            monotonicMs: () -> Long = ::monotonicTimeMs,
        ): DirectEndpointTestResult {
            require(routeKind != RouteKind.Relay) { "Standby/manual probes only support direct routes." }
            val dialResult = DirectRoute.dial(dialer, routeKind, endpoint, timeoutMs)
            val conn = when (dialResult) {
                is RouteDialResult.Connected -> dialResult.connection
                is RouteDialResult.Failed -> {
                    val failure = dialResult.failure as? RouteDialFailure.DirectFailure
                    return DirectEndpointTestResult.Failed(
                        kind = failure?.kind ?: DirectProbeFailureKind.Unreachable,
                        message = dialResult.failure.message,
                    )
                }
            }
            val clientPair = keys.clientKeyPair()
            val (channel, connectFrame) = SecureChannel.startConnect(
                keys = NoiseKeys(clientPair.privateKeyCopy()),
                hostPublicKey = keys.hostPublicKey(),
            )
            clientPair.zeroize()
            try {
                if (!conn.send(connectFrame)) {
                    return DirectEndpointTestResult.Failed(DirectProbeFailureKind.Unreachable, "Could not send handshake.")
                }
                val acceptFrame = withTimeoutOrNull(timeoutMs) { conn.incoming.receiveCatching().getOrNull() }
                    ?: return DirectEndpointTestResult.Failed(DirectProbeFailureKind.TimedOut, "Timed out waiting for host.")
                val acceptBytes = when (acceptFrame) {
                    is TransportFrame.Binary -> acceptFrame.bytes
                    is TransportFrame.Closed -> return DirectEndpointTestResult.Failed(
                        DirectProbeFailureKind.Unreachable,
                        "Host closed connection (${acceptFrame.code}).",
                    )
                    is TransportFrame.Failure -> return DirectEndpointTestResult.Failed(
                        OkHttpWebSocketDialer.classifyThrowable(acceptFrame.cause),
                        acceptFrame.cause.message ?: "Connection failed.",
                    )
                }
                when (val event = channel.onFrame(acceptBytes)) {
                    ChannelEvent.Connected -> Unit
                    is ChannelEvent.Rejected -> {
                        val kind = if (event.reject == ChannelReject.UnknownDevice || event.reject == ChannelReject.BadHandshake) {
                            DirectProbeFailureKind.HostMismatch
                        } else {
                            DirectProbeFailureKind.Unreachable
                        }
                        return DirectEndpointTestResult.Failed(
                            kind = kind,
                            message = if (kind == DirectProbeFailureKind.HostMismatch) {
                                "Different computer answered or device is no longer trusted."
                            } else {
                                "Host rejected probe: ${event.rawReason}."
                            },
                        )
                    }
                    else -> return DirectEndpointTestResult.Failed(DirectProbeFailureKind.HostMismatch, "Unexpected handshake reply.")
                }

                channel.queueMessage(ClientMessage.encodeToBytes(ClientMessage.HelloMessage(androidHello(helloBuild))))
                for (frame in channel.drainOutgoingFrames(clockMs())) {
                    if (!conn.send(frame)) {
                        return DirectEndpointTestResult.Failed(DirectProbeFailureKind.Unreachable, "Failed sending hello.")
                    }
                }
                while (true) {
                    val msgFrame = withTimeoutOrNull(timeoutMs) { conn.incoming.receiveCatching().getOrNull() }
                        ?: return DirectEndpointTestResult.Failed(DirectProbeFailureKind.TimedOut, "Timed out waiting for welcome.")
                    val bin = when (msgFrame) {
                        is TransportFrame.Binary -> msgFrame.bytes
                        else -> return DirectEndpointTestResult.Failed(DirectProbeFailureKind.Unreachable, "Closed before welcome.")
                    }
                    when (val ev = channel.onFrame(bin)) {
                        null -> for (f in channel.drainOutgoingFrames(clockMs())) conn.send(f)
                        is ChannelEvent.Message -> {
                            val parsed = HostMessage.decode(ev.payload).getOrNull()
                            if (parsed is HostMessage.WelcomeMessage && parsed.value.version == PROTOCOL_VERSION) {
                                channel.markHandled()
                                return withTimeoutOrNull(timeoutMs) {
                                    pingDirectEndpoint(conn, channel, clockMs, monotonicMs)
                                } ?: DirectEndpointTestResult.Failed(DirectProbeFailureKind.TimedOut, "Timed out waiting for pong.")
                            }
                            return DirectEndpointTestResult.Failed(
                                DirectProbeFailureKind.Unreachable,
                                "Host did not return a compatible companion v1 welcome.",
                            )
                        }
                        is ChannelEvent.Rejected -> return DirectEndpointTestResult.Failed(
                            DirectProbeFailureKind.HostMismatch,
                            "Host rejected probe: ${ev.rawReason}.",
                        )
                        else -> return DirectEndpointTestResult.Failed(DirectProbeFailureKind.Unreachable, "Unexpected channel event.")
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: ChannelException) {
                return DirectEndpointTestResult.Failed(DirectProbeFailureKind.HostMismatch, "Different computer answered.")
            } catch (err: Throwable) {
                return DirectEndpointTestResult.Failed(
                    OkHttpWebSocketDialer.classifyThrowable(err),
                    err.message ?: "Probe failed.",
                )
            } finally {
                conn.close(1000, "Probe complete")
                conn.cancel()
                channel.close()
            }
        }

        private suspend fun pingDirectEndpoint(
            conn: WebSocketConnection,
            channel: SecureChannel,
            clockMs: () -> Long,
            monotonicMs: () -> Long,
        ): DirectEndpointTestResult {
            val failed = DirectEndpointTestResult.Failed(DirectProbeFailureKind.Unreachable, "Host did not answer ping.")
            for (frame in channel.drainOutgoingFrames(clockMs())) if (!conn.send(frame)) return failed
            val ping = PingRequest(1L)
            channel.queueMessage(ClientMessage.encodeToBytes(ClientMessage.Ping(ping)))
            val frame = channel.nextFrame(clockMs()) ?: return failed
            val sentAtMs = monotonicMs()
            if (!conn.send(frame)) return failed
            for (reply in conn.incoming) {
                when (reply) {
                    is TransportFrame.Failure -> throw reply.cause
                    is TransportFrame.Closed -> return failed
                    is TransportFrame.Binary -> when (val event = channel.onFrame(reply.bytes)) {
                        is ChannelEvent.Message -> {
                            val msg = HostMessage.decode(event.payload).getOrNull()
                            if (msg is HostMessage.PongMessage && msg.value.id == ping.id) {
                                return DirectEndpointTestResult.Reachable(elapsedRttMs(sentAtMs, monotonicMs()))
                            }
                            if (msg is HostMessage.ClosingNotice || msg is HostMessage.Error) return failed
                            channel.markHandled()
                        }
                        is ChannelEvent.Rejected -> return DirectEndpointTestResult.Failed(
                            DirectProbeFailureKind.HostMismatch, "Host rejected probe: ${event.rawReason}.",
                        )
                        null -> Unit
                        else -> return failed
                    }
                }
                for (out in channel.drainOutgoingFrames(clockMs())) if (!conn.send(out)) return failed
            }
            return failed
        }
    }
}

class RouteDialException(val failure: RouteDialFailure) : Exception(failure.message)

class RelayCloseException(val closeCode: RelayCloseCode) :
    Exception("Remote route closed: ${closeCode.reason} (${closeCode.code}).")
