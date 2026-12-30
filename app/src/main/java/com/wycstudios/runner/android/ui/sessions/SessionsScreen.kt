package com.wycstudios.runner.android.ui.sessions

import android.animation.ValueAnimator
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.Computer
import com.wycstudios.runner.android.models.DirectProbeFailureKind
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.companion.Catalog
import com.wycstudios.runner.android.models.companion.CatalogCrew
import com.wycstudios.runner.android.models.companion.CatalogRole
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.Project
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.stores.HostStore
import com.wycstudios.runner.android.stores.TerminalUnavailableKind
import com.wycstudios.runner.android.stores.Hosts
import com.wycstudios.runner.android.ui.components.BannerTone
import com.wycstudios.runner.android.ui.components.CrewAvatarGrid
import com.wycstudios.runner.android.ui.components.RoleAvatar
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerPrimaryButton
import com.wycstudios.runner.android.ui.components.RunnerStatusBanner
import com.wycstudios.runner.android.ui.components.RuntimeMark
import com.wycstudios.runner.android.ui.components.StatusGlyph
import com.wycstudios.runner.android.ui.components.platformIcon
import com.wycstudios.runner.android.ui.i18n.LocalValidationMessages
import com.wycstudios.runner.android.ui.i18n.LocalValidationStrings
import com.wycstudios.runner.android.ui.navigation.AppNavState
import com.wycstudios.runner.android.ui.navigation.AppRouter
import com.wycstudios.runner.android.ui.navigation.CreateSheetDraft
import com.wycstudios.runner.android.ui.navigation.Destination
import com.wycstudios.runner.android.ui.navigation.SessionsView
import com.wycstudios.runner.android.ui.permissions.LocalNetworkPermission
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionsScreen(
    hosts: Hosts,
    router: AppRouter,
    navState: AppNavState,
    isSignedIn: Boolean,
    showUpdateDot: Boolean = false,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val resources = LocalResources.current
    val validationStrings = remember(resources) { LocalValidationStrings.fromResources(resources) }
    val resolvedDeepLinkError = navState.deepLinkError?.let { raw ->
        LocalValidationMessages.resolvePairingError(
            error = navState.deepLinkErrorKind,
            rawMessage = raw,
            fallback = raw,
            strings = validationStrings,
        )
    }
    val scope = rememberCoroutineScope()
    val computers by hosts.computers.collectAsState()
    val openHostFp by hosts.openSessionsHost.collectAsState()
    val activeConnPair by hosts.activeConnectionState.collectAsState()

    val sessions by hosts.sessions.collectAsState()
    val activeComputer = remember(openHostFp, computers, sessions.computer) {
        openHostFp?.let { fp -> computers.firstOrNull { it.paired && it.fingerprint == fp } }
            ?: sessions.computer
    }
    val activeStore: HostStore? = remember(activeComputer?.fingerprint) {
        activeComputer?.fingerprint?.let { hosts.hostStoreFor(it) }
    }
    val overview: Overview? by key(activeComputer?.fingerprint) {
        activeStore?.overview?.collectAsState() ?: remember { mutableStateOf<Overview?>(null) }
    }
    val unavailableSessions: Map<String, TerminalUnavailableKind> by key(activeComputer?.fingerprint) {
        activeStore?.unavailableSessions?.collectAsState() ?: remember { mutableStateOf(emptyMap()) }
    }
    val storeLoadingOverview: Boolean by key(activeComputer?.fingerprint) {
        activeStore?.isLoadingOverview?.collectAsState() ?: remember { mutableStateOf(false) }
    }
    val overviewLoadFailed: Boolean by key(activeComputer?.fingerprint) {
        activeStore?.overviewLoadFailed?.collectAsState() ?: remember { mutableStateOf(false) }
    }
    val catalog: Catalog? by key(activeComputer?.fingerprint) {
        activeStore?.catalog?.collectAsState() ?: remember { mutableStateOf<Catalog?>(null) }
    }
    val connectionState = if (activeConnPair.first == activeComputer?.fingerprint) {
        activeConnPair.second
    } else {
        HostConnectionState.Disconnected
    }
    val isLoadingSessions = computeSessionsLoading(
        activeComputer = activeComputer,
        openHostFingerprint = openHostFp,
        sessionsLoadingFallback = sessions.isLoadingSessions,
        storeLoadingOverview = storeLoadingOverview,
        overview = overview,
    )

    val online = connectionState is HostConnectionState.Connected
    val hostFeatures = remember(connectionState) {
        (connectionState as? HostConnectionState.Connected)?.welcome?.features.orEmpty().toSet()
    }
    val activeHostName = activeComputer?.name
        ?: (connectionState as? HostConnectionState.Connected)?.welcome?.name
        ?: stringResource(R.string.common_computer_fallback)
    val latestHostFp by rememberUpdatedState(activeComputer?.fingerprint)
    val actionGuard = remember { ActionInFlightGuard() }

    val sessionsView = navState.sessionsView == SessionsView.Projects || navState.sessionsView == SessionsView.Active
    val isTeamView = navState.sessionsView == SessionsView.Crews || navState.sessionsView == SessionsView.Roles
    val showLoading = isLoadingSessions && overview == null && (sessionsView || activeComputer == null)
    val hasLoadedCurrentView = hasLoadedViewContent(navState.sessionsView, overview, catalog)
    val listState = remember(activeComputer?.fingerprint) { LazyListState() }
    var viewMenuOpen by remember(showLoading) { mutableStateOf(false) }
    var newMenuOpen by remember(showLoading) { mutableStateOf(false) }
    var hostSwitcherOpen by remember { mutableStateOf(false) }
    var teamFilterFocused by remember { mutableStateOf(false) }
    var contextTarget by remember { mutableStateOf<PinnedRowTarget?>(null) }
    var renameTarget by remember { mutableStateOf<PinnedRowTarget?>(null) }
    var pendingConfirmation by remember { mutableStateOf<ActionConfirmation?>(null) }
    var actionFeedback by remember { mutableStateOf<String?>(null) }
    var hasLanGrant by remember { mutableStateOf(LocalNetworkPermission.hasGrant(context)) }
    var askedLanPermission by remember { mutableStateOf(false) }

    fun openContextSheet(item: SessionListItem) {
        val fp = activeComputer?.fingerprint ?: return
        val actions = SessionRowActions.resolveActions(item, overview, hostFeatures, online, unavailableSessions)
        if (actions.isEmpty()) return
        contextTarget = SessionRowActions.pinTarget(fp, item)
    }

    fun dispatchSessionsAction(
        originHostFp: String,
        targetStore: HostStore,
        wireAction: ValidatedWireAction,
        fallbackErrorResId: Int,
    ) {
        val guardKey = "$originHostFp:${wireAction.inFlightKey}"
        if (!actionGuard.tryAcquire(guardKey)) return
        if (latestHostFp == originHostFp) {
            actionFeedback = null
        }
        scope.launch {
            try {
                val res = targetStore.dispatchValidatedAction(wireAction)
                res.onFailure { err ->
                    if (latestHostFp == originHostFp) {
                        actionFeedback = err.message ?: resources.getString(fallbackErrorResId)
                    }
                }
                res.onSuccess {
                    targetStore.refreshOverview()
                }
            } finally {
                actionGuard.release(guardKey)
            }
        }
    }

    val lanPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        askedLanPermission = true
        hasLanGrant = granted
        if (granted) {
            hosts.requestOnLocalNetworkPermissionGranted()
        }
    }

    LifecycleResumeEffect(Unit) {
        val prev = hasLanGrant
        val now = LocalNetworkPermission.hasGrant(context)
        hasLanGrant = now
        if (!prev && now) {
            hosts.requestOnLocalNetworkPermissionGranted()
        }
        onPauseOrDispose { }
    }

    LaunchedEffect(navState.sessionsView) {
        teamFilterFocused = false
    }

    LaunchedEffect(activeComputer?.fingerprint) {
        teamFilterFocused = false
        contextTarget = null
        renameTarget = null
        pendingConfirmation = null
        actionFeedback = null
        router.syncActiveHost(activeComputer?.fingerprint)
    }

    val liveContextItem = remember(contextTarget, activeComputer?.fingerprint, overview, unavailableSessions) {
        val pinned = contextTarget ?: return@remember null
        SessionRowActions.resolvePinnedItem(pinned, activeComputer?.fingerprint, overview, unavailableSessions)
    }
    val liveContextActions = remember(liveContextItem, overview, hostFeatures, online, unavailableSessions) {
        liveContextItem?.let {
            SessionRowActions.resolveActions(it, overview, hostFeatures, online, unavailableSessions)
        }.orEmpty()
    }
    val liveRenameItem = remember(renameTarget, activeComputer?.fingerprint, overview, unavailableSessions) {
        val pinned = renameTarget ?: return@remember null
        SessionRowActions.resolvePinnedItem(pinned, activeComputer?.fingerprint, overview, unavailableSessions)
    }

    LaunchedEffect(contextTarget, liveContextItem, liveContextActions, online) {
        val pinned = contextTarget ?: return@LaunchedEffect
        if (!online || liveContextItem == null || liveContextActions.isEmpty()) {
            contextTarget = null
        } else if (pinned.showingMovePicker && SessionRowAction.MoveToProject !in liveContextActions) {
            contextTarget = pinned.copy(showingMovePicker = false)
        }
    }

    LaunchedEffect(renameTarget, liveRenameItem, online, hostFeatures) {
        if (renameTarget != null && (!online || liveRenameItem == null || "rename" !in hostFeatures)) {
            renameTarget = null
        }
    }

    LaunchedEffect(pendingConfirmation, activeComputer?.fingerprint, overview, hostFeatures, online, unavailableSessions) {
        val pending = pendingConfirmation ?: return@LaunchedEffect
        if (SessionRowActions.validateConfirmation(
                confirmation = pending,
                activeHostFingerprint = activeComputer?.fingerprint,
                overview = overview,
                features = hostFeatures,
                online = online,
                unavailableSessions = unavailableSessions,
            ) == null
        ) {
            pendingConfirmation = null
        }
    }

    LaunchedEffect(activeStore, connectionState is HostConnectionState.Connected, isTeamView, catalog == null) {
        if (isTeamView && connectionState is HostConnectionState.Connected && catalog == null) {
            activeStore?.refreshCatalogIfNeeded()
        }
    }

    LaunchedEffect(activeStore, connectionState is HostConnectionState.Connected, viewMenuOpen, catalog == null) {
        if (viewMenuOpen && connectionState is HostConnectionState.Connected && catalog == null) {
            activeStore?.refreshCatalogIfNeeded()
        }
    }

    // Application-scoped opener: never cancelled when openHostFp updates mid-dial.
    val needsInitialOpen = activeComputer != null && openHostFp == null
    LaunchedEffect(needsInitialOpen) {
        if (needsInitialOpen) {
            hosts.requestEnsureOpenHost()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (activeComputer == null && !showLoading) {
                UnpairedTopBar(onScanQr = { router.navigate(Destination.QrScanner()) })
                UnpairedGuideContent(
                    directoryUnavailable = sessions.directoryUnavailable,
                    onRetryDirectory = { hosts.requestSyncAccountHosts() },
                    deepLinkError = resolvedDeepLinkError,
                    onDismissError = { router.clearDeepLinkError() },
                    onScanQr = { router.navigate(Destination.QrScanner()) },
                    onSignIn = { router.navigate(Destination.HubSignIn) },
                    modifier = Modifier.weight(1f),
                )
            } else if (navState.searchActive) {
                SearchTopBar(
                    query = navState.searchQuery,
                    onQueryChange = { router.setSearchQuery(it) },
                    onCancel = { router.closeSearch() },
                )
                SearchResultsList(
                    hostName = activeComputer?.name ?: stringResource(R.string.common_computer_fallback),
                    overview = overview,
                    unavailableSessions = unavailableSessions,
                    query = navState.searchQuery,
                    onOpenSession = { tabRow ->
                        val fp = activeComputer?.fingerprint ?: return@SearchResultsList
                        val sid = tabRow.primarySessionId ?: return@SearchResultsList
                        router.navigate(Destination.Terminal(fp, sid, tabRow.tabId))
                    },
                    onOpenMission = { mission ->
                        val fp = activeComputer?.fingerprint ?: return@SearchResultsList
                        router.navigate(Destination.Mission(fp, mission.id))
                    },
                    onJumpToProject = { projectId -> router.expandProject(projectId) },
                    modifier = Modifier.weight(1f),
                )
            } else {
                SessionsRootTopBar(
                    currentView = navState.sessionsView,
                    loading = showLoading,
                    crewsCount = catalog?.crews?.size ?: 0,
                    rolesCount = catalog?.roles?.size ?: 0,
                    viewMenuOpen = viewMenuOpen,
                    onToggleViewMenu = { viewMenuOpen = !viewMenuOpen },
                    onDismissViewMenu = { viewMenuOpen = false },
                    onSelectView = {
                        viewMenuOpen = false
                        router.setSessionsView(it)
                    },
                    showSearchButton = sessionsView,
                    onOpenSearch = { router.openSearch() },
                    newMenuOpen = newMenuOpen,
                    onToggleNewMenu = { newMenuOpen = !newMenuOpen },
                    onDismissNewMenu = { newMenuOpen = false },
                    hostConnected = connectionState is HostConnectionState.Connected,
                    onNewChat = {
                        newMenuOpen = false
                        activeComputer?.fingerprint?.let { fp ->
                            router.openCreateSheet(CreateSheetDraft.NewChat(hostFingerprint = fp))
                        }
                    },
                    onNewMission = {
                        newMenuOpen = false
                        activeComputer?.fingerprint?.let { fp ->
                            router.openCreateSheet(CreateSheetDraft.NewMission(hostFingerprint = fp))
                        }
                    },
                    onNewTerminal = {
                        newMenuOpen = false
                        activeComputer?.fingerprint?.let { fp ->
                            router.openCreateSheet(CreateSheetDraft.NewTerminal(hostFingerprint = fp))
                        }
                    },
                    onNewProject = {
                        newMenuOpen = false
                        activeComputer?.fingerprint?.let { fp ->
                            router.openCreateSheet(CreateSheetDraft.NewProject(hostFingerprint = fp))
                        }
                    },
                    onScanQr = {
                        newMenuOpen = false
                        router.navigate(Destination.QrScanner())
                    },
                )

                if (!showLoading && actionFeedback != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        RunnerStatusBanner(
                            title = stringResource(R.string.common_action_failed),
                            body = actionFeedback!!,
                            tone = BannerTone.Warning,
                            icon = RunnerIcons.AlertTriangle,
                            secondaryActionLabel = stringResource(R.string.common_dismiss),
                            onSecondaryAction = { actionFeedback = null },
                        )
                    }
                }

                val contentBottomPad = 92.dp
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = if (showLoading) 0.dp else 6.dp,
                        bottom = contentBottomPad,
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (showLoading) {
                        item(key = "loading_sessions") { SessionsLoadingList() }
                        return@LazyColumn
                    }
                    if (resolvedDeepLinkError != null) {
                        item(key = "deeplink_err") {
                            RunnerStatusBanner(
                                title = stringResource(R.string.pairing_link_error_title),
                                body = resolvedDeepLinkError,
                                tone = BannerTone.Danger,
                                icon = RunnerIcons.AlertTriangle,
                                secondaryActionLabel = stringResource(R.string.common_dismiss),
                                onSecondaryAction = { router.clearDeepLinkError() },
                            )
                        }
                    }

                    // Active host connection / local network permission / revoked banners (1E parity).
                    if (activeComputer != null) {
                        if (!hasLanGrant && LocalNetworkPermission.isLanEnabledFor(activeComputer)) {
                            item(key = "lan_perm_banner") {
                                val settingsFallback = askedLanPermission && !LocalNetworkPermission.shouldShowRationale(context)
                                val hasFallback = LocalNetworkPermission.hasNonLanFallback(activeComputer, isSignedIn)
                                RunnerStatusBanner(
                                    title = stringResource(R.string.perm_lan_needed_sessions_title),
                                    body = if (hasFallback) {
                                        stringResource(R.string.perm_lan_needed_sessions_fallback_body, activeComputer.name)
                                    } else {
                                        stringResource(R.string.perm_lan_needed_sessions_only_body, activeComputer.name)
                                    },
                                    tone = BannerTone.Warning,
                                    icon = RunnerIcons.WifiOff,
                                    primaryActionLabel = if (settingsFallback) {
                                        stringResource(R.string.perm_open_app_settings)
                                    } else {
                                        stringResource(R.string.perm_allow_local_network)
                                    },
                                    onPrimaryAction = {
                                        if (settingsFallback) {
                                            LocalNetworkPermission.openAppSettings(context)
                                        } else {
                                            lanPermissionLauncher.launch(LocalNetworkPermission.PERMISSION)
                                        }
                                    },
                                    secondaryActionLabel = stringResource(R.string.sessions_banner_edit_routes),
                                    onSecondaryAction = {
                                        router.navigate(Destination.ComputerDetail(activeComputer.fingerprint))
                                    },
                                )
                            }
                        }

                        val overviewUnavailable = sessionsView && overview == null && overviewLoadFailed
                        val hideLanPermissionError = !hasLanGrant && LocalNetworkPermission.isLanEnabledFor(activeComputer)
                        if (shouldShowConnectionBanner(
                                computer = activeComputer,
                                state = connectionState,
                                overviewUnavailable = overviewUnavailable,
                                hasLoadedContent = hasLoadedCurrentView,
                                isLoadingSessions = isLoadingSessions,
                                hideLanPermissionError = hideLanPermissionError,
                            )
                        ) {
                            item(key = "conn_banner") {
                                HostConnectionBanner(
                                    computer = activeComputer,
                                    state = connectionState,
                                    overviewUnavailable = overviewUnavailable,
                                    hasLoadedContent = hasLoadedCurrentView,
                                    isLoadingSessions = isLoadingSessions,
                                    isSignedIn = isSignedIn,
                                    hideLanPermissionError = hideLanPermissionError,
                                    onRepairQr = {
                                        router.navigate(Destination.QrScanner(expectedFingerprint = activeComputer.fingerprint))
                                    },
                                    onRepairPin = {
                                        val relayId = activeComputer.relayHostId
                                        if (relayId != null) {
                                            router.navigate(
                                                Destination.PairWithPin(
                                                    fingerprint = activeComputer.fingerprint,
                                                    relayHostId = relayId,
                                                    computerName = activeComputer.name,
                                                ),
                                            )
                                        }
                                    },
                                    onRetry = {
                                        if (connectionState is HostConnectionState.Connected) {
                                            activeStore?.requestRefreshOverview(showLoadingSkeleton = true)
                                        } else {
                                            hosts.requestOpenHost(activeComputer.fingerprint)
                                        }
                                    },
                                    onEditRoutes = {
                                        router.navigate(Destination.ComputerDetail(activeComputer.fingerprint))
                                    },
                                    onSignIn = { router.navigate(Destination.HubSignIn) },
                                )
                            }
                        }
                    }

                    when (navState.sessionsView) {
                        SessionsView.Projects -> {
                            val ov = overview
                            if (ov != null) {
                                val proj = SessionsProjector.projectProjects(ov, navState.collapsedProjects, unavailableSessions)
                                if (proj.pinned.isNotEmpty()) {
                                    item(key = "hdr_pinned") {
                                        SectionHeaderRow(title = stringResource(R.string.sessions_section_pinned))
                                    }
                                    items(proj.pinned, key = { "pin_${it.key}" }) { row ->
                                        SessionRowBlock(
                                            item = row,
                                            showProjectSubtitle = true,
                                            expandedRollups = navState.expandedRollups,
                                            onToggleRollup = { router.toggleRollupExpanded(it) },
                                            onOpenTab = { tab ->
                                                val fp = activeComputer?.fingerprint ?: return@SessionRowBlock
                                                val sid = tab.primarySessionId ?: return@SessionRowBlock
                                                router.navigate(Destination.Terminal(fp, sid, tab.tabId))
                                            },
                                            onOpenMission = { mission ->
                                                val fp = activeComputer?.fingerprint ?: return@SessionRowBlock
                                                router.navigate(Destination.Mission(fp, mission.id))
                                            },
                                            onLongPress = ::openContextSheet,
                                        )
                                    }
                                }

                                if (proj.projects.isNotEmpty()) {
                                    item(key = "hdr_projects") {
                                        SectionHeaderRow(title = stringResource(R.string.sessions_section_projects))
                                    }
                                    for (group in proj.projects) {
                                        item(key = "proj_hdr_${group.id}") {
                                            ProjectHeaderRow(
                                                group = group,
                                                onToggle = { router.toggleProjectCollapsed(group.id) },
                                            )
                                        }
                                        if (!group.collapsed) {
                                            items(group.items, key = { "proj_${group.id}_${it.key}" }) { row ->
                                                Box(modifier = Modifier.padding(start = 12.dp)) {
                                                    SessionRowBlock(
                                                        item = row,
                                                        showProjectSubtitle = false,
                                                        expandedRollups = navState.expandedRollups,
                                                        onToggleRollup = { router.toggleRollupExpanded(it) },
                                                        onOpenTab = { tab ->
                                                            val fp = activeComputer?.fingerprint ?: return@SessionRowBlock
                                                            val sid = tab.primarySessionId ?: return@SessionRowBlock
                                                            router.navigate(Destination.Terminal(fp, sid, tab.tabId))
                                                        },
                                                        onOpenMission = { mission ->
                                                            val fp = activeComputer?.fingerprint ?: return@SessionRowBlock
                                                            router.navigate(Destination.Mission(fp, mission.id))
                                                        },
                                                        onLongPress = ::openContextSheet,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                if (proj.recents.isNotEmpty()) {
                                    item(key = "hdr_recents") {
                                        SectionHeaderRow(title = stringResource(R.string.sessions_section_recents), count = proj.recents.size)
                                    }
                                    items(proj.recents, key = { "recent_${it.key}" }) { row ->
                                        SessionRowBlock(
                                            item = row,
                                            showProjectSubtitle = false,
                                            expandedRollups = navState.expandedRollups,
                                            onToggleRollup = { router.toggleRollupExpanded(it) },
                                            onOpenTab = { tab ->
                                                val fp = activeComputer?.fingerprint ?: return@SessionRowBlock
                                                val sid = tab.primarySessionId ?: return@SessionRowBlock
                                                router.navigate(Destination.Terminal(fp, sid, tab.tabId))
                                            },
                                            onOpenMission = { mission ->
                                                val fp = activeComputer?.fingerprint ?: return@SessionRowBlock
                                                router.navigate(Destination.Mission(fp, mission.id))
                                            },
                                            onLongPress = ::openContextSheet,
                                        )
                                    }
                                }

                                if (proj.pinned.isEmpty() && proj.projects.isEmpty() && proj.recents.isEmpty()) {
                                    item(key = "empty_ov") {
                                        EmptyOverviewCard(
                                            onNewChat = {
                                                activeComputer?.fingerprint?.let { fp ->
                                                    router.openCreateSheet(CreateSheetDraft.NewChat(hostFingerprint = fp))
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        SessionsView.Active -> {
                            val ov = overview
                            if (ov != null) {
                                val activeProj = SessionsProjector.projectActive(ov, unavailableSessions)
                                if (activeProj.pinned.isNotEmpty()) {
                                    item(key = "hdr_active_pinned") {
                                        SectionHeaderRow(title = stringResource(R.string.sessions_section_pinned))
                                    }
                                    items(activeProj.pinned, key = { "act_pin_${it.key}" }) { row ->
                                        SessionRowBlock(
                                            item = row,
                                            showProjectSubtitle = true,
                                            expandedRollups = navState.expandedRollups,
                                            onToggleRollup = { router.toggleRollupExpanded(it) },
                                            onOpenTab = { tab ->
                                                val fp = activeComputer?.fingerprint ?: return@SessionRowBlock
                                                val sid = tab.primarySessionId ?: return@SessionRowBlock
                                                router.navigate(Destination.Terminal(fp, sid, tab.tabId))
                                            },
                                            onOpenMission = { mission ->
                                                val fp = activeComputer?.fingerprint ?: return@SessionRowBlock
                                                router.navigate(Destination.Mission(fp, mission.id))
                                            },
                                            onLongPress = ::openContextSheet,
                                        )
                                    }
                                }
                                if (activeProj.active.isNotEmpty()) {
                                    item(key = "hdr_active") {
                                        SectionHeaderRow(title = stringResource(R.string.sessions_section_active), count = activeProj.active.size)
                                    }
                                    items(activeProj.active, key = { "act_${it.key}" }) { row ->
                                        SessionRowBlock(
                                            item = row,
                                            showProjectSubtitle = true,
                                            expandedRollups = navState.expandedRollups,
                                            onToggleRollup = { router.toggleRollupExpanded(it) },
                                            onOpenTab = { tab ->
                                                val fp = activeComputer?.fingerprint ?: return@SessionRowBlock
                                                val sid = tab.primarySessionId ?: return@SessionRowBlock
                                                router.navigate(Destination.Terminal(fp, sid, tab.tabId))
                                            },
                                            onOpenMission = { mission ->
                                                val fp = activeComputer?.fingerprint ?: return@SessionRowBlock
                                                router.navigate(Destination.Mission(fp, mission.id))
                                            },
                                            onLongPress = ::openContextSheet,
                                        )
                                    }
                                }
                                if (activeProj.terminals.isNotEmpty()) {
                                    item(key = "hdr_terminals") {
                                        SectionHeaderRow(title = stringResource(R.string.sessions_section_terminals), count = activeProj.terminals.size)
                                    }
                                    items(activeProj.terminals, key = { "term_${it.key}" }) { row ->
                                        SessionRowBlock(
                                            item = row,
                                            showProjectSubtitle = true,
                                            expandedRollups = navState.expandedRollups,
                                            onToggleRollup = { router.toggleRollupExpanded(it) },
                                            onOpenTab = { tab ->
                                                val fp = activeComputer?.fingerprint ?: return@SessionRowBlock
                                                val sid = tab.primarySessionId ?: return@SessionRowBlock
                                                router.navigate(Destination.Terminal(fp, sid, tab.tabId))
                                            },
                                            onOpenMission = { },
                                            onLongPress = ::openContextSheet,
                                        )
                                    }
                                }
                                if (activeProj.pinned.isEmpty() && activeProj.active.isEmpty() && activeProj.terminals.isEmpty()) {
                                    item(key = "empty_active") {
                                        Text(
                                            text = stringResource(
                                                R.string.sessions_no_active,
                                                activeComputer?.name ?: stringResource(R.string.common_this_computer),
                                            ),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.fg2,
                                            modifier = Modifier.padding(vertical = 28.dp, horizontal = 8.dp),
                                        )
                                    }
                                }
                            }
                        }

                        SessionsView.Crews -> {
                            item(key = "crews_filter") {
                                InlineFilterBox(
                                    placeholder = stringResource(R.string.sessions_filter_crews),
                                    query = navState.teamFilterQuery,
                                    onQueryChange = { router.setTeamFilterQuery(it) },
                                    onFocusChanged = { teamFilterFocused = it },
                                )
                            }
                            val crews = SessionsProjector.projectCrews(catalog, navState.teamFilterQuery)
                            if (crews.isEmpty()) {
                                item(key = "empty_crews") {
                                    Text(
                                        text = if (catalog == null) {
                                            stringResource(R.string.sessions_loading_crews)
                                        } else {
                                            stringResource(R.string.sessions_no_crews)
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.fg2,
                                        modifier = Modifier.padding(12.dp),
                                    )
                                }
                            } else {
                                items(crews, key = { it.id }) { crew ->
                                    CrewRow(
                                        crew = crew,
                                        onClick = {
                                            activeComputer?.fingerprint?.let { fp ->
                                                router.openCreateSheet(
                                                    CreateSheetDraft.NewMission(hostFingerprint = fp, crewId = crew.id),
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        }

                        SessionsView.Roles -> {
                            item(key = "roles_filter") {
                                InlineFilterBox(
                                    placeholder = stringResource(R.string.sessions_filter_roles),
                                    query = navState.teamFilterQuery,
                                    onQueryChange = { router.setTeamFilterQuery(it) },
                                    onFocusChanged = { teamFilterFocused = it },
                                )
                            }
                            val roles = SessionsProjector.projectRoles(catalog, navState.teamFilterQuery)
                            if (roles.isEmpty()) {
                                item(key = "empty_roles") {
                                    Text(
                                        text = if (catalog == null) {
                                            stringResource(R.string.sessions_loading_roles)
                                        } else {
                                            stringResource(R.string.sessions_no_roles)
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.fg2,
                                        modifier = Modifier.padding(12.dp),
                                    )
                                }
                            } else {
                                items(roles, key = { it.id }) { role ->
                                    RoleRow(
                                        role = role,
                                        onClick = {
                                            activeComputer?.fingerprint?.let { fp ->
                                                router.openCreateSheet(
                                                    CreateSheetDraft.NewChat(hostFingerprint = fp, roleId = role.id),
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Floating bottom controls — hidden during search/filter input and on pushed screens.
        if (!navState.searchActive && !teamFilterFocused) {
            val localizedComputerName = activeComputer?.name ?: if (isLoadingSessions) {
                stringResource(R.string.sessions_finding_computers)
            } else {
                stringResource(R.string.sessions_no_computer)
            }
            FloatingSessionsBottomBar(
                activeComputer = activeComputer,
                computerName = localizedComputerName,
                loading = isLoadingSessions,
                connectionState = connectionState,
                showUpdateDot = showUpdateDot,
                onOpenHostSwitcher = {
                    if (activeComputer == null) {
                        router.navigate(Destination.QrScanner())
                    } else {
                        hosts.requestProbeStandbyHosts()
                        hostSwitcherOpen = true
                    }
                },
                onOpenSettings = { router.navigate(Destination.SettingsIndex) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }

    if (hostSwitcherOpen && activeComputer != null) {
        HostSwitcherSheet(
            computers = computers,
            openHostFingerprint = openHostFp,
            activeConnectionState = connectionState,
            onDismiss = { hostSwitcherOpen = false },
            onSelectComputer = { fp ->
                router.syncActiveHost(fp)
                hosts.requestOpenHost(fp)
            },
            onOpenRoutesAndPairing = {
                router.navigate(Destination.Computers)
            },
            onScanQr = {
                router.navigate(Destination.QrScanner())
            },
        )
    }

    val activeDraft = navState.activeCreateSheet
    if (activeDraft != null &&
        activeStore != null &&
        activeComputer != null &&
        activeDraft.hostFingerprint == activeComputer.fingerprint
    ) {
        val draftHostFp = activeDraft.hostFingerprint
        val draftStore = hosts.hostStoreFor(draftHostFp)
        LaunchedEffect(draftHostFp, draftStore, connectionState is HostConnectionState.Connected, catalog == null) {
            if (connectionState is HostConnectionState.Connected && catalog == null) {
                draftStore.refreshCatalogIfNeeded()
            }
        }
        when (activeDraft) {
            is CreateSheetDraft.NewChat -> NewChatSheet(
                hostName = activeComputer.name,
                hostStore = draftStore,
                catalog = catalog,
                overview = overview,
                draft = activeDraft,
                onUpdateDraft = { updated -> router.updateCreateSheet { updated } },
                onDismiss = { router.closeCreateSheet() },
                onCreated = { sessionId ->
                    router.closeCreateSheet()
                    scope.launch { draftStore.refreshOverview() }
                    router.navigate(Destination.Terminal(draftHostFp, sessionId, null))
                },
            )
            is CreateSheetDraft.NewMission -> NewMissionSheet(
                hostName = activeComputer.name,
                hostStore = draftStore,
                catalog = catalog,
                overview = overview,
                draft = activeDraft,
                onUpdateDraft = { updated -> router.updateCreateSheet { updated } },
                onDismiss = { router.closeCreateSheet() },
                onCreated = { missionId ->
                    router.closeCreateSheet()
                    scope.launch { draftStore.refreshOverview() }
                    router.navigate(Destination.Mission(draftHostFp, missionId))
                },
            )
            is CreateSheetDraft.NewTerminal -> NewTerminalSheet(
                hostName = activeComputer.name,
                hostStore = draftStore,
                catalog = catalog,
                overview = overview,
                draft = activeDraft,
                onUpdateDraft = { updated -> router.updateCreateSheet { updated } },
                onDismiss = { router.closeCreateSheet() },
                onCreated = { sessionId ->
                    router.closeCreateSheet()
                    scope.launch { draftStore.refreshOverview() }
                    router.navigate(Destination.Terminal(draftHostFp, sessionId, null))
                },
            )
            is CreateSheetDraft.NewProject -> NewProjectSheet(
                hostName = activeComputer.name,
                hostStore = draftStore,
                catalog = catalog,
                draft = activeDraft,
                onUpdateDraft = { updated -> router.updateCreateSheet { updated } },
                onDismiss = { router.closeCreateSheet() },
                onCreated = {
                    router.closeCreateSheet()
                    scope.launch {
                        draftStore.refreshOverview()
                        draftStore.refreshCatalog()
                    }
                },
            )
        }
    }

    val pinnedContext = contextTarget
    val targetForActions = liveContextItem
    val liveOverview = overview
    if (pinnedContext != null && targetForActions != null && activeStore != null && liveOverview != null && liveContextActions.isNotEmpty()) {
        val currentProjectId = remember(targetForActions, liveOverview) {
            val tabRow = targetForActions as? SessionListItem.TabRow ?: return@remember null
            val tab = liveOverview.tabs.firstOrNull { it.id == tabRow.tabId } ?: return@remember tabRow.projectId
            SessionRowActions.currentTabProjectId(liveOverview, tab)
        }
        SessionContextActionsSheet(
            item = targetForActions,
            actions = liveContextActions,
            showingMovePicker = pinnedContext.showingMovePicker,
            projects = liveOverview.projects,
            currentProjectId = currentProjectId,
            onDismiss = { contextTarget = null },
            onBackFromMovePicker = { contextTarget = pinnedContext.copy(showingMovePicker = false) },
            onSelectAction = { action ->
                when (action) {
                    SessionRowAction.Rename -> {
                        contextTarget = null
                        val freshTarget = SessionRowActions.resolvePinnedItem(
                            pinned = pinnedContext,
                            activeHostFingerprint = activeComputer?.fingerprint,
                            overview = activeStore.overview.value,
                            unavailableSessions = activeStore.unavailableSessions.value,
                        ) ?: return@SessionContextActionsSheet
                        renameTarget = SessionRowActions.pinTarget(
                            hostFingerprint = pinnedContext.hostFingerprint,
                            item = freshTarget,
                            enforceRunAction = false,
                        )
                    }
                    SessionRowAction.MoveToProject -> {
                        if (SessionRowActions.resolvePinnedItem(
                                pinned = pinnedContext,
                                activeHostFingerprint = activeComputer?.fingerprint,
                                overview = activeStore.overview.value,
                                unavailableSessions = activeStore.unavailableSessions.value,
                            ) == null
                        ) {
                            contextTarget = null
                            return@SessionContextActionsSheet
                        }
                        contextTarget = pinnedContext.copy(showingMovePicker = true)
                    }
                    SessionRowAction.Pin,
                    SessionRowAction.Stop,
                    SessionRowAction.Resume,
                    -> {
                        contextTarget = null
                        val validated = SessionRowActions.validateDirectAction(
                            pinned = pinnedContext,
                            action = action,
                            activeHostFingerprint = activeComputer?.fingerprint,
                            overview = activeStore.overview.value,
                            features = hostFeatures,
                            online = online,
                            unavailableSessions = activeStore.unavailableSessions.value,
                        ) ?: return@SessionContextActionsSheet
                        val fallbackRes = if (action == SessionRowAction.Pin) {
                            R.string.sessions_pin_failed
                        } else {
                            R.string.sessions_state_failed
                        }
                        dispatchSessionsAction(pinnedContext.hostFingerprint, activeStore, validated, fallbackRes)
                    }
                    SessionRowAction.ArchiveChat,
                    SessionRowAction.CloseTerminal,
                    SessionRowAction.ArchiveMission,
                    -> {
                        contextTarget = null
                        val freshOverview = activeStore.overview.value
                        val freshUnavailable = activeStore.unavailableSessions.value
                        val freshTarget = SessionRowActions.resolvePinnedItem(
                            pinned = pinnedContext,
                            activeHostFingerprint = activeComputer?.fingerprint,
                            overview = freshOverview,
                            unavailableSessions = freshUnavailable,
                        ) ?: return@SessionContextActionsSheet
                        pendingConfirmation = SessionRowActions.buildConfirmation(
                            item = freshTarget,
                            action = action,
                            hostFingerprint = pinnedContext.hostFingerprint,
                            hostName = activeHostName,
                            overview = freshOverview,
                            features = hostFeatures,
                            online = online,
                            unavailableSessions = freshUnavailable,
                        )
                    }
                }
            },
            onSelectMoveProject = { destinationProjectId ->
                contextTarget = null
                val tabRow = targetForActions as? SessionListItem.TabRow ?: return@SessionContextActionsSheet
                val validated = SessionRowActions.validateMove(
                    tabId = tabRow.tabId,
                    destinationProjectId = destinationProjectId,
                    hostFingerprint = pinnedContext.hostFingerprint,
                    activeHostFingerprint = activeComputer?.fingerprint,
                    overview = activeStore.overview.value,
                    features = hostFeatures,
                    online = online,
                    expectedSingleSessionId = pinnedContext.expectedSingleSessionId,
                    expectedSingleSessionKind = pinnedContext.expectedSingleSessionKind,
                    enforceSingleSessionPin = true,
                ) ?: return@SessionContextActionsSheet
                dispatchSessionsAction(
                    originHostFp = pinnedContext.hostFingerprint,
                    targetStore = activeStore,
                    wireAction = validated,
                    fallbackErrorResId = R.string.sessions_move_failed,
                )
            },
        )
    }

    val activeConfirmation = pendingConfirmation
    if (activeConfirmation != null && activeStore != null) {
        ActionConfirmationDialog(
            confirmation = activeConfirmation,
            onDismiss = { pendingConfirmation = null },
            onConfirm = {
                pendingConfirmation = null
                val validated = SessionRowActions.validateConfirmation(
                    confirmation = activeConfirmation,
                    activeHostFingerprint = activeComputer?.fingerprint,
                    overview = activeStore.overview.value,
                    features = hostFeatures,
                    online = online,
                    unavailableSessions = activeStore.unavailableSessions.value,
                ) ?: return@ActionConfirmationDialog
                val fallbackRes = when (validated) {
                    is ValidatedWireAction.CloseShell -> R.string.sessions_close_terminal_failed
                    else -> R.string.sessions_archive_failed
                }
                dispatchSessionsAction(
                    originHostFp = activeConfirmation.hostFingerprint,
                    targetStore = activeStore,
                    wireAction = validated,
                    fallbackErrorResId = fallbackRes,
                )
            },
        )
    }

    val pinnedRename = renameTarget
    val targetForRename = liveRenameItem
    if (pinnedRename != null && targetForRename != null && activeStore != null) {
        var newName by remember(
            pinnedRename.hostFingerprint,
            pinnedRename.itemKey,
            pinnedRename.expectedSingleSessionId,
        ) {
            mutableStateOf(targetForRename.title)
        }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = colors.panel,
            titleContentColor = colors.fg,
            textContentColor = colors.fg2,
            title = { Text(stringResource(R.string.common_rename)) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = online && newName.trim().isNotEmpty(),
                    onClick = {
                        val trimmed = newName.trim()
                        renameTarget = null
                        val validated = SessionRowActions.validateDirectAction(
                            pinned = pinnedRename,
                            action = SessionRowAction.Rename,
                            activeHostFingerprint = activeComputer?.fingerprint,
                            overview = activeStore.overview.value,
                            features = hostFeatures,
                            online = online,
                            newName = trimmed,
                            unavailableSessions = activeStore.unavailableSessions.value,
                        ) ?: return@TextButton
                        dispatchSessionsAction(
                            originHostFp = pinnedRename.hostFingerprint,
                            targetStore = activeStore,
                            wireAction = validated,
                            fallbackErrorResId = R.string.sessions_rename_failed,
                        )
                    },
                ) {
                    Text(stringResource(R.string.common_save), color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text(stringResource(R.string.common_cancel), color = colors.fg2)
                }
            },
        )
    }
}

@Composable
private fun UnpairedTopBar(onScanQr: () -> Unit) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(colors.accentTint)
                .border(1.dp, colors.accentBorder, CircleShape)
                .clickable(onClick = onScanQr),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = RunnerIcons.Plus,
                contentDescription = stringResource(R.string.sessions_unpaired_pair_cd),
                tint = colors.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun UnpairedGuideContent(
    directoryUnavailable: Boolean,
    onRetryDirectory: () -> Unit,
    deepLinkError: String?,
    onDismissError: () -> Unit,
    onScanQr: () -> Unit,
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunnerThemeTokens.colors
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 100.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (deepLinkError != null) {
            item {
                RunnerStatusBanner(
                    title = stringResource(R.string.pairing_link_error_title),
                    body = deepLinkError,
                    tone = BannerTone.Danger,
                    icon = RunnerIcons.AlertTriangle,
                    secondaryActionLabel = stringResource(R.string.common_dismiss),
                    onSecondaryAction = onDismissError,
                )
            }
        }
        if (directoryUnavailable) {
            item {
                RunnerStatusBanner(
                    title = stringResource(R.string.sessions_directory_unavailable_title),
                    body = stringResource(R.string.sessions_directory_unavailable_body),
                    tone = BannerTone.Warning,
                    icon = RunnerIcons.WifiOff,
                    primaryActionLabel = stringResource(R.string.common_retry),
                    onPrimaryAction = onRetryDirectory,
                )
            }
            return@LazyColumn
        }
        item {
            Spacer(modifier = Modifier.height(24.dp))
            Icon(
                imageVector = RunnerIcons.Monitor,
                contentDescription = null,
                tint = colors.fg2,
                modifier = Modifier.size(42.dp),
            )
        }
        item {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(R.string.sessions_no_computers_paired_title),
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                    color = colors.fg,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.sessions_no_computers_paired_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.fg2,
                    textAlign = TextAlign.Center,
                )
            }
        }
        item {
            RunnerCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    GuideStepRow(
                        step = "1",
                        title = stringResource(R.string.sessions_guide_step1_title),
                        description = stringResource(R.string.sessions_guide_step1_desc),
                    )
                    GuideStepRow(
                        step = "2",
                        title = stringResource(R.string.sessions_guide_step2_title),
                        description = stringResource(R.string.sessions_guide_step2_desc),
                    )
                }
            }
        }
        item {
            RunnerPrimaryButton(
                text = stringResource(R.string.pair_pin_scan_instead),
                icon = RunnerIcons.QrCode,
                onClick = onScanQr,
            )
        }
        item {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .clickable(onClick = onSignIn)
                    .padding(vertical = 4.dp, horizontal = 12.dp),
            ) {
                Text(
                    text = stringResource(R.string.first_launch_sign_in),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.accent,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.first_launch_relay_beta),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg3,
                )
            }
        }
    }
}

@Composable
private fun GuideStepRow(
    step: String,
    title: String,
    description: String,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(colors.raised),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = step,
                style = MaterialTheme.typography.labelMedium,
                color = colors.fg2,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.fg,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = colors.fg2,
            )
        }
    }
}

@Composable
private fun SessionsRootTopBar(
    currentView: SessionsView,
    loading: Boolean,
    crewsCount: Int,
    rolesCount: Int,
    viewMenuOpen: Boolean,
    onToggleViewMenu: () -> Unit,
    onDismissViewMenu: () -> Unit,
    onSelectView: (SessionsView) -> Unit,
    showSearchButton: Boolean,
    onOpenSearch: () -> Unit,
    newMenuOpen: Boolean,
    onToggleNewMenu: () -> Unit,
    onDismissNewMenu: () -> Unit,
    hostConnected: Boolean,
    onNewChat: () -> Unit,
    onNewMission: () -> Unit,
    onNewTerminal: () -> Unit,
    onNewProject: () -> Unit,
    onScanQr: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val viewIcon = when (currentView) {
        SessionsView.Projects -> RunnerIcons.Folder
        SessionsView.Active -> RunnerIcons.Activity
        SessionsView.Crews -> RunnerIcons.Users
        SessionsView.Roles -> RunnerIcons.User
    }
    val currentViewLabel = when (currentView) {
        SessionsView.Projects -> stringResource(R.string.sessions_view_projects)
        SessionsView.Active -> stringResource(R.string.sessions_view_active)
        SessionsView.Crews -> stringResource(R.string.sessions_view_crews)
        SessionsView.Roles -> stringResource(R.string.sessions_view_roles)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (loading) 0.55f else 1f)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Row(
                modifier = Modifier
                    .height(40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(colors.panel)
                    .border(1.dp, colors.lineStrong, RoundedCornerShape(20.dp))
                    .clickable(enabled = !loading, onClick = onToggleViewMenu)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = viewIcon,
                    contentDescription = null,
                    tint = if (currentView == SessionsView.Projects) colors.fg2 else colors.accent,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = currentViewLabel,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.fg,
                )
                Icon(
                    imageVector = RunnerIcons.ChevronDown,
                    contentDescription = stringResource(R.string.sessions_switch_view_cd),
                    tint = colors.fg2,
                    modifier = Modifier.size(14.dp),
                )
            }

            DropdownMenu(
                expanded = viewMenuOpen,
                onDismissRequest = onDismissViewMenu,
                containerColor = colors.panel,
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(
                    text = stringResource(R.string.sessions_menu_views),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.fg3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                ViewMenuItem(
                    label = stringResource(R.string.sessions_view_projects),
                    icon = RunnerIcons.Folder,
                    selected = currentView == SessionsView.Projects,
                    count = null,
                    onClick = { onSelectView(SessionsView.Projects) },
                )
                ViewMenuItem(
                    label = stringResource(R.string.sessions_view_active),
                    icon = RunnerIcons.Activity,
                    selected = currentView == SessionsView.Active,
                    count = null,
                    onClick = { onSelectView(SessionsView.Active) },
                )
                HorizontalDivider(color = colors.line, modifier = Modifier.padding(vertical = 4.dp))
                Text(
                    text = stringResource(R.string.sessions_menu_team),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.fg3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                ViewMenuItem(
                    label = stringResource(R.string.sessions_view_crews),
                    icon = RunnerIcons.Users,
                    selected = currentView == SessionsView.Crews,
                    count = crewsCount.takeIf { it > 0 },
                    onClick = { onSelectView(SessionsView.Crews) },
                )
                ViewMenuItem(
                    label = stringResource(R.string.sessions_view_roles),
                    icon = RunnerIcons.User,
                    selected = currentView == SessionsView.Roles,
                    count = rolesCount.takeIf { it > 0 },
                    onClick = { onSelectView(SessionsView.Roles) },
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showSearchButton) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(colors.panel)
                        .border(1.dp, colors.lineStrong, CircleShape)
                        .clickable(enabled = !loading, onClick = onOpenSearch),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = RunnerIcons.Search,
                        contentDescription = stringResource(R.string.sessions_search_cd),
                        tint = colors.fg,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Box {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(colors.accentTint)
                        .border(1.dp, colors.accentBorder, CircleShape)
                        .clickable(enabled = !loading, onClick = onToggleNewMenu),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = RunnerIcons.Plus,
                        contentDescription = stringResource(R.string.sessions_new_cd),
                        tint = colors.accent,
                        modifier = Modifier.size(19.dp),
                    )
                }

                DropdownMenu(
                    expanded = newMenuOpen,
                    onDismissRequest = onDismissNewMenu,
                    containerColor = colors.panel,
                    shape = RoundedCornerShape(16.dp),
                ) {
                    DropdownMenuItem(
                        enabled = hostConnected,
                        leadingIcon = {
                            Icon(RunnerIcons.MessageSquarePlus, null, tint = colors.fg2, modifier = Modifier.size(18.dp))
                        },
                        text = { Text(stringResource(R.string.sessions_new_chat), color = if (hostConnected) colors.fg else colors.fg3) },
                        onClick = onNewChat,
                    )
                    DropdownMenuItem(
                        enabled = hostConnected,
                        leadingIcon = {
                            Icon(RunnerIcons.Users, null, tint = colors.fg2, modifier = Modifier.size(18.dp))
                        },
                        text = { Text(stringResource(R.string.sessions_new_mission), color = if (hostConnected) colors.fg else colors.fg3) },
                        onClick = onNewMission,
                    )
                    DropdownMenuItem(
                        enabled = hostConnected,
                        leadingIcon = {
                            Icon(RunnerIcons.SquareTerminal, null, tint = colors.fg2, modifier = Modifier.size(18.dp))
                        },
                        text = { Text(stringResource(R.string.sessions_new_terminal), color = if (hostConnected) colors.fg else colors.fg3) },
                        onClick = onNewTerminal,
                    )
                    HorizontalDivider(color = colors.line)
                    DropdownMenuItem(
                        enabled = hostConnected,
                        leadingIcon = {
                            Icon(RunnerIcons.FolderPlus, null, tint = colors.fg2, modifier = Modifier.size(18.dp))
                        },
                        text = { Text(stringResource(R.string.sessions_new_project_ellipsis), color = if (hostConnected) colors.fg else colors.fg3) },
                        onClick = onNewProject,
                    )
                    HorizontalDivider(color = colors.line)
                    Text(
                        text = stringResource(R.string.sessions_menu_computers),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.fg3,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                    DropdownMenuItem(
                        leadingIcon = {
                            Icon(RunnerIcons.QrCode, null, tint = colors.accent, modifier = Modifier.size(18.dp))
                        },
                        text = {
                            Column {
                                Text(
                                    text = stringResource(R.string.sessions_scan_qr_ellipsis),
                                    color = colors.accent,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = stringResource(R.string.sessions_scan_qr_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.fg2,
                                )
                            }
                        },
                        onClick = onScanQr,
                    )
                }
            }
        }
    }
}

@Composable
private fun ViewMenuItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    count: Int?,
    onClick: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    DropdownMenuItem(
        modifier = Modifier
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) colors.raised else colors.panel),
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) colors.accent else colors.fg2,
                modifier = Modifier.size(18.dp),
            )
        },
        text = {
            Text(
                text = label,
                color = colors.fg,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            )
        },
        trailingIcon = {
            if (selected) {
                Icon(RunnerIcons.Check, null, tint = colors.accent, modifier = Modifier.size(16.dp))
            } else if (count != null) {
                Text(count.toString(), style = MaterialTheme.typography.bodySmall, color = colors.fg3)
            }
        },
        onClick = onClick,
    )
}

@Composable
private fun SearchTopBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(42.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.panel)
                .border(1.5.dp, colors.accent, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = RunnerIcons.Search,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(17.dp),
            )
            Box(modifier = Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.sessions_search_placeholder),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.fg3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.fg),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                Icon(
                    imageVector = RunnerIcons.Close,
                    contentDescription = stringResource(R.string.sessions_clear_search_cd),
                    tint = colors.fg2,
                    modifier = Modifier
                        .size(16.dp)
                        .clickable { onQueryChange("") },
                )
            }
        }
        Text(
            text = stringResource(R.string.common_cancel),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
            color = colors.accent,
            modifier = Modifier
                .clickable(onClick = onCancel)
                .padding(vertical = 6.dp, horizontal = 4.dp),
        )
    }
}

@Composable
private fun SearchResultsList(
    hostName: String,
    overview: Overview?,
    unavailableSessions: Map<String, TerminalUnavailableKind>,
    query: String,
    onOpenSession: (SessionListItem.TabRow) -> Unit,
    onOpenMission: (MissionItem) -> Unit,
    onJumpToProject: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunnerThemeTokens.colors
    if (overview == null) {
        Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.sessions_connect_to_search), color = colors.fg2)
        }
        return
    }
    val projection = remember(overview, unavailableSessions, query) {
        SessionsProjector.projectSearch(overview, query, unavailableSessions)
    }
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item(key = "search_hdr") {
            SectionHeaderRow(
                title = stringResource(R.string.sessions_on_host_header, hostName),
                count = projection.totalCount,
            )
        }
        items(projection.results, key = { item ->
            when (item) {
                is SearchResultItem.SessionMatch -> "sm_${item.item.key}"
                is SearchResultItem.ProjectMatch -> "pm_${item.projectId}"
            }
        }) { match ->
            when (match) {
                is SearchResultItem.SessionMatch -> SessionRowBlock(
                    item = match.item,
                    showProjectSubtitle = true,
                    expandedRollups = emptySet(),
                    onToggleRollup = {},
                    onOpenTab = onOpenSession,
                    onOpenMission = onOpenMission,
                    onLongPress = {},
                )
                is SearchResultItem.ProjectMatch -> Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onJumpToProject(match.projectId) }
                        .padding(horizontal = 6.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = RunnerIcons.Folder,
                        contentDescription = null,
                        tint = colors.fg2,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = match.name,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.fg,
                        )
                        Text(
                            text = stringResource(R.string.sessions_open_in_projects),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fg3,
                        )
                    }
                    Icon(
                        imageVector = RunnerIcons.ChevronRight,
                        contentDescription = null,
                        tint = colors.fg3,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun InlineFilterBox(
    placeholder: String,
    query: String,
    onQueryChange: (String) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.panel)
            .border(1.dp, colors.line, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(RunnerIcons.Search, null, tint = colors.fg3, modifier = Modifier.size(16.dp))
        Box(modifier = Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(placeholder, style = MaterialTheme.typography.bodyMedium, color = colors.fg3)
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.fg),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { onFocusChanged(it.isFocused) },
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                imageVector = RunnerIcons.Close,
                contentDescription = stringResource(R.string.sessions_clear_filter_cd),
                tint = colors.fg2,
                modifier = Modifier
                    .size(15.dp)
                    .clickable { onQueryChange("") },
            )
        }
    }
}

@Composable
private fun SectionHeaderRow(
    title: String,
    count: Int? = null,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 2.dp, start = 2.dp, end = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = colors.fg3,
        )
        if (count != null) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = colors.fg3,
            )
        }
    }
}

@Composable
private fun ProjectHeaderRow(
    group: ProjectGroup,
    onToggle: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onToggle)
            .padding(vertical = 8.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (group.collapsed) RunnerIcons.ChevronRight else RunnerIcons.ChevronDown,
            contentDescription = if (group.collapsed) {
                stringResource(R.string.sessions_expand_project_cd)
            } else {
                stringResource(R.string.sessions_collapse_project_cd)
            },
            tint = colors.fg3,
            modifier = Modifier.size(14.dp),
        )
        Icon(
            imageVector = RunnerIcons.Folder,
            contentDescription = null,
            tint = colors.fg2,
            modifier = Modifier.size(17.dp),
        )
        Text(
            text = group.name,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = colors.fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (group.collapsed) {
            if (group.summaryStatus != null) {
                StatusGlyph(status = group.summaryStatus, unread = false, size = 16.dp)
            } else if (group.totalCount > 0) {
                Text(
                    text = group.totalCount.toString(),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg3,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SessionRowBlock(
    item: SessionListItem,
    showProjectSubtitle: Boolean,
    expandedRollups: Set<String>,
    onToggleRollup: (String) -> Unit,
    onOpenTab: (SessionListItem.TabRow) -> Unit,
    onOpenMission: (MissionItem) -> Unit,
    onLongPress: (SessionListItem) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .combinedClickable(
                    onClick = {
                        when (item) {
                            is SessionListItem.TabRow -> onOpenTab(item)
                            is SessionListItem.MissionRow -> onOpenMission(item.mission)
                        }
                    },
                    onLongClick = { onLongPress(item) },
                )
                .padding(horizontal = 6.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (item) {
                is SessionListItem.TabRow -> {
                    val stopped = item.status.effective() == Status.Stopped
                    when {
                        item.isSplit -> Icon(
                            imageVector = RunnerIcons.Columns2,
                            contentDescription = stringResource(R.string.sessions_split_tab_cd),
                            tint = if (stopped) colors.fg3 else colors.fg2,
                            modifier = Modifier.size(18.dp),
                        )
                        !item.roleHandle.isNullOrBlank() -> RoleAvatar(
                            seed = item.roleHandle,
                            size = 22.dp,
                            stopped = stopped,
                        )
                        item.kind.effective() == SessionKind.Shell -> RuntimeMark(
                            runtime = "shell",
                            size = 18.dp,
                            stopped = stopped,
                        )
                        else -> RuntimeMark(
                            runtime = item.runtime,
                            size = 20.dp,
                            stopped = stopped,
                        )
                    }
                }
                is SessionListItem.MissionRow -> Icon(
                    imageVector = RunnerIcons.Flag,
                    contentDescription = stringResource(R.string.sessions_mission_cd),
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (item.status.effective() == Status.Stopped) colors.fg2 else colors.fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = buildSubtitle(
                    projectName = if (showProjectSubtitle) item.projectName else null,
                    branch = item.branch,
                )
                if (subtitle != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(top = 2.dp),
                    ) {
                        Icon(
                            imageVector = if (item.branch != null) RunnerIcons.GitBranch else RunnerIcons.Folder,
                            contentDescription = null,
                            tint = colors.fg3,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fg3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (item is SessionListItem.TabRow && item.rollup != null) {
                val expanded = item.key in expandedRollups
                RollupPill(
                    rollup = item.rollup,
                    expanded = expanded,
                    onClick = { onToggleRollup(item.key) },
                )
            }

            StatusGlyph(
                status = item.status,
                unread = item.unread,
                size = 18.dp,
            )
        }

        if (item is SessionListItem.TabRow && item.linkedMissions.isNotEmpty() && item.key in expandedRollups) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, top = 2.dp, bottom = 4.dp)
                    .border(
                        width = 0.dp,
                        color = androidx.compose.ui.graphics.Color.Transparent,
                    ),
            ) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .width(1.5.dp)
                            .height((item.linkedMissions.size * 52).dp)
                            .background(colors.lineStrong),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for (mission in item.linkedMissions) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .combinedClickable(
                                        onClick = { onOpenMission(mission) },
                                        onLongClick = { onLongPress(SessionListItem.MissionRow(mission)) },
                                    )
                                    .padding(horizontal = 6.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = RunnerIcons.Flag,
                                    contentDescription = stringResource(R.string.sessions_linked_mission_cd),
                                    tint = colors.accent,
                                    modifier = Modifier.size(16.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = mission.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.fg,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (!mission.branch.isNullOrBlank()) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = RunnerIcons.GitBranch,
                                                contentDescription = null,
                                                tint = colors.fg3,
                                                modifier = Modifier.size(11.dp),
                                            )
                                            Text(
                                                text = mission.branch,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.fg3,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                                StatusGlyph(
                                    status = mission.status,
                                    unread = mission.unread,
                                    size = 16.dp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RollupPill(
    rollup: MissionRollup,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val (bg, border, content) = when (rollup.tone) {
        RollupTone.NeedsYou -> Triple(colors.warnTint, colors.warnBorder, colors.warn)
        RollupTone.Working -> Triple(colors.raised, colors.lineStrong, colors.fg2)
        RollupTone.Neutral -> Triple(colors.bg, colors.line, colors.fg2)
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        when (rollup.tone) {
            RollupTone.NeedsYou -> Icon(RunnerIcons.AlertTriangle, null, tint = content, modifier = Modifier.size(12.dp))
            RollupTone.Working -> StatusGlyph(status = Status.Working, unread = false, size = 12.dp)
            RollupTone.Neutral -> Icon(RunnerIcons.Flag, null, tint = content, modifier = Modifier.size(12.dp))
        }
        Text(
            text = rollup.count.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = content,
        )
        Icon(
            imageVector = if (expanded) RunnerIcons.ChevronDown else RunnerIcons.ChevronRight,
            contentDescription = if (expanded) {
                stringResource(R.string.sessions_collapse_missions_cd)
            } else {
                stringResource(R.string.sessions_expand_missions_cd)
            },
            tint = content,
            modifier = Modifier.size(12.dp),
        )
    }
}

@Composable
private fun CrewRow(
    crew: CatalogCrew,
    onClick: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        CrewAvatarGrid(
            seeds = crew.slots.map { it.handle.ifBlank { it.role } },
            size = 40.dp,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = crew.name,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.fg,
            )
            Text(
                text = crew.slots.joinToString(" · ") { it.handle.ifBlank { it.role } },
                style = MaterialTheme.typography.bodySmall,
                color = colors.fg2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(RunnerIcons.ChevronRight, null, tint = colors.fg3, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun RoleRow(
    role: CatalogRole,
    onClick: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val meta = listOfNotNull(
        role.runtime.replaceFirstChar { it.uppercase() }.takeIf { it.isNotBlank() },
        role.model?.takeIf { it.isNotBlank() },
        role.effort?.takeIf { it.isNotBlank() },
    ).joinToString(" · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RoleAvatar(seed = role.handle.ifBlank { role.name }, size = 36.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = role.name,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.fg,
            )
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(RunnerIcons.ChevronRight, null, tint = colors.fg3, modifier = Modifier.size(16.dp))
    }
}

internal fun computeSessionsLoading(
    activeComputer: Computer?,
    openHostFingerprint: String?,
    sessionsLoadingFallback: Boolean,
    storeLoadingOverview: Boolean,
    overview: Overview?,
): Boolean {
    if (activeComputer == null || openHostFingerprint == null) {
        return sessionsLoadingFallback
    }
    val enabled = !activeComputer.isTurnedOff && activeComputer.availableRoutes.any {
        it !in activeComputer.routeOverride?.disabled.orEmpty()
    }
    return storeLoadingOverview && enabled && overview == null
}

internal fun hasLoadedViewContent(
    sessionsView: SessionsView,
    overview: Overview?,
    catalog: Catalog?,
): Boolean = when (sessionsView) {
    SessionsView.Projects, SessionsView.Active -> overview != null
    SessionsView.Crews, SessionsView.Roles -> catalog != null
}

internal enum class ConnectionBannerKind {
    None,
    TurnedOff,
    Revoked,
    RelaySignedOut,
    Error,
    RouteDisabled,
    Offline,
    Reconnecting,
    OverviewUnavailable,
}

internal fun classifyConnectionBanner(
    computer: Computer,
    state: HostConnectionState,
    overviewUnavailable: Boolean,
    hasLoadedContent: Boolean,
    isLoadingSessions: Boolean,
    hideLanPermissionError: Boolean,
): ConnectionBannerKind = when {
    computer.isTurnedOff -> ConnectionBannerKind.TurnedOff
    state is HostConnectionState.Revoked -> ConnectionBannerKind.Revoked
    state is HostConnectionState.RelaySignedOut -> ConnectionBannerKind.RelaySignedOut
    state is HostConnectionState.Error &&
        !(hideLanPermissionError && state.message == com.wycstudios.runner.android.stores.LOCAL_NETWORK_PERMISSION_ERROR) ->
        ConnectionBannerKind.Error
    state is HostConnectionState.RouteDisabled ||
        computer.availableRoutes.none { it !in computer.routeOverride?.disabled.orEmpty() } ->
        ConnectionBannerKind.RouteDisabled
    state is HostConnectionState.Disconnected || state is HostConnectionState.Paused ->
        ConnectionBannerKind.Offline
    state is HostConnectionState.Connecting && hasLoadedContent ->
        ConnectionBannerKind.Reconnecting
    state is HostConnectionState.Connecting && !isLoadingSessions ->
        ConnectionBannerKind.Offline
    state is HostConnectionState.Connected && overviewUnavailable ->
        ConnectionBannerKind.OverviewUnavailable
    else -> ConnectionBannerKind.None
}

internal fun shouldShowConnectionBanner(
    computer: Computer,
    state: HostConnectionState,
    overviewUnavailable: Boolean,
    hasLoadedContent: Boolean,
    isLoadingSessions: Boolean,
    hideLanPermissionError: Boolean,
): Boolean = classifyConnectionBanner(
    computer = computer,
    state = state,
    overviewUnavailable = overviewUnavailable,
    hasLoadedContent = hasLoadedContent,
    isLoadingSessions = isLoadingSessions,
    hideLanPermissionError = hideLanPermissionError,
) != ConnectionBannerKind.None

internal fun resolveConnectionErrorMessage(
    state: HostConnectionState.Error,
    timedOutLabel: String,
): String = when (state.directFailureKind) {
    DirectProbeFailureKind.TimedOut -> timedOutLabel
    else -> state.message
}

@Composable
private fun HostConnectionBanner(
    computer: Computer,
    state: HostConnectionState,
    overviewUnavailable: Boolean,
    hasLoadedContent: Boolean,
    isLoadingSessions: Boolean,
    isSignedIn: Boolean,
    hideLanPermissionError: Boolean,
    onRepairQr: () -> Unit,
    onRepairPin: () -> Unit,
    onRetry: () -> Unit,
    onEditRoutes: () -> Unit,
    onSignIn: () -> Unit,
) {
    when (
        classifyConnectionBanner(
            computer = computer,
            state = state,
            overviewUnavailable = overviewUnavailable,
            hasLoadedContent = hasLoadedContent,
            isLoadingSessions = isLoadingSessions,
            hideLanPermissionError = hideLanPermissionError,
        )
    ) {
        ConnectionBannerKind.TurnedOff -> {
            RunnerStatusBanner(
                title = stringResource(R.string.sessions_banner_turned_off_title, computer.name),
                body = stringResource(R.string.sessions_banner_turned_off_body),
                tone = BannerTone.Warning,
                icon = RunnerIcons.PowerOff,
                primaryActionLabel = stringResource(R.string.sessions_banner_manage_routes),
                onPrimaryAction = onEditRoutes,
            )
        }
        ConnectionBannerKind.Revoked -> {
            RunnerStatusBanner(
                title = stringResource(R.string.computers_revoked_title, computer.name),
                body = stringResource(R.string.sessions_banner_revoked_body),
                tone = BannerTone.Warning,
                icon = RunnerIcons.ShieldAlert,
                primaryActionLabel = stringResource(R.string.computers_repair_qr),
                onPrimaryAction = onRepairQr,
                secondaryActionLabel = if (isSignedIn && computer.relayHostId != null) {
                    stringResource(R.string.computers_repair_pin)
                } else {
                    null
                },
                onSecondaryAction = if (isSignedIn && computer.relayHostId != null) onRepairPin else null,
            )
        }
        ConnectionBannerKind.RelaySignedOut -> {
            RunnerStatusBanner(
                title = stringResource(R.string.sessions_banner_relay_expired_title),
                body = stringResource(R.string.sessions_banner_relay_expired_body),
                tone = BannerTone.Warning,
                icon = RunnerIcons.Cloud,
                primaryActionLabel = stringResource(R.string.sessions_banner_sign_in),
                onPrimaryAction = onSignIn,
                secondaryActionLabel = stringResource(R.string.sessions_banner_edit_routes),
                onSecondaryAction = onEditRoutes,
            )
        }
        ConnectionBannerKind.Error -> {
            val errorState = state as HostConnectionState.Error
            val errorBody = resolveConnectionErrorMessage(
                state = errorState,
                timedOutLabel = stringResource(R.string.route_diag_timed_out),
            )
            RunnerStatusBanner(
                title = stringResource(R.string.sessions_banner_cant_reach_title, computer.name),
                body = errorBody,
                tone = BannerTone.Warning,
                icon = RunnerIcons.WifiOff,
                primaryActionLabel = stringResource(R.string.common_retry),
                onPrimaryAction = onRetry,
                secondaryActionLabel = stringResource(R.string.sessions_banner_edit_routes),
                onSecondaryAction = onEditRoutes,
            )
        }
        ConnectionBannerKind.RouteDisabled -> {
            RunnerStatusBanner(
                title = stringResource(R.string.sessions_banner_route_disabled_title),
                body = stringResource(R.string.sessions_banner_route_disabled_body, computer.name),
                tone = BannerTone.Warning,
                icon = RunnerIcons.WifiOff,
                primaryActionLabel = stringResource(R.string.sessions_banner_edit_routes),
                onPrimaryAction = onEditRoutes,
            )
        }
        ConnectionBannerKind.Offline -> {
            RunnerStatusBanner(
                title = stringResource(R.string.sessions_banner_offline_title, computer.name),
                body = stringResource(R.string.sessions_banner_offline_body),
                tone = BannerTone.Warning,
                icon = RunnerIcons.WifiOff,
                primaryActionLabel = stringResource(R.string.common_retry),
                onPrimaryAction = onRetry,
                secondaryActionLabel = stringResource(R.string.sessions_banner_edit_routes),
                onSecondaryAction = onEditRoutes,
            )
        }
        ConnectionBannerKind.Reconnecting -> {
            RunnerStatusBanner(
                title = stringResource(R.string.sessions_banner_reconnecting_title, computer.name),
                body = stringResource(R.string.sessions_banner_reconnecting_body),
                tone = BannerTone.Neutral,
                icon = RunnerIcons.WifiOff,
            )
        }
        ConnectionBannerKind.OverviewUnavailable -> {
            RunnerStatusBanner(
                title = stringResource(R.string.sessions_banner_unavailable_title),
                body = stringResource(R.string.sessions_banner_unavailable_body, computer.name),
                tone = BannerTone.Warning,
                icon = RunnerIcons.AlertTriangle,
                primaryActionLabel = stringResource(R.string.common_retry),
                onPrimaryAction = onRetry,
            )
        }
        ConnectionBannerKind.None -> Unit
    }
}

@Composable
private fun SessionsLoadingList() {
    val colors = RunnerThemeTokens.colors
    val loadingDescription = stringResource(R.string.sessions_loading_cd)
    val pulse = if (ValueAnimator.areAnimatorsEnabled()) {
        rememberInfiniteTransition(label = "Sessions").animateFloat(
            initialValue = 1f,
            targetValue = 0.55f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = EaseInOut),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "Loading opacity",
        )
    } else null
    val rowColor = if (colors.isLight) colors.line else colors.raised
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = loadingDescription }
            .graphicsLayer { alpha = pulse?.value ?: 1f },
    ) {
        for ((section, widths) in listOf(52 to listOf(150, 212), 70 to listOf(184, 122, 240, 168, 204, 136))) {
            Box(Modifier.height(44.dp).padding(top = 18.dp)) {
                Spacer(Modifier.size(section.dp, 8.dp).background(colors.lineStrong, RoundedCornerShape(4.dp)))
            }
            for (width in widths) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                        Spacer(Modifier.size(16.dp).background(rowColor, RoundedCornerShape(5.dp)))
                    }
                    Spacer(Modifier.size(width.dp, 10.dp).background(rowColor, RoundedCornerShape(5.dp)))
                }
            }
        }
    }
}

@Composable
private fun EmptyOverviewCard(onNewChat: () -> Unit) {
    val colors = RunnerThemeTokens.colors
    RunnerCard(modifier = Modifier.padding(top = 16.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.sessions_empty_title),
                style = MaterialTheme.typography.titleMedium,
                color = colors.fg,
            )
            Text(
                text = stringResource(R.string.sessions_empty_body),
                style = MaterialTheme.typography.bodySmall,
                color = colors.fg2,
                textAlign = TextAlign.Center,
            )
            RunnerPrimaryButton(
                text = stringResource(R.string.sessions_new_chat),
                icon = RunnerIcons.MessageSquarePlus,
                onClick = onNewChat,
            )
        }
    }
}

@Composable
private fun FloatingSessionsBottomBar(
    activeComputer: Computer?,
    computerName: String,
    loading: Boolean,
    connectionState: HostConnectionState,
    showUpdateDot: Boolean,
    onOpenHostSwitcher: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunnerThemeTokens.colors
    val connected = connectionState as? HostConnectionState.Connected
    val discovering = loading && activeComputer == null
    val routeSubtitle = when {
        activeComputer == null -> stringResource(R.string.sessions_pair_to_start)
        activeComputer.isTurnedOff -> stringResource(R.string.conn_turned_off)
        connected != null -> {
            val label = when (connected.route) {
                RouteKind.Lan -> stringResource(R.string.route_lan)
                RouteKind.Tailscale -> stringResource(R.string.route_tailscale)
                RouteKind.Relay -> stringResource(R.string.route_relay)
            }
            val rtt = connected.rttMs
            if (rtt != null) stringResource(R.string.conn_route_rtt, label, rtt) else label
        }
        loading || connectionState is HostConnectionState.Connecting -> stringResource(R.string.conn_connecting)
        connectionState is HostConnectionState.Revoked -> stringResource(R.string.conn_access_revoked)
        else -> stringResource(R.string.conn_offline)
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f, fill = false)
                .shadow(elevation = if (colors.isLight) 6.dp else 0.dp, shape = RoundedCornerShape(28.dp))
                .clip(RoundedCornerShape(28.dp))
                .background(colors.panel)
                .border(1.dp, colors.lineStrong, RoundedCornerShape(28.dp))
                .clickable(enabled = !discovering, onClick = onOpenHostSwitcher)
                .padding(start = 8.dp, end = 14.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(colors.raised),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = activeComputer?.let { platformIcon(it.info.platform) } ?: RunnerIcons.Monitor,
                    contentDescription = null,
                    tint = if (activeComputer == null) colors.fg3 else colors.fg2,
                    modifier = Modifier.size(16.dp),
                )
            }
            val typography = MaterialTheme.typography
            val labelHeight = with(LocalDensity.current) {
                typography.titleSmall.lineHeight.toDp() + typography.bodySmall.lineHeight.toDp()
            }
            Column(
                modifier = Modifier.weight(1f, fill = false).heightIn(min = labelHeight),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = computerName,
                    style = if (discovering) typography.titleSmall else typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (activeComputer == null) colors.fg2 else colors.fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!discovering) Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (activeComputer != null) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        connected != null -> colors.accent
                                        connectionState is HostConnectionState.Revoked -> colors.warn
                                        else -> colors.fg3
                                    },
                                ),
                        )
                    }
                    Text(
                        text = routeSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.fg2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (activeComputer != null) {
                Icon(
                    imageVector = RunnerIcons.ChevronsUpDown,
                    contentDescription = stringResource(R.string.sessions_switch_computer_cd),
                    tint = colors.fg3,
                    modifier = Modifier.size(15.dp),
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Box(modifier = Modifier.size(48.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .shadow(elevation = if (colors.isLight) 6.dp else 0.dp, shape = CircleShape)
                    .clip(CircleShape)
                    .background(colors.panel)
                    .border(1.dp, colors.lineStrong, CircleShape)
                    .clickable(onClick = onOpenSettings),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = RunnerIcons.Settings,
                    contentDescription = if (showUpdateDot) {
                        stringResource(R.string.sessions_settings_update_cd)
                    } else {
                        stringResource(R.string.sessions_settings_cd)
                    },
                    tint = colors.fg,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (showUpdateDot) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = (-1).dp, y = 1.dp)
                        .size(12.dp)
                        .background(colors.accent, CircleShape)
                        .border(2.5.dp, colors.bg, CircleShape),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionContextActionsSheet(
    item: SessionListItem,
    actions: List<SessionRowAction>,
    showingMovePicker: Boolean,
    projects: List<Project>,
    currentProjectId: String?,
    onDismiss: () -> Unit,
    onBackFromMovePicker: () -> Unit,
    onSelectAction: (SessionRowAction) -> Unit,
    onSelectMoveProject: (String?) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.panel,
        contentColor = colors.fg,
    ) {
        if (showingMovePicker && item is SessionListItem.TabRow) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onBackFromMovePicker),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = RunnerIcons.ArrowLeft,
                            contentDescription = stringResource(R.string.common_back),
                            tint = colors.fg,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(
                        text = stringResource(R.string.sessions_action_move_to_project),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (project in projects) {
                        ContextActionRow(
                            icon = RunnerIcons.Folder,
                            label = project.name,
                            selected = project.id == currentProjectId,
                            onClick = { onSelectMoveProject(project.id) },
                        )
                    }
                    if (projects.isNotEmpty()) {
                        HorizontalDivider(
                            color = colors.line,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                    ContextActionRow(
                        icon = RunnerIcons.History,
                        label = stringResource(R.string.sessions_move_no_project),
                        selected = currentProjectId == null,
                        onClick = { onSelectMoveProject(null) },
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                for (action in actions) {
                    when (action) {
                        SessionRowAction.Rename -> ContextActionRow(
                            icon = RunnerIcons.Edit,
                            label = stringResource(R.string.common_rename),
                            onClick = { onSelectAction(action) },
                        )
                        SessionRowAction.Pin -> ContextActionRow(
                            icon = RunnerIcons.Pin,
                            label = if (item.pinned) {
                                stringResource(R.string.sessions_action_unpin)
                            } else {
                                stringResource(R.string.sessions_action_pin)
                            },
                            onClick = { onSelectAction(action) },
                        )
                        SessionRowAction.MoveToProject -> ContextActionRow(
                            icon = RunnerIcons.FolderInput,
                            label = stringResource(R.string.sessions_action_move_to_project),
                            onClick = { onSelectAction(action) },
                        )
                        SessionRowAction.Stop -> ContextActionRow(
                            icon = RunnerIcons.StopSquare,
                            label = stringResource(R.string.common_stop),
                            onClick = { onSelectAction(action) },
                        )
                        SessionRowAction.Resume -> ContextActionRow(
                            icon = RunnerIcons.Play,
                            label = stringResource(R.string.common_resume),
                            onClick = { onSelectAction(action) },
                        )
                        SessionRowAction.ArchiveChat,
                        SessionRowAction.ArchiveMission,
                        -> ContextActionRow(
                            icon = RunnerIcons.Archive,
                            label = stringResource(R.string.common_archive),
                            tint = colors.danger,
                            onClick = { onSelectAction(action) },
                        )
                        SessionRowAction.CloseTerminal -> ContextActionRow(
                            icon = RunnerIcons.CircleX,
                            label = stringResource(R.string.sessions_action_close_terminal),
                            tint = colors.danger,
                            onClick = { onSelectAction(action) },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun ContextActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: androidx.compose.ui.graphics.Color = RunnerThemeTokens.colors.fg,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                imageVector = RunnerIcons.Check,
                contentDescription = stringResource(R.string.common_selected),
                tint = colors.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

private fun buildSubtitle(projectName: String?, branch: String?): String? = when {
    !projectName.isNullOrBlank() && !branch.isNullOrBlank() -> "$projectName › $branch"
    !branch.isNullOrBlank() -> branch
    !projectName.isNullOrBlank() -> projectName
    else -> null
}
