package com.wycstudios.runner.android.ui.missions

import android.content.Context
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.companion.Ask
import com.wycstudios.runner.android.models.companion.AttachmentKind
import com.wycstudios.runner.android.models.companion.Checkout
import com.wycstudios.runner.android.models.companion.FeedAttachment
import com.wycstudios.runner.android.models.companion.FeedContent
import com.wycstudios.runner.android.models.companion.FeedEntry
import com.wycstudios.runner.android.models.companion.Mission
import com.wycstudios.runner.android.models.companion.MissionPhase
import com.wycstudios.runner.android.models.companion.MissionState
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.POST_FEATURE
import com.wycstudios.runner.android.models.companion.QuestionOutcome
import com.wycstudios.runner.android.models.companion.QuestionUpdateStatus
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.canPostPhotos
import com.wycstudios.runner.android.services.photos.PhotoDraftState
import com.wycstudios.runner.android.stores.MissionFeedState
import com.wycstudios.runner.android.stores.MissionRecipientSelection
import com.wycstudios.runner.android.stores.TerminalUnavailableKind
import com.wycstudios.runner.android.ui.i18n.AppLocale
import com.wycstudios.runner.android.ui.i18n.SupportedLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.ZoneId

data class MissionStrings(
    val endedMissionTitle: String = "Ended mission",
    val loadingMissionTitle: String = "Loading mission…",
    val unavailableMissionTitle: String = "Mission unavailable",
    val you: String = "you",
    val crew: String = "Crew",
    val messageCrewPlaceholder: String = "Message the crew or @someone",
    val messageTargetsPlaceholder: (String) -> String = { "Message $it" },
    val statusNeedsYou: String = "Needs you",
    val statusWorking: String = "Working",
    val statusStarting: String = "Starting",
    val statusIdle: String = "Idle",
    val statusStopped: String = "Stopped",
    val statusError: String = "Error",
    val agentsCount: (Int) -> String = { if (it == 1) "1 agent" else "$it agents" },
    val asksWaitingCount: (Int) -> String = { if (it == 1) "1 ask waiting" else "$it asks waiting" },
    val needsYouCount: (Int) -> String = { "$it needs you" },
    val signalStarted: String = "Mission started",
    val signalStopped: String = "Mission stopped",
    val signalResumed: String = "Mission resumed",
    val signalRoleJoined: (String) -> String = { "$it joined the crew" },
    val signalRoleRemoved: (String) -> String = { "$it left the crew" },
    val signalSlotRestarted: (String) -> String = { "$it restarted" },
    val signalEntryTooLarge: String = "This feed entry is too large to send. View it on the host.",
    val signalQuestionUpdate: (String) -> String = { "Question update ($it)" },
    val signalRejectedAnswer: (String, String) -> String = { sender, answer -> "$sender answer: $answer" },
) {
    companion object {
        fun fromContext(context: Context): MissionStrings {
            val res = context.resources
            return MissionStrings(
                endedMissionTitle = context.getString(R.string.mission_ended_title),
                loadingMissionTitle = context.getString(R.string.mission_loading_title),
                unavailableMissionTitle = context.getString(R.string.mission_unavailable_title),
                you = context.getString(R.string.common_you),
                crew = context.getString(R.string.mission_recipient_crew),
                messageCrewPlaceholder = context.getString(R.string.mission_composer_placeholder_crew),
                messageTargetsPlaceholder = { targets ->
                    context.getString(R.string.mission_composer_placeholder_targets, targets)
                },
                statusNeedsYou = context.getString(R.string.status_needs_you),
                statusWorking = context.getString(R.string.status_working),
                statusStarting = context.getString(R.string.status_starting),
                statusIdle = context.getString(R.string.status_idle),
                statusStopped = context.getString(R.string.status_stopped),
                statusError = context.getString(R.string.status_error),
                agentsCount = { count -> res.getQuantityString(R.plurals.mission_agents_count, count, count) },
                asksWaitingCount = { count -> res.getQuantityString(R.plurals.mission_asks_waiting_count, count, count) },
                needsYouCount = { count -> context.getString(R.string.mission_switcher_needs_you_count, count) },
                signalStarted = context.getString(R.string.mission_signal_started),
                signalStopped = context.getString(R.string.mission_signal_stopped),
                signalResumed = context.getString(R.string.mission_signal_resumed),
                signalRoleJoined = { handle -> context.getString(R.string.mission_signal_role_joined, handle) },
                signalRoleRemoved = { handle -> context.getString(R.string.mission_signal_role_removed, handle) },
                signalSlotRestarted = { handle -> context.getString(R.string.mission_signal_slot_restarted, handle) },
                signalEntryTooLarge = context.getString(R.string.mission_signal_entry_too_large),
                signalQuestionUpdate = { raw -> context.getString(R.string.mission_signal_question_update, raw) },
                signalRejectedAnswer = { sender, answer ->
                    context.getString(R.string.mission_signal_rejected_answer, sender, answer)
                },
            )
        }
    }
}

sealed interface MissionViewMode {
    data object Feed : MissionViewMode
    data class Agent(val sessionId: String) : MissionViewMode
}

enum class QuestionMutation {
    Answering,
    Dismissing,
    Reopening,
}

sealed class ServerQuestionSignature {
    data class Loaded(
        val lastEntryId: String?,
        val resolvedOutcome: ResolvedQuestionOutcome?,
    ) : ServerQuestionSignature()

    data class OffPage(
        val lastEntryId: String?,
        val resolvedOutcome: ResolvedQuestionOutcome?,
        val inOverviewAsks: Boolean,
    ) : ServerQuestionSignature()
}

sealed class QuestionOptimisticOverride {
    data class Resolved(val outcome: ResolvedQuestionOutcome) : QuestionOptimisticOverride()
    data object Reopened : QuestionOptimisticOverride()
}

data class PendingOptimisticOverride(
    val override: QuestionOptimisticOverride,
    val baseline: ServerQuestionSignature?,
)

data class QuestionMutationState(
    val inFlight: Map<String, QuestionMutation> = emptyMap(),
    val inFlightBaselines: Map<String, ServerQuestionSignature?> = emptyMap(),
    val optimisticOverrides: Map<String, PendingOptimisticOverride> = emptyMap(),
) {
    fun begin(
        questionId: String,
        mutation: QuestionMutation,
        serverSignatures: Map<String, ServerQuestionSignature>,
    ): QuestionMutationState? {
        if (questionId in inFlight) return null
        return copy(
            inFlight = inFlight + (questionId to mutation),
            inFlightBaselines = inFlightBaselines + (questionId to serverSignatures[questionId]),
        )
    }

    fun completeSuccess(
        questionId: String,
        override: QuestionOptimisticOverride,
        currentServerSignatures: Map<String, ServerQuestionSignature>,
    ): QuestionMutationState {
        val hasBaseline = questionId in inFlightBaselines
        val baseline = inFlightBaselines[questionId]
        val serverAlreadyAdvanced = hasBaseline && currentServerSignatures[questionId] != baseline
        val nextOverrides = if (serverAlreadyAdvanced) {
            optimisticOverrides - questionId
        } else {
            optimisticOverrides + (questionId to PendingOptimisticOverride(override, baseline))
        }
        return copy(
            inFlight = inFlight - questionId,
            inFlightBaselines = inFlightBaselines - questionId,
            optimisticOverrides = nextOverrides,
        ).reconcile(currentServerSignatures)
    }

    fun completeFailure(
        questionId: String,
        currentServerSignatures: Map<String, ServerQuestionSignature>,
    ): QuestionMutationState = copy(
        inFlight = inFlight - questionId,
        inFlightBaselines = inFlightBaselines - questionId,
    ).reconcile(currentServerSignatures)

    fun reconcile(currentServerSignatures: Map<String, ServerQuestionSignature>): QuestionMutationState {
        if (optimisticOverrides.isEmpty()) return this
        val retained = optimisticOverrides.filter { (qid, entry) ->
            currentServerSignatures[qid] == entry.baseline
        }
        return if (retained.size == optimisticOverrides.size) this else copy(optimisticOverrides = retained)
    }

    fun activeResolvedOutcomes(
        currentServerSignatures: Map<String, ServerQuestionSignature>,
    ): Map<String, ResolvedQuestionOutcome> = buildMap {
        for ((qid, entry) in optimisticOverrides) {
            if (currentServerSignatures[qid] == entry.baseline && entry.override is QuestionOptimisticOverride.Resolved) {
                put(qid, entry.override.outcome)
            }
        }
    }

    fun activeReopenedIds(
        currentServerSignatures: Map<String, ServerQuestionSignature>,
    ): Set<String> = buildSet {
        for ((qid, entry) in optimisticOverrides) {
            if (currentServerSignatures[qid] == entry.baseline && entry.override is QuestionOptimisticOverride.Reopened) {
                add(qid)
            }
        }
    }
}

class MissionQuestionActionRunner(
    private val currentServerSignatures: () -> Map<String, ServerQuestionSignature>,
    private val answerRpc: suspend (questionId: String, choice: String) -> Result<Unit>,
    private val dismissRpc: suspend (questionId: String) -> Result<Unit>,
    private val reopenRpc: suspend (questionId: String) -> Result<Unit>,
    private val clearReplyDraft: (questionId: String) -> Unit = {},
    private val onRefresh: () -> Unit = {},
    private val onError: (String) -> Unit = {},
    private val defaultAnswerError: () -> String = { "Failed to answer ask." },
    private val defaultDismissError: () -> String = { "Failed to dismiss question." },
    private val defaultReopenError: () -> String = { "Failed to reopen question." },
) {
    private val lock = Any()
    private val _state = MutableStateFlow(QuestionMutationState())
    val state: StateFlow<QuestionMutationState> = _state.asStateFlow()

    fun reconcile(signatures: Map<String, ServerQuestionSignature> = currentServerSignatures()) {
        synchronized(lock) {
            _state.value = _state.value.reconcile(signatures)
        }
    }

    suspend fun answer(questionId: String, answerText: String, canAnswer: Boolean = true): Boolean {
        if (!canAnswer || answerText.isBlank()) return false
        if (!tryBegin(questionId, QuestionMutation.Answering)) return false
        return try {
            answerRpc(questionId, answerText)
                .onSuccess {
                    finishSuccess(
                        questionId,
                        QuestionOptimisticOverride.Resolved(ResolvedQuestionOutcome.Answered(choice = answerText)),
                    )
                    clearReplyDraft(questionId)
                    onRefresh()
                }
                .onFailure { err ->
                    finishFailure(questionId)
                    onError(err.message ?: defaultAnswerError())
                    onRefresh()
                }
            true
        } catch (err: Throwable) {
            finishFailure(questionId)
            throw err
        }
    }

    suspend fun dismiss(questionId: String, canDismiss: Boolean = true): Boolean {
        if (!canDismiss) return false
        if (!tryBegin(questionId, QuestionMutation.Dismissing)) return false
        return try {
            dismissRpc(questionId)
                .onSuccess {
                    finishSuccess(
                        questionId,
                        QuestionOptimisticOverride.Resolved(ResolvedQuestionOutcome.Dismissed),
                    )
                    onRefresh()
                }
                .onFailure { err ->
                    finishFailure(questionId)
                    onError(err.message ?: defaultDismissError())
                    onRefresh()
                }
            true
        } catch (err: Throwable) {
            finishFailure(questionId)
            throw err
        }
    }

    suspend fun reopen(questionId: String, canReopen: Boolean = true): Boolean {
        if (!canReopen) return false
        if (!tryBegin(questionId, QuestionMutation.Reopening)) return false
        return try {
            reopenRpc(questionId)
                .onSuccess {
                    finishSuccess(questionId, QuestionOptimisticOverride.Reopened)
                    onRefresh()
                }
                .onFailure { err ->
                    finishFailure(questionId)
                    onError(err.message ?: defaultReopenError())
                    onRefresh()
                }
            true
        } catch (err: Throwable) {
            finishFailure(questionId)
            throw err
        }
    }

    private fun tryBegin(questionId: String, mutation: QuestionMutation): Boolean = synchronized(lock) {
        val next = _state.value.begin(questionId, mutation, currentServerSignatures()) ?: return false
        _state.value = next
        true
    }

    private fun finishSuccess(questionId: String, override: QuestionOptimisticOverride) = synchronized(lock) {
        _state.value = _state.value.completeSuccess(questionId, override, currentServerSignatures())
    }

    private fun finishFailure(questionId: String) = synchronized(lock) {
        _state.value = _state.value.completeFailure(questionId, currentServerSignatures())
    }
}

sealed class ResolvedQuestionOutcome {
    data class Answered(
        val choice: String,
        val note: String? = null,
    ) : ResolvedQuestionOutcome() {
        val formattedText: String
            get() = MissionProjector.formatAnswerText(choice, note)
    }

    data object Dismissed : ResolvedQuestionOutcome()

    data class Withdrawn(
        val reason: String,
    ) : ResolvedQuestionOutcome()

    data class Replaced(
        val replacementQuestionId: String,
        val reason: String,
    ) : ResolvedQuestionOutcome()

    data class Unknown(
        val rawKind: String? = null,
    ) : ResolvedQuestionOutcome()
}

data class MissionPresentation(
    val title: String,
    val stateLabel: String,
    val isEnded: Boolean,
    val isLoading: Boolean,
    val isRunning: Boolean,
    val canToggleRunning: Boolean,
    val crewName: String?,
    val branch: String?,
) {
    companion object {
        /**
         * Matches Runner desktop's Stop vs. Resume mission rule: `runnerd` may keep stored
         * `mission.state == Running` after Stop while `phase == Ended` and all member sessions are
         * `Status.Stopped`. A mission is stoppable only when running, not ended, and at least one
         * member session is live.
         */
        fun isMissionRunning(
            mission: Mission,
            sessions: Map<String, Session>? = null,
            unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
        ): Boolean {
            if (mission.state.effective() != MissionState.Running) return false
            if (mission.phase?.effective() == MissionPhase.Ended) return false
            if (sessions == null || mission.members.isEmpty()) return true
            val memberSessions = mission.members.mapNotNull { member ->
                sessions[member.session]?.let { member.session to it }
            }
            if (memberSessions.isEmpty()) return false
            return memberSessions.any { (sid, session) ->
                !session.hasNoLiveTerminal() && sid !in unavailableSessions
            }
        }

        fun project(
            overviewLoaded: Boolean,
            missionId: String,
            mission: Mission?,
            sessions: Map<String, Session>? = null,
            unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
            lastKnownMission: Mission? = null,
            confirmedAbsent: Boolean = false,
            refreshFailed: Boolean = false,
            strings: MissionStrings = MissionStrings(),
        ): MissionPresentation {
            val hasSeenLive = lastKnownMission != null
            val isEnded = overviewLoaded && mission == null && (hasSeenLive || confirmedAbsent)
            val isLoading = mission == null && !isEnded && !refreshFailed
            val effective = mission ?: lastKnownMission
            val running = mission != null && isMissionRunning(mission, sessions, unavailableSessions)
            val title = mission?.title?.ifBlank { null }
                ?: lastKnownMission?.title?.ifBlank { null }
                ?: when {
                    isEnded -> strings.endedMissionTitle
                    isLoading -> strings.loadingMissionTitle
                    else -> strings.unavailableMissionTitle
                }
            val stateLabel = when {
                isEnded -> "ended"
                isLoading -> "loading"
                mission == null -> "unavailable"
                !running -> MissionState.Stopped.wireValue
                else -> mission.state.wireValue
            }
            return MissionPresentation(
                title = title,
                stateLabel = stateLabel,
                isEnded = isEnded,
                isLoading = isLoading,
                isRunning = running,
                canToggleRunning = mission != null,
                crewName = effective?.crew?.ifBlank { null },
                branch = (effective?.checkout as? Checkout.Git)?.branch?.ifBlank { null },
            )
        }
    }
}

data class MissionMemberOption(
    val handle: String,
    val sessionId: String,
    val lead: Boolean,
    val runtimeLabel: String?,
    val status: Status,
    val statusLabel: String,
    val unread: Boolean,
    val selected: Boolean,
)

data class MissionSwitcherProjection(
    val missionTitle: String,
    val feedSelected: Boolean,
    val feedSubtitle: String,
    val feedHasPendingAsk: Boolean,
    val pendingAskCount: Int,
    val members: List<MissionMemberOption>,
    val activeMember: MissionMemberOption?,
    val otherViewNeedsYou: Boolean,
    val headerStatus: Status,
    val headerUnread: Boolean,
)

data class PendingAskSummary(
    val questionId: String,
    val from: String,
    val prompt: String,
    val choices: List<String>?,
    val timestampLabel: String?,
    val isOffPage: Boolean,
    val rowKey: String?,
)

sealed class MissionFeedRow {
    abstract val key: String

    data class MessageRow(
        override val key: String,
        val entryId: String,
        val from: String,
        val isHuman: Boolean,
        val recipients: List<String>,
        val text: String,
        val timestampLabel: String,
        val isGoal: Boolean = false,
        val attachments: List<FeedAttachment> = emptyList(),
        val attachmentCount: Int = 0,
    ) : MissionFeedRow() {
        val imageAttachments: List<FeedAttachment>
            get() = attachments.filter { it.kind == AttachmentKind.Image }

        fun otherAttachmentCount(canReadPhotos: Boolean): Int {
            if (!canReadPhotos) return maxOf(attachmentCount, attachments.size)
            val nonImage = attachments.count { it.kind != AttachmentKind.Image }
            val extraCountOnly = (attachmentCount - attachments.size).coerceAtLeast(0)
            return nonImage + extraCountOnly
        }
    }

    data class PendingAskRow(
        override val key: String,
        val entryId: String,
        val from: String,
        val questionId: String,
        val prompt: String,
        val choices: List<String>?,
        val timestampLabel: String,
    ) : MissionFeedRow()

    data class ResolvedAskRow(
        override val key: String,
        val entryId: String,
        val from: String,
        val questionId: String,
        val prompt: String,
        val outcome: ResolvedQuestionOutcome,
        val timestampLabel: String,
    ) : MissionFeedRow()

    data class AnswerRow(
        override val key: String,
        val entryId: String,
        val from: String,
        val isHuman: Boolean,
        val questionId: String,
        val askerHandle: String?,
        val promptPreview: String?,
        val choice: String,
        val note: String?,
        val text: String,
        val timestampLabel: String,
    ) : MissionFeedRow()

    data class SignalRow(
        override val key: String,
        val entryId: String,
        val signalName: String,
        val summary: String,
        val timestampLabel: String,
    ) : MissionFeedRow()

    data class UnknownRow(
        override val key: String,
        val entryId: String,
        val from: String,
        val rawKind: String?,
        val timestampLabel: String,
    ) : MissionFeedRow()
}

data class MissionFeedProjection(
    val rows: List<MissionFeedRow>,
    val pendingAsks: List<PendingAskSummary>,
    val questionRowKeys: Map<String, String>,
    val hasOlderHistory: Boolean,
    val serverResolvedQuestionIds: Set<String> = emptySet(),
    val serverPendingQuestionIds: Set<String> = emptySet(),
    val serverQuestionSignatures: Map<String, ServerQuestionSignature> = emptyMap(),
)

object MissionProjector {

    private sealed class FoldedState {
        data object Pending : FoldedState()
        data class Resolved(val outcome: ResolvedQuestionOutcome) : FoldedState()
    }

    fun formatAnswerText(choice: String, note: String?): String {
        val trimmedNote = note?.trim()?.takeIf { it.isNotEmpty() }
        return if (trimmedNote != null) "$choice — $trimmedNote" else choice
    }

    fun serverQuestionSignatures(
        mission: Mission?,
        feedState: MissionFeedState?,
    ): Map<String, ServerQuestionSignature> = foldQuestionLifecycle(mission, feedState).serverSignatures

    private data class FoldedLifecycle(
        val loadedAskEntries: Map<String, FeedEntry>,
        val rawFoldedState: Map<String, FoldedState>,
        val standaloneUpdates: Map<String, Pair<FeedEntry, ResolvedQuestionOutcome>>,
        val closedQuestions: Set<String>,
        val serverSignatures: Map<String, ServerQuestionSignature>,
    )

    private fun foldQuestionLifecycle(
        mission: Mission?,
        feedState: MissionFeedState?,
    ): FoldedLifecycle {
        val entries = feedState?.entries.orEmpty()
        val missionAsksByQuestion = mission?.asks.orEmpty().associateBy { it.question }
        val loadedAskEntries = LinkedHashMap<String, FeedEntry>()
        val rawFoldedState = LinkedHashMap<String, FoldedState>()
        val standaloneUpdates = LinkedHashMap<String, Pair<FeedEntry, ResolvedQuestionOutcome>>()
        val closedQuestions = HashSet<String>()
        val lastFeedEntryIdByQuestion = LinkedHashMap<String, String>()

        for (entry in entries) {
            when (val content = entry.content) {
                is FeedContent.Ask -> {
                    loadedAskEntries[content.question] = entry
                    standaloneUpdates.remove(content.question)
                    lastFeedEntryIdByQuestion[content.question] = entry.id
                    val wireOutcome = content.outcome
                    if (wireOutcome == null) {
                        rawFoldedState[content.question] = FoldedState.Pending
                        closedQuestions.remove(content.question)
                    } else {
                        rawFoldedState[content.question] = FoldedState.Resolved(mapWireOutcome(wireOutcome))
                        closedQuestions.add(content.question)
                    }
                    val replacedId = content.replaces?.takeIf { it.isNotBlank() }
                    if (replacedId != null) {
                        val replacedOutcome = ResolvedQuestionOutcome.Replaced(
                            replacementQuestionId = content.question,
                            reason = content.reason.orEmpty(),
                        )
                        if (replacedId in loadedAskEntries) {
                            rawFoldedState[replacedId] = FoldedState.Resolved(replacedOutcome)
                        }
                        lastFeedEntryIdByQuestion[replacedId] = entry.id
                        closedQuestions.add(replacedId)
                    }
                }

                is FeedContent.Answer -> {
                    if (entry.from == "human") {
                        val outcome = ResolvedQuestionOutcome.Answered(choice = content.text, note = content.note)
                        if (content.question in loadedAskEntries) {
                            rawFoldedState[content.question] = FoldedState.Resolved(outcome)
                        }
                        standaloneUpdates.remove(content.question)
                        lastFeedEntryIdByQuestion[content.question] = entry.id
                        closedQuestions.add(content.question)
                    }
                }

                is FeedContent.QuestionUpdate -> {
                    when (content.status) {
                        QuestionUpdateStatus.Dismissed -> {
                            val outcome = ResolvedQuestionOutcome.Dismissed
                            if (content.question in loadedAskEntries) {
                                rawFoldedState[content.question] = FoldedState.Resolved(outcome)
                            } else {
                                standaloneUpdates[content.question] = entry to outcome
                            }
                            lastFeedEntryIdByQuestion[content.question] = entry.id
                            closedQuestions.add(content.question)
                        }

                        QuestionUpdateStatus.Withdrawn -> {
                            val outcome = ResolvedQuestionOutcome.Withdrawn(reason = content.reason.orEmpty())
                            if (content.question in loadedAskEntries) {
                                rawFoldedState[content.question] = FoldedState.Resolved(outcome)
                            } else {
                                standaloneUpdates[content.question] = entry to outcome
                            }
                            lastFeedEntryIdByQuestion[content.question] = entry.id
                            closedQuestions.add(content.question)
                        }

                        QuestionUpdateStatus.Reopened -> {
                            if (content.question in loadedAskEntries) {
                                rawFoldedState[content.question] = FoldedState.Pending
                            } else {
                                standaloneUpdates.remove(content.question)
                            }
                            lastFeedEntryIdByQuestion[content.question] = entry.id
                            closedQuestions.remove(content.question)
                        }

                        is QuestionUpdateStatus.Unrecognized -> Unit
                    }
                }

                else -> Unit
            }
        }

        val allQuestionIds = LinkedHashSet<String>()
        allQuestionIds.addAll(loadedAskEntries.keys)
        allQuestionIds.addAll(standaloneUpdates.keys)
        allQuestionIds.addAll(lastFeedEntryIdByQuestion.keys)
        allQuestionIds.addAll(missionAsksByQuestion.keys)

        val serverSignatures = LinkedHashMap<String, ServerQuestionSignature>(allQuestionIds.size)
        for (qid in allQuestionIds) {
            if (qid in loadedAskEntries) {
                val folded = rawFoldedState[qid]
                val resolved = (folded as? FoldedState.Resolved)?.outcome
                serverSignatures[qid] = ServerQuestionSignature.Loaded(
                    lastEntryId = lastFeedEntryIdByQuestion[qid],
                    resolvedOutcome = resolved,
                )
            } else {
                serverSignatures[qid] = ServerQuestionSignature.OffPage(
                    lastEntryId = lastFeedEntryIdByQuestion[qid],
                    resolvedOutcome = standaloneUpdates[qid]?.second,
                    inOverviewAsks = qid in missionAsksByQuestion,
                )
            }
        }

        return FoldedLifecycle(
            loadedAskEntries = loadedAskEntries,
            rawFoldedState = rawFoldedState,
            standaloneUpdates = standaloneUpdates,
            closedQuestions = closedQuestions,
            serverSignatures = serverSignatures,
        )
    }

    fun projectFeed(
        mission: Mission?,
        feedState: MissionFeedState?,
        sessions: Map<String, Session>? = null,
        optimisticallyResolvedOutcomes: Map<String, ResolvedQuestionOutcome> = emptyMap(),
        optimisticallyReopenedIds: Set<String> = emptySet(),
        questionMutationState: QuestionMutationState = QuestionMutationState(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        language: SupportedLanguage = SupportedLanguage.English,
        is24Hour: Boolean = true,
        strings: MissionStrings = MissionStrings(),
    ): MissionFeedProjection {
        val entries = feedState?.entries.orEmpty()
        val hasOlderHistory = feedState?.beforeCursor != null
        val missionAsksByQuestion = mission?.asks.orEmpty().associateBy { it.question }

        val normalizedServerGoal = feedState?.goal?.trim()?.takeIf { it.isNotEmpty() }
        val hasServerGoal = feedState?.hasServerGoal == true || normalizedServerGoal != null

        // Pass 1: Walk loaded entries chronologically to fold question lifecycle state.
        val lifecycle = foldQuestionLifecycle(mission, feedState)
        val loadedAskEntries = lifecycle.loadedAskEntries
        val rawFoldedState = lifecycle.rawFoldedState
        val standaloneUpdates = lifecycle.standaloneUpdates
        val closedQuestions = lifecycle.closedQuestions
        val serverSignatures = lifecycle.serverSignatures

        val effectiveResolved = if (questionMutationState.optimisticOverrides.isEmpty()) {
            optimisticallyResolvedOutcomes
        } else {
            optimisticallyResolvedOutcomes + questionMutationState.activeResolvedOutcomes(serverSignatures)
        }
        val effectiveReopened = if (questionMutationState.optimisticOverrides.isEmpty()) {
            optimisticallyReopenedIds
        } else {
            optimisticallyReopenedIds + questionMutationState.activeReopenedIds(serverSignatures)
        }

        val serverResolvedIds = rawFoldedState.entries
            .filter { it.value is FoldedState.Resolved }
            .mapTo(HashSet()) { it.key }
        val serverPendingIds = rawFoldedState.entries
            .filter { it.value is FoldedState.Pending }
            .mapTo(HashSet()) { it.key }

        fun effectiveStateForLoadedAsk(questionId: String): FoldedState {
            effectiveResolved[questionId]?.let { return FoldedState.Resolved(it) }
            if (questionId in effectiveReopened) return FoldedState.Pending
            return rawFoldedState[questionId] ?: FoldedState.Pending
        }

        // Pass 2: Emit chronological rows, folding answers/updates onto their loaded Ask and placing Goal.
        val rows = ArrayList<MissionFeedRow>(entries.size + 1)
        val questionRowKeys = LinkedHashMap<String, String>()
        val loadedPendingSummaries = ArrayList<PendingAskSummary>()
        var emittedServerGoal = false

        for (entry in entries) {
            val tsLabel = formatTimestamp(entry.ts, zoneId, language, is24Hour)
            when (val content = entry.content) {
                is FeedContent.Message -> {
                    rows.add(
                        MissionFeedRow.MessageRow(
                            key = "msg:${entry.id}",
                            entryId = entry.id,
                            from = entry.from,
                            isHuman = isHumanHandle(entry.from),
                            recipients = entry.to,
                            text = content.text,
                            timestampLabel = tsLabel,
                            attachments = content.attachments.orEmpty(),
                            attachmentCount = content.attachmentCount,
                        ),
                    )
                }

                is FeedContent.Ask -> {
                    val rowKey = "ask:${entry.id}"
                    val askerHandle = resolveAskerHandle(entry.from, content.question, missionAsksByQuestion)
                    val choices = normalizeChoices(content.choices)
                    questionRowKeys[content.question] = rowKey
                    when (val state = effectiveStateForLoadedAsk(content.question)) {
                        FoldedState.Pending -> {
                            rows.add(
                                MissionFeedRow.PendingAskRow(
                                    key = rowKey,
                                    entryId = entry.id,
                                    from = askerHandle,
                                    questionId = content.question,
                                    prompt = content.prompt,
                                    choices = choices,
                                    timestampLabel = tsLabel,
                                ),
                            )
                            loadedPendingSummaries.add(
                                PendingAskSummary(
                                    questionId = content.question,
                                    from = askerHandle,
                                    prompt = content.prompt,
                                    choices = choices,
                                    timestampLabel = tsLabel.ifEmpty { null },
                                    isOffPage = false,
                                    rowKey = rowKey,
                                ),
                            )
                        }

                        is FoldedState.Resolved -> {
                            rows.add(
                                MissionFeedRow.ResolvedAskRow(
                                    key = rowKey,
                                    entryId = entry.id,
                                    from = askerHandle,
                                    questionId = content.question,
                                    prompt = content.prompt,
                                    outcome = state.outcome,
                                    timestampLabel = tsLabel,
                                ),
                            )
                        }
                    }
                }

                is FeedContent.Answer -> {
                    if (entry.from != "human") {
                        val formatted = formatAnswerText(content.text, content.note)
                        rows.add(
                            MissionFeedRow.SignalRow(
                                key = "sig:${entry.id}",
                                entryId = entry.id,
                                signalName = "answer",
                                summary = strings.signalRejectedAnswer(formatSenderLabel(entry.from, strings), formatted),
                                timestampLabel = tsLabel,
                            ),
                        )
                    } else if (content.question !in loadedAskEntries) {
                        // Partial-page standalone valid answer; once loadOlderFeed brings in the Ask it folds in place.
                        val formatted = formatAnswerText(content.text, content.note)
                        val missionAsk = missionAsksByQuestion[content.question]
                        rows.add(
                            MissionFeedRow.AnswerRow(
                                key = "ans:${entry.id}",
                                entryId = entry.id,
                                from = entry.from,
                                isHuman = true,
                                questionId = content.question,
                                askerHandle = missionAsk?.from,
                                promptPreview = missionAsk?.prompt,
                                choice = content.text,
                                note = content.note?.trim()?.takeIf { it.isNotEmpty() },
                                text = formatted,
                                timestampLabel = tsLabel,
                            ),
                        )
                    }
                }

                is FeedContent.QuestionUpdate -> {
                    when (val status = content.status) {
                        QuestionUpdateStatus.Reopened -> Unit
                        QuestionUpdateStatus.Dismissed, QuestionUpdateStatus.Withdrawn -> {
                            if (content.question !in loadedAskEntries && content.question !in effectiveReopened) {
                                val latest = standaloneUpdates[content.question]
                                if (latest != null && latest.first.id == entry.id) {
                                    val rowKey = "qu:${entry.id}"
                                    val asker = content.asker?.trim()?.takeIf { it.isNotEmpty() }
                                        ?: missionAsksByQuestion[content.question]?.from?.trim()?.takeIf { it.isNotEmpty() }
                                        ?: entry.from
                                    questionRowKeys[content.question] = rowKey
                                    rows.add(
                                        MissionFeedRow.ResolvedAskRow(
                                            key = rowKey,
                                            entryId = entry.id,
                                            from = asker,
                                            questionId = content.question,
                                            prompt = content.prompt.orEmpty(),
                                            outcome = latest.second,
                                            timestampLabel = tsLabel,
                                        ),
                                    )
                                }
                            }
                        }

                        is QuestionUpdateStatus.Unrecognized -> {
                            rows.add(
                                MissionFeedRow.SignalRow(
                                    key = "sig:${entry.id}",
                                    entryId = entry.id,
                                    signalName = "questionUpdate",
                                    summary = strings.signalQuestionUpdate(status.wireValue),
                                    timestampLabel = tsLabel,
                                ),
                            )
                        }
                    }
                }

                is FeedContent.Signal -> {
                    if (content.signal == "mission_goal" && !hasServerGoal) {
                        val obj = content.payload as? JsonObject
                        val goalText = obj?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (goalText.isNotBlank()) {
                            rows.add(
                                MissionFeedRow.MessageRow(
                                    key = "goal:${entry.id}",
                                    entryId = entry.id,
                                    from = entry.from,
                                    isHuman = isHumanHandle(entry.from),
                                    recipients = extractSignalRecipients(obj) ?: entry.to,
                                    text = goalText,
                                    timestampLabel = tsLabel,
                                    isGoal = true,
                                ),
                            )
                        } else {
                            rows.add(
                                MissionFeedRow.SignalRow(
                                    key = "sig:${entry.id}",
                                    entryId = entry.id,
                                    signalName = content.signal,
                                    summary = formatSignalSummary(entry, content, strings),
                                    timestampLabel = tsLabel,
                                ),
                            )
                        }
                    } else {
                        rows.add(
                            MissionFeedRow.SignalRow(
                                key = "sig:${entry.id}",
                                entryId = entry.id,
                                signalName = content.signal,
                                summary = formatSignalSummary(entry, content, strings),
                                timestampLabel = tsLabel,
                            ),
                        )
                        if (content.signal == "mission_start" && normalizedServerGoal != null && !emittedServerGoal) {
                            rows.add(
                                MissionFeedRow.MessageRow(
                                    key = "mission_goal",
                                    entryId = "mission_goal",
                                    from = "human",
                                    isHuman = true,
                                    recipients = emptyList(),
                                    text = normalizedServerGoal,
                                    timestampLabel = tsLabel,
                                    isGoal = true,
                                ),
                            )
                            emittedServerGoal = true
                        }
                    }
                }

                is FeedContent.Unknown -> {
                    val rawKind = (content.raw["kind"] as? JsonPrimitive)?.contentOrNull
                    rows.add(
                        MissionFeedRow.UnknownRow(
                            key = "unk:${entry.id}",
                            entryId = entry.id,
                            from = entry.from,
                            rawKind = rawKind,
                            timestampLabel = tsLabel,
                        ),
                    )
                }
            }
        }

        if (normalizedServerGoal != null && !emittedServerGoal && !hasOlderHistory) {
            rows.add(
                0,
                MissionFeedRow.MessageRow(
                    key = "mission_goal",
                    entryId = "mission_goal",
                    from = "human",
                    isHuman = true,
                    recipients = emptyList(),
                    text = normalizedServerGoal,
                    timestampLabel = "",
                    isGoal = true,
                ),
            )
        }

        // Build oldest-first pendingAsks: off-page asks from mission.asks (older pages) first,
        // followed by loaded pending asks in chronological order.
        val pendingAsks = ArrayList<PendingAskSummary>()
        val seenPendingIds = HashSet<String>()
        for (ask in mission?.asks.orEmpty()) {
            if (ask.question in loadedAskEntries) continue
            if (ask.question in effectiveResolved) continue
            if (ask.question in closedQuestions && ask.question !in effectiveReopened) continue
            if (seenPendingIds.add(ask.question)) {
                pendingAsks.add(
                    PendingAskSummary(
                        questionId = ask.question,
                        from = ask.from,
                        prompt = ask.prompt,
                        choices = normalizeChoices(ask.choices),
                        timestampLabel = null,
                        isOffPage = true,
                        rowKey = null,
                    ),
                )
            }
        }
        for (loaded in loadedPendingSummaries) {
            if (seenPendingIds.add(loaded.questionId)) {
                pendingAsks.add(loaded)
            }
        }

        return MissionFeedProjection(
            rows = rows,
            pendingAsks = pendingAsks,
            questionRowKeys = questionRowKeys,
            hasOlderHistory = hasOlderHistory,
            serverResolvedQuestionIds = serverResolvedIds,
            serverPendingQuestionIds = serverPendingIds,
            serverQuestionSignatures = serverSignatures,
        )
    }

    private fun mapWireOutcome(outcome: QuestionOutcome): ResolvedQuestionOutcome = when (outcome) {
        is QuestionOutcome.Answered -> ResolvedQuestionOutcome.Answered(choice = outcome.choice, note = outcome.note)
        QuestionOutcome.Dismissed -> ResolvedQuestionOutcome.Dismissed
        is QuestionOutcome.Withdrawn -> ResolvedQuestionOutcome.Withdrawn(reason = outcome.reason)
        is QuestionOutcome.Replaced -> ResolvedQuestionOutcome.Replaced(
            replacementQuestionId = outcome.replacement,
            reason = outcome.reason,
        )
        is QuestionOutcome.Unknown -> {
            val rawKind = (outcome.raw as? JsonObject)?.get("kind")?.let { (it as? JsonPrimitive)?.contentOrNull }
            ResolvedQuestionOutcome.Unknown(rawKind)
        }
    }

    private fun resolveAskerHandle(
        entryFrom: String,
        questionId: String,
        missionAsksByQuestion: Map<String, Ask>,
    ): String {
        if (entryFrom == "router") {
            val fromMission = missionAsksByQuestion[questionId]?.from?.trim()?.takeIf { it.isNotEmpty() }
            if (fromMission != null) return fromMission
        }
        return entryFrom
    }

    private fun normalizeChoices(choices: List<String>?): List<String>? =
        choices?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }

    fun projectSwitcher(
        mission: Mission?,
        overview: Overview?,
        presentation: MissionPresentation,
        selectedView: MissionViewMode,
        pendingAsks: List<PendingAskSummary>,
        strings: MissionStrings = MissionStrings(),
    ): MissionSwitcherProjection {
        val sessions = overview?.sessions.orEmpty()
        val selectedAgentId = (selectedView as? MissionViewMode.Agent)?.sessionId
        val members = mission?.members.orEmpty().map { member ->
            val session = sessions[member.session]
            val status = session?.status?.status ?: Status.Idle
            val unread = session?.status?.unread ?: false
            MissionMemberOption(
                handle = member.handle,
                sessionId = member.session,
                lead = member.lead,
                runtimeLabel = formatRuntimeDisplay(session?.runtime),
                status = status,
                statusLabel = formatStatusLabel(status, strings),
                unread = unread,
                selected = selectedAgentId == member.session,
            )
        }

        val actionablePendingCount = if (presentation.isRunning && !presentation.isEnded) pendingAsks.size else 0
        val needsYouAgentsCount = members.count { it.status.effective() == Status.NeedsYou }
        val feedHasPendingAsk = actionablePendingCount > 0
        val totalNeeds = needsYouAgentsCount + if (feedHasPendingAsk && needsYouAgentsCount == 0) 1 else 0
        val agentCountText = strings.agentsCount(members.size)
        val feedSubtitle = buildString {
            append(agentCountText)
            if (feedHasPendingAsk) {
                append(" · ")
                append(strings.asksWaitingCount(actionablePendingCount))
            } else if (needsYouAgentsCount > 0) {
                append(" · ")
                append(strings.needsYouCount(needsYouAgentsCount))
            }
        }

        val activeMember = members.firstOrNull { it.selected }
        val otherViewNeedsYou = when (selectedView) {
            MissionViewMode.Feed -> members.any { it.status.effective() == Status.NeedsYou }
            is MissionViewMode.Agent -> feedHasPendingAsk ||
                members.any { it.sessionId != selectedView.sessionId && it.status.effective() == Status.NeedsYou }
        }

        val headerStatus = when (selectedView) {
            is MissionViewMode.Agent -> activeMember?.status ?: Status.Idle
            MissionViewMode.Feed -> when {
                feedHasPendingAsk || mission?.phase?.effective() == MissionPhase.NeedsYou || totalNeeds > 0 -> Status.NeedsYou
                mission?.phase?.effective() == MissionPhase.Failed || members.any { it.status.effective() == Status.Error } -> Status.Error
                presentation.isEnded || !presentation.isRunning -> Status.Stopped
                mission?.phase?.effective() == MissionPhase.Working ||
                    members.any { it.status.effective() == Status.Working || it.status.effective() == Status.Starting } -> Status.Working
                else -> Status.Idle
            }
        }
        val headerUnread = when (selectedView) {
            is MissionViewMode.Agent -> activeMember?.unread ?: false
            MissionViewMode.Feed -> members.any { it.unread }
        }

        return MissionSwitcherProjection(
            missionTitle = presentation.title,
            feedSelected = selectedView is MissionViewMode.Feed,
            feedSubtitle = feedSubtitle,
            feedHasPendingAsk = feedHasPendingAsk,
            pendingAskCount = actionablePendingCount,
            members = members,
            activeMember = activeMember,
            otherViewNeedsYou = otherViewNeedsYou,
            headerStatus = headerStatus,
            headerUnread = headerUnread,
        )
    }

    fun toggleRecipient(current: List<String>, handle: String): List<String> {
        val cleaned = handle.trim().removePrefix("@")
        if (cleaned.isEmpty()) return current
        return if (cleaned in current) current - cleaned else current + cleaned
    }

    fun toggleRecipientSelection(
        current: List<MissionRecipientSelection>,
        handle: String,
        sessionId: String?,
    ): List<MissionRecipientSelection> {
        val cleaned = handle.trim().removePrefix("@")
        if (cleaned.isEmpty()) return current
        val existingIdx = current.indexOfFirst { it.handle == cleaned }
        return if (existingIdx >= 0) {
            val existing = current[existingIdx]
            if (existing.sessionId == sessionId) {
                current.filterIndexed { idx, _ -> idx != existingIdx }
            } else {
                current.mapIndexed { idx, item ->
                    if (idx == existingIdx) MissionRecipientSelection(handle = cleaned, sessionId = sessionId) else item
                }
            }
        } else {
            current + MissionRecipientSelection(handle = cleaned, sessionId = sessionId)
        }
    }

    fun extractLeadingAtHandle(
        text: String,
        hasExplicitRecipients: Boolean,
    ): String? {
        if (hasExplicitRecipients) return null
        val trimmed = text.trimStart()
        if (!trimmed.startsWith("@")) return null
        return trimmed.drop(1).takeWhile { !it.isWhitespace() && it != ',' && it != ':' }
    }

    fun stripLeadingAtToken(text: String): String {
        val trimmed = text.trimStart()
        if (!trimmed.startsWith("@")) return text
        val handle = trimmed.drop(1).takeWhile { !it.isWhitespace() && it != ',' && it != ':' }
        var rest = trimmed.drop(1 + handle.length)
        if (rest.startsWith(",") || rest.startsWith(":")) {
            rest = rest.drop(1)
        }
        return rest.trimStart()
    }

    fun hasBlockedLeadingAt(
        text: String,
        hasExplicitRecipients: Boolean,
    ): Boolean = extractLeadingAtHandle(text, hasExplicitRecipients) != null

    fun canSendMissionPost(
        online: Boolean,
        isRunning: Boolean,
        liveFeatures: Set<String>,
        sending: Boolean,
        text: String,
        selectedRecipients: List<MissionRecipientSelection>,
        unavailableRecipients: Set<String>,
        photoState: PhotoDraftState,
    ): Boolean {
        if (!online || !isRunning || sending) return false
        if (POST_FEATURE !in liveFeatures) return false
        if (unavailableRecipients.isNotEmpty()) return false
        if (hasBlockedLeadingAt(text, hasExplicitRecipients = selectedRecipients.isNotEmpty())) return false
        if (photoState.locked || photoState.unconfirmed) return false
        return if (photoState.items.isNotEmpty()) {
            photoState.ready && liveFeatures.canPostPhotos()
        } else {
            text.trim().isNotEmpty()
        }
    }

    fun formatRecipientPill(
        recipients: List<String>,
        strings: MissionStrings = MissionStrings(),
    ): String = when {
        recipients.isEmpty() -> strings.crew
        recipients.size == 1 -> "@${recipients[0]}"
        else -> "@${recipients[0]} +${recipients.size - 1}"
    }

    fun formatComposerPlaceholder(
        recipients: List<String>,
        strings: MissionStrings = MissionStrings(),
    ): String = when {
        recipients.isEmpty() -> strings.messageCrewPlaceholder
        recipients.size == 1 -> strings.messageTargetsPlaceholder("@${recipients[0]}")
        else -> strings.messageTargetsPlaceholder(recipients.joinToString(", ") { "@$it" })
    }

    fun isHumanHandle(handle: String): Boolean =
        handle.equals("human", ignoreCase = true) || handle.equals("you", ignoreCase = true)

    fun formatSenderLabel(
        from: String,
        strings: MissionStrings = MissionStrings(),
    ): String =
        if (isHumanHandle(from)) strings.you else "@${from.removePrefix("@")}"

    fun formatTimestamp(
        isoTimestamp: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
        language: SupportedLanguage = SupportedLanguage.English,
        is24Hour: Boolean = true,
    ): String = AppLocale.formatFeedTime(
        isoTimestamp = isoTimestamp,
        language = language,
        zoneId = zoneId,
        is24Hour = is24Hour,
    )

    fun formatRuntimeDisplay(runtime: String?): String? = when (runtime?.trim()?.lowercase()) {
        null, "" -> null
        "claude", "claude-code", "claude code" -> "Claude Code"
        "codex" -> "Codex"
        "copilot" -> "GitHub Copilot"
        "trae" -> "Trae"
        "cursor" -> "Cursor"
        "grok" -> "Grok"
        "omp", "oh-my-pi" -> "oh-my-pi"
        "antigravity" -> "Antigravity"
        "opencode" -> "OpenCode"
        "pi" -> "Pi"
        else -> runtime.trim().replaceFirstChar { it.uppercase() }
    }

    fun formatStatusLabel(
        status: Status,
        strings: MissionStrings = MissionStrings(),
    ): String = when (status.effective()) {
        Status.NeedsYou -> strings.statusNeedsYou
        Status.Working -> strings.statusWorking
        Status.Starting -> strings.statusStarting
        Status.Idle -> strings.statusIdle
        Status.Stopped -> strings.statusStopped
        Status.Error -> strings.statusError
        is Status.Unrecognized -> strings.statusIdle
    }

    fun formatSignalSummary(
        entry: FeedEntry,
        signal: FeedContent.Signal,
        strings: MissionStrings = MissionStrings(),
    ): String {
        val obj = signal.payload as? JsonObject
        val explicitMessage = obj?.get("message")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        if (explicitMessage != null) return explicitMessage

        val actor = if (entry.from.isBlank() || entry.from == "system") null else formatSenderLabel(entry.from, strings)
        val targets = entry.to.takeIf { it.isNotEmpty() }?.joinToString(", ") { "@$it" }
        return when (signal.signal) {
            "mission_start" -> strings.signalStarted
            "mission_stopped" -> strings.signalStopped
            "mission_reopened" -> strings.signalResumed
            "role_joined" -> {
                val handle = obj?.get("handle")?.jsonPrimitive?.contentOrNull ?: entry.from
                strings.signalRoleJoined("@${handle.removePrefix("@")}")
            }
            "role_removed" -> {
                val handle = obj?.get("handle")?.jsonPrimitive?.contentOrNull ?: entry.from
                strings.signalRoleRemoved("@${handle.removePrefix("@")}")
            }
            "slot_restarted" -> {
                val handle = obj?.get("handle")?.jsonPrimitive?.contentOrNull ?: entry.from
                strings.signalSlotRestarted("@${handle.removePrefix("@")}")
            }
            "feedEntryTooLarge" -> strings.signalEntryTooLarge
            else -> {
                val label = signal.signal.ifBlank { "event" }
                val textSnippet = obj?.get("text")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                buildString {
                    if (actor != null) append(actor).append(' ')
                    append(label)
                    if (targets != null) append(" → ").append(targets)
                    if (textSnippet != null) append(": ").append(textSnippet.take(120))
                }.trim()
            }
        }
    }

    private fun extractSignalRecipients(obj: JsonObject?): List<String>? {
        val target = obj?.get("target") ?: return null
        return when (target) {
            is JsonArray -> target.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.removePrefix("@") }
                .filter { it.isNotBlank() }
            is JsonPrimitive -> target.contentOrNull
                ?.takeIf { it.isNotBlank() && !it.equals("all", ignoreCase = true) && !it.equals("crew", ignoreCase = true) }
                ?.let { listOf(it.removePrefix("@")) }
            else -> null
        }
    }
}
