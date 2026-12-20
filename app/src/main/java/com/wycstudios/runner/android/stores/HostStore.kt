package com.wycstudios.runner.android.stores

import com.wycstudios.runner.android.models.companion.ActionRequest
import com.wycstudios.runner.android.models.companion.AnswerRequest
import com.wycstudios.runner.android.models.companion.AttachRequest
import com.wycstudios.runner.android.models.companion.AttachResult
import com.wycstudios.runner.android.models.companion.Catalog
import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.ClipboardPush
import com.wycstudios.runner.android.models.companion.Closed
import com.wycstudios.runner.android.models.companion.ClosedReason
import com.wycstudios.runner.android.models.companion.CompanionJson
import com.wycstudios.runner.android.models.companion.ControlMode
import com.wycstudios.runner.android.models.companion.Controller
import com.wycstudios.runner.android.models.companion.FeedAppended
import com.wycstudios.runner.android.models.companion.FeedEntry
import com.wycstudios.runner.android.models.companion.FeedPage
import com.wycstudios.runner.android.models.companion.FeedRequest
import com.wycstudios.runner.android.models.companion.HostMessage
import com.wycstudios.runner.android.models.companion.InputRequest
import com.wycstudios.runner.android.models.companion.MissionRequest
import com.wycstudios.runner.android.models.companion.Output
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.OverviewRequest
import com.wycstudios.runner.android.models.companion.PostRequest
import com.wycstudios.runner.android.models.companion.Resized
import com.wycstudios.runner.android.models.companion.SessionRequest
import com.wycstudios.runner.android.models.companion.Snapshot
import com.wycstudios.runner.android.models.companion.StatusPush
import com.wycstudios.runner.android.models.companion.TerminalBytes
import com.wycstudios.runner.android.models.companion.ViewportRequest
import com.wycstudios.runner.android.models.companion.Welcome
import com.wycstudios.runner.android.models.companion.terminalChunks
import com.wycstudios.runner.android.services.connection.HostClient
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.connection.HostEvent
import com.wycstudios.runner.android.services.connection.ReceiptToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.decodeFromJsonElement

data class MissionFeedState(
    val missionId: String,
    /** Entries normalized to canonical chronological (oldest-first) order. */
    val entries: List<FeedEntry> = emptyList(),
    val beforeCursor: String? = null,
    val following: Boolean = false,
)

data class TerminalChunk(
    val seq: Long,
    val bytes: ByteArray,
    val isSnapshot: Boolean,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is TerminalChunk &&
            seq == other.seq &&
            isSnapshot == other.isSnapshot &&
            bytes.contentEquals(other.bytes))

    override fun hashCode(): Int = 31 * (31 * seq.hashCode() + isSnapshot.hashCode()) + bytes.contentHashCode()

    override fun toString(): String = "TerminalChunk(seq=$seq, size=${bytes.size}, isSnapshot=$isSnapshot)"
}

/**
 * Retained per-session terminal state owned above Activity/Compose so fold/unfold, orientation
 * changes, and route upgrades preserve attachment intent, replay buffer, credit receipts, and drafts.
 */
data class TerminalSessionState(
    val sessionId: String,
    val attached: Boolean = false,
    val cols: Int = 80,
    val rows: Int = 24,
    val cellWidth: Int = 0,
    val cellHeight: Int = 0,
    val controller: Controller = Controller.None,
    val lastSeq: Long = 0L,
    val replayChunks: List<TerminalChunk> = emptyList(),
    val replayTotalBytes: Int = 0,
    val snapshotInProgress: Boolean = false,
    val hasCompleteSnapshot: Boolean = false,
    val precedingChar: String? = null,
    val unfinishedLen: Int = 0,
    val unackedReceipts: Int = 0,
    val ackedCreditBytes: Long = 0L,
    val draftText: String = "",
    val closedReason: ClosedReason? = null,
    val clipboardTarget: String? = null,
    val clipboardText: String? = null,
) {
    fun flattenedReplayBytes(): ByteArray {
        val out = ByteArray(replayTotalBytes)
        var offset = 0
        for (chunk in replayChunks) {
            System.arraycopy(chunk.bytes, 0, out, offset, chunk.bytes.size)
            offset += chunk.bytes.size
        }
        return out
    }

    override fun toString(): String =
        "TerminalSessionState(sessionId=$sessionId, attached=$attached, ${cols}x$rows, seq=$lastSeq, " +
            "replayBytes=$replayTotalBytes, unackedReceipts=$unackedReceipts, ackedBytes=$ackedCreditBytes)"
}

/**
 * Per-computer state container exposing immutable [StateFlow] projections for overview, catalog,
 * mission feeds, and retained [TerminalSessionState]s independent of visible screens.
 */
class HostStore(
    val fingerprint: String,
    private val scope: CoroutineScope,
    private val viewportDebounceMs: Long = DEFAULT_VIEWPORT_DEBOUNCE_MS,
    private val maxReplayBytes: Int = DEFAULT_MAX_REPLAY_BYTES,
) {
    private data class DesiredAttachment(
        val cols: Int,
        val rows: Int,
        val cellWidth: Int?,
        val cellHeight: Int?,
        val control: ControlMode,
        val history: Long?,
    )

    private data class PartialClipboard(
        val text: StringBuilder = StringBuilder(),
        var utf8ByteLen: Long = 0L,
    )

    private val _connectionState = MutableStateFlow<HostConnectionState>(HostConnectionState.Disconnected)
    val connectionState: StateFlow<HostConnectionState> = _connectionState.asStateFlow()

    private val _overview = MutableStateFlow<Overview?>(null)
    val overview: StateFlow<Overview?> = _overview.asStateFlow()

    private val _catalog = MutableStateFlow<Catalog?>(null)
    val catalog: StateFlow<Catalog?> = _catalog.asStateFlow()

    private val _feeds = MutableStateFlow<Map<String, MissionFeedState>>(emptyMap())
    val feeds: StateFlow<Map<String, MissionFeedState>> = _feeds.asStateFlow()

    private val _terminals = MutableStateFlow<Map<String, TerminalSessionState>>(emptyMap())
    val terminals: StateFlow<Map<String, TerminalSessionState>> = _terminals.asStateFlow()

    @Volatile
    private var boundClient: HostClient? = null
    private var stateCollectorJob: Job? = null
    private var eventCollectorJob: Job? = null
    private var resubscribeJob: Job? = null
    private val viewportDebounceJobs = LinkedHashMap<String, Job>()

    private val receiptLock = Any()
    private val manualReceiptSessions = HashSet<String>()
    private val pendingReceiptsBySession = LinkedHashMap<String, ArrayDeque<Pair<ReceiptToken, Int>>>()

    private val subscriptionLock = Any()
    private val desiredFollows = LinkedHashSet<String>()
    private val desiredAttachments = LinkedHashMap<String, DesiredAttachment>()

    private val clipboardLock = Any()
    private val clipboardBuffers = LinkedHashMap<String, PartialClipboard>()

    fun bindClient(client: HostClient) {
        unbindClient(preserveState = true)
        boundClient = client
        stateCollectorJob = scope.launch {
            client.state.collect { state ->
                _connectionState.value = state
            }
        }
        eventCollectorJob = scope.launch {
            for (event in client.eventChannel) {
                when (event) {
                    is HostEvent.Message -> applyHostMessage(event.message, client, event.receipt)
                    is HostEvent.RouteUpgraded -> handleRouteUpgraded(client, event.welcome)
                    is HostEvent.ClosingReceived -> Unit
                    is HostEvent.Disconnected -> handleDisconnected()
                }
            }
        }
    }

    fun unbindClient(preserveState: Boolean = true) {
        resubscribeJob?.cancel()
        resubscribeJob = null
        stateCollectorJob?.cancel()
        eventCollectorJob?.cancel()
        stateCollectorJob = null
        eventCollectorJob = null
        boundClient = null
        clearTransientTransportState()
        if (!preserveState) {
            synchronized(subscriptionLock) {
                desiredFollows.clear()
                desiredAttachments.clear()
            }
            _overview.value = null
            _catalog.value = null
            _feeds.value = emptyMap()
            _terminals.value = emptyMap()
        } else {
            resetTransportAttachmentsOnDisconnect()
        }
        _connectionState.value = HostConnectionState.Disconnected
    }

    fun setManualReceiptMode(sessionId: String, enabled: Boolean) {
        synchronized(receiptLock) {
            if (enabled) {
                manualReceiptSessions.add(sessionId)
            } else {
                manualReceiptSessions.remove(sessionId)
                // Flush any queued receipts for this session if manual mode is turned off.
                val queue = pendingReceiptsBySession.remove(sessionId)
                val client = boundClient
                if (queue != null && client != null) {
                    var ackedBytes = 0L
                    while (queue.isNotEmpty()) {
                        val (token, size) = queue.removeFirst()
                        ackedBytes += size
                        client.acknowledgeReceipt(token)
                    }
                    _terminals.update { map ->
                        val cur = map[sessionId] ?: return@update map
                        map + (sessionId to cur.copy(
                            unackedReceipts = 0,
                            ackedCreditBytes = cur.ackedCreditBytes + ackedBytes,
                        ))
                    }
                }
            }
        }
    }

    /**
     * Acknowledges completion of parsing for the oldest pending deferred terminal frame belonging
     * to [sessionId]. Stale or wrong-session acknowledgements are ignored and never release another
     * session's or newer connection's frame.
     */
    fun acknowledgeTerminalParsed(sessionId: String, parsedBytes: Int) {
        val nextToken: ReceiptToken = synchronized(receiptLock) {
            val queue = pendingReceiptsBySession[sessionId] ?: return
            if (queue.isEmpty()) return
            val (token, _) = queue.removeFirst()
            if (queue.isEmpty()) pendingReceiptsBySession.remove(sessionId)
            token
        }
        _terminals.update { map ->
            val current = map[sessionId] ?: return@update map
            map + (sessionId to current.copy(
                unackedReceipts = (current.unackedReceipts - 1).coerceAtLeast(0),
                ackedCreditBytes = current.ackedCreditBytes + parsedBytes.coerceAtLeast(0),
            ))
        }
        boundClient?.acknowledgeReceipt(nextToken)
    }

    fun updateDraft(sessionId: String, draftText: String) {
        _terminals.update { map ->
            val current = map[sessionId] ?: TerminalSessionState(sessionId = sessionId)
            map + (sessionId to current.copy(draftText = draftText))
        }
    }

    fun clearDraft(sessionId: String) {
        updateDraft(sessionId, "")
    }

    suspend fun refreshOverview(): Result<Overview> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id -> ClientMessage.Overview(OverviewRequest(id)) }
            .mapCatching { element ->
                CompanionJson.decodeFromJsonElement<Overview>(element).also { _overview.value = it }
            }
    }

    suspend fun refreshCatalog(): Result<Catalog> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id -> ClientMessage.Action(ActionRequest.Catalog(id)) }
            .mapCatching { element ->
                CompanionJson.decodeFromJsonElement<Catalog>(element).also { _catalog.value = it }
            }
    }

    /**
     * Loads a page of mission feed entries. Wire `result_feed` returns entries newest-first;
     * this normalizes and merges them into canonical chronological (oldest-first) order while
     * preserving older history and `beforeCursor` across refreshes.
     */
    suspend fun loadFeedPage(missionId: String, before: String? = null, limit: Long = 50L): Result<FeedPage> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.Feed(FeedRequest(id = id, mission = missionId, before = before, limit = limit))
        }.mapCatching { element ->
            val page = CompanionJson.decodeFromJsonElement<FeedPage>(element)
            val pageChronological = page.entries.asReversed()
            _feeds.update { current ->
                val existing = current[missionId] ?: MissionFeedState(missionId = missionId)
                val (merged, nextCursor) = if (before != null) {
                    // Older history page prepends before existing newer entries and updates beforeCursor.
                    mergeChronological(older = pageChronological, newer = existing.entries) to page.before
                } else if (existing.entries.isEmpty()) {
                    mergeChronological(older = emptyList(), newer = pageChronological) to page.before
                } else {
                    // Latest-page refresh: keep older already-paginated entries ahead of refreshed latest page
                    // and retain the older beforeCursor whenever older history is already loaded.
                    val pageIds = pageChronological.mapTo(HashSet()) { it.id }
                    val existingHasOlder = existing.entries.first().id !in pageIds
                    val mergedEntries = mergeChronological(older = existing.entries, newer = pageChronological)
                    val cursor = if (existingHasOlder) existing.beforeCursor else page.before
                    mergedEntries to cursor
                }
                current + (missionId to existing.copy(entries = merged, beforeCursor = nextCursor))
            }
            page
        }
    }

    suspend fun followMission(missionId: String): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        synchronized(subscriptionLock) { desiredFollows.add(missionId) }
        return client.request { id -> ClientMessage.Follow(MissionRequest(id, missionId)) }
            .map {
                _feeds.update { current ->
                    val existing = current[missionId] ?: MissionFeedState(missionId = missionId)
                    current + (missionId to existing.copy(following = true))
                }
            }
    }

    suspend fun unfollowMission(missionId: String): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        synchronized(subscriptionLock) { desiredFollows.remove(missionId) }
        return client.request { id -> ClientMessage.Unfollow(MissionRequest(id, missionId)) }
            .map {
                _feeds.update { current ->
                    val existing = current[missionId] ?: return@update current
                    current + (missionId to existing.copy(following = false))
                }
            }
    }

    suspend fun postMissionMessage(missionId: String, to: List<String>, text: String): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id -> ClientMessage.Post(PostRequest(id, missionId, to, text)) }.map { }
    }

    suspend fun answerMissionAsk(missionId: String, questionId: String, text: String): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id -> ClientMessage.Answer(AnswerRequest(id, missionId, questionId, text)) }.map { }
    }

    suspend fun attachTerminal(
        sessionId: String,
        cols: Int,
        rows: Int,
        cellWidth: Int? = null,
        cellHeight: Int? = null,
        control: ControlMode = ControlMode.IfFree,
        history: Long? = null,
        resumeSeq: Long? = null,
    ): Result<AttachResult> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        val desired = DesiredAttachment(cols, rows, cellWidth, cellHeight, control, history)
        synchronized(subscriptionLock) { desiredAttachments[sessionId] = desired }
        return sendAttach(client, sessionId, desired, explicitResumeSeq = resumeSeq)
    }

    private suspend fun sendAttach(
        client: HostClient,
        sessionId: String,
        desired: DesiredAttachment,
        explicitResumeSeq: Long? = null,
        welcomeOverride: Welcome? = null,
    ): Result<AttachResult> {
        val welcome = welcomeOverride ?: (client.state.value as? HostConnectionState.Connected)?.welcome
        val existing = _terminals.value[sessionId]
        val canResume = welcome?.supportsTerminalResume == true &&
            existing != null &&
            existing.hasCompleteSnapshot &&
            !existing.snapshotInProgress &&
            existing.lastSeq > 0L
        val effectiveResume = explicitResumeSeq ?: if (canResume) existing.lastSeq else null

        return client.request { id ->
            ClientMessage.Attach(
                AttachRequest(
                    id = id,
                    session = sessionId,
                    cols = desired.cols,
                    rows = desired.rows,
                    cellWidth = desired.cellWidth,
                    cellHeight = desired.cellHeight,
                    control = desired.control,
                    history = desired.history,
                    resume = effectiveResume,
                ),
            )
        }.mapCatching { element ->
            val parsed = runCatching { CompanionJson.decodeFromJsonElement<AttachResult>(element) }
                .getOrDefault(AttachResult(resumed = false))
            _terminals.update { map ->
                val cur = map[sessionId] ?: TerminalSessionState(sessionId = sessionId)
                map + (sessionId to cur.copy(
                    attached = true,
                    cols = desired.cols,
                    rows = desired.rows,
                    cellWidth = desired.cellWidth ?: cur.cellWidth,
                    cellHeight = desired.cellHeight ?: cur.cellHeight,
                    closedReason = null,
                ))
            }
            parsed
        }
    }

    suspend fun detachTerminal(sessionId: String): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        synchronized(subscriptionLock) { desiredAttachments.remove(sessionId) }
        synchronized(viewportDebounceJobs) { viewportDebounceJobs.remove(sessionId)?.cancel() }
        return client.request { id -> ClientMessage.Detach(SessionRequest(id, sessionId)) }
            .map {
                _terminals.update { map ->
                    val cur = map[sessionId] ?: return@update map
                    map + (sessionId to cur.copy(attached = false))
                }
            }
    }

    suspend fun sendTerminalInput(sessionId: String, bytes: ByteArray): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        for (chunk in terminalChunks(bytes)) {
            val res = client.request { id ->
                ClientMessage.Input(InputRequest(id = id, session = sessionId, data = TerminalBytes(chunk)))
            }
            if (res.isFailure) return res.map { }
        }
        return Result.success(Unit)
    }

    suspend fun takeControl(
        sessionId: String,
        cols: Int,
        rows: Int,
        cellWidth: Int? = null,
        cellHeight: Int? = null,
    ): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.TakeControl(
                ViewportRequest(
                    id = id,
                    session = sessionId,
                    cols = cols,
                    rows = rows,
                    cellWidth = cellWidth,
                    cellHeight = cellHeight,
                ),
            )
        }.map { }
    }

    /**
     * Debounces rapid viewport size updates across fold/unfold and IME animations so only the
     * settled cell grid is sent to the host.
     */
    fun scheduleViewportResize(
        sessionId: String,
        cols: Int,
        rows: Int,
        cellWidth: Int? = null,
        cellHeight: Int? = null,
    ) {
        synchronized(viewportDebounceJobs) {
            viewportDebounceJobs.remove(sessionId)?.cancel()
            viewportDebounceJobs[sessionId] = scope.launch {
                delay(viewportDebounceMs)
                val client = boundClient ?: return@launch
                client.request { id ->
                    ClientMessage.Viewport(
                        ViewportRequest(
                            id = id,
                            session = sessionId,
                            cols = cols,
                            rows = rows,
                            cellWidth = cellWidth,
                            cellHeight = cellHeight,
                        ),
                    )
                }
            }
        }
    }

    private fun handleDisconnected() {
        resubscribeJob?.cancel()
        resubscribeJob = null
        clearTransientTransportState()
        resetTransportAttachmentsOnDisconnect()
    }

    private fun handleRouteUpgraded(client: HostClient, welcome: Welcome) {
        clearTransientTransportState()
        resetTransportAttachmentsOnDisconnect()
        val (followsSnapshot, attachmentsSnapshot) = synchronized(subscriptionLock) {
            desiredFollows.toList() to desiredAttachments.entries.map { it.key to it.value }
        }
        if (followsSnapshot.isEmpty() && attachmentsSnapshot.isEmpty()) return
        resubscribeJob?.cancel()
        resubscribeJob = scope.launch {
            for (missionId in followsSnapshot) {
                if (boundClient !== client) return@launch
                client.request { id -> ClientMessage.Follow(MissionRequest(id, missionId)) }
                    .onSuccess {
                        _feeds.update { current ->
                            val existing = current[missionId] ?: MissionFeedState(missionId = missionId)
                            current + (missionId to existing.copy(following = true))
                        }
                    }
            }
            for ((sessionId, desired) in attachmentsSnapshot) {
                if (boundClient !== client) return@launch
                sendAttach(client, sessionId, desired, explicitResumeSeq = null, welcomeOverride = welcome)
            }
        }
    }

    private fun clearTransientTransportState() {
        synchronized(clipboardLock) { clipboardBuffers.clear() }
        synchronized(receiptLock) { pendingReceiptsBySession.clear() }
    }

    private fun resetTransportAttachmentsOnDisconnect() {
        _terminals.update { map ->
            map.mapValues { (_, term) ->
                if (term.snapshotInProgress) {
                    // Partial snapshot cannot be resumed; force fresh snapshot on next attach while keeping draft.
                    term.copy(
                        attached = false,
                        snapshotInProgress = false,
                        hasCompleteSnapshot = false,
                        replayChunks = emptyList(),
                        replayTotalBytes = 0,
                        lastSeq = 0L,
                        precedingChar = null,
                        unfinishedLen = 0,
                        unackedReceipts = 0,
                    )
                } else {
                    term.copy(attached = false, unackedReceipts = 0)
                }
            }
        }
        _feeds.update { map ->
            map.mapValues { (_, feed) -> feed.copy(following = false) }
        }
    }

    internal fun applyHostMessage(
        message: HostMessage,
        client: HostClient? = boundClient,
        receipt: ReceiptToken? = null,
    ) {
        when (message) {
            is HostMessage.OverviewPush -> _overview.value = message.value
            is HostMessage.Status -> applyStatusPush(message.value)
            is HostMessage.Feed -> applyFeedAppended(message.value)
            is HostMessage.SnapshotPush -> applySnapshot(message.value, client, receipt)
            is HostMessage.OutputPush -> applyOutput(message.value, client, receipt)
            is HostMessage.ResizedPush -> applyResized(message.value)
            is HostMessage.ClosedPush -> applyClosed(message.value)
            is HostMessage.Clipboard -> applyClipboard(message.value)
            else -> Unit
        }
    }

    private fun applyStatusPush(push: StatusPush) {
        _overview.update { current ->
            val ov = current ?: return@update null
            val existing = ov.sessions[push.session] ?: return@update ov
            ov.copy(sessions = ov.sessions + (push.session to existing.copy(status = push.status)))
        }
    }

    private fun applyFeedAppended(appended: FeedAppended) {
        _feeds.update { current ->
            val existing = current[appended.mission] ?: MissionFeedState(missionId = appended.mission)
            val merged = mergeChronological(older = existing.entries, newer = appended.entries)
            current + (appended.mission to existing.copy(entries = merged))
        }
    }

    private fun applySnapshot(snapshot: Snapshot, client: HostClient?, receipt: ReceiptToken?) {
        val bytes = snapshot.data.bytes.copyOf()
        val manual = synchronized(receiptLock) {
            val isManual = snapshot.session in manualReceiptSessions
            if (isManual && receipt != null) {
                pendingReceiptsBySession.getOrPut(snapshot.session) { ArrayDeque() }
                    .addLast(receipt to bytes.size)
            }
            isManual
        }
        _terminals.update { map ->
            val cur = map[snapshot.session] ?: TerminalSessionState(sessionId = snapshot.session)
            val baseChunks = if (cur.snapshotInProgress) cur.replayChunks else emptyList()
            val (nextChunks, nextTotal) = appendBoundedChunk(
                baseChunks,
                TerminalChunk(seq = snapshot.seq, bytes = bytes, isSnapshot = true),
            )
            map + (snapshot.session to cur.copy(
                attached = true,
                cols = snapshot.cols,
                rows = snapshot.rows,
                cellWidth = snapshot.cellWidth,
                cellHeight = snapshot.cellHeight,
                lastSeq = snapshot.seq,
                replayChunks = nextChunks,
                replayTotalBytes = nextTotal,
                snapshotInProgress = snapshot.more,
                hasCompleteSnapshot = !snapshot.more,
                precedingChar = snapshot.precedingChar,
                unfinishedLen = snapshot.unfinishedLen,
                unackedReceipts = if (manual && receipt != null) cur.unackedReceipts + 1 else cur.unackedReceipts,
                ackedCreditBytes = if (manual && receipt != null) cur.ackedCreditBytes else cur.ackedCreditBytes + bytes.size,
                closedReason = null,
            ))
        }
        if (!manual && receipt != null) {
            client?.acknowledgeReceipt(receipt)
        }
    }

    private fun applyOutput(output: Output, client: HostClient?, receipt: ReceiptToken?) {
        val bytes = output.data.bytes.copyOf()
        val currentBefore = _terminals.value[output.session]
        if (currentBefore != null && output.seq <= currentBefore.lastSeq && currentBefore.lastSeq > 0L) {
            // Settle ignored duplicates immediately so deferred backpressure never deadlocks reads.
            if (receipt != null) {
                client?.acknowledgeReceipt(receipt)
            }
            return
        }
        val manual = synchronized(receiptLock) {
            val isManual = output.session in manualReceiptSessions
            if (isManual && receipt != null) {
                pendingReceiptsBySession.getOrPut(output.session) { ArrayDeque() }
                    .addLast(receipt to bytes.size)
            }
            isManual
        }
        _terminals.update { map ->
            val cur = map[output.session] ?: TerminalSessionState(sessionId = output.session)
            val (nextChunks, nextTotal) = appendBoundedChunk(
                cur.replayChunks,
                TerminalChunk(seq = output.seq, bytes = bytes, isSnapshot = false),
            )
            map + (output.session to cur.copy(
                attached = true,
                lastSeq = output.seq,
                replayChunks = nextChunks,
                replayTotalBytes = nextTotal,
                unackedReceipts = if (manual && receipt != null) cur.unackedReceipts + 1 else cur.unackedReceipts,
                ackedCreditBytes = if (manual && receipt != null) cur.ackedCreditBytes else cur.ackedCreditBytes + bytes.size,
            ))
        }
        if (!manual && receipt != null) {
            client?.acknowledgeReceipt(receipt)
        }
    }

    private fun applyResized(resized: Resized) {
        _terminals.update { map ->
            val cur = map[resized.session] ?: TerminalSessionState(sessionId = resized.session)
            map + (resized.session to cur.copy(
                cols = resized.cols,
                rows = resized.rows,
                cellWidth = resized.cellWidth,
                cellHeight = resized.cellHeight,
                controller = resized.controller,
                lastSeq = maxOf(cur.lastSeq, resized.seq),
            ))
        }
    }

    private fun applyClosed(closed: Closed) {
        synchronized(subscriptionLock) { desiredAttachments.remove(closed.session) }
        _terminals.update { map ->
            val cur = map[closed.session] ?: TerminalSessionState(sessionId = closed.session)
            map + (closed.session to cur.copy(attached = false, closedReason = closed.reason))
        }
    }

    /**
     * Reassembles OSC 52 clipboard chunks per `(session, target)` using strict UTF-8 byte offsets
     * and the desktop 1 MiB cap (`MAX_CLIPBOARD_BYTES`), dropping invalid/out-of-order/oversized writes.
     */
    private fun applyClipboard(push: ClipboardPush) {
        val key = "${push.session}\u0000${push.target}"
        val completed: String? = synchronized(clipboardLock) {
            val existing = clipboardBuffers.remove(key)
            val partial = if (push.offset == 0L) {
                PartialClipboard()
            } else {
                if (existing == null || existing.utf8ByteLen != push.offset) {
                    return@synchronized null
                }
                existing
            }
            val pieceBytes = push.text.toByteArray(Charsets.UTF_8).size.toLong()
            if (partial.utf8ByteLen + pieceBytes > MAX_CLIPBOARD_BYTES) {
                return@synchronized null
            }
            partial.text.append(push.text)
            partial.utf8ByteLen += pieceBytes
            if (push.more) {
                clipboardBuffers[key] = partial
                null
            } else {
                partial.text.toString()
            }
        }
        if (completed != null) {
            _terminals.update { map ->
                val cur = map[push.session] ?: TerminalSessionState(sessionId = push.session)
                map + (push.session to cur.copy(clipboardTarget = push.target, clipboardText = completed))
            }
        }
    }

    private fun appendBoundedChunk(
        existing: List<TerminalChunk>,
        chunk: TerminalChunk,
    ): Pair<List<TerminalChunk>, Int> {
        val list = ArrayList<TerminalChunk>(existing.size + 1)
        list.addAll(existing)
        list.add(chunk)
        var total = list.sumOf { it.bytes.size }
        while (total > maxReplayBytes && list.size > 1) {
            total -= list.removeAt(0).bytes.size
        }
        return list to total
    }

    /**
     * Merges two chronological (oldest-first) slices, preserving older-before-newer ordering while
     * deduplicating by entry id.
     */
    private fun mergeChronological(older: List<FeedEntry>, newer: List<FeedEntry>): List<FeedEntry> {
        val merged = LinkedHashMap<String, FeedEntry>(older.size + newer.size)
        for (entry in older) merged[entry.id] = entry
        for (entry in newer) merged[entry.id] = entry
        return merged.values.toList()
    }

    companion object {
        const val DEFAULT_VIEWPORT_DEBOUNCE_MS: Long = 200L
        const val DEFAULT_MAX_REPLAY_BYTES: Int = 2 * 1024 * 1024
        const val MAX_CLIPBOARD_BYTES: Long = 1L shl 20
    }
}
