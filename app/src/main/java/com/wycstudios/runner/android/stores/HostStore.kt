package com.wycstudios.runner.android.stores

import com.wycstudios.runner.android.models.companion.ActionKind
import com.wycstudios.runner.android.models.companion.ActionPane
import com.wycstudios.runner.android.models.companion.ActionRequest
import com.wycstudios.runner.android.models.companion.ActionTarget
import com.wycstudios.runner.android.models.companion.AnswerRequest
import com.wycstudios.runner.android.models.companion.AttachRequest
import com.wycstudios.runner.android.models.companion.AttachResult
import com.wycstudios.runner.android.models.companion.Catalog
import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.ClipboardPush
import com.wycstudios.runner.android.models.companion.Closed
import com.wycstudios.runner.android.models.companion.ClosedReason
import com.wycstudios.runner.android.models.companion.CompanionErrorException
import com.wycstudios.runner.android.models.companion.CompanionJson
import com.wycstudios.runner.android.models.companion.ControlMode
import com.wycstudios.runner.android.models.companion.Controller
import com.wycstudios.runner.android.models.companion.ErrorCode
import com.wycstudios.runner.android.models.companion.FeedAppended
import com.wycstudios.runner.android.models.companion.FeedEntry
import com.wycstudios.runner.android.models.companion.FeedPage
import com.wycstudios.runner.android.models.companion.FeedRequest
import com.wycstudios.runner.android.models.companion.FolderPage
import com.wycstudios.runner.android.models.companion.HostMessage
import com.wycstudios.runner.android.models.companion.InputRequest
import com.wycstudios.runner.android.models.companion.MissionCreatedResult
import com.wycstudios.runner.android.models.companion.MissionRequest
import com.wycstudios.runner.android.models.companion.MissionResumedResult
import com.wycstudios.runner.android.models.companion.Output
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.OverviewRequest
import com.wycstudios.runner.android.models.companion.PostRequest
import com.wycstudios.runner.android.models.companion.ProjectCreatedResult
import com.wycstudios.runner.android.models.companion.Resized
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionCreatedResult
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SessionRequest
import com.wycstudios.runner.android.models.companion.SessionStatus
import com.wycstudios.runner.android.models.companion.Snapshot
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.StatusPush
import com.wycstudios.runner.android.models.companion.TERMINAL_CHUNK_SIZE
import com.wycstudios.runner.android.models.companion.Tab
import com.wycstudios.runner.android.models.companion.TerminalBytes
import com.wycstudios.runner.android.models.companion.TerminalPasteUploadsRequest
import com.wycstudios.runner.android.models.companion.TerminalPasteUploadsResult
import com.wycstudios.runner.android.models.companion.ViewportRequest
import com.wycstudios.runner.android.models.companion.Welcome
import com.wycstudios.runner.android.models.companion.WorktreeSpec
import com.wycstudios.runner.android.models.companion.canPastePhotos
import com.wycstudios.runner.android.models.companion.canPostPhotos
import com.wycstudios.runner.android.models.companion.terminalChunks
import com.wycstudios.runner.android.services.connection.HostClient
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.connection.HostEvent
import com.wycstudios.runner.android.services.connection.OutboundWriteStatus
import com.wycstudios.runner.android.services.connection.PhotoChannel
import com.wycstudios.runner.android.services.connection.ReceiptToken
import com.wycstudios.runner.android.services.connection.monotonicTimeMs
import com.wycstudios.runner.android.services.photos.AndroidPhotoCodec
import com.wycstudios.runner.android.services.photos.FeedImageStore
import com.wycstudios.runner.android.services.photos.PhotoDeliveryResult
import com.wycstudios.runner.android.services.photos.PhotoDraftController
import com.wycstudios.runner.android.services.photos.PhotoImageCodec
import com.wycstudios.runner.android.services.photos.PhotoPayload
import com.wycstudios.runner.android.terminal.TerminalController
import com.wycstudios.runner.android.ui.missions.MissionPresentation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import java.util.concurrent.atomic.AtomicLong

data class MissionFeedState(
    val missionId: String,
    /** Entries normalized to canonical chronological (oldest-first) order. */
    val entries: List<FeedEntry> = emptyList(),
    val beforeCursor: String? = null,
    val goal: String? = null,
    val hasServerGoal: Boolean = false,
    val following: Boolean = false,
    val hasLoadedPage: Boolean = false,
)

data class MissionRecipientSelection(
    val handle: String,
    val sessionId: String? = null,
)

data class MissionComposeDraft(
    val text: String = "",
    val recipients: List<String> = emptyList(),
    val selectedRecipients: List<MissionRecipientSelection> = recipients.map { MissionRecipientSelection(it) },
    val unavailableRecipients: Set<String> = emptySet(),
) {
    val hasUnavailableRecipient: Boolean
        get() = unavailableRecipients.isNotEmpty()
}

/**
 * Opaque identity of a single deferred terminal frame on a specific live connection.
 * Parsers must return this exact receipt to [HostStore.acknowledgeTerminalParsed] when processing
 * finishes; duplicates, wrong-session, or previous-socket receipts are ignored.
 */
class TerminalFrameReceipt internal constructor(
    internal val token: ReceiptToken,
) {
    val sessionId: String get() = token.sessionId
    val seq: Long get() = token.seq

    override fun equals(other: Any?): Boolean =
        other is TerminalFrameReceipt && token == other.token

    override fun hashCode(): Int = token.hashCode()

    override fun toString(): String =
        "TerminalFrameReceipt(sessionId=${token.sessionId}, seq=${token.seq}, frameId=${token.frameId})"
}

data class TerminalChunk(
    val seq: Long,
    val bytes: ByteArray,
    val isSnapshot: Boolean,
    val receipt: TerminalFrameReceipt? = null,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is TerminalChunk &&
            seq == other.seq &&
            isSnapshot == other.isSnapshot &&
            receipt == other.receipt &&
            bytes.contentEquals(other.bytes))

    override fun hashCode(): Int {
        var result = seq.hashCode()
        result = 31 * result + isSnapshot.hashCode()
        result = 31 * result + (receipt?.hashCode() ?: 0)
        result = 31 * result + bytes.contentHashCode()
        return result
    }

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
    val pendingReceipts: List<TerminalFrameReceipt> = emptyList(),
    val unackedReceipts: Int = 0,
    val ackedCreditBytes: Long = 0L,
    val draftText: String = "",
    val draftSelectionStart: Int = -1,
    val draftSelectionEnd: Int = -1,
    val draftExternalRevision: Long = 0L,
    val returnToDraftAfterReview: Boolean = false,
    val returnKeyboardOpenAfterReview: Boolean = false,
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
 * Host-confirmed terminal unavailability that persists across terminal screen navigation until
 * explicit resume or fresh live host evidence arrives.
 */
enum class TerminalUnavailableKind {
    NotRunning,
    NotFound,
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
    private val onActivity: (() -> Unit)? = null,
    private val monotonicMs: () -> Long = ::monotonicTimeMs,
    private val photoCodec: PhotoImageCodec = AndroidPhotoCodec,
    private val photoPayloadStore: (ByteArray) -> PhotoPayload = { PhotoPayload.InMemory(it) },
    feedImageValidator: (ByteArray) -> Boolean = { bytes ->
        AndroidPhotoCodec.validateDecodedImageBounds(bytes) != null
    },
) {
    private data class DesiredAttachment(
        val cols: Int,
        val rows: Int,
        val cellWidth: Int?,
        val cellHeight: Int?,
    )

    private data class SuspendedAttachment(
        val desired: DesiredAttachment,
        val hadController: Boolean,
    )

    private data class TerminalControlState(
        var heldControl: Boolean = false,
        var lastAttachControl: ControlMode = ControlMode.IfFree,
        var receivedControl: Boolean = false,
        var priorController: Controller = Controller.None,
        var pendingTakeControlCount: Int = 0,
        var youTransitions: Long = 0L,
    )

    private data class AttachDispatch(
        val attachGen: Long,
        val control: ControlMode,
        val effectiveResume: Long?,
        val controlState: TerminalControlState,
        val deferred: CompletableDeferred<Result<JsonElement>>,
    )

    private data class FollowUpTakeDispatch(
        val controlState: TerminalControlState,
        val youCountBefore: Long,
        val deferred: CompletableDeferred<Result<JsonElement>>,
    )

    private data class TakeControlDispatch(
        val attachGen: Long?,
        val controlState: TerminalControlState,
        val priorControl: ControlMode,
        val priorReceived: Boolean,
        val youCountBefore: Long,
        val deferred: CompletableDeferred<Result<JsonElement>>,
    )

    private data class PendingReceiptEntry(
        val client: HostClient,
        val byteCount: Int,
    )

    private data class PartialClipboard(
        val text: StringBuilder = StringBuilder(),
        var utf8ByteLen: Long = 0L,
    )

    private data class UnavailableTerminalRecord(
        val kind: TerminalUnavailableKind,
        val observedStatus: SessionStatus?,
        val hadOverview: Boolean,
        val observedPresent: Boolean,
    )

    private val _connectionState = MutableStateFlow<HostConnectionState>(HostConnectionState.Disconnected)
    val connectionState: StateFlow<HostConnectionState> = _connectionState.asStateFlow()

    private val _connectionGeneration = MutableStateFlow(0L)
    val connectionGeneration: StateFlow<Long> = _connectionGeneration.asStateFlow()

    private val _activeFeatures = MutableStateFlow<Set<String>>(emptySet())
    val activeFeatures: StateFlow<Set<String>> = _activeFeatures.asStateFlow()

    private val _hasKnownCapabilities = MutableStateFlow(false)
    val hasKnownCapabilities: StateFlow<Boolean> = _hasKnownCapabilities.asStateFlow()

    val feedImageStore: FeedImageStore = FeedImageStore(validateImageBytes = feedImageValidator)

    private val photoDraftsLock = Any()
    private val terminalPhotoDrafts = LinkedHashMap<String, PhotoDraftController>()
    private val missionPhotoDrafts = LinkedHashMap<String, PhotoDraftController>()

    @Volatile
    private var lastKnownFeatures: Set<String> = emptySet()

    val liveFeatures: Set<String>
        get() = (_connectionState.value as? HostConnectionState.Connected)?.welcome?.features?.toSet().orEmpty()

    fun photoChannel(): PhotoChannel? = boundClient

    fun terminalPhotoDraft(sessionId: String): PhotoDraftController = synchronized(photoDraftsLock) {
        terminalPhotoDrafts.getOrPut(sessionId) {
            PhotoDraftController(
                scope = scope,
                codec = photoCodec,
                payloadStore = photoPayloadStore,
            )
        }
    }

    fun missionPhotoDraft(missionId: String): PhotoDraftController = synchronized(photoDraftsLock) {
        missionPhotoDrafts.getOrPut(missionId) {
            PhotoDraftController(
                scope = scope,
                codec = photoCodec,
                payloadStore = photoPayloadStore,
            )
        }
    }

    fun clearFeedImageCache() {
        feedImageStore.clear()
    }

    private fun interruptAllPhotoUploads() {
        val all = synchronized(photoDraftsLock) {
            terminalPhotoDrafts.values.toList() + missionPhotoDrafts.values.toList()
        }
        for (draft in all) {
            draft.cancel(interrupted = true)
        }
    }

    private fun interruptTerminalPhotoUpload(sessionId: String) {
        synchronized(photoDraftsLock) { terminalPhotoDrafts[sessionId] }?.cancel(interrupted = true)
    }

    private fun clearAllPhotoDrafts() {
        val all = synchronized(photoDraftsLock) {
            val copy = terminalPhotoDrafts.values.toList() + missionPhotoDrafts.values.toList()
            terminalPhotoDrafts.clear()
            missionPhotoDrafts.clear()
            copy
        }
        for (draft in all) {
            draft.forceClear()
        }
    }

    private fun clearTerminalPhotoDraft(sessionId: String) {
        synchronized(photoDraftsLock) { terminalPhotoDrafts.remove(sessionId) }?.forceClear()
    }

    private val _overview = MutableStateFlow<Overview?>(null)
    val overview: StateFlow<Overview?> = _overview.asStateFlow()
    private val _isLoadingOverview = MutableStateFlow(false)
    val isLoadingOverview: StateFlow<Boolean> = _isLoadingOverview.asStateFlow()
    private val _overviewLoadFailed = MutableStateFlow(false)
    val overviewLoadFailed: StateFlow<Boolean> = _overviewLoadFailed.asStateFlow()

    private val _catalog = MutableStateFlow<Catalog?>(null)
    val catalog: StateFlow<Catalog?> = _catalog.asStateFlow()

    private val _feeds = MutableStateFlow<Map<String, MissionFeedState>>(emptyMap())
    val feeds: StateFlow<Map<String, MissionFeedState>> = _feeds.asStateFlow()

    private val _feedEvents = MutableSharedFlow<FeedAppended>(extraBufferCapacity = 64)
    val feedEvents: SharedFlow<FeedAppended> = _feedEvents.asSharedFlow()

    private val _missionDrafts = MutableStateFlow<Map<String, MissionComposeDraft>>(emptyMap())
    val missionDrafts: StateFlow<Map<String, MissionComposeDraft>> = _missionDrafts.asStateFlow()

    private val nextExternalDraftRevision = AtomicLong(1L)
    private val _missionDraftExternalRevisions = MutableStateFlow<Map<String, Long>>(emptyMap())
    val missionDraftExternalRevisions: StateFlow<Map<String, Long>> = _missionDraftExternalRevisions.asStateFlow()

    private val _questionReplyDrafts = MutableStateFlow<Map<Pair<String, String>, String>>(emptyMap())
    val questionReplyDrafts: StateFlow<Map<Pair<String, String>, String>> = _questionReplyDrafts.asStateFlow()

    private val _terminals = MutableStateFlow<Map<String, TerminalSessionState>>(emptyMap())
    val terminals: StateFlow<Map<String, TerminalSessionState>> = _terminals.asStateFlow()

    private val _unavailableSessions = MutableStateFlow<Map<String, TerminalUnavailableKind>>(emptyMap())
    val unavailableSessions: StateFlow<Map<String, TerminalUnavailableKind>> = _unavailableSessions.asStateFlow()

    @Volatile
    private var boundClient: HostClient? = null
    private var stateCollectorJob: Job? = null
    private var eventCollectorJob: Job? = null
    private var resubscribeJob: Job? = null
    private val viewportDebounceJobs = LinkedHashMap<String, Job>()

    private val receiptLock = Any()
    private val manualReceiptSessions = HashSet<String>()
    private val pendingReceiptsByToken = LinkedHashMap<ReceiptToken, PendingReceiptEntry>()

    private val subscriptionLock = Any()
    private val desiredFollows = LinkedHashSet<String>()
    private val desiredAttachments = LinkedHashMap<String, DesiredAttachment>()
    private val backgroundSuspendedAttachments = LinkedHashMap<String, SuspendedAttachment>()
    private val pendingDetachAcks = HashMap<String, Int>()
    private val retiredTerminalSessions = HashSet<String>()
    private val sessionAttachGenerations = HashMap<String, Long>()
    private val sessionAttachmentTokens = HashMap<String, Long>()
    private var nextAttachGeneration: Long = 1L
    private var nextAttachmentToken: Long = 1L
    private val terminalControlStates = LinkedHashMap<String, TerminalControlState>()
    private val resumedSessionsOnActiveConn = HashSet<String>()
    private val unavailableSessionRecords = HashMap<String, UnavailableTerminalRecord>()
    private val invalidatedTerminalSessions = HashSet<String>()
    private val sessionStatusPushSeq = HashMap<String, Long>()
    private var activeConnectionId: Long = 0L
    private var lastRestoredConnectionId: Long = 0L
    private var overviewApplySeq: Long = 0L
    private var lastAppliedOverviewSeq: Long = 0L

    private val clipboardLock = Any()
    private val clipboardBuffers = LinkedHashMap<String, PartialClipboard>()

    private val catalogLock = Any()
    private var inFlightCatalogClient: HostClient? = null
    private var inFlightCatalogJob: Deferred<Result<Catalog>>? = null

    private val resumeLock = Any()
    private val inFlightResumes = HashMap<String, Pair<HostClient, Deferred<Result<Unit>>>>()

    private val controllers = mutableMapOf<String, TerminalController>()

    internal fun openTerminal(id: String): TerminalController = synchronized(controllers) {
        controllers.getOrPut(id) {
            val initialClosedReason = synchronized(subscriptionLock) {
                when (unavailableSessionRecords[id]?.kind) {
                    TerminalUnavailableKind.NotFound -> ClosedReason.Archived
                    TerminalUnavailableKind.NotRunning -> ClosedReason.Exited
                    null -> null
                }
            }
            _terminals.update { map ->
                val prior = map[id]
                map + (id to TerminalSessionState(
                    sessionId = id,
                    draftText = prior?.draftText.orEmpty(),
                    draftSelectionStart = prior?.draftSelectionStart ?: -1,
                    draftSelectionEnd = prior?.draftSelectionEnd ?: -1,
                    draftExternalRevision = prior?.draftExternalRevision ?: 0L,
                    closedReason = initialClosedReason,
                ))
            }
            setManualReceiptMode(id, true)
            TerminalController(this, id, scope, clockMs = monotonicMs)
        }
    }

    internal fun releaseTerminal(id: String) = synchronized(controllers) {
        interruptTerminalPhotoUpload(id)
        controllers.remove(id)?.let {
            it.dispose()
            setManualReceiptMode(id, false)
            synchronized(subscriptionLock) {
                desiredAttachments.remove(id)
                backgroundSuspendedAttachments.remove(id)
                retiredTerminalSessions.add(id)
                sessionAttachGenerations.remove(id)
                sessionAttachmentTokens.remove(id)
                terminalControlStates.remove(id)
            }
            synchronized(viewportDebounceJobs) { viewportDebounceJobs.remove(id)?.cancel() }
            _terminals.update { map ->
                val prior = map[id]
                val draft = prior?.draftText.orEmpty()
                if (draft.isEmpty()) map - id else map + (id to TerminalSessionState(
                    sessionId = id,
                    draftText = draft,
                    draftSelectionStart = prior?.draftSelectionStart ?: -1,
                    draftSelectionEnd = prior?.draftSelectionEnd ?: -1,
                    draftExternalRevision = prior?.draftExternalRevision ?: 0L,
                ))
            }
            clearTerminalPhotoDraft(id)
        }
    }

    internal fun attachedTerminalIds(): List<String> = synchronized(subscriptionLock) {
        desiredAttachments.keys.toList()
    }

    /**
     * Clears held-control flags before a Keep-alive OFF background socket close so returning to
     * the foreground reattaches with [ControlMode.IfFree] and waits for host `Resized` instead of
     * flashing [Controller.You], while retaining [desiredAttachments], `lastSeq`, complete snapshot
     * state, and unsent drafts for `terminalResume`.
     */
    internal fun clearControlForBackgroundSuspend() {
        val activeControllers = synchronized(controllers) { controllers.values.toList() }
        synchronized(subscriptionLock) {
            for (sessionId in desiredAttachments.keys) {
                terminalControlStates[sessionId] = TerminalControlState()
            }
            for ((_, state) in terminalControlStates) {
                state.heldControl = false
                state.lastAttachControl = ControlMode.IfFree
                state.receivedControl = false
                state.priorController = Controller.None
                state.pendingTakeControlCount = 0
            }
        }
        for (controller in activeControllers) {
            controller.cancelScrolling(dropQueuedDiscrete = true)
        }
    }

    /**
     * Keep-alive ON background hook: keeps the host channel alive for notifications while detaching
     * all currently attached terminals so desktop can reclaim PTY control immediately. Retains
     * desired viewports, [TerminalController] instances, and unsent drafts for foreground return.
     */
    fun suspendTerminalsForBackground(): Job {
        val client = boundClient
        val toAck = ArrayList<Pair<HostClient, ReceiptToken>>()
        val ackedBytesBySession = LinkedHashMap<String, Long>()
        var connId = 0L
        val enqueuedDetaches = ArrayList<Pair<String, CompletableDeferred<Result<JsonElement>>>>()
        val suspendedIds: List<String> = synchronized(controllers) {
            val mounted = controllers.keys.toSet()
            val ids = synchronized(subscriptionLock) {
                connId = activeConnectionId
                if (desiredAttachments.isEmpty()) return CompletableDeferred(Unit)
                val entries = desiredAttachments.entries.toList()
                desiredAttachments.clear()
                entries.map { (sessionId, desired) ->
                    backgroundSuspendedAttachments[sessionId] = SuspendedAttachment(
                        desired = desired,
                        hadController = sessionId in mounted,
                    )
                    sessionAttachGenerations.remove(sessionId)
                    sessionAttachmentTokens.remove(sessionId)
                    if (client != null) {
                        pendingDetachAcks[sessionId] = (pendingDetachAcks[sessionId] ?: 0) + 1
                        enqueuedDetaches.add(
                            sessionId to client.enqueueRequest { id -> ClientMessage.Detach(SessionRequest(id, sessionId)) },
                        )
                    }
                    terminalControlStates[sessionId] = TerminalControlState()
                    sessionId
                }
            }

            synchronized(viewportDebounceJobs) {
                for (sessionId in ids) {
                    viewportDebounceJobs.remove(sessionId)?.cancel()
                }
            }

            synchronized(receiptLock) {
                val active = boundClient
                val suspendedSet = ids.toHashSet()
                val iterator = pendingReceiptsByToken.entries.iterator()
                while (iterator.hasNext()) {
                    val (token, entry) = iterator.next()
                    if (token.sessionId in suspendedSet) {
                        iterator.remove()
                        if (active != null && entry.client === active) {
                            toAck.add(active to token)
                            ackedBytesBySession[token.sessionId] =
                                (ackedBytesBySession[token.sessionId] ?: 0L) + entry.byteCount
                        }
                    }
                }
            }

            val suspendedSet = ids.toHashSet()
            _terminals.update { map ->
                map.mapValues { (sessionId, cur) ->
                    if (sessionId in suspendedSet) {
                        cur.copy(
                            attached = false,
                            controller = Controller.None,
                            snapshotInProgress = false,
                            hasCompleteSnapshot = false,
                            lastSeq = 0L,
                            precedingChar = null,
                            unfinishedLen = 0,
                            pendingReceipts = emptyList(),
                            unackedReceipts = 0,
                            ackedCreditBytes = cur.ackedCreditBytes + (ackedBytesBySession[sessionId] ?: 0L),
                        )
                    } else {
                        cur
                    }
                }
            }
            for (sessionId in ids) {
                controllers[sessionId]?.let {
                    it.engine.disconnected()
                    it.cancelScrolling(dropQueuedDiscrete = true)
                }
                interruptTerminalPhotoUpload(sessionId)
            }
            ids
        }
        for ((ackClient, token) in toAck) {
            ackClient.acknowledgeReceipt(token)
        }

        val activeClient = client ?: return CompletableDeferred(Unit)
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            coroutineScope {
                for ((sessionId, deferred) in enqueuedDetaches) {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        val res = deferred.await()
                        if (res.isFailure && res.exceptionOrNull() !is CompanionErrorException) {
                            decrementPendingDetachAckIfStillBound(activeClient, connId, sessionId)
                        }
                    }
                }
            }
        }
    }

    /**
     * Keep-alive ON foreground return hook: reattaches each still-mounted background-suspended
     * terminal with [ControlMode.IfFree] (never [ControlMode.Take]) so desktop keeps PTY control
     * when it reclaimed the terminal while Android was backgrounded.
     */
    fun resumeBackgroundSuspendedTerminals(): Job {
        var expectedConnId: Long? = null
        val toResume: List<Triple<String, Long, TerminalController?>> = synchronized(controllers) {
            val mounted = HashMap(controllers)
            val resumed = synchronized(subscriptionLock) {
                if (backgroundSuspendedAttachments.isEmpty()) return CompletableDeferred(Unit)
                expectedConnId = activeConnectionId.takeIf { it != 0L }
                val snapshot = backgroundSuspendedAttachments.entries.toList()
                backgroundSuspendedAttachments.clear()
                snapshot.mapNotNull { (sessionId, entry) ->
                    if (entry.hadController && sessionId !in mounted) return@mapNotNull null
                    retiredTerminalSessions.remove(sessionId)
                    sessionAttachGenerations.remove(sessionId)
                    desiredAttachments[sessionId] = entry.desired
                    val token = nextAttachmentToken++
                    sessionAttachmentTokens[sessionId] = token
                    terminalControlStates[sessionId] = TerminalControlState()
                    Triple(sessionId, token, mounted[sessionId])
                }
            }
            if (resumed.isNotEmpty()) {
                val resumeSet = resumed.mapTo(HashSet()) { it.first }
                _terminals.update { map ->
                    map.mapValues { (sessionId, cur) ->
                        if (sessionId in resumeSet) {
                            cur.copy(attached = false, controller = Controller.None)
                        } else {
                            cur
                        }
                    }
                }
            }
            resumed
        }
        if (toResume.isEmpty()) return CompletableDeferred(Unit)

        val client = boundClient ?: return CompletableDeferred(Unit)
        val welcome = (client.state.value as? HostConnectionState.Connected)?.welcome
            ?: return CompletableDeferred(Unit)
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            coroutineScope {
                for ((sessionId, token, originalController) in toResume) {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        val attachResult = sendAttachOrSkip(
                            client = client,
                            sessionId = sessionId,
                            registerDesired = null,
                            controlOverride = ControlMode.IfFree,
                            history = null,
                            welcomeOverride = welcome,
                            expectedToken = token,
                            expectedConnectionId = expectedConnId,
                        ) ?: return@launch
                        attachResult.onSuccess {
                            resolveOwnedController(client, expectedConnId, sessionId, token, originalController)
                                ?.onAttachmentRestored()
                        }.onFailure { err ->
                            val code = (err as? CompanionErrorException)?.error?.code?.effective()
                            if (code == ErrorCode.NotRunning || code == ErrorCode.NotFound) {
                                if (boundClient === client) {
                                    refreshOverview()
                                }
                            } else {
                                resolveOwnedController(client, expectedConnId, sessionId, token, originalController)
                                    ?.onAttachmentFailed(err.message)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun resolveOwnedController(
        client: HostClient,
        expectedConnectionId: Long?,
        sessionId: String,
        expectedToken: Long,
        originalController: TerminalController?,
    ): TerminalController? = synchronized(controllers) {
        val stillOwned = synchronized(subscriptionLock) {
            boundClient === client &&
                (expectedConnectionId == null || activeConnectionId == expectedConnectionId) &&
                sessionAttachmentTokens[sessionId] == expectedToken
        }
        if (!stillOwned) return@synchronized null
        val current = controllers[sessionId] ?: return@synchronized null
        if (originalController != null && current !== originalController) return@synchronized null
        current
    }

    internal fun consumeClipboard(id: String): String? = synchronized(controllers) {
        val text = _terminals.value[id]?.clipboardText ?: return null
        _terminals.update { map ->
            val current = map[id] ?: return@update map
            map + (id to current.copy(clipboardText = null))
        }
        text
    }

    internal fun beginConnecting(showLoadingSkeleton: Boolean = true) {
        _overviewLoadFailed.value = false
        _isLoadingOverview.value = showLoadingSkeleton && _overview.value == null
        _connectionState.value = HostConnectionState.Connecting
    }

    internal fun markOpenFailed() {
        _isLoadingOverview.value = false
    }

    /**
     * Releases transient cached sessions state (`overview`, `catalog`, `feeds`), mission follows,
     * and retired terminal attachment/control intent when switching away to a different host while
     * retaining unsent terminal and mission drafts.
     */
    fun retire() {
        unbindClientInternal(preserveState = true, resetLoadingAndConnection = true)
        synchronized(controllers) {
            val controllerIds = controllers.keys.toList()
            for (id in controllerIds) {
                controllers.remove(id)?.dispose()
                setManualReceiptMode(id, false)
            }
            synchronized(subscriptionLock) {
                desiredFollows.clear()
                desiredAttachments.clear()
                backgroundSuspendedAttachments.clear()
                sessionAttachmentTokens.clear()
                terminalControlStates.clear()
                resumedSessionsOnActiveConn.clear()
                unavailableSessionRecords.clear()
                invalidatedTerminalSessions.clear()
                sessionStatusPushSeq.clear()
                syncUnavailableSessionsLocked()
                lastRestoredConnectionId = 0L
            }
            _terminals.update { map ->
                val retainedDrafts = LinkedHashMap<String, TerminalSessionState>()
                for ((id, term) in map) {
                    if (term.draftText.isNotEmpty()) {
                        retainedDrafts[id] = TerminalSessionState(
                            sessionId = id,
                            draftText = term.draftText,
                            draftSelectionStart = term.draftSelectionStart,
                            draftSelectionEnd = term.draftSelectionEnd,
                            draftExternalRevision = term.draftExternalRevision,
                        )
                    }
                }
                retainedDrafts
            }
        }
        _overview.value = null
        _catalog.value = null
        _feeds.value = emptyMap()
        _overviewLoadFailed.value = false
        _isLoadingOverview.value = false
        lastKnownFeatures = emptySet()
        _activeFeatures.value = emptySet()
        _hasKnownCapabilities.value = false
        _connectionGeneration.value = 0L
        clearAllPhotoDrafts()
        feedImageStore.clear()
    }

    fun bindClient(client: HostClient, showLoadingSkeleton: Boolean = true) {
        val hadBoundClient = boundClient != null
        unbindClientInternal(preserveState = true, resetLoadingAndConnection = false)
        boundClient = client
        _overviewLoadFailed.value = false
        _isLoadingOverview.value = showLoadingSkeleton && _overview.value == null
        if (hadBoundClient) {
            _connectionState.value = client.state.value
        }
        stateCollectorJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // A newly bound client starts Disconnected before its first dial.
            client.state.dropWhile { it == HostConnectionState.Disconnected }.collect { state ->
                _connectionState.value = state
                if (state !is HostConnectionState.Connecting && state !is HostConnectionState.Connected) {
                    _isLoadingOverview.value = false
                }
            }
        }
        eventCollectorJob = scope.launch {
            for (event in client.eventChannel) {
                when (event) {
                    is HostEvent.Connected -> {
                        val nextFeatures = event.welcome.features.toSet()
                        synchronized(subscriptionLock) {
                            activeConnectionId = event.connectionId
                            resumedSessionsOnActiveConn.clear()
                        }
                        lastKnownFeatures = nextFeatures
                        _activeFeatures.value = nextFeatures
                        _hasKnownCapabilities.value = true
                        _connectionGeneration.value = event.connectionId
                        restoreSubscriptionsIfNeeded(client, event.connectionId, event.welcome)
                    }
                    is HostEvent.Message -> applyHostMessage(event.message, client, event.receipt)
                    is HostEvent.RouteUpgraded -> {
                        handleRouteUpgraded(client, event.connectionId, event.welcome)
                    }
                    is HostEvent.Detached -> decrementPendingDetachAckIfStillBound(client, event.connectionId, event.sessionId)
                    is HostEvent.ClosingReceived -> Unit
                    is HostEvent.Disconnected -> handleDisconnected()
                }
            }
        }
    }

    fun unbindClient(preserveState: Boolean = true) {
        unbindClientInternal(preserveState = preserveState, resetLoadingAndConnection = true)
    }

    internal fun unbindClientForReconnect() {
        unbindClientInternal(preserveState = true, resetLoadingAndConnection = false)
    }

    private fun unbindClientInternal(preserveState: Boolean, resetLoadingAndConnection: Boolean) {
        resubscribeJob?.cancel()
        resubscribeJob = null
        stateCollectorJob?.cancel()
        eventCollectorJob?.cancel()
        stateCollectorJob = null
        eventCollectorJob = null
        boundClient = null
        synchronized(catalogLock) {
            inFlightCatalogJob?.cancel()
            inFlightCatalogClient = null
            inFlightCatalogJob = null
        }
        synchronized(resumeLock) {
            for ((_, pair) in inFlightResumes) pair.second.cancel()
            inFlightResumes.clear()
        }
        if (resetLoadingAndConnection) {
            _isLoadingOverview.value = false
            _overviewLoadFailed.value = false
        }
        clearTransientTransportState()
        interruptAllPhotoUploads()
        synchronized(subscriptionLock) {
            activeConnectionId = 0L
            pendingDetachAcks.clear()
            retiredTerminalSessions.clear()
            sessionAttachGenerations.clear()
            resumedSessionsOnActiveConn.clear()
            invalidatedTerminalSessions.clear()
            sessionStatusPushSeq.clear()
            lastAppliedOverviewSeq = ++overviewApplySeq
        }
        _connectionGeneration.value = 0L
        if (!preserveState) {
            synchronized(subscriptionLock) {
                desiredFollows.clear()
                desiredAttachments.clear()
                backgroundSuspendedAttachments.clear()
                sessionAttachmentTokens.clear()
                terminalControlStates.clear()
                resumedSessionsOnActiveConn.clear()
                unavailableSessionRecords.clear()
                syncUnavailableSessionsLocked()
                lastRestoredConnectionId = 0L
            }
            synchronized(controllers) {
                controllers.keys.toList().forEach { releaseTerminal(it) }
                _terminals.value = emptyMap()
            }
            _overview.value = null
            _catalog.value = null
            _feeds.value = emptyMap()
            val clearedMissionIds = _missionDrafts.value.keys
            _missionDrafts.value = emptyMap()
            if (clearedMissionIds.isNotEmpty()) {
                _missionDraftExternalRevisions.update { revMap ->
                    val next = LinkedHashMap(revMap)
                    for (mid in clearedMissionIds) {
                        next[mid] = nextExternalDraftRevision.getAndIncrement()
                    }
                    next
                }
            }
            _questionReplyDrafts.value = emptyMap()
            lastKnownFeatures = emptySet()
            _activeFeatures.value = emptySet()
            _hasKnownCapabilities.value = false
            clearAllPhotoDrafts()
            feedImageStore.clear()
        } else {
            resetTransportAttachmentsOnDisconnect()
        }
        if (resetLoadingAndConnection) {
            _connectionState.value = HostConnectionState.Disconnected
        }
    }

    fun setManualReceiptMode(sessionId: String, enabled: Boolean) {
        val toAck = ArrayList<Pair<HostClient, ReceiptToken>>()
        var ackedBytes = 0L
        synchronized(receiptLock) {
            if (enabled) {
                manualReceiptSessions.add(sessionId)
            } else {
                manualReceiptSessions.remove(sessionId)
                val client = boundClient
                val iterator = pendingReceiptsByToken.entries.iterator()
                while (iterator.hasNext()) {
                    val (token, entry) = iterator.next()
                    if (token.sessionId == sessionId) {
                        iterator.remove()
                        if (client != null && entry.client === client) {
                            toAck.add(client to token)
                            ackedBytes += entry.byteCount
                        }
                    }
                }
            }
        }
        if (toAck.isNotEmpty()) {
            _terminals.update { map ->
                val cur = map[sessionId] ?: return@update map
                map + (sessionId to cur.copy(
                    pendingReceipts = emptyList(),
                    unackedReceipts = 0,
                    ackedCreditBytes = cur.ackedCreditBytes + ackedBytes,
                ))
            }
            for ((client, token) in toAck) {
                client.acknowledgeReceipt(token)
            }
        }
    }

    /**
     * Acknowledges completion of parsing for the exact pending deferred terminal frame identified
     * by [receipt]. Duplicate, wrong-session, or previous-socket receipts are ignored and never
     * release a newer frame's backpressure.
     */
    fun acknowledgeTerminalParsed(receipt: TerminalFrameReceipt, parsedBytes: Int? = null): Boolean {
        val (client, byteCount) = synchronized(receiptLock) {
            val entry = pendingReceiptsByToken[receipt.token] ?: return false
            val currentClient = boundClient
            if (currentClient !== entry.client) {
                pendingReceiptsByToken.remove(receipt.token)
                return false
            }
            pendingReceiptsByToken.remove(receipt.token)
            entry.client to (parsedBytes?.coerceAtLeast(0) ?: entry.byteCount)
        }
        val sessionId = receipt.sessionId
        _terminals.update { map ->
            val current = map[sessionId] ?: return@update map
            val remaining = current.pendingReceipts.filterNot { it == receipt }
            map + (sessionId to current.copy(
                pendingReceipts = remaining,
                unackedReceipts = remaining.size,
                ackedCreditBytes = current.ackedCreditBytes + byteCount,
            ))
        }
        client.acknowledgeReceipt(receipt.token)
        return true
    }

    fun updateDraft(
        sessionId: String,
        draftText: String,
        selectionStart: Int = -1,
        selectionEnd: Int = -1,
    ) {
        _terminals.update { map ->
            val current = map[sessionId] ?: TerminalSessionState(sessionId = sessionId)
            val start = if (selectionStart >= 0) selectionStart.coerceIn(0, draftText.length) else current.draftSelectionStart.coerceIn(-1, draftText.length)
            val end = if (selectionEnd >= 0) selectionEnd.coerceIn(0, draftText.length) else current.draftSelectionEnd.coerceIn(-1, draftText.length)
            map + (sessionId to current.copy(
                draftText = draftText,
                draftSelectionStart = start,
                draftSelectionEnd = end,
            ))
        }
    }

    fun setReviewReturnState(
        sessionId: String,
        returnToDraft: Boolean,
        returnKeyboardOpen: Boolean = false,
    ) {
        _terminals.update { map ->
            val current = map[sessionId] ?: TerminalSessionState(sessionId = sessionId)
            if (current.returnToDraftAfterReview == returnToDraft &&
                current.returnKeyboardOpenAfterReview == returnKeyboardOpen
            ) {
                map
            } else {
                map + (sessionId to current.copy(
                    returnToDraftAfterReview = returnToDraft,
                    returnKeyboardOpenAfterReview = returnKeyboardOpen,
                ))
            }
        }
    }

    fun clearDraft(sessionId: String) {
        val extRev = nextExternalDraftRevision.getAndIncrement()
        _terminals.update { map ->
            val current = map[sessionId] ?: TerminalSessionState(sessionId = sessionId)
            map + (sessionId to current.copy(
                draftText = "",
                draftSelectionStart = -1,
                draftSelectionEnd = -1,
                draftExternalRevision = extRev,
            ))
        }
    }

    fun updateMissionDraftText(missionId: String, text: String) {
        _missionDrafts.update { map ->
            val current = map[missionId]
            if (current == null) {
                if (text.isEmpty()) map else map + (missionId to MissionComposeDraft(text = text))
            } else if (current.text == text) {
                map
            } else if (text.isEmpty() && current.selectedRecipients.isEmpty()) {
                map - missionId
            } else {
                map + (missionId to current.copy(text = text))
            }
        }
    }

    fun updateMissionDraft(missionId: String, text: String, recipients: List<String>) {
        val currentDraft = _missionDrafts.value[missionId]
        val existingByHandle = currentDraft?.selectedRecipients?.associateBy { it.handle }.orEmpty()
        val missionMembers = _overview.value?.missions?.firstOrNull { it.id == missionId }?.members.orEmpty()
            .associateBy { it.handle }
        val selections = recipients
            .map { it.trim().removePrefix("@") }
            .filter { it.isNotEmpty() }
            .distinct()
            .map { handle ->
                existingByHandle[handle]
                    ?: MissionRecipientSelection(handle = handle, sessionId = missionMembers[handle]?.session)
            }
        updateMissionDraftSelections(missionId, text, selections)
    }

    fun updateMissionDraftSelections(
        missionId: String,
        text: String,
        selections: List<MissionRecipientSelection>,
    ) {
        val cleaned = selections
            .mapNotNull { sel ->
                val h = sel.handle.trim().removePrefix("@")
                if (h.isEmpty()) null else MissionRecipientSelection(handle = h, sessionId = sel.sessionId)
            }
            .distinctBy { it.handle }
        val mission = _overview.value?.missions?.firstOrNull { it.id == missionId }
        val unavailable = computeUnavailableRecipients(cleaned, mission)
        var textChanged = false
        _missionDrafts.update { map ->
            val previousText = map[missionId]?.text.orEmpty()
            textChanged = previousText != text
            if (text.isEmpty() && cleaned.isEmpty()) {
                map - missionId
            } else {
                map + (missionId to MissionComposeDraft(
                    text = text,
                    recipients = cleaned.map { it.handle },
                    selectedRecipients = cleaned,
                    unavailableRecipients = unavailable,
                ))
            }
        }
        if (textChanged) {
            bumpMissionDraftExternalRevision(missionId)
        }
    }

    fun clearMissionDraft(missionId: String) {
        _missionDrafts.update { it - missionId }
        bumpMissionDraftExternalRevision(missionId)
    }

    fun clearMissionDraftText(missionId: String) {
        _missionDrafts.update { map ->
            val current = map[missionId] ?: return@update map
            if (current.selectedRecipients.isEmpty()) {
                map - missionId
            } else {
                map + (missionId to current.copy(text = ""))
            }
        }
        bumpMissionDraftExternalRevision(missionId)
    }

    private fun bumpMissionDraftExternalRevision(missionId: String) {
        val rev = nextExternalDraftRevision.getAndIncrement()
        _missionDraftExternalRevisions.update { it + (missionId to rev) }
    }

    private fun computeUnavailableRecipients(
        selections: List<MissionRecipientSelection>,
        mission: com.wycstudios.runner.android.models.companion.Mission?,
    ): Set<String> {
        if (selections.isEmpty()) return emptySet()
        val members = mission?.members ?: return emptySet()
        return selections.mapNotNullTo(LinkedHashSet()) { sel ->
            val matches = members.any { member ->
                member.handle == sel.handle && (sel.sessionId == null || member.session == sel.sessionId)
            }
            if (matches) null else sel.handle
        }
    }

    private fun reconcileMissionDraftsWithOverview(overview: Overview) {
        val currentDrafts = _missionDrafts.value
        val invalidatedMissions = HashSet<String>()
        if (currentDrafts.isNotEmpty()) {
            _missionDrafts.update { map ->
                var changed = false
                val updated = LinkedHashMap<String, MissionComposeDraft>(map.size)
                for ((mid, draft) in map) {
                    val mission = overview.missions.firstOrNull { it.id == mid }
                    val nextUnavailable = if (mission == null) {
                        draft.selectedRecipients.mapTo(LinkedHashSet()) { it.handle }
                    } else {
                        computeUnavailableRecipients(draft.selectedRecipients, mission)
                    }
                    if (nextUnavailable.isNotEmpty()) {
                        invalidatedMissions.add(mid)
                    }
                    if (nextUnavailable != draft.unavailableRecipients) {
                        changed = true
                        updated[mid] = draft.copy(unavailableRecipients = nextUnavailable)
                    } else {
                        updated[mid] = draft
                    }
                }
                if (changed) updated else map
            }
        }
        val trackedPhotoMissions = synchronized(photoDraftsLock) { missionPhotoDrafts.keys.toList() }
        val unavailableMap = _unavailableSessions.value
        for (mid in trackedPhotoMissions) {
            val mission = overview.missions.firstOrNull { it.id == mid }
            val running = mission != null && MissionPresentation.isMissionRunning(mission, overview.sessions, unavailableMap)
            if (!running || mid in invalidatedMissions) {
                synchronized(photoDraftsLock) { missionPhotoDrafts[mid] }?.cancel(interrupted = true)
            }
        }
    }

    fun updateQuestionReplyDraft(missionId: String, questionId: String, text: String) {
        val key = missionId to questionId
        _questionReplyDrafts.update { map ->
            if (text.isEmpty()) map - key else map + (key to text)
        }
    }

    fun clearQuestionReplyDraft(missionId: String, questionId: String) {
        _questionReplyDrafts.update { it - (missionId to questionId) }
    }

    fun requestRefreshOverview(showLoadingSkeleton: Boolean = false): Job = scope.launch {
        refreshOverview(showLoadingSkeleton = showLoadingSkeleton)
    }

    suspend fun refreshOverview(showLoadingSkeleton: Boolean = false): Result<Overview> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        val requestSeq = synchronized(subscriptionLock) { ++overviewApplySeq }
        val priorOverviewLoadFailed = _overviewLoadFailed.value
        _overviewLoadFailed.value = false
        val startedSkeleton = showLoadingSkeleton && _overview.value == null
        if (startedSkeleton) {
            _isLoadingOverview.value = true
        }
        val result = try {
            client.request { id -> ClientMessage.Overview(OverviewRequest(id)) }
                .mapCatching { element -> CompanionJson.decodeFromJsonElement<Overview>(element) }
        } catch (ce: CancellationException) {
            if (boundClient === client && _overview.value == null) {
                if (startedSkeleton) {
                    _isLoadingOverview.value = false
                }
                if (priorOverviewLoadFailed) {
                    _overviewLoadFailed.value = true
                }
            }
            throw ce
        }
        if (boundClient === client) {
            result.onSuccess { ov ->
                val controllersToClose = synchronized(controllers) {
                    val effectiveOverview = synchronized(subscriptionLock) {
                        if (boundClient !== client || requestSeq < lastAppliedOverviewSeq) {
                            return@synchronized null
                        }
                        val merged = mergeNewerStatusPushesLocked(_overview.value, ov, requestSeq)
                        lastAppliedOverviewSeq = requestSeq
                        sessionStatusPushSeq.entries.removeAll { it.value <= requestSeq }
                        merged
                    } ?: return@synchronized emptyList()
                    applyOverviewLocked(effectiveOverview)
                }
                for (ctrl in controllersToClose) {
                    ctrl.closed()
                }
            }.onFailure {
                val isLatest = synchronized(subscriptionLock) {
                    boundClient === client && requestSeq >= lastAppliedOverviewSeq
                }
                if (isLatest) {
                    _overviewLoadFailed.value = _overview.value == null
                }
            }
            _isLoadingOverview.value = false
        }
        return result
    }

    suspend fun refreshCatalog(): Result<Catalog> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return refreshCatalogForClient(client)
    }

    suspend fun refreshCatalogIfNeeded(): Result<Catalog> {
        _catalog.value?.let { return Result.success(it) }
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        val job = synchronized(catalogLock) {
            _catalog.value?.let { return Result.success(it) }
            val existing = inFlightCatalogJob
            if (inFlightCatalogClient === client && existing != null && existing.isActive) {
                existing
            } else {
                var started: Deferred<Result<Catalog>>? = null
                started = scope.async {
                    try {
                        refreshCatalogForClient(client)
                    } finally {
                        synchronized(catalogLock) {
                            if (inFlightCatalogJob === started) {
                                inFlightCatalogClient = null
                                inFlightCatalogJob = null
                            }
                        }
                    }
                }
                inFlightCatalogClient = client
                inFlightCatalogJob = started
                started
            }
        }
        return job.await()
    }

    private suspend fun refreshCatalogForClient(client: HostClient): Result<Catalog> {
        val result = client.request { id -> ClientMessage.Action(ActionRequest.Catalog(id)) }
            .mapCatching { element -> CompanionJson.decodeFromJsonElement<Catalog>(element) }
        if (boundClient === client) {
            result.onSuccess { _catalog.value = it }
        }
        return result
    }

    suspend fun ping(): Result<Int> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.ping()
    }

    suspend fun listFolders(path: String? = null): Result<FolderPage> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id -> ClientMessage.Action(ActionRequest.Folders(id = id, path = path)) }
            .mapCatching { element -> CompanionJson.decodeFromJsonElement<FolderPage>(element) }
    }

    suspend fun startChat(
        role: String? = null,
        runtime: String? = null,
        model: String? = null,
        effort: String? = null,
        speed: String? = null,
        project: String? = null,
        cwd: String? = null,
        worktree: WorktreeSpec? = null,
        cols: Int = 80,
        rows: Int = 24,
    ): Result<SessionCreatedResult> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.Action(
                ActionRequest.StartChat(
                    id = id,
                    role = role,
                    runtime = runtime,
                    model = model,
                    effort = effort,
                    speed = speed,
                    project = project,
                    cwd = cwd,
                    worktree = worktree,
                    cols = cols,
                    rows = rows,
                ),
            )
        }.mapCatching { element -> CompanionJson.decodeFromJsonElement<SessionCreatedResult>(element) }
    }

    suspend fun startShell(
        project: String? = null,
        cwd: String? = null,
        worktree: WorktreeSpec? = null,
        cols: Int = 80,
        rows: Int = 24,
    ): Result<SessionCreatedResult> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.Action(
                ActionRequest.StartShell(
                    id = id,
                    project = project,
                    cwd = cwd,
                    worktree = worktree,
                    cols = cols,
                    rows = rows,
                ),
            )
        }.mapCatching { element -> CompanionJson.decodeFromJsonElement<SessionCreatedResult>(element) }
    }

    suspend fun startMission(
        crew: String,
        title: String,
        goal: String? = null,
        project: String? = null,
        cwd: String? = null,
        worktree: WorktreeSpec? = null,
        cols: Int = 80,
        rows: Int = 24,
    ): Result<MissionCreatedResult> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.Action(
                ActionRequest.StartMission(
                    id = id,
                    crew = crew,
                    project = project,
                    title = title,
                    goal = goal,
                    cwd = cwd,
                    worktree = worktree,
                    cols = cols,
                    rows = rows,
                ),
            )
        }.mapCatching { element -> CompanionJson.decodeFromJsonElement<MissionCreatedResult>(element) }
    }

    suspend fun createProject(name: String, path: String? = null): Result<ProjectCreatedResult> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.Action(ActionRequest.CreateProject(id = id, name = name, path = path))
        }.mapCatching { element -> CompanionJson.decodeFromJsonElement<ProjectCreatedResult>(element) }
    }

    suspend fun renameTarget(target: ActionTarget, name: String): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.Action(ActionRequest.Rename(id = id, target = target, name = name))
        }.map { }
    }

    suspend fun pinTarget(target: ActionTarget, pinned: Boolean): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.Action(ActionRequest.Pin(id = id, target = target, pinned = pinned))
        }.map { }
    }

    suspend fun moveTarget(
        target: ActionTarget,
        project: String?,
        order: List<ActionTarget>,
    ): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.Action(ActionRequest.Move(id = id, target = target, project = project, order = order))
        }.map { }
    }

    suspend fun archiveTarget(target: ActionTarget, withMissions: Boolean = false): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.Action(ActionRequest.Archive(id = id, target = target, withMissions = withMissions))
        }.map { }
    }

    suspend fun closeSession(sessionId: String): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id -> ClientMessage.Action(ActionRequest.Close(id, sessionId)) }.map { }
    }

    suspend fun updateTab(tab: Tab, panes: ActionPane): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.Action(ActionRequest.Layout(id, ActionTarget(ActionKind.Tab, tab.id),
                tab.project, tab.name, panes, emptyList()))
        }.map { }
    }

    suspend fun stopSession(sessionId: String): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.Action(ActionRequest.Stop(id = id, session = sessionId))
        }.map { }.also { res ->
            if (res.isSuccess && boundClient === client) {
                synchronized(subscriptionLock) {
                    resumedSessionsOnActiveConn.remove(sessionId)
                }
            }
        }
    }

    suspend fun resumeSession(sessionId: String, cols: Int = 80, rows: Int = 24): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        val isMissing = synchronized(subscriptionLock) {
            unavailableSessionRecords[sessionId]?.kind == TerminalUnavailableKind.NotFound
        }
        if (isMissing) {
            return Result.failure(IllegalStateException("Session is no longer available."))
        }
        val known = _overview.value?.sessions?.get(sessionId)
        if (known != null && !known.canResumeConversation()) {
            return Result.failure(IllegalStateException("Session is not resumable."))
        }
        val alreadyLive = synchronized(subscriptionLock) {
            if (sessionId in unavailableSessionRecords) return@synchronized false
            if (_terminals.value[sessionId]?.closedReason != null) return@synchronized false
            sessionId in resumedSessionsOnActiveConn || (known != null && !known.hasNoLiveTerminal())
        }
        if (alreadyLive) {
            return Result.success(Unit)
        }
        val job = synchronized(resumeLock) {
            val existing = inFlightResumes[sessionId]
            if (existing != null && existing.first === client && existing.second.isActive) {
                existing.second
            } else {
                var started: Deferred<Result<Unit>>? = null
                started = scope.async {
                    val connId = synchronized(subscriptionLock) {
                        if (boundClient === client) activeConnectionId else 0L
                    }
                    try {
                        client.request { id ->
                            ClientMessage.Action(ActionRequest.Resume(id = id, session = sessionId, cols = cols, rows = rows))
                        }.mapCatching { element ->
                            val returnedId = (element as? JsonObject)?.get("session")?.let {
                                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
                            }
                            if (returnedId != null && returnedId != sessionId) {
                                throw IllegalStateException("Host resumed unexpected session.")
                            }
                        }.also { res ->
                            if (res.isSuccess) {
                                markSessionResumed(client, connId, sessionId)
                            }
                        }
                    } finally {
                        synchronized(resumeLock) {
                            if (inFlightResumes[sessionId]?.second === started) {
                                inFlightResumes.remove(sessionId)
                            }
                        }
                    }
                }
                inFlightResumes[sessionId] = client to started
                started
            }
        }
        return job.await()
    }

    private fun markSessionResumed(client: HostClient, expectedConnId: Long, sessionId: String) {
        synchronized(controllers) {
            val stillCurrent = synchronized(subscriptionLock) {
                if (boundClient !== client) return@synchronized false
                if (expectedConnId != 0L && activeConnectionId != expectedConnId) return@synchronized false
                resumedSessionsOnActiveConn.add(sessionId)
                if (unavailableSessionRecords.remove(sessionId) != null) {
                    syncUnavailableSessionsLocked()
                }
                sessionStatusPushSeq.remove(sessionId)
                lastAppliedOverviewSeq = ++overviewApplySeq
                true
            }
            if (!stillCurrent) return
            // Promote stale non-live overview state immediately so Terminal, Sessions, and reopen agree even if overview refresh fails.
            val currentOverview = _overview.value
            val existingSession = currentOverview?.sessions?.get(sessionId)
            if (existingSession != null && existingSession.hasNoLiveTerminal()) {
                val resumedSession = existingSession.copy(
                    status = existingSession.status.copy(
                        status = Status.Idle,
                        reason = null,
                        interruptedSince = null,
                    ),
                )
                _overview.value = currentOverview.copy(
                    sessions = currentOverview.sessions + (sessionId to resumedSession),
                )
            }
            _terminals.update { map ->
                val cur = map[sessionId] ?: return@update map
                if (cur.closedReason == null) map else map + (sessionId to cur.copy(closedReason = null))
            }
        }
    }

    internal fun isResumedOnActiveConnection(sessionId: String): Boolean = synchronized(subscriptionLock) {
        sessionId in resumedSessionsOnActiveConn
    }

    internal fun canAttachTerminal(sessionId: String): Boolean = synchronized(subscriptionLock) {
        canAttachTerminalLocked(sessionId)
    }

    private fun canAttachTerminalLocked(sessionId: String): Boolean {
        if (sessionId in unavailableSessionRecords) return false
        val state = _terminals.value[sessionId]
        if (state?.closedReason != null) return false
        val overviewSession = _overview.value?.sessions?.get(sessionId) ?: return true
        if (!overviewSession.hasNoLiveTerminal()) return true
        return sessionId in resumedSessionsOnActiveConn
    }

    suspend fun stopMission(missionId: String): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.Action(ActionRequest.StopMission(id = id, mission = missionId))
        }.map { }
    }

    suspend fun resumeMission(
        missionId: String,
        cols: Int = 80,
        rows: Int = 24,
    ): Result<MissionResumedResult> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.Action(ActionRequest.ResumeMission(id = id, mission = missionId, cols = cols, rows = rows))
        }.mapCatching { element -> CompanionJson.decodeFromJsonElement<MissionResumedResult>(element) }
    }

    suspend fun markViewed(sessionId: String): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id ->
            ClientMessage.Action(ActionRequest.MarkViewed(id = id, session = sessionId))
        }.map { }
    }

    /**
     * Loads a page of mission feed entries. Wire `result_feed` returns entries newest-first;
     * this normalizes and merges them into canonical chronological (oldest-first) order while
     * preserving older history and `beforeCursor` across refreshes.
     */
    suspend fun loadFeedPage(missionId: String, before: String? = null, limit: Long = 50L): Result<FeedPage> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        val preRequestIds = if (before == null) {
            _feeds.value[missionId]?.entries?.mapTo(HashSet()) { it.id }.orEmpty()
        } else {
            emptySet()
        }
        return client.request { id ->
            ClientMessage.Feed(FeedRequest(id = id, mission = missionId, before = before, limit = limit))
        }.mapCatching { element ->
            val page = CompanionJson.decodeFromJsonElement<FeedPage>(element)
            val pageChronological = page.entries.asReversed()
            _feeds.update { current ->
                val existing = current[missionId] ?: MissionFeedState(missionId = missionId)
                val (merged, nextCursor) = when {
                    before != null -> {
                        // Older history page prepends before existing newer entries and updates beforeCursor.
                        mergeChronological(older = pageChronological, newer = existing.entries) to page.before
                    }
                    !existing.hasLoadedPage -> {
                        // First history page merges AHEAD of any live-only FeedAppended entries and
                        // adopts the page's beforeCursor.
                        mergeChronological(older = pageChronological, newer = existing.entries) to page.before
                    }
                    else -> {
                        mergeLatestPageRefresh(
                            existing = existing.entries,
                            existingBeforeCursor = existing.beforeCursor,
                            pageChronological = pageChronological,
                            pageBeforeCursor = page.before,
                            preRequestIds = preRequestIds,
                        )
                    }
                }
                val nextHasServerGoal = if (before == null) page.goal != null else existing.hasServerGoal
                val nextGoal = if (before == null) {
                    page.goal?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    existing.goal
                }
                current + (missionId to existing.copy(
                    entries = merged,
                    beforeCursor = nextCursor,
                    goal = nextGoal,
                    hasServerGoal = nextHasServerGoal,
                    hasLoadedPage = true,
                ))
            }
            page
        }
    }

    suspend fun loadOlderFeed(missionId: String, limit: Long = 50L): Result<FeedPage?> {
        val cursor = _feeds.value[missionId]?.beforeCursor ?: return Result.success(null)
        return loadFeedPage(missionId = missionId, before = cursor, limit = limit).map { it }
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
        synchronized(subscriptionLock) { desiredFollows.remove(missionId) }
        _feeds.update { current ->
            val existing = current[missionId] ?: return@update current
            current + (missionId to existing.copy(following = false))
        }
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        return client.request { id -> ClientMessage.Unfollow(MissionRequest(id, missionId)) }.map { }
    }

    suspend fun postMissionMessage(missionId: String, to: List<String>, text: String): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        onActivity?.invoke()
        return client.request { id -> ClientMessage.Post(PostRequest(id, missionId, to, text)) }.map { }
    }

    internal fun isTerminalAnsweringPrompt(sessionId: String): Boolean {
        val session = _overview.value?.sessions?.get(sessionId) ?: return false
        return session.kind != SessionKind.Shell && session.status.status.effective() == Status.NeedsYou
    }

    internal fun canDispatchTerminalPhotoPaste(sessionId: String, expectedConnectionId: Long): Boolean {
        if (!canDispatchTerminalInput(sessionId, expectedConnectionId)) return false
        if (!liveFeatures.canPastePhotos()) return false
        if (isTerminalAnsweringPrompt(sessionId)) return false
        val ov = _overview.value
        if (ov != null && sessionId !in ov.sessions) return false
        return true
    }

    fun startPasteTerminalPhotos(
        sessionId: String,
        generation: Long = activeConnectionId(),
        extraEligible: () -> Boolean = { true },
    ): Deferred<PhotoDeliveryResult> {
        val client = boundClient ?: return CompletableDeferred(PhotoDeliveryResult.Failed(null))
        if (generation == 0L || !canDispatchTerminalPhotoPaste(sessionId, generation) || !extraEligible()) {
            return CompletableDeferred(PhotoDeliveryResult.Failed(null))
        }
        val draft = terminalPhotoDraft(sessionId)
        val expectedCount = draft.state.value.items.size
        val controller = synchronized(controllers) { controllers[sessionId] }
        onActivity?.invoke()
        return draft.startDelivery(
            channel = client,
            connectionId = generation,
            terminalSession = sessionId,
            eligible = {
                boundClient === client &&
                    canDispatchTerminalPhotoPaste(sessionId, generation) &&
                    extraEligible()
            },
            beforeStart = {
                // Allow any already-queued earlier multi-chunk user paste to finish cleanly before
                // uploading and pasting photo paths, avoiding truncation or out-of-order interleaving.
                controller?.awaitPendingDiscreteDrained()
            },
            buildFinal = { reqId, uploadIds ->
                ClientMessage.TerminalPasteUploads(
                    TerminalPasteUploadsRequest(id = reqId, session = sessionId, uploads = uploadIds),
                )
            },
            validateFinal = { element ->
                runCatching {
                    CompanionJson.decodeFromJsonElement<TerminalPasteUploadsResult>(element).count == expectedCount
                }.getOrDefault(false)
            },
        )
    }

    suspend fun pasteTerminalPhotos(
        sessionId: String,
        generation: Long = activeConnectionId(),
        eligible: () -> Boolean = { true },
    ): PhotoDeliveryResult = startPasteTerminalPhotos(sessionId, generation, eligible).await()

    fun startPostMissionPhotos(
        missionId: String,
        submittedText: String,
        submittedSelections: List<MissionRecipientSelection>,
        generation: Long = activeConnectionId(),
        extraEligible: () -> Boolean = { true },
    ): Deferred<PhotoDeliveryResult> {
        val client = boundClient ?: return CompletableDeferred(PhotoDeliveryResult.Failed(null))
        if (generation == 0L || activeConnectionId() != generation || !liveFeatures.canPostPhotos()) {
            return CompletableDeferred(PhotoDeliveryResult.Failed(null))
        }
        val draft = missionPhotoDraft(missionId)
        val targets = submittedSelections.map { it.handle }
        val trimmedText = submittedText.trim()
        fun isMissionEligible(): Boolean {
            if (boundClient !== client || activeConnectionId() != generation || !liveFeatures.canPostPhotos()) {
                return false
            }
            val ov = _overview.value
            val liveMission = ov?.missions?.firstOrNull { it.id == missionId }
            if (ov != null) {
                val liveRunning = liveMission != null && MissionPresentation.isMissionRunning(
                    liveMission,
                    ov.sessions,
                    _unavailableSessions.value,
                )
                if (!liveRunning) return false
            }
            val latestDraft = _missionDrafts.value[missionId]
            if (latestDraft != null) {
                if (latestDraft.hasUnavailableRecipient) return false
                if (latestDraft.selectedRecipients != submittedSelections) return false
                if (latestDraft.text != submittedText) return false
            } else if (submittedText.isNotEmpty() || submittedSelections.isNotEmpty()) {
                return false
            }
            return extraEligible()
        }
        if (!isMissionEligible()) return CompletableDeferred(PhotoDeliveryResult.Failed(null))
        onActivity?.invoke()
        return draft.startDelivery(
            channel = client,
            connectionId = generation,
            terminalSession = null,
            eligible = ::isMissionEligible,
            buildFinal = { reqId, uploadIds ->
                ClientMessage.Post(
                    PostRequest(
                        id = reqId,
                        mission = missionId,
                        to = targets,
                        text = trimmedText,
                        uploads = uploadIds,
                    ),
                )
            },
            validateFinal = { true },
            onConfirmed = {
                val latest = _missionDrafts.value[missionId]
                if (latest == null || (latest.text == submittedText && latest.selectedRecipients == submittedSelections)) {
                    clearMissionDraft(missionId)
                }
                scope.launch { loadFeedPage(missionId) }
            },
        )
    }

    suspend fun postMissionPhotos(
        missionId: String,
        to: List<String>,
        text: String,
        generation: Long,
        eligible: () -> Boolean = { true },
    ): PhotoDeliveryResult {
        val currentDraft = _missionDrafts.value[missionId]
        val selections = if (currentDraft != null && currentDraft.recipients == to) {
            currentDraft.selectedRecipients
        } else {
            to.map { MissionRecipientSelection(it) }
        }
        val rawText = if (currentDraft != null && currentDraft.text.trim() == text.trim()) currentDraft.text else text
        return startPostMissionPhotos(
            missionId = missionId,
            submittedText = rawText,
            submittedSelections = selections,
            generation = generation,
            extraEligible = eligible,
        ).await()
    }

    suspend fun answerMission(missionId: String, questionId: String, text: String): Result<Unit> =
        answerMissionAsk(missionId = missionId, questionId = questionId, text = text)

    suspend fun answerMissionAsk(missionId: String, questionId: String, text: String): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        onActivity?.invoke()
        return client.request { id -> ClientMessage.Answer(AnswerRequest(id, missionId, questionId, text)) }.map { }
    }

    suspend fun dismissQuestion(missionId: String, questionId: String): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        onActivity?.invoke()
        return client.request { id ->
            ClientMessage.Action(ActionRequest.DismissQuestion(id = id, mission = missionId, question = questionId))
        }.map { }
    }

    suspend fun reopenQuestion(missionId: String, questionId: String): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        onActivity?.invoke()
        return client.request { id ->
            ClientMessage.Action(ActionRequest.ReopenQuestion(id = id, mission = missionId, question = questionId))
        }.map { }
    }

    suspend fun attachTerminal(
        sessionId: String,
        cols: Int,
        rows: Int,
        cellWidth: Int? = null,
        cellHeight: Int? = null,
        control: ControlMode = ControlMode.IfFree,
        history: Long? = null,
    ): Result<AttachResult> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        val desired = DesiredAttachment(cols, rows, cellWidth, cellHeight)
        return sendAttachOrSkip(
            client = client,
            sessionId = sessionId,
            registerDesired = desired,
            controlOverride = control,
            history = history,
        ) ?: Result.failure(
            if (boundClient !== client) IllegalStateException("Host is not connected.")
            else IllegalStateException("The session has no live terminal."),
        )
    }

    /**
     * Atomically validates attachment ownership, assigns a new attach generation, and enqueues
     * [ClientMessage.Attach] under [subscriptionLock] so a concurrent suspend/detach cannot race
     * ahead of the enqueue on the live socket, then awaits the reply outside the lock. Returns
     * `null` when an automatic restore/resume was superseded before enqueueing.
     */
    private suspend fun sendAttachOrSkip(
        client: HostClient,
        sessionId: String,
        registerDesired: DesiredAttachment?,
        controlOverride: ControlMode?,
        history: Long?,
        welcomeOverride: Welcome? = null,
        expectedToken: Long? = null,
        expectedConnectionId: Long? = null,
    ): Result<AttachResult>? {
        val welcome = welcomeOverride ?: (client.state.value as? HostConnectionState.Connected)?.welcome
        val dispatch = synchronized(subscriptionLock) {
            if (boundClient !== client) return@synchronized null
            if (expectedConnectionId != null && activeConnectionId != expectedConnectionId) {
                return@synchronized null
            }
            if (!canAttachTerminalLocked(sessionId)) {
                return@synchronized null
            }
            val desired = if (registerDesired != null) {
                backgroundSuspendedAttachments.remove(sessionId)
                retiredTerminalSessions.remove(sessionId)
                desiredAttachments[sessionId] = registerDesired
                sessionAttachmentTokens[sessionId] = nextAttachmentToken++
                registerDesired
            } else {
                if (sessionId in backgroundSuspendedAttachments || sessionId in retiredTerminalSessions) {
                    return@synchronized null
                }
                if (expectedToken != null && sessionAttachmentTokens[sessionId] != expectedToken) {
                    return@synchronized null
                }
                if (sessionAttachGenerations[sessionId] != null) {
                    return@synchronized null
                }
                desiredAttachments[sessionId] ?: return@synchronized null
            }
            val controlState = terminalControlStates.getOrPut(sessionId) { TerminalControlState() }
            val control = controlOverride ?: when {
                controlState.heldControl -> ControlMode.Take
                controlState.pendingTakeControlCount > 0 -> ControlMode.Take
                !controlState.receivedControl && controlState.lastAttachControl == ControlMode.Take -> ControlMode.Take
                else -> ControlMode.IfFree
            }
            val existing = _terminals.value[sessionId]
            val canResume = welcome?.supportsTerminalResume == true &&
                existing != null &&
                existing.hasCompleteSnapshot &&
                !existing.snapshotInProgress &&
                existing.lastSeq > 0L
            val effectiveResume = if (canResume) existing.lastSeq else null
            val gen = nextAttachGeneration++
            invalidatedTerminalSessions.remove(sessionId)
            sessionAttachGenerations[sessionId] = gen
            controlState.lastAttachControl = control
            controlState.receivedControl = false
            controlState.pendingTakeControlCount = 0
            val deferred = client.enqueueRequest { id ->
                ClientMessage.Attach(
                    AttachRequest(
                        id = id,
                        session = sessionId,
                        cols = desired.cols,
                        rows = desired.rows,
                        cellWidth = desired.cellWidth,
                        cellHeight = desired.cellHeight,
                        control = control,
                        history = history,
                        resume = effectiveResume,
                    ),
                )
            }
            AttachDispatch(
                attachGen = gen,
                control = control,
                effectiveResume = effectiveResume,
                controlState = controlState,
                deferred = deferred,
            )
        } ?: return null

        val attachGen = dispatch.attachGen
        val control = dispatch.control
        val effectiveResume = dispatch.effectiveResume
        val attachResult = dispatch.deferred.await().mapCatching { element ->
            val parsed = runCatching { CompanionJson.decodeFromJsonElement<AttachResult>(element) }
                .getOrDefault(AttachResult(resumed = false))
            var shouldConverge = false
            var followUpTake: FollowUpTakeDispatch? = null
            synchronized(controllers) {
                val (stillCurrent, receivedFreshControl, restoredController) = synchronized(subscriptionLock) {
                    if (boundClient !== client ||
                        sessionId !in desiredAttachments ||
                        sessionAttachGenerations[sessionId] != attachGen
                    ) {
                        return@synchronized Triple(false, false, null)
                    }
                    val controlState = terminalControlStates[sessionId]
                    val alreadyReceived = controlState?.receivedControl == true
                    val restored = if (parsed.resumed && controlState != null && !alreadyReceived) {
                        val candidate = when {
                            controlState.priorController != Controller.None -> controlState.priorController
                            controlState.heldControl -> Controller.You
                            else -> null
                        }
                        if (candidate != null) {
                            controlState.receivedControl = true
                            controlState.heldControl = candidate == Controller.You
                            controlState.priorController = candidate
                        }
                        candidate
                    } else {
                        null
                    }
                    // runnerd >= v0.22.3 downgrades any Attach with a non-null resume seq to IfFree,
                    // even when control=take and even when resume falls back to a cold attach (e.g. a
                    // half-open prior Wi-Fi channel still holds control). Enqueue TakeControl
                    // atomically under subscriptionLock so a concurrent Detach always orders after it.
                    if (control == ControlMode.Take &&
                        effectiveResume != null &&
                        sessionId !in backgroundSuspendedAttachments
                    ) {
                        desiredAttachments[sessionId]?.let { latestDesired ->
                            val cs = controlState ?: terminalControlStates.getOrPut(sessionId) { TerminalControlState() }
                            cs.lastAttachControl = ControlMode.Take
                            cs.pendingTakeControlCount++
                            val deferred = client.enqueueRequest { id ->
                                ClientMessage.TakeControl(
                                    ViewportRequest(
                                        id = id,
                                        session = sessionId,
                                        cols = latestDesired.cols,
                                        rows = latestDesired.rows,
                                        cellWidth = latestDesired.cellWidth,
                                        cellHeight = latestDesired.cellHeight,
                                    ),
                                )
                            }
                            followUpTake = FollowUpTakeDispatch(cs, cs.youTransitions, deferred)
                        }
                    }
                    Triple(true, alreadyReceived, restored)
                }
                if (!stillCurrent) return@synchronized
                var updatedCols = 0
                var updatedRows = 0
                var updatedController: Controller = Controller.None
                _terminals.update { map ->
                    val cur = map[sessionId] ?: TerminalSessionState(sessionId = sessionId)
                    val nextController = when {
                        restoredController != null && cur.controller == Controller.None -> restoredController
                        receivedFreshControl -> cur.controller
                        else -> Controller.None
                    }
                    updatedCols = cur.cols
                    updatedRows = cur.rows
                    updatedController = nextController
                    map + (sessionId to cur.copy(
                        attached = true,
                        controller = nextController,
                        closedReason = null,
                    ))
                }
                if (followUpTake == null && restoredController != null && updatedController == Controller.You) {
                    shouldConverge = synchronized(subscriptionLock) {
                        desiredAttachments[sessionId]?.let { it.cols != updatedCols || it.rows != updatedRows } == true
                    }
                }
            }
            if (shouldConverge) {
                scheduleViewportConvergence(sessionId)
            }
            parsed to followUpTake
        }
        val (parsed, followUpTake) = attachResult.getOrElse { err ->
            handleAttachFailure(client, sessionId, attachGen, err)
            return Result.failure(err)
        }
        if (followUpTake != null) {
            val (capturedState, youCountBefore, takeDeferred) = followUpTake
            var settled = false
            try {
                val takeResult = takeDeferred.await()
                settled = true
                synchronized(subscriptionLock) {
                    val cs = terminalControlStates[sessionId]
                    if (cs === capturedState &&
                        boundClient === client &&
                        sessionAttachGenerations[sessionId] == attachGen
                    ) {
                        cs.pendingTakeControlCount = (cs.pendingTakeControlCount - 1).coerceAtLeast(0)
                        if (takeResult.exceptionOrNull() !is CompanionErrorException &&
                            !cs.heldControl &&
                            cs.youTransitions == youCountBefore
                        ) {
                            cs.lastAttachControl = ControlMode.Take
                            cs.receivedControl = false
                        }
                    }
                }
            } finally {
                if (!settled) {
                    synchronized(subscriptionLock) {
                        val cs = terminalControlStates[sessionId]
                        if (cs === capturedState &&
                            boundClient === client &&
                            sessionAttachGenerations[sessionId] == attachGen
                        ) {
                            cs.pendingTakeControlCount = (cs.pendingTakeControlCount - 1).coerceAtLeast(0)
                        }
                    }
                }
            }
        }
        return Result.success(parsed)
    }

    private fun handleAttachFailure(
        client: HostClient,
        sessionId: String,
        attachGen: Long,
        err: Throwable,
    ) {
        val code = (err as? CompanionErrorException)?.error?.code?.effective()
        val isUnavailable = code == ErrorCode.NotRunning || code == ErrorCode.NotFound
        var controllerToClose: TerminalController? = null
        synchronized(controllers) {
            val stillCurrent = synchronized(subscriptionLock) {
                if (boundClient !== client || sessionAttachGenerations[sessionId] != attachGen) {
                    return@synchronized false
                }
                sessionAttachGenerations.remove(sessionId)
                if (isUnavailable) {
                    desiredAttachments.remove(sessionId)
                    backgroundSuspendedAttachments.remove(sessionId)
                    sessionAttachmentTokens.remove(sessionId)
                    terminalControlStates.remove(sessionId)
                    resumedSessionsOnActiveConn.remove(sessionId)
                    invalidatedTerminalSessions.add(sessionId)
                    val ov = _overview.value
                    val observed = ov?.sessions?.get(sessionId)
                    val kind = if (code == ErrorCode.NotFound) {
                        TerminalUnavailableKind.NotFound
                    } else {
                        TerminalUnavailableKind.NotRunning
                    }
                    unavailableSessionRecords[sessionId] = UnavailableTerminalRecord(
                        kind = kind,
                        observedStatus = observed?.status,
                        hadOverview = ov != null,
                        observedPresent = observed != null,
                    )
                    syncUnavailableSessionsLocked()
                }
                true
            }
            if (!stillCurrent || !isUnavailable) return
            synchronized(viewportDebounceJobs) {
                viewportDebounceJobs.remove(sessionId)?.cancel()
            }
            val closedReason = if (code == ErrorCode.NotFound) ClosedReason.Archived else ClosedReason.Exited
            _terminals.update { map ->
                val cur = map[sessionId] ?: TerminalSessionState(sessionId = sessionId)
                map + (sessionId to cur.copy(
                    attached = false,
                    controller = Controller.None,
                    hasCompleteSnapshot = false,
                    snapshotInProgress = false,
                    lastSeq = 0L,
                    closedReason = closedReason,
                ))
            }
            controllerToClose = controllers[sessionId]
        }
        controllerToClose?.closed()
    }

    suspend fun detachTerminal(sessionId: String): Result<Unit> {
        val client = boundClient
        val (connId, detachDeferred) = synchronized(controllers) {
            val pair = synchronized(subscriptionLock) {
                desiredAttachments.remove(sessionId)
                backgroundSuspendedAttachments.remove(sessionId)
                retiredTerminalSessions.add(sessionId)
                sessionAttachGenerations.remove(sessionId)
                sessionAttachmentTokens.remove(sessionId)
                val deferred = if (client != null) {
                    pendingDetachAcks[sessionId] = (pendingDetachAcks[sessionId] ?: 0) + 1
                    client.enqueueRequest { id -> ClientMessage.Detach(SessionRequest(id, sessionId)) }
                } else {
                    null
                }
                terminalControlStates.remove(sessionId)
                activeConnectionId to deferred
            }
            synchronized(viewportDebounceJobs) { viewportDebounceJobs.remove(sessionId)?.cancel() }
            _terminals.update { map ->
                val cur = map[sessionId] ?: return@update map
                map + (sessionId to cur.copy(attached = false, controller = Controller.None))
            }
            controllers[sessionId]?.cancelScrolling(dropQueuedDiscrete = true)
            interruptTerminalPhotoUpload(sessionId)
            pair
        }
        if (client == null || detachDeferred == null) return Result.failure(IllegalStateException("Host is not connected."))
        val res = detachDeferred.await()
        if (res.isFailure && res.exceptionOrNull() !is CompanionErrorException) {
            decrementPendingDetachAckIfStillBound(client, connId, sessionId)
        }
        return res.map { }
    }

    internal data class EnqueuedTerminalInput(
        val written: CompletableDeferred<OutboundWriteStatus>,
        val response: CompletableDeferred<Result<JsonElement>>,
    )

    internal fun activeConnectionId(): Long = synchronized(subscriptionLock) { activeConnectionId }

    internal fun canDispatchTerminalInput(sessionId: String, expectedConnectionId: Long): Boolean =
        synchronized(subscriptionLock) {
            val client = boundClient ?: return@synchronized false
            if (expectedConnectionId == 0L || activeConnectionId != expectedConnectionId) return@synchronized false
            if (sessionId in backgroundSuspendedAttachments ||
                sessionId in retiredTerminalSessions ||
                (pendingDetachAcks[sessionId] ?: 0) > 0
            ) {
                return@synchronized false
            }
            if (client.state.value !is HostConnectionState.Connected) return@synchronized false
            val state = _terminals.value[sessionId] ?: return@synchronized false
            state.attached &&
                !state.snapshotInProgress &&
                state.controller == Controller.You &&
                state.closedReason == null
        }

    internal fun enqueueTerminalWheelInput(
        sessionId: String,
        bytes: ByteArray,
        expectedConnectionId: Long,
        shouldDispatch: () -> Boolean,
    ): EnqueuedTerminalInput? {
        if (bytes.isEmpty() || bytes.size > TERMINAL_CHUNK_SIZE) return null
        val dispatch = synchronized(subscriptionLock) {
            val client = boundClient ?: return@synchronized null
            if (!canDispatchTerminalInput(sessionId, expectedConnectionId) || !shouldDispatch()) {
                return@synchronized null
            }
            val written = CompletableDeferred<OutboundWriteStatus>()
            val response = client.enqueueRequest(
                written = written,
                expectedConnectionId = expectedConnectionId,
                shouldDispatch = { canDispatchTerminalInput(sessionId, expectedConnectionId) && shouldDispatch() },
            ) { id ->
                ClientMessage.Input(InputRequest(id = id, session = sessionId, data = TerminalBytes(bytes)))
            }
            EnqueuedTerminalInput(written = written, response = response)
        } ?: return null
        onActivity?.invoke()
        return dispatch
    }

    suspend fun sendTerminalInput(
        sessionId: String,
        bytes: ByteArray,
        expectedConnectionId: Long? = null,
        shouldDispatch: (() -> Boolean)? = null,
    ): Result<Unit> {
        val client = boundClient ?: return Result.failure(IllegalStateException("Host is not connected."))
        onActivity?.invoke()
        for (chunk in terminalChunks(bytes)) {
            val deferred = synchronized(subscriptionLock) {
                if (boundClient !== client) {
                    return Result.failure(IllegalStateException("Host is not connected."))
                }
                if (shouldDispatch?.invoke() == false) {
                    return Result.failure(CancellationException("Terminal input was invalidated."))
                }
                if (expectedConnectionId != null && !canDispatchTerminalInput(sessionId, expectedConnectionId)) {
                    return Result.failure(CancellationException("Terminal input is no longer eligible."))
                }
                val guard: (() -> Boolean)? = if (expectedConnectionId != null || shouldDispatch != null) {
                    {
                        (shouldDispatch?.invoke() != false) &&
                            (expectedConnectionId == null || canDispatchTerminalInput(sessionId, expectedConnectionId))
                    }
                } else {
                    null
                }
                client.enqueueRequest(
                    written = null,
                    expectedConnectionId = expectedConnectionId,
                    shouldDispatch = guard,
                ) { id ->
                    ClientMessage.Input(InputRequest(id = id, session = sessionId, data = TerminalBytes(chunk)))
                }
            }
            val res = deferred.await()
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
        val dispatch = synchronized(subscriptionLock) {
            if (boundClient !== client ||
                sessionId !in desiredAttachments ||
                sessionId in backgroundSuspendedAttachments ||
                sessionId in retiredTerminalSessions
            ) {
                return Result.failure(IllegalStateException())
            }
            val prev = desiredAttachments[sessionId]!!
            desiredAttachments[sessionId] = DesiredAttachment(
                cols = cols,
                rows = rows,
                cellWidth = cellWidth ?: prev.cellWidth,
                cellHeight = cellHeight ?: prev.cellHeight,
            )
            val cs = terminalControlStates.getOrPut(sessionId) { TerminalControlState() }
            val priorControl = cs.lastAttachControl
            val priorReceived = cs.receivedControl
            val youCountBefore = cs.youTransitions
            cs.lastAttachControl = ControlMode.Take
            cs.receivedControl = false
            cs.pendingTakeControlCount++
            val gen = sessionAttachGenerations[sessionId]
            val deferred = client.enqueueRequest { id ->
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
            }
            TakeControlDispatch(gen, cs, priorControl, priorReceived, youCountBefore, deferred)
        }
        var settled = false
        return try {
            val result = dispatch.deferred.await()
            settled = true
            synchronized(subscriptionLock) {
                val cs = terminalControlStates[sessionId]
                if (cs === dispatch.controlState &&
                    boundClient === client &&
                    sessionAttachGenerations[sessionId] == dispatch.attachGen
                ) {
                    cs.pendingTakeControlCount = (cs.pendingTakeControlCount - 1).coerceAtLeast(0)
                    when {
                        result.exceptionOrNull() !is CompanionErrorException &&
                            !cs.heldControl &&
                            cs.youTransitions == dispatch.youCountBefore -> {
                            cs.lastAttachControl = ControlMode.Take
                            cs.receivedControl = false
                        }
                        result.exceptionOrNull() is CompanionErrorException &&
                            cs.pendingTakeControlCount == 0 &&
                            !cs.receivedControl -> {
                            cs.lastAttachControl = dispatch.priorControl
                            cs.receivedControl = dispatch.priorReceived
                        }
                    }
                }
            }
            result.map { }
        } finally {
            if (!settled) {
                synchronized(subscriptionLock) {
                    val cs = terminalControlStates[sessionId]
                    if (cs === dispatch.controlState &&
                        boundClient === client &&
                        sessionAttachGenerations[sessionId] == dispatch.attachGen
                    ) {
                        cs.pendingTakeControlCount = (cs.pendingTakeControlCount - 1).coerceAtLeast(0)
                    }
                }
            }
        }
    }

    /**
     * Debounces rapid viewport size updates across fold/unfold and IME animations so only the
     * settled cell grid is sent to the host, while immediately recording the latest desired
     * viewport for automatic reattach if the route drops before the timer fires.
     */
    fun scheduleViewportResize(
        sessionId: String,
        cols: Int,
        rows: Int,
        cellWidth: Int? = null,
        cellHeight: Int? = null,
    ) {
        rememberDesiredViewport(sessionId, cols, rows, cellWidth, cellHeight)
        enqueueDebouncedViewportSend(
            sessionId = sessionId,
            explicitTarget = DesiredAttachment(cols, rows, cellWidth, cellHeight),
        )
    }

    private fun scheduleViewportConvergence(sessionId: String) {
        enqueueDebouncedViewportSend(
            sessionId = sessionId,
            explicitTarget = null,
        )
    }

    private fun enqueueDebouncedViewportSend(
        sessionId: String,
        explicitTarget: DesiredAttachment?,
    ) {
        if (synchronized(subscriptionLock) { sessionId in backgroundSuspendedAttachments }) return
        val targetForGrace = explicitTarget ?: synchronized(subscriptionLock) { desiredAttachments[sessionId] } ?: return
        // Rotation can report a keyboard-down grid before the IME relayout starts.
        val current = _terminals.value[sessionId]
        val changingWidth = current?.controller == Controller.You && current.cols != targetForGrace.cols
        synchronized(viewportDebounceJobs) {
            if (explicitTarget == null && viewportDebounceJobs[sessionId]?.isActive == true) {
                return
            }
            viewportDebounceJobs.remove(sessionId)?.cancel()
            viewportDebounceJobs[sessionId] = scope.launch {
                delay(viewportDebounceMs + if (changingWidth) IME_RELAYOUT_GRACE_MS else 0L)
                val client = boundClient ?: return@launch
                val toSend = if (explicitTarget != null) {
                    synchronized(subscriptionLock) { desiredAttachments[sessionId] } ?: explicitTarget
                } else {
                    val latest = synchronized(subscriptionLock) { desiredAttachments[sessionId] } ?: return@launch
                    val term = _terminals.value[sessionId] ?: return@launch
                    if (term.controller != Controller.You) return@launch
                    if (term.cols == latest.cols && term.rows == latest.rows) return@launch
                    latest
                }
                client.request { id ->
                    ClientMessage.Viewport(
                        ViewportRequest(
                            id = id,
                            session = sessionId,
                            cols = toSend.cols,
                            rows = toSend.rows,
                            cellWidth = toSend.cellWidth,
                            cellHeight = toSend.cellHeight,
                        ),
                    )
                }
            }
        }
    }

    private fun rememberDesiredViewport(
        sessionId: String,
        cols: Int,
        rows: Int,
        cellWidth: Int?,
        cellHeight: Int?,
    ) {
        synchronized(subscriptionLock) {
            val prev = desiredAttachments[sessionId]
            if (prev != null) {
                desiredAttachments[sessionId] = DesiredAttachment(
                    cols = cols,
                    rows = rows,
                    cellWidth = cellWidth ?: prev.cellWidth,
                    cellHeight = cellHeight ?: prev.cellHeight,
                )
            } else {
                val suspended = backgroundSuspendedAttachments[sessionId] ?: return
                backgroundSuspendedAttachments[sessionId] = suspended.copy(
                    desired = DesiredAttachment(
                        cols = cols,
                        rows = rows,
                        cellWidth = cellWidth ?: suspended.desired.cellWidth,
                        cellHeight = cellHeight ?: suspended.desired.cellHeight,
                    ),
                )
            }
        }
    }

    private fun handleDisconnected() {
        _isLoadingOverview.value = false
        resubscribeJob?.cancel()
        resubscribeJob = null
        clearTransientTransportState()
        interruptAllPhotoUploads()
        synchronized(subscriptionLock) {
            activeConnectionId = 0L
            pendingDetachAcks.clear()
            retiredTerminalSessions.clear()
            sessionAttachGenerations.clear()
            resumedSessionsOnActiveConn.clear()
            invalidatedTerminalSessions.clear()
        }
        _connectionGeneration.value = 0L
        resetTransportAttachmentsOnDisconnect()
    }

    private fun handleRouteUpgraded(client: HostClient, connectionId: Long, welcome: Welcome) {
        clearTransientTransportState()
        interruptAllPhotoUploads()
        val nextFeatures = welcome.features.toSet()
        synchronized(subscriptionLock) {
            activeConnectionId = connectionId
            pendingDetachAcks.clear()
            retiredTerminalSessions.clear()
            sessionAttachGenerations.clear()
            resumedSessionsOnActiveConn.clear()
            invalidatedTerminalSessions.clear()
        }
        lastKnownFeatures = nextFeatures
        _activeFeatures.value = nextFeatures
        _hasKnownCapabilities.value = true
        _connectionGeneration.value = connectionId
        resetTransportAttachmentsOnDisconnect()
        restoreSubscriptionsIfNeeded(client, connectionId, welcome)
    }

    private fun decrementPendingDetachAckIfStillBound(client: HostClient, connectionId: Long, sessionId: String) {
        if (boundClient !== client) return
        synchronized(subscriptionLock) {
            if (activeConnectionId != connectionId) return
            val remaining = (pendingDetachAcks[sessionId] ?: 0) - 1
            if (remaining <= 0) {
                pendingDetachAcks.remove(sessionId)
            } else {
                pendingDetachAcks[sessionId] = remaining
            }
        }
    }

    private fun shouldIgnoreTerminalPush(sessionId: String): Boolean = synchronized(subscriptionLock) {
        if (sessionId in backgroundSuspendedAttachments ||
            (pendingDetachAcks[sessionId] ?: 0) > 0 ||
            sessionId in retiredTerminalSessions ||
            sessionId in invalidatedTerminalSessions
        ) {
            return@synchronized true
        }
        val overviewSession = _overview.value?.sessions?.get(sessionId)
        overviewSession != null &&
            overviewSession.hasNoLiveTerminal() &&
            sessionId !in resumedSessionsOnActiveConn &&
            sessionId !in desiredAttachments
    }

    /**
     * Restores desired mission follows and terminal attachments once per live connection across
     * both in-place route upgrades and replacement [HostClient] failovers. Reattaches preserve
     * phone control ([ControlMode.Take]) when the phone held control or had an unacknowledged
     * take-control attach in flight, falling back to [ControlMode.IfFree] only when another
     * controller took control while open.
     */
    private fun restoreSubscriptionsIfNeeded(client: HostClient, connectionId: Long, welcome: Welcome) {
        val (followsSnapshot, attachmentSnapshots) = synchronized(controllers) {
            val mountedControllers = HashMap(controllers)
            synchronized(subscriptionLock) {
                if (lastRestoredConnectionId == connectionId) return
                lastRestoredConnectionId = connectionId
                desiredFollows.toList() to desiredAttachments.keys.map { id ->
                    val token = sessionAttachmentTokens.getOrPut(id) { nextAttachmentToken++ }
                    Triple(id, token, mountedControllers[id])
                }
            }
        }
        if (followsSnapshot.isEmpty() && attachmentSnapshots.isEmpty()) return
        resubscribeJob?.cancel()
        resubscribeJob = scope.launch {
            for (missionId in followsSnapshot) {
                if (boundClient !== client) return@launch
                val stillWanted = synchronized(subscriptionLock) { missionId in desiredFollows }
                if (!stillWanted) continue
                client.request { id -> ClientMessage.Follow(MissionRequest(id, missionId)) }
                    .onSuccess {
                        _feeds.update { current ->
                            val existing = current[missionId] ?: MissionFeedState(missionId = missionId)
                            current + (missionId to existing.copy(following = true))
                        }
                        if (boundClient === client && synchronized(subscriptionLock) { missionId in desiredFollows }) {
                            launch { loadFeedPage(missionId) }
                        }
                    }
            }
            var needsOverviewRefresh = false
            for ((sessionId, expectedToken, originalController) in attachmentSnapshots) {
                if (boundClient !== client) return@launch
                val attachResult = sendAttachOrSkip(
                    client = client,
                    sessionId = sessionId,
                    registerDesired = null,
                    controlOverride = null,
                    history = null,
                    welcomeOverride = welcome,
                    expectedToken = expectedToken,
                    expectedConnectionId = connectionId,
                ) ?: continue
                attachResult.onSuccess {
                    resolveOwnedController(client, connectionId, sessionId, expectedToken, originalController)
                        ?.onAttachmentRestored()
                }.onFailure { err ->
                    val code = (err as? CompanionErrorException)?.error?.code?.effective()
                    if (code == ErrorCode.NotRunning || code == ErrorCode.NotFound) {
                        needsOverviewRefresh = true
                    } else {
                        resolveOwnedController(client, connectionId, sessionId, expectedToken, originalController)
                            ?.onAttachmentFailed(err.message)
                    }
                }
            }
            if (needsOverviewRefresh && boundClient === client) {
                refreshOverview()
            }
        }
    }

    private fun clearTransientTransportState() {
        synchronized(viewportDebounceJobs) {
            for ((_, job) in viewportDebounceJobs) job.cancel()
            viewportDebounceJobs.clear()
        }
        synchronized(clipboardLock) { clipboardBuffers.clear() }
        synchronized(receiptLock) { pendingReceiptsByToken.clear() }
    }

    private fun resetTransportAttachmentsOnDisconnect() {
        synchronized(controllers) {
            _terminals.update { map ->
                map.mapValues { (_, term) ->
                    if (term.snapshotInProgress) {
                        // Partial snapshot cannot be resumed; force fresh snapshot on next attach while keeping draft.
                        term.copy(
                            attached = false,
                            controller = Controller.None,
                            snapshotInProgress = false,
                            hasCompleteSnapshot = false,
                            replayChunks = emptyList(),
                            replayTotalBytes = 0,
                            lastSeq = 0L,
                            precedingChar = null,
                            unfinishedLen = 0,
                            pendingReceipts = emptyList(),
                            unackedReceipts = 0,
                        )
                    } else {
                        term.copy(
                            attached = false,
                            controller = Controller.None,
                            pendingReceipts = emptyList(),
                            unackedReceipts = 0,
                        )
                    }
                }
            }
            controllers.values.forEach {
                it.engine.disconnected()
                it.cancelScrolling(dropQueuedDiscrete = true)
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
        if (client != null && boundClient !== client) {
            if (receipt != null) client.acknowledgeReceipt(receipt)
            return
        }
        when (message) {
            is HostMessage.OverviewPush -> {
                val controllersToClose = synchronized(controllers) {
                    val shouldApply = synchronized(subscriptionLock) {
                        if (client != null && boundClient !== client) {
                            false
                        } else {
                            lastAppliedOverviewSeq = ++overviewApplySeq
                            sessionStatusPushSeq.clear()
                            true
                        }
                    }
                    if (shouldApply) applyOverviewLocked(message.value) else emptyList()
                }
                for (ctrl in controllersToClose) {
                    ctrl.closed()
                }
            }
            is HostMessage.Status -> applyStatusPush(message.value, client)
            is HostMessage.Feed -> applyFeedAppended(message.value)
            is HostMessage.SnapshotPush -> synchronized(controllers) { applySnapshot(message.value, client, receipt) }
            is HostMessage.OutputPush -> synchronized(controllers) { applyOutput(message.value, client, receipt) }
            is HostMessage.ResizedPush -> synchronized(controllers) { applyResized(message.value) }
            is HostMessage.ClosedPush -> synchronized(controllers) { applyClosed(message.value) }
            is HostMessage.Clipboard -> synchronized(controllers) { applyClipboard(message.value) }
            else -> Unit
        }
    }

    private fun syncUnavailableSessionsLocked() {
        _unavailableSessions.value = if (unavailableSessionRecords.isEmpty()) {
            emptyMap()
        } else {
            unavailableSessionRecords.mapValues { it.value.kind }
        }
    }

    private fun mergeNewerStatusPushesLocked(
        current: Overview?,
        incoming: Overview,
        requestSeq: Long,
    ): Overview {
        if (current == null || sessionStatusPushSeq.isEmpty()) return incoming
        var patchedSessions: MutableMap<String, Session>? = null
        for ((sid, pushSeq) in sessionStatusPushSeq) {
            if (pushSeq > requestSeq) {
                val newerSession = current.sessions[sid]
                val incomingSession = incoming.sessions[sid]
                if (newerSession != null && incomingSession != null && incomingSession.status != newerSession.status) {
                    if (patchedSessions == null) {
                        patchedSessions = incoming.sessions.toMutableMap()
                    }
                    patchedSessions[sid] = incomingSession.copy(status = newerSession.status)
                }
            }
        }
        return if (patchedSessions != null) incoming.copy(sessions = patchedSessions) else incoming
    }

    private fun applyOverviewLocked(next: Overview): List<TerminalController> {
        val previous = _overview.value
        _overview.value = next
        _overviewLoadFailed.value = false
        _isLoadingOverview.value = false
        reconcileMissionDraftsWithOverview(next)
        for ((sid, session) in next.sessions) {
            if (session.hasNoLiveTerminal() ||
                (session.kind != SessionKind.Shell && session.status.status.effective() == Status.NeedsYou)
            ) {
                interruptTerminalPhotoUpload(sid)
            }
        }
        return reconcileTerminalsWithOverviewLocked(previous = previous, next = next)
    }

    private fun shouldClearClosedOnLiveTransition(prevSession: Session?, nextSession: Session): Boolean {
        val nextStatus = nextSession.status.status.effective()
        if (nextStatus.hasNoLiveTerminal()) return false
        val prevStatus = prevSession?.status?.status?.effective()
        return prevStatus?.hasNoLiveTerminal() == true ||
            (nextStatus == Status.Starting && prevStatus != Status.Starting)
    }

    private fun shouldClearUnavailableOnLiveStatus(
        record: UnavailableTerminalRecord,
        prevSession: Session?,
        nextSession: Session,
    ): Boolean {
        val nextStatus = nextSession.status.status.effective()
        if (nextStatus.hasNoLiveTerminal()) return false
        if (!record.hadOverview) return false
        if (!record.observedPresent) return true
        if (prevSession?.hasNoLiveTerminal() == true) return true
        val observed = record.observedStatus?.status?.effective()
        return observed != null && nextStatus != observed
    }

    private fun reconcileTerminalsWithOverviewLocked(previous: Overview?, next: Overview): List<TerminalController> {
        val controllersToClose = ArrayList<TerminalController>()
        val trackedIds = LinkedHashSet<String>()
        trackedIds.addAll(_terminals.value.keys)
        trackedIds.addAll(controllers.keys)
        val unavailableSnapshot: Map<String, UnavailableTerminalRecord>
        synchronized(subscriptionLock) {
            trackedIds.addAll(desiredAttachments.keys)
            trackedIds.addAll(backgroundSuspendedAttachments.keys)
            trackedIds.addAll(resumedSessionsOnActiveConn)
            trackedIds.addAll(unavailableSessionRecords.keys)
            unavailableSnapshot = HashMap(unavailableSessionRecords)
        }
        if (trackedIds.isEmpty()) return emptyList()

        val inactiveIds = HashSet<String>()
        val vanishedIds = HashSet<String>()
        val revivedIds = HashSet<String>()
        val liveIds = HashSet<String>()
        val recordsToRemove = HashSet<String>()
        val recordsToUpdate = HashMap<String, UnavailableTerminalRecord>()

        for (sid in trackedIds) {
            val prevSession = previous?.sessions?.get(sid)
            val nextSession = next.sessions[sid]
            val record = unavailableSnapshot[sid]
            when {
                nextSession == null -> {
                    if (prevSession != null) vanishedIds.add(sid)
                    if (record != null) {
                        val updatedRecord = UnavailableTerminalRecord(
                            kind = TerminalUnavailableKind.NotFound,
                            observedStatus = null,
                            hadOverview = true,
                            observedPresent = false,
                        )
                        if (updatedRecord != record) {
                            recordsToUpdate[sid] = updatedRecord
                        }
                    }
                }
                nextSession.hasNoLiveTerminal() -> {
                    inactiveIds.add(sid)
                    if (record != null) {
                        if (record.kind == TerminalUnavailableKind.NotRunning) {
                            recordsToRemove.add(sid)
                        } else {
                            val updatedRecord = record.copy(
                                observedStatus = nextSession.status,
                                hadOverview = true,
                                observedPresent = true,
                            )
                            if (updatedRecord != record) {
                                recordsToUpdate[sid] = updatedRecord
                            }
                        }
                    }
                }
                else -> {
                    liveIds.add(sid)
                    if (record != null) {
                        if (shouldClearUnavailableOnLiveStatus(record, prevSession, nextSession)) {
                            recordsToRemove.add(sid)
                            revivedIds.add(sid)
                        } else if (!record.hadOverview) {
                            recordsToUpdate[sid] = record.copy(
                                observedStatus = nextSession.status,
                                hadOverview = true,
                                observedPresent = true,
                            )
                        }
                    } else if (shouldClearClosedOnLiveTransition(prevSession, nextSession)) {
                        revivedIds.add(sid)
                    }
                }
            }
        }

        val toDetach = inactiveIds + vanishedIds
        if (toDetach.isEmpty() && revivedIds.isEmpty() && liveIds.isEmpty() &&
            recordsToRemove.isEmpty() && recordsToUpdate.isEmpty()
        ) {
            return emptyList()
        }

        synchronized(subscriptionLock) {
            for (sid in toDetach) {
                desiredAttachments.remove(sid)
                backgroundSuspendedAttachments.remove(sid)
                sessionAttachGenerations.remove(sid)
                sessionAttachmentTokens.remove(sid)
                terminalControlStates.remove(sid)
                resumedSessionsOnActiveConn.remove(sid)
                invalidatedTerminalSessions.add(sid)
            }
            for (sid in liveIds) {
                resumedSessionsOnActiveConn.remove(sid)
            }
            var unavailableChanged = false
            for (sid in recordsToRemove) {
                if (unavailableSessionRecords.remove(sid) != null) unavailableChanged = true
            }
            for ((sid, updatedRecord) in recordsToUpdate) {
                if (unavailableSessionRecords.put(sid, updatedRecord) != updatedRecord) unavailableChanged = true
            }
            if (unavailableChanged) {
                syncUnavailableSessionsLocked()
            }
        }
        if (toDetach.isNotEmpty()) {
            synchronized(viewportDebounceJobs) {
                for (sid in toDetach) viewportDebounceJobs.remove(sid)?.cancel()
            }
        }
        if (toDetach.isNotEmpty() || revivedIds.isNotEmpty()) {
            _terminals.update { map ->
                var updated = map
                for (sid in toDetach) {
                    val cur = updated[sid] ?: continue
                    val nextReason = if (sid in vanishedIds) ClosedReason.Archived else cur.closedReason
                    if (cur.attached || cur.controller != Controller.None || cur.hasCompleteSnapshot ||
                        cur.snapshotInProgress || cur.lastSeq != 0L || cur.closedReason != nextReason
                    ) {
                        updated = updated + (sid to cur.copy(
                            attached = false,
                            controller = Controller.None,
                            hasCompleteSnapshot = false,
                            snapshotInProgress = false,
                            lastSeq = 0L,
                            closedReason = nextReason,
                        ))
                    }
                }
                for (sid in revivedIds) {
                    val cur = updated[sid] ?: continue
                    if (cur.closedReason != null) {
                        updated = updated + (sid to cur.copy(closedReason = null))
                    }
                }
                updated
            }
            for (sid in toDetach) {
                controllers[sid]?.let { controllersToClose.add(it) }
                interruptTerminalPhotoUpload(sid)
            }
        }
        return controllersToClose
    }

    private fun applyStatusPush(push: StatusPush, client: HostClient?) {
        var controllerToClose: TerminalController? = null
        synchronized(controllers) {
            if (client != null && boundClient !== client) return
            val current = _overview.value ?: return
            val existing = current.sessions[push.session] ?: return
            val updated = existing.copy(status = push.status)
            _overview.value = current.copy(sessions = current.sessions + (push.session to updated))
            val sessionId = push.session
            if (updated.hasNoLiveTerminal()) {
                synchronized(subscriptionLock) {
                    sessionStatusPushSeq[sessionId] = ++overviewApplySeq
                    desiredAttachments.remove(sessionId)
                    backgroundSuspendedAttachments.remove(sessionId)
                    sessionAttachGenerations.remove(sessionId)
                    sessionAttachmentTokens.remove(sessionId)
                    terminalControlStates.remove(sessionId)
                    resumedSessionsOnActiveConn.remove(sessionId)
                    invalidatedTerminalSessions.add(sessionId)
                    val record = unavailableSessionRecords[sessionId]
                    if (record != null) {
                        if (record.kind == TerminalUnavailableKind.NotRunning) {
                            unavailableSessionRecords.remove(sessionId)
                            syncUnavailableSessionsLocked()
                        } else {
                            unavailableSessionRecords[sessionId] = record.copy(
                                observedStatus = updated.status,
                                hadOverview = true,
                                observedPresent = true,
                            )
                        }
                    }
                }
                synchronized(viewportDebounceJobs) {
                    viewportDebounceJobs.remove(sessionId)?.cancel()
                }
                _terminals.update { map ->
                    val cur = map[sessionId] ?: return@update map
                    map + (sessionId to cur.copy(
                        attached = false,
                        controller = Controller.None,
                        hasCompleteSnapshot = false,
                        snapshotInProgress = false,
                        lastSeq = 0L,
                    ))
                }
                controllerToClose = controllers[sessionId]
                interruptTerminalPhotoUpload(sessionId)
            } else {
                if (updated.kind != SessionKind.Shell && updated.status.status.effective() == Status.NeedsYou) {
                    interruptTerminalPhotoUpload(sessionId)
                }
                val shouldClearClosed = synchronized(subscriptionLock) {
                    sessionStatusPushSeq[sessionId] = ++overviewApplySeq
                    resumedSessionsOnActiveConn.remove(sessionId)
                    val record = unavailableSessionRecords[sessionId]
                    when {
                        record != null && shouldClearUnavailableOnLiveStatus(record, existing, updated) -> {
                            unavailableSessionRecords.remove(sessionId)
                            syncUnavailableSessionsLocked()
                            true
                        }
                        record != null -> {
                            if (!record.hadOverview) {
                                unavailableSessionRecords[sessionId] = record.copy(
                                    observedStatus = updated.status,
                                    hadOverview = true,
                                    observedPresent = true,
                                )
                            }
                            false
                        }
                        else -> shouldClearClosedOnLiveTransition(existing, updated)
                    }
                }
                if (shouldClearClosed) {
                    _terminals.update { map ->
                        val cur = map[sessionId] ?: return@update map
                        if (cur.closedReason == null) map else map + (sessionId to cur.copy(closedReason = null))
                    }
                }
            }
        }
        controllerToClose?.closed()
    }

    private fun applyFeedAppended(appended: FeedAppended) {
        onActivity?.invoke()
        _feeds.update { current ->
            val existing = current[appended.mission] ?: MissionFeedState(missionId = appended.mission)
            val merged = mergeChronological(older = existing.entries, newer = appended.entries)
            current + (appended.mission to existing.copy(entries = merged))
        }
        _feedEvents.tryEmit(appended)
    }

    private fun applySnapshot(snapshot: Snapshot, client: HostClient?, receipt: ReceiptToken?) {
        if (shouldIgnoreTerminalPush(snapshot.session)) {
            if (receipt != null) client?.acknowledgeReceipt(receipt)
            return
        }
        val bytes = snapshot.data.bytes.copyOf()
        val frameReceipt: TerminalFrameReceipt? = synchronized(receiptLock) {
            val isManual = snapshot.session in manualReceiptSessions
            if (isManual && receipt != null && client != null) {
                pendingReceiptsByToken[receipt] = PendingReceiptEntry(client, bytes.size)
                TerminalFrameReceipt(receipt)
            } else {
                null
            }
        }
        val controller = controllers[snapshot.session]
        controller?.engine?.snapshot(snapshot)
        _terminals.update { map ->
            val cur = map[snapshot.session] ?: TerminalSessionState(sessionId = snapshot.session)
            val baseChunks = if (cur.snapshotInProgress) cur.replayChunks else emptyList()
            val (nextChunks, nextTotal) = appendBoundedChunk(
                baseChunks,
                TerminalChunk(seq = snapshot.seq, bytes = bytes, isSnapshot = true, receipt = frameReceipt),
            )
            val nextPending = if (frameReceipt != null) cur.pendingReceipts + frameReceipt else cur.pendingReceipts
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
                pendingReceipts = nextPending,
                unackedReceipts = nextPending.size,
                ackedCreditBytes = if (frameReceipt != null) cur.ackedCreditBytes else cur.ackedCreditBytes + bytes.size,
                closedReason = null,
            ))
        }
        if (controller != null) {
            controller.cancelScrolling(dropQueuedDiscrete = true)
            controller.revision.update { it + 1 }
            if (frameReceipt != null) acknowledgeTerminalParsed(frameReceipt)
        }
        if (frameReceipt == null && receipt != null) {
            client?.acknowledgeReceipt(receipt)
        }
    }

    private fun applyOutput(output: Output, client: HostClient?, receipt: ReceiptToken?) {
        if (shouldIgnoreTerminalPush(output.session)) {
            if (receipt != null) client?.acknowledgeReceipt(receipt)
            return
        }
        onActivity?.invoke()
        val bytes = output.data.bytes.copyOf()
        val currentBefore = _terminals.value[output.session]
        if (currentBefore != null && output.seq <= currentBefore.lastSeq && currentBefore.lastSeq > 0L) {
            // Settle ignored duplicates immediately so deferred backpressure never deadlocks reads.
            if (receipt != null) {
                client?.acknowledgeReceipt(receipt)
            }
            return
        }
        val frameReceipt: TerminalFrameReceipt? = synchronized(receiptLock) {
            val isManual = output.session in manualReceiptSessions
            if (isManual && receipt != null && client != null) {
                pendingReceiptsByToken[receipt] = PendingReceiptEntry(client, bytes.size)
                TerminalFrameReceipt(receipt)
            } else {
                null
            }
        }
        val controller = controllers[output.session]
        val scrollSigBefore = controller?.engine?.scrollStateSignature()
        controller?.engine?.output(bytes)
        val scrollSigAfter = controller?.engine?.scrollStateSignature()
        _terminals.update { map ->
            val cur = map[output.session] ?: TerminalSessionState(sessionId = output.session)
            // The live engine already owns the full history. Retaining a growing list
            // of tiny Output frames here would copy it on every parser receipt.
            val (nextChunks, nextTotal) = appendBoundedChunk(
                if (controller == null) cur.replayChunks else emptyList(),
                TerminalChunk(seq = output.seq, bytes = bytes, isSnapshot = false, receipt = frameReceipt),
            )
            val nextPending = if (frameReceipt != null) cur.pendingReceipts + frameReceipt else cur.pendingReceipts
            map + (output.session to cur.copy(
                attached = true,
                lastSeq = output.seq,
                replayChunks = nextChunks,
                replayTotalBytes = nextTotal,
                pendingReceipts = nextPending,
                unackedReceipts = nextPending.size,
                ackedCreditBytes = if (frameReceipt != null) cur.ackedCreditBytes else cur.ackedCreditBytes + bytes.size,
            ))
        }
        if (controller != null) {
            if (scrollSigBefore != scrollSigAfter) {
                controller.cancelScrolling(dropQueuedDiscrete = false)
            }
            controller.revision.update { it + 1 }
            if (frameReceipt != null) acknowledgeTerminalParsed(frameReceipt)
        }
        if (frameReceipt == null && receipt != null) {
            client?.acknowledgeReceipt(receipt)
        }
    }

    private fun applyResized(resized: Resized) {
        if (shouldIgnoreTerminalPush(resized.session)) return
        val prior = _terminals.value[resized.session]
        val geometryOrControlChanged = prior == null ||
            prior.cols != resized.cols ||
            prior.rows != resized.rows ||
            prior.cellWidth != resized.cellWidth ||
            prior.cellHeight != resized.cellHeight ||
            prior.controller != resized.controller
        val controller = controllers[resized.session]
        controller?.engine?.resized(resized)
        val shouldConverge = synchronized(subscriptionLock) {
            val controlState = terminalControlStates.getOrPut(resized.session) { TerminalControlState() }
            controlState.receivedControl = true
            controlState.heldControl = resized.controller == Controller.You
            controlState.priorController = resized.controller
            if (resized.controller == Controller.You) {
                controlState.youTransitions++
            }
            val desired = desiredAttachments[resized.session]
            resized.controller == Controller.You &&
                desired != null &&
                (desired.cols != resized.cols || desired.rows != resized.rows)
        }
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
        if (controller != null) {
            if (geometryOrControlChanged) {
                controller.cancelScrolling(dropQueuedDiscrete = resized.controller != Controller.You)
            }
            controller.revision.update { value -> value + 1 }
        }
        if (resized.controller != Controller.You) {
            interruptTerminalPhotoUpload(resized.session)
        }
        if (shouldConverge) {
            scheduleViewportConvergence(resized.session)
        }
    }

    private fun applyClosed(closed: Closed) {
        synchronized(subscriptionLock) {
            desiredAttachments.remove(closed.session)
            backgroundSuspendedAttachments.remove(closed.session)
            sessionAttachGenerations.remove(closed.session)
            sessionAttachmentTokens.remove(closed.session)
            terminalControlStates.remove(closed.session)
            resumedSessionsOnActiveConn.remove(closed.session)
            invalidatedTerminalSessions.add(closed.session)
            val ov = _overview.value
            val observed = ov?.sessions?.get(closed.session)
            if (closed.reason == ClosedReason.Archived) {
                unavailableSessionRecords[closed.session] = UnavailableTerminalRecord(
                    kind = TerminalUnavailableKind.NotFound,
                    observedStatus = observed?.status,
                    hadOverview = ov != null,
                    observedPresent = observed != null,
                )
                syncUnavailableSessionsLocked()
            } else if (observed == null || !observed.hasNoLiveTerminal()) {
                unavailableSessionRecords[closed.session] = UnavailableTerminalRecord(
                    kind = TerminalUnavailableKind.NotRunning,
                    observedStatus = observed?.status,
                    hadOverview = ov != null,
                    observedPresent = observed != null,
                )
                syncUnavailableSessionsLocked()
            }
        }
        synchronized(viewportDebounceJobs) { viewportDebounceJobs.remove(closed.session)?.cancel() }
        _terminals.update { map ->
            val cur = map[closed.session] ?: TerminalSessionState(sessionId = closed.session)
            map + (closed.session to cur.copy(
                attached = false,
                controller = Controller.None,
                hasCompleteSnapshot = false,
                snapshotInProgress = false,
                lastSeq = 0L,
                closedReason = closed.reason,
            ))
        }
        controllers[closed.session]?.closed()
        interruptTerminalPhotoUpload(closed.session)
    }

    /**
     * Reassembles OSC 52 clipboard chunks per `(session, target)` using strict UTF-8 byte offsets
     * and the desktop 1 MiB cap (`MAX_CLIPBOARD_BYTES`), dropping invalid/out-of-order/oversized writes.
     */
    private fun applyClipboard(push: ClipboardPush) {
        if (shouldIgnoreTerminalPush(push.session)) return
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

    private fun mergeLatestPageRefresh(
        existing: List<FeedEntry>,
        existingBeforeCursor: String?,
        pageChronological: List<FeedEntry>,
        pageBeforeCursor: String?,
        preRequestIds: Set<String>,
    ): Pair<List<FeedEntry>, String?> {
        if (pageChronological.isEmpty()) return existing to existingBeforeCursor
        val pageIds = pageChronological.mapTo(HashSet()) { it.id }
        val firstOverlap = existing.indexOfFirst { it.id in pageIds }
        val lastOverlap = existing.indexOfLast { it.id in pageIds }
        if (firstOverlap == -1) {
            // Discontinuous gap larger than one page: discard stale pre-request slice so no silent
            // middle gap is created, retain only live entries appended during the RPC, and adopt page.before.
            val appendedDuringRequest = existing.filter { it.id !in preRequestIds }
            return mergeChronological(older = pageChronological, newer = appendedDuringRequest) to pageBeforeCursor
        }
        val prefixOlder = existing.subList(0, firstOverlap)
        val suffixNewer = existing.subList(lastOverlap + 1, existing.size)
        val merged = LinkedHashMap<String, FeedEntry>(prefixOlder.size + pageChronological.size + suffixNewer.size)
        for (entry in prefixOlder) merged[entry.id] = entry
        for (entry in pageChronological) merged[entry.id] = entry
        for (entry in suffixNewer) merged[entry.id] = entry
        val cursor = if (prefixOlder.isNotEmpty()) existingBeforeCursor else pageBeforeCursor
        return merged.values.toList() to cursor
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
        private const val IME_RELAYOUT_GRACE_MS = 350L
        const val DEFAULT_MAX_REPLAY_BYTES: Int = 2 * 1024 * 1024
        const val MAX_CLIPBOARD_BYTES: Long = 1L shl 20
    }
}
