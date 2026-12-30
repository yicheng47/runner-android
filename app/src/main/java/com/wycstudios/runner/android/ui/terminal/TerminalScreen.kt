package com.wycstudios.runner.android.ui.terminal

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.getSystemService
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.companion.*
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.stores.AppPreferences
import com.wycstudios.runner.android.stores.HostStore
import com.wycstudios.runner.android.stores.TerminalTypingMode
import com.wycstudios.runner.android.stores.TerminalUnavailableKind
import com.wycstudios.runner.android.terminal.ALT
import com.wycstudios.runner.android.terminal.CTRL
import com.wycstudios.runner.android.terminal.SHIFT
import com.wycstudios.runner.android.terminal.TerminalEngine
import com.wycstudios.runner.android.terminal.TerminalKey
import com.wycstudios.runner.android.terminal.view.TerminalView
import com.wycstudios.runner.android.terminal.view.readText
import com.wycstudios.runner.android.ui.components.*
import com.wycstudios.runner.android.ui.missions.MissionProjector
import com.wycstudios.runner.android.ui.missions.MissionStrings
import com.wycstudios.runner.android.ui.navigation.AppRouter
import com.wycstudios.runner.android.ui.navigation.Destination
import com.wycstudios.runner.android.ui.sessions.ActionConfirmation
import com.wycstudios.runner.android.ui.sessions.ActionConfirmationDialog
import com.wycstudios.runner.android.ui.sessions.SessionRowActions
import com.wycstudios.runner.android.ui.sessions.ValidatedWireAction
import com.wycstudios.runner.android.ui.sessions.dispatchValidatedAction
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
internal fun TerminalScreen(
    hostName: String,
    host: HostStore,
    onReconnect: () -> Unit,
    destination: Destination.Terminal,
    router: AppRouter,
    prefs: AppPreferences,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val currentContext by rememberUpdatedState(context)
    val terminalStrings = remember(context) { TerminalStrings.fromContext(context) }
    val missionStrings = remember(context) { MissionStrings.fromContext(context) }
    val scope = rememberCoroutineScope()
    val id = destination.sessionId
    val controller = remember(host, id) { host.openTerminal(id) }
    DisposableEffect(controller) {
        onDispose {
            // Navigation survives Activity recreation. Only a route change ends attachment.
            if (!destination.isSameSession(router.state.value.current)) host.releaseTerminal(id)
        }
    }
    val overview by host.overview.collectAsState()
    val unavailableSessions by host.unavailableSessions.collectAsState()
    val state by remember(controller) {
        host.terminals.map { it[id] }.distinctUntilChanged { prior, next ->
            prior?.attached == next?.attached && prior?.controller == next?.controller &&
                prior?.closedReason == next?.closedReason && prior?.snapshotInProgress == next?.snapshotInProgress
        }
    }.collectAsState(initial = null)
    val connection by host.connectionState.collectAsState()
    val session = overview?.sessions?.get(id)
    val tab = resolveTerminalTab(overview, id, destination.tabId)
    val owningTab = remember(overview, id, destination.tabId) {
        resolveOwningTerminalTab(overview, id, destination.tabId)
    }
    val paneIds = remember(tab, overview) {
        tab?.let { liveTabPaneIds(it, overview?.sessions.orEmpty()) }.orEmpty()
    }
    val features = remember(connection) {
        (connection as? HostConnectionState.Connected)?.welcome?.features.orEmpty().toSet()
    }
    val resolvedHostName = hostName.ifBlank {
        (connection as? HostConnectionState.Connected)?.welcome?.name
            ?: stringResource(R.string.common_computer_fallback)
    }
    var lastSession by remember(host, id) { mutableStateOf<Session?>(null) }
    var lastTitle by remember(host, id) { mutableStateOf<String?>(null) }
    var absent by remember(host, id) { mutableStateOf(false) }
    var failed by remember(host, id) { mutableStateOf(false) }
    var busy by remember(host, id) { mutableStateOf(false) }
    var menuPin by remember(host, id) { mutableStateOf<TerminalMenuPin?>(null) }
    var panes by remember(host, id) { mutableStateOf(false) }
    var rename by remember(host, id) { mutableStateOf<PinnedTerminalRename?>(null) }
    var pendingConfirmation by remember(host, id) { mutableStateOf<ActionConfirmation?>(null) }
    var adding by remember(host, id) { mutableStateOf(false) }

    LaunchedEffect(session, tab) {
        if (session != null) lastSession = session
        if (!tab?.name.isNullOrBlank()) lastTitle = tab?.name
    }
    LaunchedEffect(host, id, connection is HostConnectionState.Connected) {
        if (connection is HostConnectionState.Connected && session == null && lastSession == null) {
            host.refreshOverview().onSuccess { absent = id !in it.sessions }.onFailure { failed = true }
        }
    }

    val presentation = TerminalPresentation.project(
        overviewLoaded = overview != null,
        sessionId = id,
        session = session,
        tab = tab,
        lastKnownSession = lastSession,
        lastKnownTabName = lastTitle,
        confirmedAbsent = absent,
        refreshFailed = failed,
        strings = terminalStrings,
    )
    val overlay = presentation.overlay(state?.closedReason, attached = state?.attached == true)
    val online = connection is HostConnectionState.Connected
    val owner = state?.controller
    val readOnly = online && state?.attached == true && owner != Controller.You && overlay == null
    val canAddPane = remember(id, owningTab, overview, features, online) {
        canAddPaneToTerminalTab(id, owningTab, overview, features, online)
    }
    val menuActions = remember(
        id,
        overview,
        features,
        online,
        readOnly,
        overlay,
        state?.closedReason,
        state?.attached,
        unavailableSessions,
    ) {
        resolveTerminalMenuActions(
            sessionId = id,
            overview = overview,
            features = features,
            online = online,
            readOnly = readOnly,
            overlay = overlay,
            closedReason = state?.closedReason,
            attached = state?.attached == true,
            unavailableSessions = unavailableSessions,
        )
    }
    val currentMenuLive = remember(id, session, state?.closedReason, state?.attached, unavailableSessions) {
        session != null && isTerminalLiveForActions(
            sessionId = id,
            session = session,
            closedReason = state?.closedReason,
            attached = state?.attached == true,
            unavailableSessions = unavailableSessions,
        )
    }
    val currentMenuRunAction = remember(menuActions) {
        menuActions.firstOrNull { it == TerminalMenuAction.Stop || it == TerminalMenuAction.Resume }
    }

    LaunchedEffect(menuPin, id, online, menuActions, currentMenuRunAction, currentMenuLive) {
        val opened = menuPin ?: return@LaunchedEffect
        if (!online ||
            menuActions.isEmpty() ||
            opened.sessionId != id ||
            opened.runAction != currentMenuRunAction ||
            opened.isLive != currentMenuLive
        ) {
            menuPin = null
        }
    }

    LaunchedEffect(adding, canAddPane) {
        if (adding && !canAddPane) {
            adding = false
        }
    }

    LaunchedEffect(rename, id, destination.tabId, overview, features, online) {
        val activeRename = rename ?: return@LaunchedEffect
        if (!isTerminalRenameTargetValid(activeRename.target, id, destination.tabId, overview, features, online)) {
            rename = null
        }
    }

    LaunchedEffect(pendingConfirmation, overview, features, online, state?.closedReason, unavailableSessions) {
        val pending = pendingConfirmation ?: return@LaunchedEffect
        val alreadyMissing = state?.closedReason == ClosedReason.Archived ||
            unavailableSessions[id] == TerminalUnavailableKind.NotFound
        if (alreadyMissing ||
            SessionRowActions.validateConfirmation(
                confirmation = pending,
                activeHostFingerprint = destination.hostFingerprint,
                overview = overview,
                features = features,
                online = online,
                unavailableSessions = unavailableSessions,
            ) == null
        ) {
            pendingConfirmation = null
        }
    }

    fun action(block: suspend () -> Result<Unit>) {
        if (busy) return
        busy = true
        val targetController = controller
        val targetHost = host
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
                    .onSuccess { targetHost.refreshOverview() }
            } finally {
                busy = false
            }
        }
    }

    fun removeSessionAndNavigate(wireAction: ValidatedWireAction, fallbackErrorResId: Int) {
        if (busy) return
        busy = true
        val targetController = controller
        val targetHost = host
        targetController.error.value = null
        val originDestination = destination
        val originTabId = owningTab?.id ?: tab?.id ?: destination.tabId
        val removedSessionId = when (wireAction) {
            is ValidatedWireAction.ArchiveSession -> wireAction.sessionId
            is ValidatedWireAction.CloseShell -> wireAction.sessionId
            else -> id
        }
        scope.launch {
            try {
                targetHost.dispatchValidatedAction(wireAction)
                    .onFailure {
                        if (!targetController.isDisposed) {
                            targetController.error.value = it.message ?: currentContext.getString(fallbackErrorResId)
                        }
                    }
                    .onSuccess {
                        val refreshed = targetHost.refreshOverview().getOrNull() ?: targetHost.overview.value
                        when (
                            val nav = resolvePostRemovalNavigation(
                                currentDestination = router.state.value.current,
                                originDestination = originDestination,
                                removedSessionId = removedSessionId,
                                originTabId = originTabId,
                                refreshedOverview = refreshed,
                            )
                        ) {
                            PostRemovalNavigation.None -> Unit
                            PostRemovalNavigation.PopBack -> router.popBack()
                            is PostRemovalNavigation.SwitchToPane -> router.replaceTop(nav.destination)
                        }
                    }
            } finally {
                busy = false
            }
        }
    }

    fun switchTo(next: String) {
        panes = false
        if (next == id) return
        router.replaceTop(destination.copy(sessionId = next, tabId = tab?.id))
    }

    Column(Modifier.fillMaxSize().background(Color(colors.spec.terminal.background))) {
        Row(Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { router.popBack() }) {
                Icon(RunnerIcons.ArrowLeft, stringResource(R.string.common_back), Modifier.size(20.dp), tint = colors.fg)
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Row(Modifier.clip(CircleShape).clickable(enabled = tab != null) { panes = true }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    TerminalMark(
                        kind = presentation.kind,
                        handle = presentation.roleHandle,
                        runtime = presentation.runtime,
                        stopped = presentation.status.effective() == Status.Stopped,
                    )
                    Text(presentation.title, Modifier.weight(1f, fill = false), color = colors.fg,
                        fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (tab != null) Icon(RunnerIcons.ChevronDown, stringResource(R.string.terminal_switch_pane_cd), Modifier.size(14.dp), tint = colors.fg2)
                    StatusGlyph(presentation.status, presentation.unread, size = 16.dp)
                }
                DropdownMenu(expanded = panes, onDismissRequest = { panes = false },
                    modifier = Modifier.width(306.dp), containerColor = colors.panel, shape = RoundedCornerShape(18.dp)) {
                    paneIds.forEach { sid ->
                        val pane = overview?.sessions?.get(sid)
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        pane?.title?.ifBlank { null } ?: stringResource(R.string.terminal_title_default),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = colors.fg,
                                        fontSize = 14.sp,
                                    )
                                    val paneMeta = listOfNotNull(
                                        MissionProjector.formatRuntimeDisplay(pane?.runtime),
                                        pane?.status?.status?.let { MissionProjector.formatStatusLabel(it, missionStrings) },
                                    ).joinToString(" · ")
                                    Text(
                                        paneMeta,
                                        color = colors.fg2,
                                        fontSize = 12.sp,
                                    )
                                }
                            },
                            leadingIcon = {
                                TerminalMark(
                                    kind = pane?.kind,
                                    handle = pane?.roleHandle,
                                    runtime = pane?.runtime,
                                    stopped = pane?.status?.status?.effective() == Status.Stopped,
                                )
                            },
                            trailingIcon = {
                                if (sid == id) Icon(RunnerIcons.Check, stringResource(R.string.common_selected), tint = colors.accent)
                                else if (pane != null) StatusGlyph(pane.status.status, pane.status.unread)
                            },
                            modifier = Modifier.background(if (sid == id) colors.raised else Color.Transparent),
                            onClick = { switchTo(sid) },
                        )
                    }
                    HorizontalDivider(color = colors.lineStrong)
                    DropdownMenuItem(text = { Text(stringResource(R.string.terminal_add_pane_ellipsis)) }, enabled = canAddPane && !busy,
                        leadingIcon = { Icon(RunnerIcons.Plus, null) }, onClick = { panes = false; adding = true })
                }
            }
            Box {
                IconButton(
                    onClick = { menuPin = TerminalMenuPin(id, currentMenuRunAction, currentMenuLive) },
                    enabled = menuActions.isNotEmpty() && !busy,
                ) {
                    Icon(
                        RunnerIcons.MoreVert,
                        stringResource(R.string.terminal_menu_cd),
                        Modifier.size(20.dp),
                        tint = if (menuActions.isNotEmpty() && !busy) colors.fg else colors.fg3,
                    )
                }
                DropdownMenu(expanded = menuPin != null, onDismissRequest = { menuPin = null }, containerColor = colors.panel) {
                    menuActions.forEach { menuAction ->
                        when (menuAction) {
                            TerminalMenuAction.TakeControl -> DropdownMenuItem(
                                text = { Text(stringResource(R.string.terminal_take_control)) },
                                enabled = online && !busy,
                                onClick = {
                                    val activePin = menuPin ?: return@DropdownMenuItem
                                    menuPin = null
                                    val liveOnline = host.connectionState.value is HostConnectionState.Connected
                                    val liveOverview = host.overview.value
                                    val liveState = host.terminals.value[id]
                                    val liveUnavailable = host.unavailableSessions.value
                                    val pinValid = liveOnline && activePin.sessionId == id && (
                                        liveOverview == null || isTerminalMenuPinValid(
                                            pin = activePin,
                                            sessionId = id,
                                            overview = liveOverview,
                                            features = features,
                                            online = true,
                                            closedReason = liveState?.closedReason,
                                            attached = liveState?.attached == true,
                                            unavailableSessions = liveUnavailable,
                                        )
                                    )
                                    if (pinValid) {
                                        action { controller.takeControl() }
                                    }
                                },
                            )
                            TerminalMenuAction.Rename -> DropdownMenuItem(
                                text = { Text(stringResource(R.string.common_rename)) },
                                enabled = online && session != null && !busy,
                                onClick = {
                                    val activePin = menuPin ?: return@DropdownMenuItem
                                    menuPin = null
                                    val liveOnline = host.connectionState.value is HostConnectionState.Connected
                                    val liveOverview = host.overview.value
                                    val liveState = host.terminals.value[id]
                                    val liveUnavailable = host.unavailableSessions.value
                                    if ("rename" in features && isTerminalMenuPinValid(
                                            pin = activePin,
                                            sessionId = id,
                                            overview = liveOverview,
                                            features = features,
                                            online = liveOnline,
                                            closedReason = liveState?.closedReason,
                                            attached = liveState?.attached == true,
                                            unavailableSessions = liveUnavailable,
                                        )
                                    ) {
                                        val liveTab = resolveOwningTerminalTab(liveOverview, id, destination.tabId)
                                        rename = PinnedTerminalRename(
                                            target = resolveTerminalRenameTarget(id, liveTab),
                                            text = presentation.title,
                                        )
                                    }
                                },
                            )
                            TerminalMenuAction.Stop -> DropdownMenuItem(
                                text = { Text(stringResource(R.string.common_stop)) },
                                enabled = online && session != null && !busy,
                                onClick = {
                                    val activePin = menuPin ?: return@DropdownMenuItem
                                    menuPin = null
                                    val liveOnline = host.connectionState.value is HostConnectionState.Connected
                                    val liveState = host.terminals.value[id]
                                    if (canDispatchTerminalRunAction(
                                            action = TerminalMenuAction.Stop,
                                            sessionId = id,
                                            overview = host.overview.value,
                                            features = features,
                                            online = liveOnline,
                                            closedReason = liveState?.closedReason,
                                            attached = liveState?.attached == true,
                                            unavailableSessions = host.unavailableSessions.value,
                                            menuPin = activePin,
                                        )
                                    ) {
                                        action { host.stopSession(id) }
                                    }
                                },
                            )
                            TerminalMenuAction.Resume -> DropdownMenuItem(
                                text = { Text(stringResource(R.string.common_resume)) },
                                enabled = online && session != null && !busy,
                                onClick = {
                                    val activePin = menuPin ?: return@DropdownMenuItem
                                    menuPin = null
                                    val liveOnline = host.connectionState.value is HostConnectionState.Connected
                                    val liveState = host.terminals.value[id]
                                    if (canDispatchTerminalRunAction(
                                            action = TerminalMenuAction.Resume,
                                            sessionId = id,
                                            overview = host.overview.value,
                                            features = features,
                                            online = liveOnline,
                                            closedReason = liveState?.closedReason,
                                            attached = liveState?.attached == true,
                                            unavailableSessions = host.unavailableSessions.value,
                                            menuPin = activePin,
                                        )
                                    ) {
                                        action { controller.resume() }
                                    }
                                },
                            )
                            TerminalMenuAction.ArchiveChat -> DropdownMenuItem(
                                text = { Text(stringResource(R.string.common_archive), color = colors.danger) },
                                enabled = online && session != null && !busy,
                                onClick = {
                                    val activePin = menuPin ?: return@DropdownMenuItem
                                    menuPin = null
                                    val liveOnline = host.connectionState.value is HostConnectionState.Connected
                                    val liveOverview = host.overview.value
                                    val liveTab = resolveOwningTerminalTab(liveOverview, id, destination.tabId)
                                    val liveState = host.terminals.value[id]
                                    when (
                                        val decision = resolveTerminalArchiveDecision(
                                            sessionId = id,
                                            hostFingerprint = destination.hostFingerprint,
                                            hostName = resolvedHostName,
                                            tab = liveTab,
                                            overview = liveOverview,
                                            features = features,
                                            online = liveOnline,
                                            fallbackTitle = presentation.title,
                                            closedReason = liveState?.closedReason,
                                            attached = liveState?.attached == true,
                                            unavailableSessions = host.unavailableSessions.value,
                                            menuPin = activePin,
                                        )
                                    ) {
                                        TerminalArchiveDecision.Ignore -> Unit
                                        is TerminalArchiveDecision.Immediate -> removeSessionAndNavigate(
                                            wireAction = ValidatedWireAction.ArchiveSession(decision.sessionId),
                                            fallbackErrorResId = R.string.sessions_archive_failed,
                                        )
                                        is TerminalArchiveDecision.Confirm -> {
                                            pendingConfirmation = decision.confirmation
                                        }
                                    }
                                },
                            )
                            TerminalMenuAction.CloseTerminal -> DropdownMenuItem(
                                text = { Text(stringResource(R.string.sessions_action_close_terminal), color = colors.danger) },
                                enabled = online && session != null && !busy,
                                onClick = {
                                    val activePin = menuPin ?: return@DropdownMenuItem
                                    menuPin = null
                                    val liveOnline = host.connectionState.value is HostConnectionState.Connected
                                    val liveOverview = host.overview.value
                                    val liveTab = resolveOwningTerminalTab(liveOverview, id, destination.tabId)
                                    val liveState = host.terminals.value[id]
                                    pendingConfirmation = resolveTerminalCloseConfirmation(
                                        sessionId = id,
                                        hostFingerprint = destination.hostFingerprint,
                                        hostName = resolvedHostName,
                                        tab = liveTab,
                                        overview = liveOverview,
                                        features = features,
                                        online = liveOnline,
                                        fallbackTitle = presentation.title,
                                        closedReason = liveState?.closedReason,
                                        attached = liveState?.attached == true,
                                        unavailableSessions = host.unavailableSessions.value,
                                        menuPin = activePin,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = colors.line)
        TerminalPaneBody(
            host = host,
            sessionId = id,
            controller = controller,
            presentation = presentation,
            connection = connection,
            sessionPresent = session != null,
            prefs = prefs,
            busy = busy,
            onReconnect = onReconnect,
            onAction = ::action,
            onBackFromEnded = { router.popBack() },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
    }

    val activeConfirmation = pendingConfirmation
    if (activeConfirmation != null) {
        ActionConfirmationDialog(
            confirmation = activeConfirmation,
            confirmEnabled = !busy,
            onDismiss = { pendingConfirmation = null },
            onConfirm = {
                pendingConfirmation = null
                val validated = SessionRowActions.validateConfirmation(
                    confirmation = activeConfirmation,
                    activeHostFingerprint = destination.hostFingerprint,
                    overview = host.overview.value,
                    features = features,
                    online = online,
                    unavailableSessions = host.unavailableSessions.value,
                ) ?: return@ActionConfirmationDialog
                val fallbackRes = when (validated) {
                    is ValidatedWireAction.CloseShell -> R.string.sessions_close_terminal_failed
                    else -> R.string.sessions_archive_failed
                }
                removeSessionAndNavigate(validated, fallbackRes)
            },
        )
    }

    val activeRename = rename
    if (activeRename != null) {
        AlertDialog(
            onDismissRequest = { rename = null },
            title = { Text(stringResource(R.string.common_rename)) },
            text = {
                OutlinedTextField(
                    value = activeRename.text,
                    onValueChange = { rename = activeRename.copy(text = it) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = online && !busy && activeRename.text.trim().isNotEmpty(),
                    onClick = {
                        rename = null
                        val validated = validateTerminalRename(
                            pinned = activeRename,
                            sessionId = id,
                            destinationTabId = destination.tabId,
                            overview = host.overview.value,
                            features = features,
                            online = online,
                        ) ?: return@TextButton
                        action { host.dispatchValidatedAction(validated) }
                    },
                ) { Text(stringResource(R.string.common_save)) }
            },
            dismissButton = {
                TextButton(onClick = { rename = null }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
    if (adding && owningTab != null && canAddPane) {
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(stringResource(R.string.terminal_add_pane_title)) },
            text = { Text(stringResource(R.string.terminal_add_pane_body, owningTab.name.ifBlank { presentation.title })) },
            confirmButton = {
                TextButton(
                    enabled = canAddPane && !busy,
                    onClick = {
                        adding = false
                        val liveOverview = host.overview.value
                        val liveTab = resolveOwningTerminalTab(liveOverview, id, destination.tabId)
                        if (!canAddPaneToTerminalTab(id, liveTab, liveOverview, features, online) || liveTab == null) {
                            return@TextButton
                        }
                        val liveSession = liveOverview?.sessions?.get(id)
                        action {
                            runCatching {
                                val created = host.startShell(liveTab.project, liveSession?.cwd).getOrThrow().session
                                val current = host.refreshOverview().getOrThrow().tabs.firstOrNull { it.id == liveTab.id }
                                    ?: error(currentContext.getString(R.string.terminal_tab_closed_error))
                                check(!current.hasLocalFiles && current.shells.isEmpty() && id in current.panes.sessionIds()) {
                                    currentContext.getString(R.string.terminal_pane_closed_error)
                                }
                                host.updateTab(
                                    current,
                                    current.panes.splitWith(
                                        selected = id,
                                        shell = created,
                                        unknownLayoutMessage = currentContext.getString(R.string.terminal_pane_unknown_layout),
                                    ),
                                ).getOrThrow()
                                host.refreshOverview().getOrThrow()
                                switchTo(created)
                            }
                        }
                    },
                ) { Text(stringResource(R.string.terminal_new_shell)) }
            },
            dismissButton = {
                TextButton(onClick = { adding = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}

@Composable
internal fun TerminalPaneBody(
    host: HostStore,
    sessionId: String,
    controller: com.wycstudios.runner.android.terminal.TerminalController,
    presentation: TerminalPresentation,
    connection: HostConnectionState,
    sessionPresent: Boolean,
    prefs: AppPreferences,
    busy: Boolean,
    onReconnect: () -> Unit,
    onAction: (suspend () -> Result<Unit>) -> Unit,
    onBackFromEnded: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val clipboardLabel = stringResource(R.string.common_clipboard_terminal_label)
    val terminalContentDesc = stringResource(R.string.terminal_title_default)
    val copyActionLabel = stringResource(R.string.common_copy)
    val pasteActionLabel = stringResource(R.string.terminal_key_paste)
    val encodeDraftFailedMsg = stringResource(R.string.terminal_encode_draft_failed)
    val clipboard = remember { context.getSystemService<ClipboardManager>() }
    val view = remember(controller) { TerminalView(context, controller) }
    LaunchedEffect(view) { controller.revision.collect { view.refresh() } }
    LaunchedEffect(view) { controller.scrollCancellation.collect { view.onControllerScrollCancelled(it) } }
    DisposableEffect(view) {
        onDispose { view.keyboard(false) }
    }
    // Output drives the View through revision. Recompose chrome only for input and lifecycle changes.
    val state by remember(controller) {
        host.terminals.map { it[sessionId] }.distinctUntilChanged { prior, next ->
            prior?.attached == next?.attached && prior?.controller == next?.controller &&
                prior?.closedReason == next?.closedReason && prior?.snapshotInProgress == next?.snapshotInProgress &&
                prior?.draftText == next?.draftText && prior?.clipboardText == next?.clipboardText
        }
    }.collectAsState(initial = null)
    val failure by controller.error.collectAsState()
    var modifiers by remember(sessionId) { mutableIntStateOf(0) }
    var draft by rememberSaveable(sessionId) { mutableStateOf(prefs.terminalTypingMode == TerminalTypingMode.Draft) }
    var opened by rememberSaveable(sessionId) { mutableStateOf(false) }
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    LaunchedEffect(state?.clipboardText, clipboardLabel) {
        host.consumeClipboard(sessionId)?.let { clipboard?.setPrimaryClip(ClipData.newPlainText(clipboardLabel, it)) }
    }

    val overlay = presentation.overlay(state?.closedReason, attached = state?.attached == true)
    val bannerAction = presentation.bannerAction(
        overlay = overlay,
        sessionPresent = sessionPresent,
        attached = state?.attached == true,
    )
    val online = connection is HostConnectionState.Connected
    val enabled = online && overlay == null && controller.interactive
    val shell = presentation.kind == SessionKind.Shell
    val owner = state?.controller
    val readOnly = online && state?.attached == true && owner != Controller.You && overlay == null

    fun takeModifiers(): Int = modifiers.also { modifiers = 0 }

    fun press(token: String) {
        when (token) {
            "ctrl" -> {
                modifiers = modifiers xor CTRL
                return
            }
            "alt" -> {
                modifiers = modifiers xor ALT
                return
            }
        }
        view.flushComposing()
        val bytes = encodeKeyBarToken(
            engine = controller.engine,
            token = token,
            mods = takeModifiers(),
            clipboardText = { clipboard?.readText(context).orEmpty() },
        )
        if (bytes.isNotEmpty()) controller.send(bytes)
    }

    LaunchedEffect(enabled, draft, overlay) {
        if (overlay != null || (!opened && !prefs.terminalKeyboardOnOpen)) view.keyboard(false)
        if (enabled && !draft) {
            view.requestFocus()
            if (!opened && prefs.terminalKeyboardOnOpen) view.post { view.keyboard(true) }
            opened = true
        }
    }

    Column(modifier = modifier.background(Color(colors.spec.terminal.background))) {
        if (!online || readOnly || failure != null) {
            Row(
                Modifier.fillMaxWidth().background(colors.panel).padding(start = 14.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val label = when (owner) {
                    Controller.Desktop -> stringResource(R.string.terminal_desktop_has_control)
                    is Controller.Browser -> stringResource(R.string.terminal_browser_has_control, owner.name)
                    else -> stringResource(R.string.terminal_read_only)
                }
                val message = when {
                    connection is HostConnectionState.Connecting -> stringResource(R.string.conn_connecting)
                    !online -> stringResource(R.string.conn_disconnected)
                    else -> failure ?: label
                }
                Text(
                    message,
                    Modifier.weight(1f).padding(vertical = 8.dp),
                    color = colors.warnText,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (connection.canReconnectTerminal()) TextButton(onClick = onReconnect) { Text(stringResource(R.string.conn_reconnect)) }
                if (readOnly) TextButton(onClick = { onAction { controller.takeControl() } }) { Text(stringResource(R.string.terminal_take_control)) }
                if (online && failure != null) {
                    TextButton(
                        onClick = {
                            controller.error.value = null
                            if (bannerAction == TerminalBannerAction.RetryAttach) controller.attach()
                        },
                    ) {
                        Text(
                            if (bannerAction == TerminalBannerAction.RetryAttach) stringResource(R.string.common_retry)
                            else stringResource(R.string.common_dismiss),
                        )
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            key(controller) {
                AndroidView(
                    factory = { view },
                    modifier = Modifier.fillMaxSize(),
                    update = {
                        it.contentDescription = terminalContentDesc
                        it.clipboardLabel = clipboardLabel
                        it.copyLabel = copyActionLabel
                        it.pasteLabel = pasteActionLabel
                        it.canAttach = state != null && sessionPresent && online && overlay == null && failure == null
                        it.onKey = { key, mods -> controller.send(controller.engine.key(key, mods or takeModifiers())) }
                        it.onText = { text, mods -> controller.send(controller.engine.text(text, mods or takeModifiers())) }
                        it.live = enabled && !draft
                        it.configure(prefs, colors.spec)
                        it.viewport()
                    },
                )
            }
            if (!sessionPresent && overlay == null) Text(presentation.title, color = colors.fg2)
            if (overlay != null) {
                EndedCard(
                    overlay = overlay,
                    enabled = online && !busy,
                    onBack = onBackFromEnded,
                    onResume = { onAction { controller.resume() } },
                )
            }
        }
        if (draft && overlay == null) {
            val text = state?.draftText.orEmpty()
            DraftPanel(
                text = text,
                enabled = enabled,
                showKeyboard = opened || prefs.terminalKeyboardOnOpen,
                onChange = { host.updateDraft(sessionId, it) },
                onCancel = { draft = false; view.keyboard(false) },
                onSend = {
                    val paste = controller.engine.paste(text)
                    val enter = controller.engine.key(TerminalKey.Enter)
                    if (paste.isNotEmpty() && enter.isNotEmpty()) {
                        controller.send(paste + enter, text)
                        draft = false
                    } else {
                        controller.error.value = encodeDraftFailedMsg
                    }
                },
            )
        } else {
            if (presentation.status == Status.NeedsYou && overlay == null) {
                HorizontalDivider(color = colors.line)
                Text(
                    text = stringResource(R.string.terminal_needs_you_hint),
                    color = colors.fg2,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.bg)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
            KeyBar(
                keys = when {
                    presentation.status == Status.NeedsYou -> listOf("up", "down", "return", "esc")
                    shell -> prefs.shellKeyRow
                    else -> prefs.agentKeyRow
                },
                enabled = enabled,
                docked = keyboard,
                mods = modifiers,
                moreKeys = if (presentation.status == Status.NeedsYou) null else terminalMoreKeys(shell),
                onKey = ::press,
                onDraft = { modifiers = 0; opened = true; draft = true },
                onKeyboard = { view.keyboard(!keyboard) },
            )
        }
    }
}

internal fun encodeKeyBarToken(
    engine: TerminalEngine,
    token: String,
    mods: Int = 0,
    clipboardText: () -> String = { "" },
): ByteArray = when (token) {
    "ctrl", "alt" -> byteArrayOf()
    "paste" -> engine.paste(clipboardText())
    "esc" -> engine.key(TerminalKey.Escape, mods)
    "return" -> engine.key(TerminalKey.Enter, mods)
    "tab", "^I" -> engine.key(TerminalKey.Tab, mods)
    "shiftTab" -> engine.key(TerminalKey.Tab, mods or SHIFT)
    "up" -> engine.key(TerminalKey.Up, mods)
    "down" -> engine.key(TerminalKey.Down, mods)
    "left" -> engine.key(TerminalKey.Left, mods)
    "right" -> engine.key(TerminalKey.Right, mods)
    "|", "/", "@", "~" -> engine.text(token, mods)
    else -> if (token.startsWith("^") && token.length == 2) {
        engine.text(token.drop(1).lowercase(), mods or CTRL)
    } else {
        byteArrayOf()
    }
}

@Composable
private fun TerminalMark(
    kind: SessionKind?,
    handle: String?,
    runtime: String?,
    stopped: Boolean = false,
) {
    when {
        kind == SessionKind.Shell -> RuntimeMark(runtime = "shell", size = 18.dp, stopped = stopped)
        !handle.isNullOrBlank() -> RoleAvatar(handle, size = 20.dp, stopped = stopped)
        else -> RuntimeMark(runtime = runtime, size = 18.dp, stopped = stopped)
    }
}

@Composable
private fun EndedCard(overlay: TerminalOverlay, enabled: Boolean, onBack: () -> Unit, onResume: () -> Unit) {
    val colors = RunnerThemeTokens.colors
    val stopped = overlay == TerminalOverlay.Stopped
    Box(Modifier.fillMaxSize().background(colors.bg.copy(alpha = .8f)).padding(22.dp), contentAlignment = Alignment.Center) {
        Surface(color = colors.panel, shape = RoundedCornerShape(22.dp), shadowElevation = 10.dp) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(RunnerIcons.StopSquare, null, tint = colors.fg2)
                Text(
                    if (stopped) stringResource(R.string.terminal_chat_stopped_title)
                    else stringResource(R.string.terminal_session_ended_title),
                    color = colors.fg,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (stopped) stringResource(R.string.terminal_chat_stopped_body)
                    else stringResource(R.string.terminal_session_ended_body),
                    color = colors.fg2,
                    fontSize = 14.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Button(onClick = if (stopped) onResume else onBack, enabled = !stopped || enabled,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.accentInk)) {
                    if (stopped) {
                        Icon(RunnerIcons.Play, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(if (stopped) stringResource(R.string.common_resume) else stringResource(R.string.common_back))
                }
            }
        }
    }
}
