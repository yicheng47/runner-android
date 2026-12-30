package com.wycstudios.runner.android.ui.missions

import android.text.format.DateFormat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.companion.ActionKind
import com.wycstudios.runner.android.models.companion.ActionTarget
import com.wycstudios.runner.android.models.companion.Controller
import com.wycstudios.runner.android.models.companion.Mission
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.canPostPhotos
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.photos.PhotoDeliveryResult
import com.wycstudios.runner.android.services.photos.PhotoDraftController
import com.wycstudios.runner.android.services.photos.PhotoDraftNotice
import com.wycstudios.runner.android.services.photos.PhotoDraftState
import com.wycstudios.runner.android.services.photos.PhotoInput
import com.wycstudios.runner.android.stores.AppPreferences
import com.wycstudios.runner.android.stores.HostStore
import com.wycstudios.runner.android.stores.MissionComposeDraft
import com.wycstudios.runner.android.stores.MissionRecipientSelection
import com.wycstudios.runner.android.ui.components.PhotoTransferStatusBar
import com.wycstudios.runner.android.ui.components.PhotoTray
import com.wycstudios.runner.android.ui.components.PixelAvatarSpec
import com.wycstudios.runner.android.ui.components.RoleAvatar
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerSecondaryButton
import com.wycstudios.runner.android.ui.components.StatusGlyph
import com.wycstudios.runner.android.ui.components.announceForAccessibility
import com.wycstudios.runner.android.ui.components.localizedPhotoNotice
import com.wycstudios.runner.android.ui.components.rememberImageReceiveContentListener
import com.wycstudios.runner.android.ui.components.rememberPhotoPickerActions
import com.wycstudios.runner.android.ui.i18n.LocalAppLocale
import com.wycstudios.runner.android.ui.navigation.AppRouter
import com.wycstudios.runner.android.ui.navigation.Destination
import com.wycstudios.runner.android.ui.terminal.TerminalPaneBody
import com.wycstudios.runner.android.ui.terminal.TerminalPresentation
import com.wycstudios.runner.android.ui.terminal.TerminalStrings
import com.wycstudios.runner.android.ui.terminal.canReconnectTerminal
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private class MissionMetadataCache {
    var mission: Mission? = null
}

internal fun switchMissionAgentSession(
    currentAgentSessionId: String?,
    nextAgentSessionId: String?,
    hostStore: HostStore,
): String? {
    if (currentAgentSessionId != null && currentAgentSessionId != nextAgentSessionId) {
        hostStore.releaseTerminal(currentAgentSessionId)
    }
    return nextAgentSessionId
}

@Composable
internal fun MissionScreen(
    hostName: String,
    hostStore: HostStore,
    appScope: CoroutineScope,
    destination: Destination.Mission,
    router: AppRouter,
    prefs: AppPreferences,
    onReconnect: () -> Unit,
    onActiveAgentChanged: (String?) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val currentContext by rememberUpdatedState(context)
    val appLocale = LocalAppLocale.current
    val is24Hour = DateFormat.is24HourFormat(context)
    val missionStrings = remember(context) { MissionStrings.fromContext(context) }
    val terminalStrings = remember(context) { TerminalStrings.fromContext(context) }
    val scope = rememberCoroutineScope()
    val missionId = destination.missionId

    val overview by hostStore.overview.collectAsState()
    val unavailableSessions by hostStore.unavailableSessions.collectAsState()
    val feeds by hostStore.feeds.collectAsState()
    val drafts by hostStore.missionDrafts.collectAsState()
    val questionReplyDrafts by hostStore.questionReplyDrafts.collectAsState()
    val connection by hostStore.connectionState.collectAsState()
    val activeFeatures by hostStore.activeFeatures.collectAsState()
    val hasKnownCapabilities by hostStore.hasKnownCapabilities.collectAsState()
    val connectionGeneration by hostStore.connectionGeneration.collectAsState()

    val missionPhotoDraft = remember(hostStore, missionId) { hostStore.missionPhotoDraft(missionId) }
    val photoState by missionPhotoDraft.state.collectAsState()
    val hostView = LocalView.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    val mission = overview?.missions?.firstOrNull { it.id == missionId }
    val feedState = feeds[missionId]
    val composeDraft = drafts[missionId] ?: MissionComposeDraft()
    val online = connection is HostConnectionState.Connected
    val welcome = (connection as? HostConnectionState.Connected)?.welcome

    val cache = remember(missionId) { MissionMetadataCache() }
    if (mission != null) {
        cache.mission = mission
    }

    var confirmedAbsent by remember(missionId) { mutableStateOf(false) }
    var refreshFailed by remember(missionId) { mutableStateOf(false) }
    var actionBusy by remember(missionId) { mutableStateOf(false) }
    var actionError by remember(missionId) { mutableStateOf<String?>(null) }
    var loadingOlder by remember(missionId) { mutableStateOf(false) }
    var sendingMessage by remember(missionId) { mutableStateOf(false) }
    var switcherOpen by remember(missionId) { mutableStateOf(false) }
    var overflowOpen by remember(missionId) { mutableStateOf(false) }

    fun refreshAfterQuestionMutation() {
        scope.launch { hostStore.refreshOverview() }
        scope.launch { hostStore.loadFeedPage(missionId) }
    }

    val questionActionRunner = remember(hostStore, missionId) {
        MissionQuestionActionRunner(
            currentServerSignatures = {
                val liveMission = hostStore.overview.value?.missions?.firstOrNull { it.id == missionId }
                val liveFeed = hostStore.feeds.value[missionId]
                MissionProjector.serverQuestionSignatures(liveMission, liveFeed)
            },
            answerRpc = { questionId, choice -> hostStore.answerMission(missionId, questionId, choice) },
            dismissRpc = { questionId -> hostStore.dismissQuestion(missionId, questionId) },
            reopenRpc = { questionId -> hostStore.reopenQuestion(missionId, questionId) },
            clearReplyDraft = { questionId -> hostStore.clearQuestionReplyDraft(missionId, questionId) },
            onRefresh = { refreshAfterQuestionMutation() },
            onError = { message -> actionError = message },
            defaultAnswerError = { currentContext.getString(R.string.mission_error_answer_failed) },
            defaultDismissError = { currentContext.getString(R.string.mission_error_dismiss_failed) },
            defaultReopenError = { currentContext.getString(R.string.mission_error_reopen_failed) },
        )
    }
    val questionMutationState by questionActionRunner.state.collectAsState()

    // Retain selected sub-view and feed scroll flag across recreation; release hidden agent terminals immediately on switch.
    var selectedAgentSessionId by rememberSaveable(missionId) {
        mutableStateOf(destination.initialAgentSessionId)
    }
    var lastAppliedRequestId by rememberSaveable(missionId) {
        mutableLongStateOf(destination.requestId)
    }
    var didInitialFeedScroll by rememberSaveable(missionId) { mutableStateOf(false) }
    val feedListState = rememberLazyListState()

    fun switchSelectedAgent(nextAgentId: String?) {
        selectedAgentSessionId = switchMissionAgentSession(
            currentAgentSessionId = selectedAgentSessionId,
            nextAgentSessionId = nextAgentId,
            hostStore = hostStore,
        )
    }

    LaunchedEffect(destination.requestId, destination.initialAgentSessionId) {
        if (destination.requestId != 0L && destination.requestId != lastAppliedRequestId) {
            lastAppliedRequestId = destination.requestId
            switchSelectedAgent(destination.initialAgentSessionId)
        }
    }

    // Release the active agent terminal only when genuinely leaving this mission (not on Activity recreation).
    val latestSelectedAgent = remember { mutableStateOf(selectedAgentSessionId) }
    latestSelectedAgent.value = selectedAgentSessionId

    LaunchedEffect(selectedAgentSessionId) {
        onActiveAgentChanged(selectedAgentSessionId)
    }

    DisposableEffect(hostStore, missionId) {
        onDispose {
            onActiveAgentChanged(null)
            if (!destination.isSameMission(router.state.value.current)) {
                missionPhotoDraft.cancel(interrupted = true)
                latestSelectedAgent.value?.let { hostStore.releaseTerminal(it) }
                appScope.launch { hostStore.unfollowMission(missionId) }
            }
        }
    }

    LaunchedEffect(hostStore, missionId, online) {
        if (!online) return@LaunchedEffect
        val present = hostStore.overview.value?.missions?.any { it.id == missionId } == true
        if (!present && cache.mission == null) {
            hostStore.refreshOverview()
                .onSuccess { ov ->
                    if (ov.missions.none { it.id == missionId }) {
                        confirmedAbsent = true
                    }
                }
                .onFailure { refreshFailed = true }
        }
        // Subscribe first so live events aren't missed during page load, then unconditionally refresh
        // the latest page to backfill messages/asks posted while this screen was closed or offline.
        if (hostStore.feeds.value[missionId]?.following != true) {
            hostStore.followMission(missionId)
        }
        hostStore.loadFeedPage(missionId)
    }

    val presentation = MissionPresentation.project(
        overviewLoaded = overview != null,
        missionId = missionId,
        mission = mission,
        sessions = overview?.sessions,
        unavailableSessions = unavailableSessions,
        lastKnownMission = cache.mission,
        confirmedAbsent = confirmedAbsent,
        refreshFailed = refreshFailed,
        strings = missionStrings,
    )

    val feedProjection = remember(mission, overview?.sessions, feedState, questionMutationState, appLocale, is24Hour, missionStrings) {
        MissionProjector.projectFeed(
            mission = mission,
            feedState = feedState,
            sessions = overview?.sessions,
            questionMutationState = questionMutationState,
            language = appLocale,
            is24Hour = is24Hour,
            strings = missionStrings,
        )
    }

    LaunchedEffect(feedProjection.serverQuestionSignatures, questionMutationState.optimisticOverrides) {
        questionActionRunner.reconcile(feedProjection.serverQuestionSignatures)
    }

    val activeView: MissionViewMode = remember(selectedAgentSessionId) {
        selectedAgentSessionId?.let { MissionViewMode.Agent(it) } ?: MissionViewMode.Feed
    }

    val switcher = remember(mission, overview, presentation, activeView, feedProjection.pendingAsks, missionStrings) {
        MissionProjector.projectSwitcher(
            mission = mission,
            overview = overview,
            presentation = presentation,
            selectedView = activeView,
            pendingAsks = feedProjection.pendingAsks,
            strings = missionStrings,
        )
    }

    val canDismissQuestions = online && presentation.isRunning && welcome?.supportsDismissQuestion == true
    val canReopenQuestions = online && presentation.isRunning && welcome?.supportsReopenQuestion == true
    val canAnswerQuestions = online && presentation.isRunning

    fun selectView(mode: MissionViewMode) {
        switcherOpen = false
        when (mode) {
            MissionViewMode.Feed -> switchSelectedAgent(null)
            is MissionViewMode.Agent -> {
                missionPhotoDraft.cancel(interrupted = true)
                switchSelectedAgent(mode.sessionId)
            }
        }
    }

    fun runMissionAction(block: suspend () -> Result<Unit>) {
        if (actionBusy) return
        actionBusy = true
        actionError = null
        scope.launch {
            try {
                block()
                    .onFailure { actionError = it.message ?: currentContext.getString(R.string.common_action_failed_period) }
                    .onSuccess { hostStore.refreshOverview() }
            } finally {
                actionBusy = false
            }
        }
    }

    fun handleAnswerQuestion(questionId: String, answerText: String) {
        if (!canAnswerQuestions || answerText.isBlank()) return
        actionError = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            questionActionRunner.answer(questionId, answerText, canAnswer = canAnswerQuestions)
        }
    }

    fun handleDismissQuestion(questionId: String) {
        if (!canDismissQuestions) return
        actionError = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            questionActionRunner.dismiss(questionId, canDismiss = canDismissQuestions)
        }
    }

    fun handleReopenQuestion(questionId: String) {
        if (!canReopenQuestions) return
        actionError = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            questionActionRunner.reopen(questionId, canReopen = canReopenQuestions)
        }
    }

    val activeAgentId = selectedAgentSessionId
    val activeAgentController = activeAgentId?.let { sid ->
        remember(hostStore, sid) { hostStore.openTerminal(sid) }
    }
    val activeAgentReadOnly by remember(hostStore, activeAgentId, online) {
        hostStore.terminals
            .map { map ->
                val st = activeAgentId?.let { map[it] }
                activeAgentId != null && online && st?.attached == true && st.controller != Controller.You
            }
            .distinctUntilChanged()
    }.collectAsState(initial = false)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg),
    ) {
        MissionHeaderBar(
            switcher = switcher,
            switcherOpen = switcherOpen,
            overflowOpen = overflowOpen,
            presentation = presentation,
            online = online,
            actionBusy = actionBusy,
            activeAgentReadOnly = activeAgentReadOnly,
            onBack = { router.popBack() },
            onToggleSwitcher = { switcherOpen = !switcherOpen },
            onDismissSwitcher = { switcherOpen = false },
            onSelectView = ::selectView,
            onToggleOverflow = { overflowOpen = !overflowOpen },
            onDismissOverflow = { overflowOpen = false },
            onTakeAgentControl = {
                overflowOpen = false
                val ctrl = activeAgentController ?: return@MissionHeaderBar
                if (actionBusy) return@MissionHeaderBar
                actionBusy = true
                ctrl.error.value = null
                scope.launch {
                    try {
                        ctrl.takeControl()
                            .onFailure {
                                if (!ctrl.isDisposed) {
                                    ctrl.error.value =
                                        it.message ?: currentContext.getString(R.string.common_action_failed)
                                }
                            }
                            .onSuccess { hostStore.refreshOverview() }
                    } finally {
                        actionBusy = false
                    }
                }
            },
            onToggleMissionRunning = {
                overflowOpen = false
                runMissionAction {
                    if (presentation.isRunning) {
                        hostStore.stopMission(missionId)
                    } else {
                        hostStore.resumeMission(missionId).map { }
                    }
                }
            },
            onArchiveMission = {
                overflowOpen = false
                runMissionAction {
                    hostStore.archiveTarget(ActionTarget(ActionKind.Mission, missionId))
                        .onSuccess { router.popBack() }
                }
            },
        )
        HorizontalDivider(thickness = 1.dp, color = colors.line)

        if (activeView is MissionViewMode.Feed) {
            MissionFeedBody(
                hostName = hostName,
                hostStore = hostStore,
                missionId = missionId,
                mission = mission,
                presentation = presentation,
                projection = feedProjection,
                switcher = switcher,
                connection = connection,
                online = online,
                activeFeatures = activeFeatures,
                hasKnownCapabilities = hasKnownCapabilities,
                connectionGeneration = connectionGeneration,
                canAnswerQuestions = canAnswerQuestions,
                canDismissQuestions = canDismissQuestions,
                canReopenQuestions = canReopenQuestions,
                listState = feedListState,
                didInitialScroll = didInitialFeedScroll,
                onInitialScrollDone = { didInitialFeedScroll = true },
                loadingOlder = loadingOlder,
                actionError = actionError,
                composeDraft = composeDraft,
                photoDraftController = missionPhotoDraft,
                photoState = photoState,
                questionReplyDrafts = questionReplyDrafts,
                sendingMessage = sendingMessage,
                inFlightQuestionIds = questionMutationState.inFlight,
                onDismissError = { actionError = null },
                onReconnect = onReconnect,
                onBack = { router.popBack() },
                onLoadOlder = {
                    if (loadingOlder || !online) return@MissionFeedBody
                    loadingOlder = true
                    scope.launch {
                        try {
                            hostStore.loadOlderFeed(missionId)
                                .onFailure { actionError = it.message ?: currentContext.getString(R.string.mission_error_load_earlier_failed) }
                        } finally {
                            loadingOlder = false
                        }
                    }
                },
                onAnswerAsk = ::handleAnswerQuestion,
                onDismissAsk = ::handleDismissQuestion,
                onReopenAsk = ::handleReopenQuestion,
                onUpdateQuestionReplyDraft = { qid, text ->
                    hostStore.updateQuestionReplyDraft(missionId, qid, text)
                },
                onReplacementNotLoaded = {
                    if (online) {
                        scope.launch { hostStore.loadFeedPage(missionId) }
                    } else {
                        actionError = currentContext.getString(R.string.mission_error_replacement_not_loaded)
                    }
                },
                onUpdateDraft = { text, selections ->
                    if (photoState.items.isEmpty() && photoState.notice != null) {
                        missionPhotoDraft.setNotice(null)
                    }
                    hostStore.updateMissionDraftSelections(missionId, text, selections)
                },
                onUpdateDraftText = { text ->
                    if (photoState.items.isEmpty() && photoState.notice != null) {
                        missionPhotoDraft.setNotice(null)
                    }
                    hostStore.updateMissionDraftText(missionId, text)
                },
                onSendMessage = { liveText ->
                    if (sendingMessage || photoState.locked || !online) return@MissionFeedBody
                    // Sync the live editor text into the store atomically without touching recipients,
                    // then read a single immutable snapshot for BOTH validation and dispatch.
                    hostStore.updateMissionDraftText(missionId, liveText)
                    val submittedDraft = hostStore.missionDrafts.value[missionId] ?: MissionComposeDraft(text = liveText)
                    val currentPhotos = missionPhotoDraft.state.value
                    val liveFeatures = hostStore.liveFeatures
                    if (!MissionProjector.canSendMissionPost(
                            online = online,
                            isRunning = presentation.isRunning,
                            liveFeatures = liveFeatures,
                            sending = sendingMessage,
                            text = submittedDraft.text,
                            selectedRecipients = submittedDraft.selectedRecipients,
                            unavailableRecipients = submittedDraft.unavailableRecipients,
                            photoState = currentPhotos,
                        )
                    ) {
                        return@MissionFeedBody
                    }
                    val trimmed = submittedDraft.text.trim()
                    val targets = submittedDraft.selectedRecipients.map { it.handle }
                    val submittedSelections = submittedDraft.selectedRecipients
                    actionError = null
                    if (currentPhotos.items.isEmpty()) {
                        sendingMessage = true
                        scope.launch {
                            try {
                                missionPhotoDraft.setNotice(null)
                                hostStore.postMissionMessage(missionId, targets, trimmed)
                                    .onFailure {
                                        actionError = it.message ?: currentContext.getString(R.string.mission_error_send_failed)
                                    }
                                    .onSuccess {
                                        val latest = hostStore.missionDrafts.value[missionId]
                                        if (latest == null || (latest.text == submittedDraft.text && latest.selectedRecipients == submittedSelections)) {
                                            hostStore.clearMissionDraft(missionId)
                                        }
                                        focusManager.clearFocus()
                                        keyboardController?.hide()
                                    }
                            } finally {
                                sendingMessage = false
                            }
                        }
                    } else {
                        val gen = hostStore.connectionGeneration.value
                        hostStore.startPostMissionPhotos(
                            missionId = missionId,
                            submittedText = submittedDraft.text,
                            submittedSelections = submittedSelections,
                            generation = gen,
                        )
                    }
                },
                missionStrings = missionStrings,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            LaunchedEffect(photoState.lastCompletion?.id) {
                val completion = photoState.lastCompletion ?: return@LaunchedEffect
                missionPhotoDraft.consumeCompletion(completion.id)
                if (completion.result is PhotoDeliveryResult.Confirmed) {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    announceForAccessibility(hostView, currentContext.getString(R.string.photo_posted))
                }
            }
        } else {
            val agentSid = (activeView as MissionViewMode.Agent).sessionId
            key(hostStore, agentSid) {
                val controller = activeAgentController ?: remember(hostStore, agentSid) { hostStore.openTerminal(agentSid) }
                val session = overview?.sessions?.get(agentSid)
                var lastAgentSession by remember(hostStore, agentSid) { mutableStateOf<Session?>(null) }
                var agentActionBusy by remember(hostStore, agentSid) { mutableStateOf(false) }
                LaunchedEffect(session) {
                    if (session != null) lastAgentSession = session
                }
                val member = mission?.members?.firstOrNull { it.session == agentSid }
                val termPresentation = TerminalPresentation.project(
                    overviewLoaded = overview != null,
                    sessionId = agentSid,
                    session = session,
                    tab = null,
                    lastKnownSession = lastAgentSession,
                    lastKnownTabName = member?.let { "@${it.handle}" },
                    confirmedAbsent = presentation.isEnded,
                    refreshFailed = refreshFailed,
                    strings = terminalStrings,
                )

                fun runAgentAction(block: suspend () -> Result<Unit>) {
                    if (agentActionBusy) return
                    agentActionBusy = true
                    val targetController = controller
                    targetController.error.value = null
                    scope.launch {
                        try {
                            block()
                                .onFailure {
                                    if (!targetController.isDisposed) {
                                        targetController.error.value =
                                            it.message ?: currentContext.getString(R.string.common_action_failed)
                                    }
                                }
                                .onSuccess { hostStore.refreshOverview() }
                        } finally {
                            agentActionBusy = false
                        }
                    }
                }

                TerminalPaneBody(
                    hostName = hostName,
                    host = hostStore,
                    sessionId = agentSid,
                    controller = controller,
                    presentation = termPresentation,
                    reviewDestinationTitle = member?.let { "@${it.handle}" } ?: termPresentation.title,
                    connection = connection,
                    sessionPresent = session != null,
                    prefs = prefs,
                    busy = actionBusy || agentActionBusy,
                    onReconnect = onReconnect,
                    onAction = ::runAgentAction,
                    onBackFromEnded = { selectView(MissionViewMode.Feed) },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun PendingAskCountIndicator(
    count: Int,
    modifier: Modifier = Modifier,
) {
    if (count <= 0) return
    val colors = RunnerThemeTokens.colors
    if (count >= 2) {
        Row(
            modifier = modifier
                .clip(CircleShape)
                .background(colors.warnTint.compositeOver(colors.panel))
                .border(1.dp, colors.warnBorder, CircleShape)
                .padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = RunnerIcons.Hand,
                contentDescription = pluralStringResource(R.plurals.mission_pending_questions_cd, count, count),
                tint = colors.warnText,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.warnText,
            )
        }
    } else {
        Icon(
            imageVector = RunnerIcons.Hand,
            contentDescription = pluralStringResource(R.plurals.mission_pending_questions_cd, 1, 1),
            tint = colors.warnText,
            modifier = modifier.size(15.dp),
        )
    }
}

@Composable
private fun MissionHeaderBar(
    switcher: MissionSwitcherProjection,
    switcherOpen: Boolean,
    overflowOpen: Boolean,
    presentation: MissionPresentation,
    online: Boolean,
    actionBusy: Boolean,
    activeAgentReadOnly: Boolean,
    onBack: () -> Unit,
    onToggleSwitcher: () -> Unit,
    onDismissSwitcher: () -> Unit,
    onSelectView: (MissionViewMode) -> Unit,
    onToggleOverflow: () -> Unit,
    onDismissOverflow: () -> Unit,
    onTakeAgentControl: () -> Unit,
    onToggleMissionRunning: () -> Unit,
    onArchiveMission: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(RunnerIcons.ArrowLeft, stringResource(R.string.common_back), Modifier.size(20.dp), tint = colors.fg)
        }

        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onToggleSwitcher)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val activeMember = switcher.activeMember
                if (activeMember != null) {
                    val memberTint = Color(PixelAvatarSpec.resolveColorHex(activeMember.handle, colors.spec.avatar))
                    RoleAvatar(seed = activeMember.handle, size = 20.dp)
                    Text(
                        text = "@${activeMember.handle}",
                        color = memberTint,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                } else {
                    Icon(
                        imageVector = RunnerIcons.Flag,
                        contentDescription = stringResource(R.string.sessions_mission_cd),
                        tint = if (presentation.isEnded) colors.fg3 else colors.accent,
                        modifier = Modifier.size(17.dp),
                    )
                    Text(
                        text = switcher.missionTitle,
                        color = colors.fg,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                Icon(
                    imageVector = RunnerIcons.ChevronDown,
                    contentDescription = stringResource(R.string.mission_switch_view_cd),
                    tint = colors.fg2,
                    modifier = Modifier.size(14.dp),
                )
                if (switcher.pendingAskCount > 0) {
                    PendingAskCountIndicator(count = switcher.pendingAskCount)
                } else if (switcher.otherViewNeedsYou) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(colors.warn),
                    )
                }
                if (activeMember != null || switcher.pendingAskCount == 0) {
                    StatusGlyph(
                        status = switcher.headerStatus,
                        unread = switcher.headerUnread,
                        size = 16.dp,
                    )
                }
            }

            DropdownMenu(
                expanded = switcherOpen,
                onDismissRequest = onDismissSwitcher,
                modifier = Modifier
                    .width(304.dp)
                    .border(1.dp, colors.lineStrong, RoundedCornerShape(18.dp)),
                containerColor = colors.panel,
                shape = RoundedCornerShape(18.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.mission_section_header),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.fg3,
                    )
                    Text(
                        text = switcher.missionTitle,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // Feed entry
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (switcher.feedSelected) colors.raised else Color.Transparent)
                        .clickable { onSelectView(MissionViewMode.Feed) }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.accentTint),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = RunnerIcons.Flag,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.mission_feed_label),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.fg,
                        )
                        Text(
                            text = switcher.feedSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fg2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (switcher.pendingAskCount > 0) {
                        PendingAskCountIndicator(count = switcher.pendingAskCount)
                    }
                    if (switcher.feedSelected) {
                        Icon(RunnerIcons.Check, stringResource(R.string.common_selected), tint = colors.accent, modifier = Modifier.size(17.dp))
                    }
                }

                if (switcher.members.isNotEmpty()) {
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = colors.line,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                    Text(
                        text = stringResource(R.string.mission_agents_header),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.fg3,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                    for (member in switcher.members) {
                        val memberColor = Color(PixelAvatarSpec.resolveColorHex(member.handle, colors.spec.avatar))
                        val subtitle = listOfNotNull(member.runtimeLabel, member.statusLabel).joinToString(" · ")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (member.selected) colors.raised else Color.Transparent)
                                .clickable { onSelectView(MissionViewMode.Agent(member.sessionId)) }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RoleAvatar(seed = member.handle, size = 28.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "@${member.handle}",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = memberColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.fg2,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (member.selected) {
                                Icon(RunnerIcons.Check, stringResource(R.string.common_selected), tint = colors.accent, modifier = Modifier.size(17.dp))
                            } else {
                                StatusGlyph(status = member.status, unread = member.unread, size = 17.dp)
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }

        Box {
            IconButton(onClick = onToggleOverflow) {
                Icon(RunnerIcons.MoreVert, stringResource(R.string.mission_menu_cd), Modifier.size(20.dp), tint = colors.fg)
            }
            DropdownMenu(
                expanded = overflowOpen,
                onDismissRequest = onDismissOverflow,
                containerColor = colors.panel,
            ) {
                if (activeAgentReadOnly) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.terminal_take_control)) },
                        enabled = online && !actionBusy,
                        onClick = onTakeAgentControl,
                    )
                }
                if (presentation.canToggleRunning) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (presentation.isRunning) {
                                    stringResource(R.string.mission_stop_action)
                                } else {
                                    stringResource(R.string.mission_resume_action)
                                },
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (presentation.isRunning) RunnerIcons.StopSquare else RunnerIcons.Play,
                                contentDescription = null,
                                tint = if (presentation.isRunning) colors.fg2 else colors.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        enabled = online && !actionBusy,
                        onClick = onToggleMissionRunning,
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.common_archive), color = colors.danger) },
                    leadingIcon = {
                        Icon(
                            imageVector = RunnerIcons.Archive,
                            contentDescription = null,
                            tint = colors.danger,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    enabled = online && !actionBusy && !presentation.isEnded,
                    onClick = onArchiveMission,
                )
            }
        }
    }
}

@Composable
private fun MissionFeedBody(
    hostName: String,
    hostStore: HostStore,
    missionId: String,
    mission: Mission?,
    presentation: MissionPresentation,
    projection: MissionFeedProjection,
    switcher: MissionSwitcherProjection,
    connection: HostConnectionState,
    online: Boolean,
    activeFeatures: Set<String>,
    hasKnownCapabilities: Boolean,
    connectionGeneration: Long,
    canAnswerQuestions: Boolean,
    canDismissQuestions: Boolean,
    canReopenQuestions: Boolean,
    listState: LazyListState,
    didInitialScroll: Boolean,
    onInitialScrollDone: () -> Unit,
    loadingOlder: Boolean,
    actionError: String?,
    composeDraft: MissionComposeDraft,
    photoDraftController: PhotoDraftController,
    photoState: PhotoDraftState,
    questionReplyDrafts: Map<Pair<String, String>, String>,
    sendingMessage: Boolean,
    inFlightQuestionIds: Map<String, QuestionMutation>,
    onDismissError: () -> Unit,
    onReconnect: () -> Unit,
    onBack: () -> Unit,
    onLoadOlder: () -> Unit,
    onAnswerAsk: (String, String) -> Unit,
    onDismissAsk: (String) -> Unit,
    onReopenAsk: (String) -> Unit,
    onUpdateQuestionReplyDraft: (String, String) -> Unit,
    onReplacementNotLoaded: () -> Unit,
    onUpdateDraft: (String, List<MissionRecipientSelection>) -> Unit,
    onUpdateDraftText: (String) -> Unit,
    onSendMessage: (String) -> Unit,
    missionStrings: MissionStrings,
    modifier: Modifier = Modifier,
) {
    val colors = RunnerThemeTokens.colors
    val scope = rememberCoroutineScope()
    var openGallery by remember(missionId) { mutableStateOf<FeedGallery?>(null) }
    val leadingItems = (if (presentation.isEnded) 1 else 0) + (if (projection.hasOlderHistory) 1 else 0)
    val lastRowKey = projection.rows.lastOrNull()?.key
    val rowIndexByKey = remember(projection.rows) {
        projection.rows.withIndex().associate { it.value.key to it.index }
    }

    LaunchedEffect(lastRowKey, leadingItems) {
        if (projection.rows.isEmpty()) return@LaunchedEffect
        val targetIndex = leadingItems + projection.rows.lastIndex
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        val nearBottom = !didInitialScroll || lastVisible >= targetIndex - 2
        if (nearBottom) {
            listState.scrollToItem(targetIndex)
            if (!didInitialScroll) onInitialScrollDone()
        }
    }

    val pendingAsks = projection.pendingAsks
    val shouldShowStickyBar by remember(pendingAsks, presentation.isRunning, presentation.isEnded, listState) {
        derivedStateOf {
            if (presentation.isEnded || !presentation.isRunning || pendingAsks.isEmpty()) return@derivedStateOf false
            val visibleKeys = listState.layoutInfo.visibleItemsInfo.mapTo(HashSet()) { it.key }
            pendingAsks.any { ask -> ask.isOffPage || ask.rowKey == null || ask.rowKey !in visibleKeys }
        }
    }

    var selectedPendingIndex by remember(missionId) { mutableIntStateOf(0) }
    var expandedOffPageQuestionId by remember(missionId) { mutableStateOf<String?>(null) }
    var pendingScrollQuestionId by remember(missionId) { mutableStateOf<String?>(null) }

    LaunchedEffect(pendingAsks.map { it.questionId }) {
        if (pendingAsks.isEmpty()) {
            selectedPendingIndex = 0
            expandedOffPageQuestionId = null
        } else {
            if (selectedPendingIndex > pendingAsks.lastIndex) {
                selectedPendingIndex = pendingAsks.lastIndex
            }
            if (expandedOffPageQuestionId != null && pendingAsks.none { it.questionId == expandedOffPageQuestionId && it.isOffPage }) {
                expandedOffPageQuestionId = null
            }
        }
    }

    fun scrollToRowKey(rowKey: String): Boolean {
        val rowIndex = rowIndexByKey[rowKey] ?: return false
        scope.launch {
            listState.animateScrollToItem(leadingItems + rowIndex)
        }
        return true
    }

    LaunchedEffect(projection.questionRowKeys, pendingScrollQuestionId) {
        val targetQid = pendingScrollQuestionId ?: return@LaunchedEffect
        val targetKey = projection.questionRowKeys[targetQid] ?: return@LaunchedEffect
        if (scrollToRowKey(targetKey)) {
            pendingScrollQuestionId = null
        }
    }

    Column(modifier = modifier) {
        if (!online || actionError != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.panel)
                    .padding(start = 14.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val msg = when {
                    connection is HostConnectionState.Connecting -> stringResource(R.string.mission_connecting_to, hostName)
                    !online -> stringResource(R.string.mission_disconnected_from, hostName)
                    else -> actionError.orEmpty()
                }
                Text(
                    text = msg,
                    color = if (!online) colors.warnText else colors.dangerText,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                )
                if (connection.canReconnectTerminal()) {
                    TextButton(onClick = onReconnect) { Text(stringResource(R.string.conn_reconnect)) }
                } else if (actionError != null) {
                    TextButton(onClick = onDismissError) { Text(stringResource(R.string.common_dismiss)) }
                }
            }
            HorizontalDivider(thickness = 1.dp, color = colors.line)
        }

        // Top sticky pending bar mounted above the feed LazyColumn so zero feed rows are obscured.
        if (shouldShowStickyBar && pendingAsks.isNotEmpty()) {
            val safeIdx = selectedPendingIndex.coerceIn(0, pendingAsks.lastIndex)
            val activeAsk = pendingAsks[safeIdx]
            val targetItemIndex = activeAsk.rowKey?.let { rowIndexByKey[it] }?.let { leadingItems + it }
            val jumpPointsUp by remember(targetItemIndex, listState) {
                derivedStateOf {
                    val firstVisible = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.index ?: 0
                    targetItemIndex != null && targetItemIndex < firstVisible
                }
            }
            val offPageExpanded = activeAsk.isOffPage && expandedOffPageQuestionId == activeAsk.questionId

            StickyPendingAskBar(
                asks = pendingAsks,
                activeIndex = safeIdx,
                jumpPointsUp = jumpPointsUp,
                offPageExpanded = offPageExpanded,
                canAnswer = canAnswerQuestions,
                canDismiss = canDismissQuestions,
                canLoadOlder = online && !loadingOlder && projection.hasOlderHistory,
                loadingOlder = loadingOlder,
                isInFlight = activeAsk.questionId in inFlightQuestionIds,
                replyDraft = questionReplyDrafts[missionId to activeAsk.questionId].orEmpty(),
                onStepPrev = {
                    selectedPendingIndex = if (safeIdx > 0) safeIdx - 1 else pendingAsks.lastIndex
                    expandedOffPageQuestionId = null
                },
                onStepNext = {
                    selectedPendingIndex = (safeIdx + 1) % pendingAsks.size
                    expandedOffPageQuestionId = null
                },
                onJump = {
                    activeAsk.rowKey?.let { scrollToRowKey(it) }
                },
                onToggleReview = {
                    expandedOffPageQuestionId = if (offPageExpanded) null else activeAsk.questionId
                },
                onLoadOlder = onLoadOlder,
                onDismissAsk = { onDismissAsk(activeAsk.questionId) },
                onAnswerAsk = { answer -> onAnswerAsk(activeAsk.questionId, answer) },
                onUpdateReplyDraft = { text -> onUpdateQuestionReplyDraft(activeAsk.questionId, text) },
                missionStrings = missionStrings,
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (presentation.isEnded) {
                item(key = "ended_card") {
                    RunnerCard {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.mission_ended_card_title),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.fg,
                            )
                            Text(
                                text = stringResource(R.string.mission_ended_card_body, hostName),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.fg2,
                            )
                            RunnerSecondaryButton(text = stringResource(R.string.common_back), onClick = onBack)
                        }
                    }
                }
            }

            if (projection.hasOlderHistory) {
                item(key = "load_older") {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.panel)
                                .border(1.dp, colors.lineStrong, CircleShape)
                                .clickable(enabled = online && !loadingOlder, onClick = onLoadOlder)
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = if (loadingOlder) {
                                    stringResource(R.string.mission_loading_earlier)
                                } else {
                                    stringResource(R.string.mission_load_earlier)
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.fg2,
                            )
                        }
                    }
                }
            }

            if (projection.rows.isEmpty() && !presentation.isEnded) {
                item(key = "empty_feed") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp, horizontal = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = if (presentation.isLoading) {
                                stringResource(R.string.mission_loading_feed)
                            } else {
                                stringResource(R.string.mission_empty_feed_title)
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.fg2,
                        )
                        if (!presentation.isLoading && mission != null) {
                            Text(
                                text = stringResource(R.string.mission_empty_feed_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.fg3,
                            )
                        }
                    }
                }
            }

            items(projection.rows, key = { it.key }) { row ->
                when (row) {
                    is MissionFeedRow.MessageRow -> FeedMessageCard(
                        row = row,
                        missionId = missionId,
                        hostName = hostName,
                        hostStore = hostStore,
                        missionStrings = missionStrings,
                        onOpenGallery = { gallery -> openGallery = gallery },
                    )
                    is MissionFeedRow.PendingAskRow -> {
                        val busy = row.questionId in inFlightQuestionIds
                        FeedPendingAskCard(
                            row = row,
                            missionStrings = missionStrings,
                            canAnswer = canAnswerQuestions && !busy,
                            canDismiss = canDismissQuestions,
                            dismissEnabled = canDismissQuestions && !busy,
                            replyDraft = questionReplyDrafts[missionId to row.questionId].orEmpty(),
                            onUpdateReplyDraft = { onUpdateQuestionReplyDraft(row.questionId, it) },
                            onAnswer = { answer -> onAnswerAsk(row.questionId, answer) },
                            onDismiss = { onDismissAsk(row.questionId) },
                        )
                    }
                    is MissionFeedRow.ResolvedAskRow -> {
                        val busy = row.questionId in inFlightQuestionIds
                        FeedResolvedAskCard(
                            row = row,
                            missionStrings = missionStrings,
                            canReopen = canReopenQuestions,
                            reopenEnabled = canReopenQuestions && !busy,
                            onReopen = { onReopenAsk(row.questionId) },
                            onViewReplacement = { replacementQuestionId ->
                                val targetKey = projection.questionRowKeys[replacementQuestionId]
                                if (targetKey == null || !scrollToRowKey(targetKey)) {
                                    pendingScrollQuestionId = replacementQuestionId
                                    onReplacementNotLoaded()
                                }
                            },
                        )
                    }
                    is MissionFeedRow.AnswerRow -> FeedAnswerCard(row = row, missionStrings = missionStrings)
                    is MissionFeedRow.SignalRow -> FeedSignalRow(row = row)
                    is MissionFeedRow.UnknownRow -> FeedUnknownRow(row = row)
                }
            }
        }

        // Composer + Recipient Picker + Photo Attachments
        if (!presentation.isEnded) {
            MissionComposerBar(
                missionId = missionId,
                hostStore = hostStore,
                members = switcher.members,
                draft = composeDraft,
                photoDraftController = photoDraftController,
                photoState = photoState,
                online = online,
                isRunning = presentation.isRunning,
                sending = sendingMessage,
                activeFeatures = activeFeatures,
                hasKnownCapabilities = hasKnownCapabilities,
                connectionGeneration = connectionGeneration,
                missionStrings = missionStrings,
                onUpdateDraft = onUpdateDraft,
                onUpdateDraftText = onUpdateDraftText,
                onSend = onSendMessage,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }

    openGallery?.let { gallery ->
        FeedPhotoViewerDialog(
            gallery = gallery,
            missionId = missionId,
            hostStore = hostStore,
            onDismiss = { openGallery = null },
        )
    }
}

@Composable
private fun StickyPendingAskBar(
    asks: List<PendingAskSummary>,
    activeIndex: Int,
    jumpPointsUp: Boolean,
    offPageExpanded: Boolean,
    canAnswer: Boolean,
    canDismiss: Boolean,
    canLoadOlder: Boolean,
    loadingOlder: Boolean,
    isInFlight: Boolean,
    replyDraft: String,
    onStepPrev: () -> Unit,
    onStepNext: () -> Unit,
    onJump: () -> Unit,
    onToggleReview: () -> Unit,
    onLoadOlder: () -> Unit,
    onDismissAsk: () -> Unit,
    onAnswerAsk: (String) -> Unit,
    onUpdateReplyDraft: (String) -> Unit,
    missionStrings: MissionStrings,
) {
    val colors = RunnerThemeTokens.colors
    val ask = asks[activeIndex]
    val senderColor = Color(PixelAvatarSpec.resolveColorHex(ask.from, colors.spec.avatar))
    val preview = remember(ask.prompt) {
        ask.prompt.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
    }
    val barBg = colors.warnTint.compositeOver(colors.panel)
    val singleLoaded = asks.size == 1 && !ask.isOffPage

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(barBg),
    ) {
        if (singleLoaded) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = RunnerIcons.Hand,
                    contentDescription = null,
                    tint = colors.warnText,
                    modifier = Modifier.size(15.dp),
                )
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = MissionProjector.formatSenderLabel(ask.from, missionStrings),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = senderColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 112.dp),
                    )
                    Text(
                        text = preview,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.fg2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                StickyJumpPill(
                    pointsUp = jumpPointsUp,
                    onClick = onJump,
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = RunnerIcons.Hand,
                            contentDescription = null,
                            tint = colors.warnText,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = stringResource(R.string.mission_pending_count, asks.size),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.warnText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (asks.size >= 2) {
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(colors.panel)
                                    .border(1.dp, colors.warnBorder, CircleShape)
                                    .padding(horizontal = 2.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .clickable(onClick = onStepPrev)
                                        .padding(horizontal = 5.dp, vertical = 2.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = RunnerIcons.ChevronLeft,
                                        contentDescription = stringResource(R.string.mission_pending_prev_cd),
                                        tint = colors.warnText,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                                Text(
                                    text = "${activeIndex + 1}/${asks.size}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.warnText,
                                    modifier = Modifier.padding(horizontal = 3.dp),
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .clickable(onClick = onStepNext)
                                        .padding(horizontal = 5.dp, vertical = 2.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = RunnerIcons.ChevronRight,
                                        contentDescription = stringResource(R.string.mission_pending_next_cd),
                                        tint = colors.warnText,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (ask.isOffPage) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.panel)
                                .border(1.dp, colors.warnBorder, CircleShape)
                                .clickable(onClick = onToggleReview)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = if (offPageExpanded) {
                                    stringResource(R.string.mission_sticky_hide)
                                } else {
                                    stringResource(R.string.mission_sticky_review)
                                },
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.warnText,
                                maxLines = 1,
                            )
                            Icon(
                                imageVector = if (offPageExpanded) RunnerIcons.ChevronUp else RunnerIcons.ChevronDown,
                                contentDescription = null,
                                tint = colors.warnText,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    } else {
                        StickyJumpPill(
                            pointsUp = jumpPointsUp,
                            onClick = onJump,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = MissionProjector.formatSenderLabel(ask.from, missionStrings),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = senderColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 112.dp),
                        )
                        Text(
                            text = preview,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fg2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (ask.isOffPage) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.panel)
                                .border(1.dp, colors.warnBorder, RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.mission_earlier_page),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                color = colors.warnText,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        if (offPageExpanded) {
            HorizontalDivider(thickness = 1.dp, color = colors.warnBorder)
            OffPageAskReviewCard(
                ask = ask,
                canAnswer = canAnswer && !isInFlight,
                canDismiss = canDismiss,
                dismissEnabled = canDismiss && !isInFlight,
                canLoadOlder = canLoadOlder,
                loadingOlder = loadingOlder,
                replyDraft = replyDraft,
                onLoadOlder = onLoadOlder,
                onDismiss = onDismissAsk,
                onAnswer = onAnswerAsk,
                onUpdateReplyDraft = onUpdateReplyDraft,
            )
        }

        HorizontalDivider(thickness = 1.dp, color = colors.warnBorder)
    }
}

@Composable
private fun StickyJumpPill(
    pointsUp: Boolean,
    onClick: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(colors.panel)
            .border(1.dp, colors.warnBorder, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = if (pointsUp) RunnerIcons.ArrowUp else RunnerIcons.ArrowDown,
            contentDescription = null,
            tint = colors.warnText,
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = stringResource(R.string.mission_sticky_jump),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.warnText,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OffPageAskReviewCard(
    ask: PendingAskSummary,
    canAnswer: Boolean,
    canDismiss: Boolean,
    dismissEnabled: Boolean,
    canLoadOlder: Boolean,
    loadingOlder: Boolean,
    replyDraft: String,
    onLoadOlder: () -> Unit,
    onDismiss: () -> Unit,
    onAnswer: (String) -> Unit,
    onUpdateReplyDraft: (String) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 320.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (canLoadOlder || loadingOlder) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(colors.panel)
                        .border(1.dp, colors.lineStrong, CircleShape)
                        .clickable(enabled = canLoadOlder, onClick = onLoadOlder)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = RunnerIcons.ArrowUp,
                        contentDescription = null,
                        tint = colors.fg2,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = if (loadingOlder) {
                            stringResource(R.string.mission_loading_earlier)
                        } else {
                            stringResource(R.string.mission_load_older)
                        },
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.fg,
                    )
                }
            }
            if (canDismiss) {
                DismissQuestionPill(
                    enabled = dismissEnabled,
                    onClick = onDismiss,
                )
            }
        }

        MarkdownContent(
            markdown = ask.prompt,
            baseTextStyle = MaterialTheme.typography.bodyMedium,
            textColor = colors.fg,
        )

        AskAnswerControls(
            questionId = ask.questionId,
            choices = ask.choices,
            enabled = canAnswer,
            replyDraft = replyDraft,
            onUpdateReplyDraft = onUpdateReplyDraft,
            onAnswer = onAnswer,
        )
    }
}

@Composable
private fun DismissQuestionPill(
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunnerThemeTokens.colors
    val tint = if (enabled) colors.warnText else colors.fg3
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(colors.panel)
            .border(1.dp, colors.warnBorder, CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = RunnerIcons.Close,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = stringResource(R.string.mission_question_dismiss),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = tint,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeedPendingAskCard(
    row: MissionFeedRow.PendingAskRow,
    missionStrings: MissionStrings,
    canAnswer: Boolean,
    canDismiss: Boolean,
    dismissEnabled: Boolean,
    replyDraft: String,
    onUpdateReplyDraft: (String) -> Unit,
    onAnswer: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val senderColor = Color(PixelAvatarSpec.resolveColorHex(row.from, colors.spec.avatar))
    val shape = RoundedCornerShape(16.dp)
    val cardBg = colors.warnTint.compositeOver(colors.panel)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(cardBg)
            .border(1.dp, colors.warnBorder, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Two-line header: Row 1 keeps @asker and Option A × Dismiss cleanly aligned;
        // Row 2 wraps "Needs your input" + timestamp below so long handles and 20 sp text never clip.
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RoleAvatar(seed = row.from, size = 22.dp)
                    Text(
                        text = MissionProjector.formatSenderLabel(row.from, missionStrings),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = senderColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (canDismiss) {
                    DismissQuestionPill(
                        enabled = dismissEnabled,
                        onClick = onDismiss,
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.panel)
                        .border(1.dp, colors.warnBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.mission_needs_your_input),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.warnText,
                    )
                }
                if (row.timestampLabel.isNotEmpty()) {
                    Text(
                        text = row.timestampLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.fg3,
                    )
                }
            }
        }

        MarkdownContent(
            markdown = row.prompt,
            baseTextStyle = MaterialTheme.typography.bodyMedium,
            textColor = colors.fg,
        )

        AskAnswerControls(
            questionId = row.questionId,
            choices = row.choices,
            enabled = canAnswer,
            replyDraft = replyDraft,
            onUpdateReplyDraft = onUpdateReplyDraft,
            onAnswer = onAnswer,
        )
    }
}

@Composable
private fun AskAnswerControls(
    questionId: String,
    choices: List<String>?,
    enabled: Boolean,
    replyDraft: String,
    onUpdateReplyDraft: (String) -> Unit,
    onAnswer: (String) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    var showCustomInput by remember(questionId) {
        mutableStateOf(choices.isNullOrEmpty() || replyDraft.isNotEmpty())
    }
    val customVisible = showCustomInput || replyDraft.isNotEmpty()

    if (!choices.isNullOrEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.forEachIndexed { idx, choice ->
                val primary = idx == 0
                val btnShape = RoundedCornerShape(12.dp)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clip(btnShape)
                        .background(
                            when {
                                primary && enabled -> colors.accentButtonBg
                                primary -> colors.accentButtonBg.copy(alpha = 0.45f)
                                else -> colors.raised
                            },
                        )
                        .let {
                            if (primary) it else it.border(1.dp, colors.lineStrong, btnShape)
                        }
                        .clickable(enabled = enabled) { onAnswer(choice) }
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = choice,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (primary) colors.accentInk else if (enabled) colors.fg else colors.fg3,
                    )
                }
            }
        }
        if (!customVisible) {
            Text(
                text = stringResource(R.string.mission_custom_reply_prompt),
                style = MaterialTheme.typography.labelMedium,
                color = colors.fg2,
                modifier = Modifier
                    .clickable(enabled = enabled) { showCustomInput = true }
                    .padding(vertical = 2.dp),
            )
        }
    }

    if (customVisible) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.panel)
                .border(1.dp, colors.lineStrong, RoundedCornerShape(12.dp))
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicTextField(
                value = replyDraft,
                onValueChange = onUpdateReplyDraft,
                enabled = enabled,
                textStyle = TextStyle(color = colors.fg, fontSize = 14.sp, lineHeight = 19.sp),
                cursorBrush = SolidColor(colors.accent),
                maxLines = 3,
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    Box {
                        if (replyDraft.isEmpty()) {
                            Text(
                                text = stringResource(R.string.mission_type_answer_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.fg3,
                            )
                        }
                        inner()
                    }
                },
            )
            val canSendAnswer = enabled && replyDraft.isNotBlank()
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (canSendAnswer) colors.accentButtonBg else colors.raised)
                    .clickable(enabled = canSendAnswer) {
                        onAnswer(replyDraft.trim())
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Text(
                    text = stringResource(R.string.common_reply),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = if (canSendAnswer) colors.accentInk else colors.fg3,
                )
            }
        }
    }
}

@Composable
private fun FeedMessageCard(
    row: MissionFeedRow.MessageRow,
    missionId: String,
    hostName: String,
    hostStore: HostStore,
    missionStrings: MissionStrings,
    onOpenGallery: (FeedGallery) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val avatarSeed = if (row.isHuman) "human" else row.from
    val senderColor = Color(PixelAvatarSpec.resolveColorHex(avatarSeed, colors.spec.avatar))
    val senderLabel = MissionProjector.formatSenderLabel(row.from, missionStrings)

    val containerModifier = if (row.isHuman) {
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.panel)
            .border(1.dp, colors.line, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp, vertical = 2.dp)
    }

    Row(
        modifier = containerModifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RoleAvatar(
            seed = avatarSeed,
            size = 26.dp,
            modifier = Modifier.padding(top = 1.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = senderLabel,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = senderColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (row.recipients.isNotEmpty()) {
                        Text(
                            text = "→ ${row.recipients.joinToString(", ") { "@${it.removePrefix("@")}" }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fg2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (row.isGoal) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.accentTint)
                                .border(1.dp, colors.accentBorder, RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        ) {
                            Text(stringResource(R.string.mission_goal_badge), style = MaterialTheme.typography.labelSmall, color = colors.accentText)
                        }
                    }
                }
                if (row.timestampLabel.isNotEmpty()) {
                    Text(
                        text = row.timestampLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.fg3,
                    )
                }
            }

            if (row.text.isNotBlank()) {
                MarkdownContent(markdown = row.text)
            }

            FeedAttachmentSection(
                row = row,
                missionId = missionId,
                hostName = hostName,
                hostStore = hostStore,
                onOpenGallery = onOpenGallery,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeedResolvedAskCard(
    row: MissionFeedRow.ResolvedAskRow,
    missionStrings: MissionStrings,
    canReopen: Boolean,
    reopenEnabled: Boolean,
    onReopen: () -> Unit,
    onViewReplacement: (String) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val senderColor = Color(PixelAvatarSpec.resolveColorHex(row.from, colors.spec.avatar))
    val askerMention = "@${row.from.removePrefix("@")}"

    val chipLabel = when (row.outcome) {
        is ResolvedQuestionOutcome.Answered -> stringResource(R.string.mission_question_answered)
        ResolvedQuestionOutcome.Dismissed -> stringResource(R.string.mission_question_dismissed_by_you)
        is ResolvedQuestionOutcome.Withdrawn -> stringResource(R.string.mission_question_withdrawn)
        is ResolvedQuestionOutcome.Replaced -> stringResource(R.string.mission_question_replaced)
        is ResolvedQuestionOutcome.Unknown -> stringResource(R.string.mission_question_updated)
    }
    val isAnswered = row.outcome is ResolvedQuestionOutcome.Answered

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.panel)
            .border(1.dp, colors.line, RoundedCornerShape(14.dp))
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RoleAvatar(seed = row.from, size = 24.dp, modifier = Modifier.padding(top = 1.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = MissionProjector.formatSenderLabel(row.from, missionStrings),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = senderColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isAnswered) colors.accentTint else colors.raised)
                        .border(1.dp, if (isAnswered) colors.accentBorder else colors.line, RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = chipLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = if (isAnswered) colors.accentText else colors.fg2,
                    )
                }
                if (row.timestampLabel.isNotEmpty()) {
                    Text(
                        text = row.timestampLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.fg3,
                    )
                }
            }

            if (row.prompt.isNotBlank()) {
                MarkdownContent(markdown = row.prompt)
            }

            when (val outcome = row.outcome) {
                is ResolvedQuestionOutcome.Answered -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.raised)
                            .border(1.dp, colors.line, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = RunnerIcons.Check,
                            contentDescription = null,
                            tint = colors.accentText,
                            modifier = Modifier.padding(top = 2.dp).size(15.dp),
                        )
                        Text(
                            text = outcome.formattedText,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = colors.fg,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                ResolvedQuestionOutcome.Dismissed -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.mission_question_no_reply, askerMention),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fg2,
                        )
                        if (canReopen) {
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(colors.raised)
                                    .border(1.dp, colors.lineStrong, CircleShape)
                                    .clickable(enabled = reopenEnabled, onClick = onReopen)
                                    .padding(horizontal = 11.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = RunnerIcons.RotateCcw,
                                    contentDescription = null,
                                    tint = if (reopenEnabled) colors.fg else colors.fg3,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = stringResource(R.string.mission_question_reopen),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (reopenEnabled) colors.fg else colors.fg3,
                                )
                            }
                        }
                    }
                }

                is ResolvedQuestionOutcome.Withdrawn -> {
                    val detail = outcome.reason.trim().takeIf { it.isNotEmpty() }
                        ?.let { "$askerMention · $it" }
                        ?: askerMention
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.fg2,
                    )
                }

                is ResolvedQuestionOutcome.Replaced -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val detail = outcome.reason.trim().takeIf { it.isNotEmpty() }
                            ?.let { "$askerMention · $it" }
                            ?: askerMention
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fg2,
                        )
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.raised)
                                .border(1.dp, colors.lineStrong, CircleShape)
                                .clickable { onViewReplacement(outcome.replacementQuestionId) }
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = RunnerIcons.ArrowDown,
                                contentDescription = null,
                                tint = colors.fg,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = stringResource(R.string.mission_question_view_new),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.fg,
                            )
                        }
                    }
                }

                is ResolvedQuestionOutcome.Unknown -> Unit
            }
        }
    }
}

@Composable
private fun FeedAnswerCard(
    row: MissionFeedRow.AnswerRow,
    missionStrings: MissionStrings,
) {
    val colors = RunnerThemeTokens.colors
    val avatarSeed = if (row.isHuman) "human" else row.from
    val senderColor = Color(PixelAvatarSpec.resolveColorHex(avatarSeed, colors.spec.avatar))

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.panel)
            .border(1.dp, colors.line, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RoleAvatar(seed = avatarSeed, size = 24.dp, modifier = Modifier.padding(top = 1.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = MissionProjector.formatSenderLabel(row.from, missionStrings),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = senderColor,
                )
                if (!row.askerHandle.isNullOrBlank()) {
                    Text(
                        text = "→ ${MissionProjector.formatSenderLabel(row.askerHandle, missionStrings)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.fg2,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (row.timestampLabel.isNotEmpty()) {
                    Text(row.timestampLabel, style = MaterialTheme.typography.labelMedium, color = colors.fg3)
                }
            }
            Text(
                text = row.text,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.fg,
            )
        }
    }
}

@Composable
private fun FeedSignalRow(row: MissionFeedRow.SignalRow) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 34.dp, end = 4.dp, top = 1.dp, bottom = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = RunnerIcons.GitBranch,
            contentDescription = null,
            tint = colors.fg3,
            modifier = Modifier.size(13.dp),
        )
        val line = if (row.timestampLabel.isNotEmpty()) "${row.summary} · ${row.timestampLabel}" else row.summary
        Text(
            text = line,
            style = MaterialTheme.typography.bodySmall,
            color = colors.fg3,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FeedUnknownRow(row: MissionFeedRow.UnknownRow) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 34.dp, end = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.panel)
            .border(1.dp, colors.line, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(RunnerIcons.Info, null, tint = colors.fg3, modifier = Modifier.size(14.dp))
        Text(
            text = stringResource(
                R.string.mission_unsupported_feed_item,
                row.rawKind ?: stringResource(R.string.mission_unknown_kind),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = colors.fg3,
            modifier = Modifier.weight(1f),
        )
        if (row.timestampLabel.isNotEmpty()) {
            Text(row.timestampLabel, style = MaterialTheme.typography.labelMedium, color = colors.fg3)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun MissionComposerBar(
    missionId: String,
    hostStore: HostStore,
    members: List<MissionMemberOption>,
    draft: MissionComposeDraft,
    photoDraftController: PhotoDraftController,
    photoState: PhotoDraftState,
    online: Boolean,
    isRunning: Boolean,
    sending: Boolean,
    activeFeatures: Set<String>,
    hasKnownCapabilities: Boolean,
    connectionGeneration: Long,
    missionStrings: MissionStrings,
    onUpdateDraft: (String, List<MissionRecipientSelection>) -> Unit,
    onUpdateDraftText: (String) -> Unit,
    onSend: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val currentContext by rememberUpdatedState(context)
    val hostView = LocalView.current
    val density = LocalDensity.current

    val stopped = !isRunning
    val frozen = photoState.locked || photoState.unconfirmed
    val addEnabled = !frozen && online && isRunning && !sending
    val hostCanPostPhotos = activeFeatures.canPostPhotos()
    val liveCanPostPhotos = online && connectionGeneration != 0L && hostStore.liveFeatures.canPostPhotos()

    var plusMenuOpen by remember(missionId) { mutableStateOf(false) }
    var rosterOpen by remember(missionId) { mutableStateOf(false) }
    var pendingPickerInputs by remember(hostStore, missionId) { mutableStateOf<List<PhotoInput>?>(null) }
    val liveConnection by hostStore.connectionState.collectAsState()

    val textFieldState = remember(hostStore, missionId) {
        TextFieldState(initialText = draft.text, initialSelection = TextRange(draft.text.length))
    }

    val currentOnUpdateDraftText by rememberUpdatedState(onUpdateDraftText)

    LaunchedEffect(hostStore, missionId, textFieldState) {
        snapshotFlow { textFieldState.text.toString() }
            .distinctUntilChanged()
            .collect { text ->
                // Update ONLY text in HostStore so a racing text change can never overwrite
                // selectedRecipients with a stale pre-recomposition snapshot.
                currentOnUpdateDraftText(text)
            }
    }

    val missionDraftExternalRev by remember(hostStore, missionId) {
        hostStore.missionDraftExternalRevisions
            .map { it[missionId] ?: 0L }
            .distinctUntilChanged()
    }.collectAsState(initial = hostStore.missionDraftExternalRevisions.value[missionId] ?: 0L)

    var lastAppliedTextExternalRev by remember(hostStore, missionId) {
        mutableLongStateOf(missionDraftExternalRev)
    }

    LaunchedEffect(missionDraftExternalRev) {
        if (missionDraftExternalRev != lastAppliedTextExternalRev) {
            lastAppliedTextExternalRev = missionDraftExternalRev
            val target = hostStore.missionDrafts.value[missionId]?.text.orEmpty()
            if (textFieldState.text.toString() != target) {
                textFieldState.edit {
                    replace(0, length, target)
                    selection = TextRange(target.length)
                }
            }
        }
    }

    DisposableEffect(hostStore, missionId) {
        onDispose {
            pendingPickerInputs?.forEach { runCatching { it.cleanup() } }
            pendingPickerInputs = null
        }
    }

    val currentText = textFieldState.text.toString()
    val leadingAtHandle = remember(currentText, draft.selectedRecipients) {
        MissionProjector.extractLeadingAtHandle(
            text = currentText,
            hasExplicitRecipients = draft.selectedRecipients.isNotEmpty(),
        )
    }
    val hasBlockedLeadingAt = leadingAtHandle != null
    val hasContent = currentText.trim().isNotEmpty() || photoState.items.isNotEmpty()
    val canSend = MissionProjector.canSendMissionPost(
        online = online,
        isRunning = isRunning,
        liveFeatures = hostStore.liveFeatures,
        sending = sending,
        text = currentText,
        selectedRecipients = draft.selectedRecipients,
        unavailableRecipients = draft.unavailableRecipients,
        photoState = photoState,
    )

    val currentStopped by rememberUpdatedState(stopped)
    val currentSending by rememberUpdatedState(sending)

    fun evaluateLiveMissionPickerReady(): Triple<Boolean, Boolean, Boolean> {
        val liveConn = hostStore.connectionState.value
        val liveGen = hostStore.activeConnectionId()
        val liveOnline = liveConn is HostConnectionState.Connected
        val liveFeatures = hostStore.liveFeatures
        val liveCanPost = liveOnline && liveGen != 0L && liveFeatures.canPostPhotos()
        val liveDraftState = photoDraftController.state.value
        val liveFrozen = liveDraftState.locked || liveDraftState.unconfirmed
        val liveOverview = hostStore.overview.value
        val liveMission = liveOverview?.missions?.firstOrNull { it.id == missionId }
        val liveRunning = if (liveOverview != null) {
            liveMission != null && MissionPresentation.isMissionRunning(
                liveMission,
                liveOverview.sessions,
                hostStore.unavailableSessions.value,
            )
        } else {
            !currentStopped
        }
        val liveUnsupported = (hostStore.hasKnownCapabilities.value && !hostStore.activeFeatures.value.canPostPhotos()) ||
            (liveOnline && !liveFeatures.canPostPhotos())
        val permanentlyOffline = when (liveConn) {
            HostConnectionState.Disconnected,
            HostConnectionState.Connecting,
            is HostConnectionState.Connected,
            -> false
            is HostConnectionState.Paused,
            is HostConnectionState.RouteDisabled,
            is HostConnectionState.Revoked,
            is HostConnectionState.RelaySignedOut,
            is HostConnectionState.Error,
            -> true
        }
        val readyNow = !liveFrozen && liveRunning && !currentSending && liveCanPost
        val waitForReconnect = !readyNow && !liveFrozen && liveRunning && !liveUnsupported && !permanentlyOffline && (!liveOnline || liveGen == 0L)
        return Triple(readyNow, waitForReconnect, liveUnsupported)
    }

    fun addPhotos(inputs: List<PhotoInput>) {
        if (inputs.isEmpty()) return
        val liveDraftState = photoDraftController.state.value
        if (liveDraftState.locked || liveDraftState.unconfirmed) {
            inputs.forEach { runCatching { it.cleanup() } }
            return
        }
        val (readyNow, _, liveUnsupported) = evaluateLiveMissionPickerReady()
        if (!readyNow) {
            inputs.forEach { runCatching { it.cleanup() } }
            val msg = if (liveUnsupported) {
                currentContext.getString(R.string.photo_feed_unsupported)
            } else {
                currentContext.getString(R.string.photo_feed_connect_running)
            }
            photoDraftController.setNotice(PhotoDraftNotice.Custom(msg))
            return
        }
        photoDraftController.add(inputs)
    }

    val photoPicker = rememberPhotoPickerActions(
        destinationKey = "mission:${hostStore.fingerprint}:$missionId",
        remaining = photoState.remaining,
        onPhotosPicked = { inputs ->
            val (readyNow, waitForReconnect, _) = evaluateLiveMissionPickerReady()
            if (readyNow) {
                addPhotos(inputs)
            } else if (waitForReconnect) {
                pendingPickerInputs?.forEach { runCatching { it.cleanup() } }
                pendingPickerInputs = inputs
            } else {
                addPhotos(inputs)
            }
        },
    )

    LaunchedEffect(
        pendingPickerInputs,
        liveConnection,
        online,
        connectionGeneration,
        addEnabled,
        liveCanPostPhotos,
        stopped,
        frozen,
        hasKnownCapabilities,
        hostCanPostPhotos,
    ) {
        val pending = pendingPickerInputs ?: return@LaunchedEffect
        val (readyNow, waitForReconnect, _) = evaluateLiveMissionPickerReady()
        when {
            readyNow -> {
                pendingPickerInputs = null
                addPhotos(pending)
            }
            !waitForReconnect -> {
                pendingPickerInputs = null
                addPhotos(pending)
            }
            else -> {
                delay(8_000L)
                if (pendingPickerInputs === pending) {
                    pendingPickerInputs = null
                    addPhotos(pending)
                }
            }
        }
    }

    val receiveContentListener = rememberImageReceiveContentListener(
        enabled = !frozen && !stopped,
        onReceiveImages = { inputs -> addPhotos(inputs) },
    )

    LaunchedEffect(stopped) {
        if (stopped) {
            photoPicker.invalidate()
        }
    }

    LaunchedEffect(photoState.progress?.item, photoState.progress?.totalItems) {
        val prog = photoState.progress ?: return@LaunchedEffect
        announceForAccessibility(
            hostView,
            currentContext.getString(R.string.photo_uploading_announce, prog.item, prog.totalItems),
        )
    }

    LaunchedEffect(photoState.unconfirmed) {
        if (photoState.unconfirmed) {
            announceForAccessibility(
                hostView,
                currentContext.getString(R.string.photo_delivery_unconfirmed_title),
            )
        }
    }

    LaunchedEffect(leadingAtHandle) {
        rosterOpen = leadingAtHandle != null
    }

    val showRoster = !frozen && !stopped && rosterOpen
    val largeFont = density.fontScale >= 1.3f
    val inlineSingleChip = draft.selectedRecipients.size == 1 && photoState.items.isEmpty() && !largeFont

    val placeholder = when {
        stopped -> stringResource(R.string.mission_composer_stopped_placeholder)
        draft.selectedRecipients.isEmpty() -> missionStrings.messageCrewPlaceholder
        else -> MissionProjector.formatComposerPlaceholder(draft.recipients, missionStrings)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (stopped) 0.65f else 1f),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showRoster) {
            AddressMemberPanel(
                members = members,
                selectedRecipients = draft.selectedRecipients,
                filter = leadingAtHandle.orEmpty(),
                fromLeadingAt = leadingAtHandle != null,
                onSelectMember = { member ->
                    if (leadingAtHandle != null) {
                        val stripped = MissionProjector.stripLeadingAtToken(textFieldState.text.toString())
                        // Update store atomically FIRST before editing textFieldState so no text
                        // observer can race ahead with empty recipients.
                        onUpdateDraft(
                            stripped,
                            listOf(MissionRecipientSelection(handle = member.handle, sessionId = member.sessionId)),
                        )
                        textFieldState.edit {
                            replace(0, length, stripped)
                            selection = TextRange(stripped.length)
                        }
                        rosterOpen = false
                    } else {
                        val next = MissionProjector.toggleRecipientSelection(
                            current = draft.selectedRecipients,
                            handle = member.handle,
                            sessionId = member.sessionId,
                        )
                        onUpdateDraft(textFieldState.text.toString(), next)
                    }
                },
                onClearRecipients = {
                    onUpdateDraft(textFieldState.text.toString(), emptyList())
                    rosterOpen = false
                },
                onDismiss = { rosterOpen = false },
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(25.dp))
                .background(colors.panel)
                .border(1.dp, colors.lineStrong, RoundedCornerShape(25.dp))
                .padding(3.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (photoState.items.isNotEmpty()) {
                PhotoTray(
                    state = photoState,
                    showAddTile = false,
                    onAddLibrary = { photoPicker.launchLibrary(photoState.remaining) },
                    onAddCamera = { photoPicker.launchCamera() },
                    onRemove = { id -> photoDraftController.remove(id) },
                    onShrink = { id -> photoDraftController.shrink(id) },
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp),
                )
                if (!hostCanPostPhotos && hasKnownCapabilities) {
                    Text(
                        text = stringResource(R.string.photo_feed_unsupported_remove),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.warnText,
                        modifier = Modifier.padding(horizontal = 10.dp),
                    )
                }
            } else if (photoState.notice != null) {
                Text(
                    text = localizedPhotoNotice(photoState.notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.warnText,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }

            if (draft.hasUnavailableRecipient) {
                Text(
                    text = stringResource(R.string.mission_recipient_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.dangerText,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                )
            } else if (hasBlockedLeadingAt) {
                Text(
                    text = stringResource(R.string.mission_recipient_leading_at_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.warnText,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                )
            }

            if (draft.selectedRecipients.isNotEmpty() && !inlineSingleChip) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 8.dp, top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (recipient in draft.selectedRecipients) {
                        RecipientChip(
                            recipient = recipient,
                            unavailable = recipient.handle in draft.unavailableRecipients,
                            frozen = frozen,
                            constrainedWidth = false,
                            onRemove = {
                                val next = draft.selectedRecipients.filterNot { it.handle == recipient.handle }
                                onUpdateDraft(textFieldState.text.toString(), next)
                            },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box {
                    val addCd = if (hostCanPostPhotos) {
                        stringResource(R.string.photo_add_feed_cd)
                    } else {
                        stringResource(R.string.mission_choose_recipient_cd)
                    }
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clickable(
                                enabled = addEnabled,
                                role = Role.Button,
                                onClick = {
                                    if (hostCanPostPhotos) {
                                        plusMenuOpen = true
                                    } else {
                                        rosterOpen = !rosterOpen
                                    }
                                },
                            )
                            .semantics { contentDescription = addCd },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(colors.raised),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = RunnerIcons.Plus,
                                contentDescription = null,
                                tint = if (addEnabled) colors.fg else colors.fg3,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = plusMenuOpen,
                        onDismissRequest = { plusMenuOpen = false },
                        containerColor = colors.panel,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        DropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    imageVector = RunnerIcons.Images,
                                    contentDescription = null,
                                    tint = if (photoState.remaining > 0) colors.fg else colors.fg3,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            text = { Text(stringResource(R.string.photo_menu_library), color = if (photoState.remaining > 0) colors.fg else colors.fg3) },
                            enabled = photoState.remaining > 0 && addEnabled,
                            onClick = {
                                plusMenuOpen = false
                                photoPicker.launchLibrary(photoState.remaining)
                            },
                        )
                        DropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    imageVector = RunnerIcons.Camera,
                                    contentDescription = null,
                                    tint = if (photoState.remaining > 0) colors.fg else colors.fg3,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            text = { Text(stringResource(R.string.photo_menu_camera), color = if (photoState.remaining > 0) colors.fg else colors.fg3) },
                            enabled = photoState.remaining > 0 && addEnabled,
                            onClick = {
                                plusMenuOpen = false
                                photoPicker.launchCamera()
                            },
                        )
                        HorizontalDivider(thickness = 1.dp, color = colors.line)
                        DropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    imageVector = RunnerIcons.AtSign,
                                    contentDescription = null,
                                    tint = colors.fg,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            text = { Text(stringResource(R.string.photo_menu_address_member), color = colors.fg) },
                            enabled = addEnabled,
                            onClick = {
                                plusMenuOpen = false
                                rosterOpen = true
                            },
                        )
                    }
                }

                if (inlineSingleChip) {
                    val single = draft.selectedRecipients.first()
                    RecipientChip(
                        recipient = single,
                        unavailable = single.handle in draft.unavailableRecipients,
                        frozen = frozen,
                        constrainedWidth = true,
                        onRemove = {
                            onUpdateDraft(textFieldState.text.toString(), emptyList())
                        },
                    )
                }

                BasicTextField(
                    state = textFieldState,
                    enabled = !stopped && (online || currentText.isNotEmpty()),
                    readOnly = frozen,
                    textStyle = TextStyle(color = colors.fg, fontSize = 15.sp, lineHeight = 20.sp),
                    cursorBrush = SolidColor(colors.accent),
                    lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 1, maxHeightInLines = 5),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                        .contentReceiver(receiveContentListener)
                        .onFocusChanged { focus ->
                            if (focus.isFocused && leadingAtHandle == null) {
                                rosterOpen = false
                            }
                        }
                        .padding(horizontal = 4.dp, vertical = 10.dp),
                    decorator = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (currentText.isEmpty()) {
                                Text(
                                    text = placeholder,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.fg3,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                    },
                )

                if (hasContent && !frozen && photoState.failure == null) {
                    val sendCd = stringResource(R.string.mission_send_message_cd)
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clickable(enabled = canSend, role = Role.Button) {
                                onSend(textFieldState.text.toString())
                            }
                            .semantics { contentDescription = sendCd },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(if (canSend) colors.accentButtonBg else colors.raised),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = RunnerIcons.ArrowUp,
                                contentDescription = null,
                                tint = if (canSend) colors.accentInk else colors.fg3,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            if (photoState.locked || photoState.unconfirmed || photoState.failure != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PhotoTransferStatusBar(
                        state = photoState,
                        isTerminal = false,
                        onCancelTransfer = { photoDraftController.cancel(interrupted = false) },
                        onCheckedDestination = { photoDraftController.checkedDestination() },
                        modifier = Modifier.weight(1f),
                    )
                    if (photoState.failure != null) {
                        Button(
                            onClick = { onSend(textFieldState.text.toString()) },
                            enabled = canSend,
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accentButtonBg,
                                contentColor = colors.accentInk,
                            ),
                        ) {
                            Text(
                                text = stringResource(R.string.common_retry),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecipientChip(
    recipient: MissionRecipientSelection,
    unavailable: Boolean,
    frozen: Boolean,
    constrainedWidth: Boolean,
    onRemove: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val removeCd = if (unavailable) {
        stringResource(R.string.mission_recipient_remove_unavailable_cd, recipient.handle)
    } else {
        stringResource(R.string.mission_recipient_remove_cd, recipient.handle)
    }
    Box(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .let { if (constrainedWidth) it.widthIn(max = 124.dp) else it }
            .clickable(enabled = !frozen, role = Role.Button, onClick = onRemove)
            .semantics { contentDescription = removeCd },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(9.dp))
                .background(if (unavailable) colors.dangerTint else colors.accentTint)
                .border(
                    1.dp,
                    if (unavailable) colors.dangerBorder else colors.accentBorder,
                    RoundedCornerShape(9.dp),
                )
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (unavailable) {
                Icon(
                    imageVector = RunnerIcons.AlertTriangle,
                    contentDescription = null,
                    tint = colors.dangerText,
                    modifier = Modifier.size(13.dp),
                )
            }
            Text(
                text = "@${recipient.handle}",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = if (unavailable) colors.dangerText else colors.accentText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (!frozen) {
                Icon(
                    imageVector = RunnerIcons.Close,
                    contentDescription = null,
                    tint = if (unavailable) colors.dangerText else colors.accentText,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

@Composable
private fun AddressMemberPanel(
    members: List<MissionMemberOption>,
    selectedRecipients: List<MissionRecipientSelection>,
    filter: String,
    fromLeadingAt: Boolean,
    onSelectMember: (MissionMemberOption) -> Unit,
    onClearRecipients: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val selectedHandles = remember(selectedRecipients) { selectedRecipients.mapTo(HashSet()) { it.handle } }
    val filtered = remember(members, filter) {
        if (filter.isEmpty()) members
        else members.filter { it.handle.contains(filter, ignoreCase = true) }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(colors.panel)
            .border(1.dp, colors.lineStrong, RoundedCornerShape(18.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.photo_menu_address_member),
                style = MaterialTheme.typography.labelLarge,
                color = colors.fg2,
                modifier = Modifier.weight(1f).padding(start = 4.dp),
            )
            if (selectedRecipients.isNotEmpty() && !fromLeadingAt) {
                TextButton(
                    onClick = onClearRecipients,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.mission_recipient_crew),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.accentText,
                    )
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    imageVector = RunnerIcons.Close,
                    contentDescription = stringResource(R.string.common_cancel),
                    tint = colors.fg2,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        if (filtered.isEmpty()) {
            Text(
                text = stringResource(R.string.mission_recipient_no_match),
                style = MaterialTheme.typography.bodySmall,
                color = colors.fg3,
                modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                for (member in filtered) {
                    val isSelected = member.handle in selectedHandles
                    val memberColor = Color(PixelAvatarSpec.resolveColorHex(member.handle, colors.spec.avatar))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isSelected) colors.raised else Color.Transparent)
                            .clickable(role = Role.Button) { onSelectMember(member) }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        RoleAvatar(seed = member.handle, size = 24.dp)
                        Text(
                            text = "@${member.handle}",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = memberColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = RunnerIcons.Check,
                                contentDescription = stringResource(R.string.common_selected),
                                tint = colors.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
