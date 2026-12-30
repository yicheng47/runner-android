package com.wycstudios.runner.android.ui.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.getSystemService
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.companion.*
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.photos.PhotoDeliveryResult
import com.wycstudios.runner.android.services.photos.PhotoInput
import com.wycstudios.runner.android.services.photos.PhotoUriReader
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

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
        val reviewDestinationTitle = remember(session, owningTab, presentation.title) {
            if (session != null) paneIdentityTitle(session, owningTab, presentation.title) else presentation.title
        }
        TerminalPaneBody(
            hostName = resolvedHostName,
            host = host,
            sessionId = id,
            controller = controller,
            presentation = presentation,
            reviewDestinationTitle = reviewDestinationTitle,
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
    hostName: String,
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
    reviewDestinationTitle: String = presentation.title,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val currentContext by rememberUpdatedState(context)
    val hostView = LocalView.current
    val imeController = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val clipboardLabel = stringResource(R.string.common_clipboard_terminal_label)
    val terminalContentDesc = stringResource(R.string.terminal_title_default)
    val copyActionLabel = stringResource(R.string.common_copy)
    val pasteActionLabel = stringResource(R.string.terminal_key_paste)
    val encodeDraftFailedMsg = stringResource(R.string.terminal_encode_draft_failed)
    val clipboard = remember { context.getSystemService<ClipboardManager>() }
    val view = remember(controller) { TerminalView(context, controller) }
    val photoDraftController = remember(host, sessionId) { host.terminalPhotoDraft(sessionId) }
    val photoState by photoDraftController.state.collectAsState()
    val activeFeatures by host.activeFeatures.collectAsState()
    val hasKnownCapabilities by host.hasKnownCapabilities.collectAsState()
    val connectionGeneration by host.connectionGeneration.collectAsState()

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
                prior?.draftExternalRevision == next?.draftExternalRevision && prior?.clipboardText == next?.clipboardText &&
                prior?.returnToDraftAfterReview == next?.returnToDraftAfterReview &&
                prior?.returnKeyboardOpenAfterReview == next?.returnKeyboardOpenAfterReview
        }
    }.collectAsState(initial = null)
    val failure by controller.error.collectAsState()
    var modifiers by remember(sessionId) { mutableIntStateOf(0) }
    var draft by rememberSaveable(sessionId) { mutableStateOf(prefs.terminalTypingMode == TerminalTypingMode.Draft) }
    var opened by rememberSaveable(sessionId) { mutableStateOf(false) }
    var draftFocusOnOpen by rememberSaveable(sessionId) { mutableStateOf(prefs.terminalKeyboardOnOpen) }
    var sendingDraft by remember(sessionId) { mutableStateOf(false) }
    var photoUnavailableMessage by remember(sessionId) { mutableStateOf<String?>(null) }
    var pastedNotice by remember(sessionId) { mutableStateOf<String?>(null) }
    var pendingPickerInputs by remember(host, sessionId) { mutableStateOf<List<PhotoInput>?>(null) }
    var prePickerKeyboardOpen by rememberSaveable(sessionId) { mutableStateOf<Boolean?>(null) }
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    val draftFieldState = remember(host, sessionId) {
        val initial = host.terminals.value[sessionId]
        val text = initial?.draftText.orEmpty()
        val sel = if (initial != null && initial.draftSelectionStart >= 0 && initial.draftSelectionEnd >= 0) {
            TextRange(
                initial.draftSelectionStart.coerceIn(0, text.length),
                initial.draftSelectionEnd.coerceIn(0, text.length),
            )
        } else {
            TextRange(text.length)
        }
        TextFieldState(initialText = text, initialSelection = sel)
    }

    LaunchedEffect(host, sessionId, draftFieldState) {
        snapshotFlow {
            Triple(
                draftFieldState.text.toString(),
                draftFieldState.selection.start,
                draftFieldState.selection.end,
            )
        }.distinctUntilChanged().collect { (text, selStart, selEnd) ->
            host.updateDraft(sessionId, text, selStart, selEnd)
        }
    }

    var lastAppliedDraftExternalRev by remember(host, sessionId) {
        mutableLongStateOf(host.terminals.value[sessionId]?.draftExternalRevision ?: 0L)
    }

    LaunchedEffect(state?.draftExternalRevision) {
        val extRev = state?.draftExternalRevision ?: 0L
        if (extRev != lastAppliedDraftExternalRev) {
            lastAppliedDraftExternalRev = extRev
            val saved = host.terminals.value[sessionId]
            val target = saved?.draftText.orEmpty()
            if (draftFieldState.text.toString() != target) {
                val start = (saved?.draftSelectionStart?.takeIf { it >= 0 } ?: target.length).coerceIn(0, target.length)
                val end = (saved?.draftSelectionEnd?.takeIf { it >= 0 } ?: start).coerceIn(0, target.length)
                draftFieldState.edit {
                    replace(0, length, target)
                    selection = TextRange(start, end)
                }
            }
        }
    }

    LaunchedEffect(state?.clipboardText, clipboardLabel) {
        host.consumeClipboard(sessionId)?.let { clipboard?.setPrimaryClip(ClipData.newPlainText(clipboardLabel, it)) }
    }

    LaunchedEffect(pastedNotice) {
        if (pastedNotice != null) {
            delay(3_500L)
            pastedNotice = null
        }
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
    val answering = !shell && presentation.status.effective() == Status.NeedsYou && overlay == null
    val owner = state?.controller
    val readOnly = online && state?.attached == true && owner != Controller.You && overlay == null
    val hostSupportsPastePhotos = activeFeatures.canPastePhotos()
    val unsupportedHost = hasKnownCapabilities && !hostSupportsPastePhotos
    val liveSupportsPastePhotos = online && host.liveFeatures.canPastePhotos() && connectionGeneration != 0L
    val photoEligible = liveSupportsPastePhotos && enabled && !answering && !busy && sessionPresent
    val reviewing = photoState.items.isNotEmpty()
    val transferLocked = photoState.locked

    val currentPhotoEligible by rememberUpdatedState(photoEligible)
    val currentUnsupportedHost by rememberUpdatedState(unsupportedHost)
    val currentDraft by rememberUpdatedState(draft)
    val currentKeyboard by rememberUpdatedState(keyboard)
    val currentReviewing by rememberUpdatedState(reviewing)
    val currentPhotoState by rememberUpdatedState(photoState)
    val currentBusy by rememberUpdatedState(busy)
    val currentPresentation by rememberUpdatedState(presentation)

    // Pause all NEW terminal input during photo transfer without dropping or truncating prior queued writes.
    SideEffect {
        controller.inputPaused = transferLocked
    }
    DisposableEffect(controller) {
        onDispose { controller.inputPaused = false }
    }
    DisposableEffect(host, sessionId) {
        onDispose {
            pendingPickerInputs?.forEach { runCatching { it.cleanup() } }
            pendingPickerInputs = null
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

    fun evaluateLivePickerRecovery(): TerminalPickerRecoveryDecision {
        val liveConn = host.connectionState.value
        val liveGen = host.activeConnectionId()
        val liveTerm = host.terminals.value[sessionId]
        val liveOv = host.overview.value
        val liveSession = liveOv?.sessions?.get(sessionId)
        val liveOverlay = currentPresentation.overlay(liveTerm?.closedReason, attached = liveTerm?.attached == true)
        val liveDraftState = photoDraftController.state.value
        return resolveTerminalPhotoPickerRecovery(
            connection = liveConn,
            connectionGeneration = liveGen,
            hasKnownCapabilities = host.hasKnownCapabilities.value,
            activeFeatures = host.activeFeatures.value,
            liveFeatures = host.liveFeatures,
            terminalState = liveTerm,
            sessionPresent = liveSession != null,
            overlayPresent = liveOverlay != null,
            controllerDisposed = controller.isDisposed,
            controllerError = controller.error.value,
            busy = currentBusy,
            isAnsweringPrompt = host.isTerminalAnsweringPrompt(sessionId),
            draftLockedOrUnconfirmed = liveDraftState.locked || liveDraftState.unconfirmed,
            canDispatchPhotoPaste = host.canDispatchTerminalPhotoPaste(sessionId, liveGen),
        )
    }

    fun addPhotos(inputs: List<PhotoInput>, fromPicker: Boolean = false): Boolean {
        if (inputs.isEmpty()) return false
        val savedPickerKeyboard = if (fromPicker) prePickerKeyboardOpen else null
        if (fromPicker) prePickerKeyboardOpen = null
        val liveDraftState = photoDraftController.state.value
        val liveEligibleNow = evaluateLivePickerRecovery() == TerminalPickerRecoveryDecision.AcceptNow
        if (!liveEligibleNow || liveDraftState.locked || liveDraftState.unconfirmed) {
            inputs.forEach { runCatching { it.cleanup() } }
            val liveUnsupported = (host.hasKnownCapabilities.value && !host.activeFeatures.value.canPastePhotos()) ||
                (host.connectionState.value is HostConnectionState.Connected && !host.liveFeatures.canPastePhotos())
            photoUnavailableMessage = if (liveUnsupported || currentUnsupportedHost) {
                currentContext.getString(R.string.photo_terminal_unsupported)
            } else {
                currentContext.getString(R.string.photo_terminal_ineligible)
            }
            return false
        }
        if (inputs.size > liveDraftState.remaining) {
            if (currentReviewing) {
                photoDraftController.add(inputs)
            } else {
                inputs.forEach { runCatching { it.cleanup() } }
                photoUnavailableMessage = currentContext.getString(R.string.photo_limit_count)
            }
            return false
        }
        if (!currentReviewing) {
            host.setReviewReturnState(
                sessionId = sessionId,
                returnToDraft = currentDraft,
                returnKeyboardOpen = savedPickerKeyboard ?: currentKeyboard,
            )
            if (currentDraft) {
                host.updateDraft(
                    sessionId = sessionId,
                    draftText = draftFieldState.text.toString(),
                    selectionStart = draftFieldState.selection.start,
                    selectionEnd = draftFieldState.selection.end,
                )
            }
        }
        modifiers = 0
        photoDraftController.add(inputs)
        return true
    }

    val photoPicker = rememberPhotoPickerActions(
        destinationKey = "terminal:${host.fingerprint}:$sessionId",
        remaining = photoState.remaining,
        onPhotosPicked = { inputs ->
            when (evaluateLivePickerRecovery()) {
                TerminalPickerRecoveryDecision.AcceptNow -> addPhotos(inputs, fromPicker = true)
                TerminalPickerRecoveryDecision.WaitForRecovery -> {
                    // Full-screen camera or picker can stop MainActivity and trigger background
                    // detach/disconnect; hold the result across disconnected -> attached/None ->
                    // snapshot completion -> Controller.You (without implicitly taking control).
                    pendingPickerInputs?.forEach { runCatching { it.cleanup() } }
                    pendingPickerInputs = inputs
                }
                TerminalPickerRecoveryDecision.Reject -> addPhotos(inputs, fromPicker = true)
            }
        },
        onPickerCancelled = {
            prePickerKeyboardOpen = null
        },
    )

    fun launchLibraryWithSavedKeyboard() {
        if (!currentReviewing) prePickerKeyboardOpen = currentKeyboard
        photoPicker.launchLibrary(photoState.remaining)
    }

    fun launchCameraWithSavedKeyboard() {
        if (!currentReviewing) prePickerKeyboardOpen = currentKeyboard
        photoPicker.launchCamera()
    }

    // Settle held picker/camera results after foreground reconnect/reattach using live store state,
    // treating attached/Controller.None and snapshotInProgress as transient while rejecting
    // confirmed Desktop/Browser control, NeedsYou, ended session, or unsupported hosts.
    LaunchedEffect(
        pendingPickerInputs,
        connection,
        connectionGeneration,
        state?.attached,
        state?.controller,
        state?.snapshotInProgress,
        state?.closedReason,
        sessionPresent,
        photoEligible,
        answering,
        overlay,
        activeFeatures,
        hasKnownCapabilities,
        failure,
        busy,
        photoState.locked,
        photoState.unconfirmed,
    ) {
        val pending = pendingPickerInputs ?: return@LaunchedEffect
        when (evaluateLivePickerRecovery()) {
            TerminalPickerRecoveryDecision.AcceptNow -> {
                pendingPickerInputs = null
                addPhotos(pending, fromPicker = true)
            }
            TerminalPickerRecoveryDecision.Reject -> {
                pendingPickerInputs = null
                addPhotos(pending, fromPicker = true)
            }
            TerminalPickerRecoveryDecision.WaitForRecovery -> {
                delay(8_000L)
                if (pendingPickerInputs === pending) {
                    pendingPickerInputs = null
                    addPhotos(pending, fromPicker = true)
                }
            }
        }
    }

    // Invalidate pending picker/camera requests only when the session itself ends.
    LaunchedEffect(overlay) {
        if (overlay != null) {
            photoPicker.invalidate()
        }
    }

    fun takeModifiers(): Int = modifiers.also { modifiers = 0 }

    fun insertAtDraftCursor(inserted: String) {
        if (inserted.isEmpty()) return
        draftFieldState.edit {
            val start = selection.min.coerceIn(0, length)
            val end = selection.max.coerceIn(start, length)
            replace(start, end, inserted)
            val cursor = (start + inserted.length).coerceIn(0, length)
            selection = TextRange(cursor)
        }
    }

    fun pastePlainText(text: String) {
        if (text.isEmpty() || transferLocked) return
        if (draft && !reviewing) {
            insertAtDraftCursor(text)
        } else {
            view.flushComposing()
            val bytes = controller.engine.paste(text)
            if (bytes.isNotEmpty()) controller.send(bytes)
        }
    }

    fun press(token: String) {
        if (transferLocked) return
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
        if (token == "paste") {
            val clipImages = extractImageInputsFromClipboard(context, clipboard)
            if (clipImages.isNotEmpty()) {
                addPhotos(clipImages)
                return
            }
            val text = clipboard?.readText(context).orEmpty()
            pastePlainText(text)
            return
        }
        if (draft && !reviewing && modifiers == 0 && token in setOf("/", "@", "|", "~")) {
            insertAtDraftCursor(token)
            return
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

    fun restoreAfterReview() {
        val saved = host.terminals.value[sessionId]
        val shouldReturnToDraft = saved?.returnToDraftAfterReview == true
        val shouldRestoreKeyboard = saved?.returnKeyboardOpenAfterReview == true
        host.setReviewReturnState(sessionId, returnToDraft = false, returnKeyboardOpen = false)
        draftFocusOnOpen = shouldRestoreKeyboard
        draft = shouldReturnToDraft
        if (!shouldReturnToDraft) {
            view.requestFocus()
            if (shouldRestoreKeyboard) {
                view.post { view.keyboard(true) }
            }
        }
    }

    fun deliverPhotos() {
        val gen = host.activeConnectionId()
        if (!photoEligible || gen == 0L || !photoState.ready) return
        host.startPasteTerminalPhotos(
            sessionId = sessionId,
            generation = gen,
        )
    }

    LaunchedEffect(photoState.lastCompletion?.id) {
        val completion = photoState.lastCompletion ?: return@LaunchedEffect
        photoDraftController.consumeCompletion(completion.id)
        when (val result = completion.result) {
            is PhotoDeliveryResult.Confirmed -> {
                val msg = currentContext.resources.getQuantityString(
                    R.plurals.photo_pasted_paths,
                    result.count,
                    result.count,
                )
                pastedNotice = msg
                announceForAccessibility(hostView, msg)
                restoreAfterReview()
            }
            is PhotoDeliveryResult.Failed -> {
                val msg = result.message ?: currentContext.getString(R.string.photo_upload_interrupted)
                announceForAccessibility(hostView, msg)
            }
            PhotoDeliveryResult.Unconfirmed, PhotoDeliveryResult.Cancelled -> Unit
        }
    }

    LaunchedEffect(enabled, draft, reviewing, overlay) {
        if (overlay != null) {
            view.keyboard(false)
            return@LaunchedEffect
        }
        if (!opened) {
            if (!prefs.terminalKeyboardOnOpen) view.keyboard(false)
            if (enabled && !reviewing) {
                if (!draft) {
                    view.requestFocus()
                    if (prefs.terminalKeyboardOnOpen) view.post { view.keyboard(true) }
                }
                opened = true
            }
        } else if (enabled && !draft && !reviewing) {
            view.requestFocus()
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
                        it.onPasteText = { text -> pastePlainText(text) }
                        it.onPastePhotos = { images -> addPhotos(images) }
                        it.onCommitImage = { uri: Uri, release: () -> Unit ->
                            val released = AtomicBoolean(false)
                            val releaseOnce = {
                                if (released.compareAndSet(false, true)) release()
                            }
                            val appCtx = currentContext.applicationContext
                            val name = runCatching { PhotoUriReader.resolveDisplayName(appCtx.contentResolver, uri) }.getOrDefault("Photo")
                            val input = PhotoInput(
                                name = name,
                                cleanup = releaseOnce,
                            ) {
                                withContext(Dispatchers.IO) {
                                    PhotoUriReader.readBounded(appCtx.contentResolver, uri)
                                }
                            }
                            addPhotos(listOf(input))
                        }
                        it.inputPaused = reviewing || transferLocked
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

        val activePastedNotice = pastedNotice
        if (activePastedNotice != null && overlay == null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.accentTint)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(RunnerIcons.Check, null, tint = colors.accentText, modifier = Modifier.size(16.dp))
                Text(
                    text = activePastedNotice,
                    color = colors.accentText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        if (reviewing && overlay == null) {
            HorizontalDivider(color = colors.line)
            TerminalPhotoReviewPanel(
                hostName = hostName,
                sessionTitle = reviewDestinationTitle,
                state = photoState,
                eligible = photoEligible,
                unsupported = unsupportedHost,
                onAddLibrary = ::launchLibraryWithSavedKeyboard,
                onAddCamera = ::launchCameraWithSavedKeyboard,
                onRemove = { itemId ->
                    photoDraftController.remove(itemId)
                    if (photoDraftController.state.value.items.isEmpty()) {
                        restoreAfterReview()
                    }
                },
                onShrink = { itemId -> photoDraftController.shrink(itemId) },
                onCancelReview = {
                    photoDraftController.discard()
                    restoreAfterReview()
                },
                onCancelTransfer = { photoDraftController.cancel(interrupted = false) },
                onCheckedDestination = { photoDraftController.checkedDestination() },
                onPastePhotos = ::deliverPhotos,
            )
        } else if (draft && overlay == null) {
            HorizontalDivider(color = colors.line)
            DraftPanel(
                textFieldState = draftFieldState,
                sendEnabled = enabled && !answering && !sendingDraft && !transferLocked,
                showKeyboard = draftFocusOnOpen,
                showPhotoButton = hostSupportsPastePhotos && !answering,
                photosEnabled = photoEligible && photoState.remaining > 0,
                onAddLibrary = ::launchLibraryWithSavedKeyboard,
                onAddCamera = ::launchCameraWithSavedKeyboard,
                onReceiveImages = { images -> addPhotos(images) },
                onCancel = {
                    host.clearDraft(sessionId)
                    draftFieldState.edit { replace(0, length, "") }
                    opened = true
                    draft = false
                    imeController?.hide()
                    view.keyboard(false)
                },
                onSend = {
                    if (sendingDraft || !enabled || answering || transferLocked) return@DraftPanel
                    val textToSend = draftFieldState.text.toString()
                    if (textToSend.isEmpty()) return@DraftPanel
                    host.updateDraft(
                        sessionId = sessionId,
                        draftText = textToSend,
                        selectionStart = draftFieldState.selection.start,
                        selectionEnd = draftFieldState.selection.end,
                    )
                    val paste = controller.engine.paste(textToSend)
                    val enter = controller.engine.key(TerminalKey.Enter)
                    if (paste.isEmpty() || enter.isEmpty()) {
                        controller.error.value = encodeDraftFailedMsg
                        return@DraftPanel
                    }
                    sendingDraft = true
                    scope.launch {
                        try {
                            controller.sendDraftAndAwait(paste + enter, textToSend)
                                .onSuccess {
                                    opened = true
                                    draft = false
                                    imeController?.hide()
                                    view.keyboard(false)
                                }
                        } finally {
                            sendingDraft = false
                        }
                    }
                },
            )
        }

        if (overlay == null) {
            if (answering && !draft && !reviewing) {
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
            val keyBarInDraftMode = draft || (reviewing && state?.returnToDraftAfterReview == true)
            val keyBarEnabled = when {
                transferLocked -> false
                reviewing -> answering && enabled
                else -> enabled
            }
            KeyBar(
                keys = when {
                    answering -> listOf("up", "down", "return", "esc")
                    shell -> prefs.shellKeyRow
                    else -> prefs.agentKeyRow
                },
                enabled = keyBarEnabled,
                docked = keyboard,
                mods = modifiers,
                moreKeys = if (answering) null else terminalMoreKeys(shell),
                draftMode = keyBarInDraftMode,
                showAddMenu = hostSupportsPastePhotos && !answering,
                photosEnabled = photoEligible && photoState.remaining > 0,
                onKey = ::press,
                onDraft = { modifiers = 0; draftFocusOnOpen = true; opened = true; draft = true },
                onAddLibrary = ::launchLibraryWithSavedKeyboard,
                onAddCamera = ::launchCameraWithSavedKeyboard,
                onLive = {
                    modifiers = 0
                    opened = true
                    draft = false
                    view.requestFocus()
                },
                onKeyboard = { view.keyboard(!keyboard) },
            )
        }
    }

    val warning = photoUnavailableMessage
    if (warning != null) {
        AlertDialog(
            onDismissRequest = { photoUnavailableMessage = null },
            title = { Text(stringResource(R.string.photo_unavailable_title)) },
            text = { Text(warning) },
            confirmButton = {
                TextButton(onClick = { photoUnavailableMessage = null }) {
                    Text(stringResource(R.string.common_close))
                }
            },
        )
    }
}

internal enum class TerminalPickerRecoveryDecision {
    AcceptNow,
    WaitForRecovery,
    Reject,
}

/**
 * Pure foreground recovery decision for terminal photo picker and camera results.
 * Treats detached, disconnected/connecting, `attached=true` with `Controller.None` (awaiting
 * `Resized`), and `snapshotInProgress=true` as transient recovery states while immediately
 * rejecting confirmed competing owners (`Desktop`/`Browser`), pending prompts, ended sessions,
 * or unsupported hosts.
 */
internal fun resolveTerminalPhotoPickerRecovery(
    connection: HostConnectionState,
    connectionGeneration: Long,
    hasKnownCapabilities: Boolean,
    activeFeatures: Set<String>,
    liveFeatures: Set<String>,
    terminalState: com.wycstudios.runner.android.stores.TerminalSessionState?,
    sessionPresent: Boolean,
    overlayPresent: Boolean,
    controllerDisposed: Boolean,
    controllerError: String?,
    busy: Boolean,
    isAnsweringPrompt: Boolean,
    draftLockedOrUnconfirmed: Boolean,
    canDispatchPhotoPaste: Boolean,
): TerminalPickerRecoveryDecision {
    if (controllerDisposed || overlayPresent || draftLockedOrUnconfirmed || isAnsweringPrompt) {
        return TerminalPickerRecoveryDecision.Reject
    }
    if (terminalState?.closedReason != null || controllerError != null) {
        return TerminalPickerRecoveryDecision.Reject
    }
    if (hasKnownCapabilities && !activeFeatures.canPastePhotos()) {
        return TerminalPickerRecoveryDecision.Reject
    }
    if (connection is HostConnectionState.Connected && !liveFeatures.canPastePhotos()) {
        return TerminalPickerRecoveryDecision.Reject
    }
    val confirmedCompetingOwner = terminalState?.attached == true &&
        (terminalState.controller == Controller.Desktop || terminalState.controller is Controller.Browser)
    if (confirmedCompetingOwner) {
        return TerminalPickerRecoveryDecision.Reject
    }
    val permanentlyOffline = when (connection) {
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
    if (permanentlyOffline) {
        return TerminalPickerRecoveryDecision.Reject
    }
    if (connection is HostConnectionState.Connected &&
        connectionGeneration != 0L &&
        sessionPresent &&
        !busy &&
        canDispatchPhotoPaste
    ) {
        return TerminalPickerRecoveryDecision.AcceptNow
    }
    return TerminalPickerRecoveryDecision.WaitForRecovery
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
