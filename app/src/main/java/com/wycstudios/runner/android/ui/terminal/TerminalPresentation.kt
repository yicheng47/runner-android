package com.wycstudios.runner.android.ui.terminal

import android.content.Context
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.companion.ActionKind
import com.wycstudios.runner.android.models.companion.ActionPane
import com.wycstudios.runner.android.models.companion.ActionTarget
import com.wycstudios.runner.android.models.companion.Checkout
import com.wycstudios.runner.android.models.companion.ClosedReason
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.Pane
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SplitDirection
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.Tab
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.stores.TerminalUnavailableKind
import com.wycstudios.runner.android.ui.missions.MissionProjector
import com.wycstudios.runner.android.ui.navigation.Destination
import com.wycstudios.runner.android.ui.sessions.ActionConfirmation
import com.wycstudios.runner.android.ui.sessions.ValidatedWireAction
import com.wycstudios.runner.android.ui.sessions.canResumeSession
import com.wycstudios.runner.android.ui.sessions.containsUnknown
import com.wycstudios.runner.android.ui.sessions.isDirectChatSession
import com.wycstudios.runner.android.ui.sessions.isSessionNoLiveTerminal
import com.wycstudios.runner.android.ui.sessions.isShellSession
import com.wycstudios.runner.android.ui.sessions.isSplitTab

internal data class TerminalStrings(
    val endedSession: String = "Ended session",
    val loadingSession: String = "Loading session…",
    val sessionUnavailable: String = "Session unavailable",
    val unknownTabLayout: String = "This tab layout needs a newer version of Runner",
) {
    companion object {
        fun fromContext(context: Context): TerminalStrings = TerminalStrings(
            endedSession = context.getString(R.string.terminal_ended_session),
            loadingSession = context.getString(R.string.terminal_loading_session),
            sessionUnavailable = context.getString(R.string.terminal_session_unavailable),
            unknownTabLayout = context.getString(R.string.terminal_pane_unknown_layout),
        )
    }
}

internal data class TerminalPresentation(
    val title: String,
    val kindLabel: String?,
    val status: Status,
    val statusLabel: String,
    val unread: Boolean,
    val isEnded: Boolean,
    val isLoading: Boolean,
    val isStopped: Boolean,
    val hasNoLiveTerminal: Boolean,
    val canResume: Boolean,
    val canToggleRunning: Boolean,
    val roleHandle: String?,
    val runtime: String?,
    val model: String?,
    val kind: SessionKind?,
    val branch: String?,
    val cwd: String?,
) {
    companion object {
        fun project(
            overviewLoaded: Boolean,
            sessionId: String,
            session: Session?,
            tab: Tab?,
            lastKnownSession: Session? = null,
            lastKnownTabName: String? = null,
            confirmedAbsent: Boolean = false,
            refreshFailed: Boolean = false,
            strings: TerminalStrings = TerminalStrings(),
        ): TerminalPresentation {
            val hasSeenLive = lastKnownSession != null
            val isEnded = overviewLoaded && session == null && (hasSeenLive || confirmedAbsent)
            val isLoading = session == null && !isEnded && !refreshFailed
            val effective = session ?: lastKnownSession
            val title = tab?.name?.ifBlank { null }
                ?: session?.title?.ifBlank { null }
                ?: lastKnownTabName?.ifBlank { null }
                ?: lastKnownSession?.title?.ifBlank { null }
                ?: when {
                    isEnded -> strings.endedSession
                    isLoading -> strings.loadingSession
                    else -> strings.sessionUnavailable
                }
            val status = when {
                isEnded -> Status.Stopped
                session != null -> session.status.status
                else -> Status.Idle
            }
            val statusLabel = when {
                isEnded -> "ended"
                isLoading -> "loading"
                session == null -> "unavailable"
                else -> status.wireValue
            }
            val hasNoLiveTerminal = session != null && status.hasNoLiveTerminal()
            val canResume = session?.canResumeConversation() == true
            return TerminalPresentation(
                title = title,
                kindLabel = effective?.kind?.wireValue,
                status = status,
                statusLabel = statusLabel,
                unread = if (session == null) false else session.status.unread,
                isEnded = isEnded,
                isLoading = isLoading,
                isStopped = session != null && status.effective() == Status.Stopped,
                hasNoLiveTerminal = hasNoLiveTerminal,
                canResume = canResume,
                canToggleRunning = session != null && (!hasNoLiveTerminal || canResume),
                roleHandle = effective?.roleHandle?.ifBlank { null },
                runtime = effective?.runtime?.ifBlank { null },
                model = effective?.model?.ifBlank { null },
                kind = effective?.kind,
                branch = (effective?.checkout as? Checkout.Git)?.branch?.ifBlank { null },
                cwd = effective?.cwd?.ifBlank { null },
            )
        }
    }
}

internal enum class TerminalOverlay { Stopped, Ended }

internal enum class TerminalRunAction { Stop, Resume, None }

internal enum class TerminalBannerAction { RetryAttach, Dismiss }

internal fun HostConnectionState.canReconnectTerminal() =
    this is HostConnectionState.Disconnected || this is HostConnectionState.Error

internal fun TerminalPresentation.overlay(
    reason: ClosedReason?,
    attached: Boolean = false,
): TerminalOverlay? = when {
    isEnded || reason == ClosedReason.Archived -> TerminalOverlay.Ended
    !hasNoLiveTerminal && reason == null -> null
    attached && reason == null && canResume -> null
    canResume -> TerminalOverlay.Stopped
    else -> TerminalOverlay.Ended
}

internal fun TerminalPresentation.runAction(
    overlay: TerminalOverlay?,
    sessionPresent: Boolean,
    attached: Boolean = false,
): TerminalRunAction = when {
    !sessionPresent -> TerminalRunAction.None
    overlay == TerminalOverlay.Stopped && canResume -> TerminalRunAction.Resume
    overlay == null && (!hasNoLiveTerminal || (attached && canResume)) -> TerminalRunAction.Stop
    else -> TerminalRunAction.None
}

internal fun TerminalPresentation.bannerAction(
    overlay: TerminalOverlay?,
    sessionPresent: Boolean,
    attached: Boolean,
): TerminalBannerAction =
    if (overlay == null && sessionPresent && !attached && !hasNoLiveTerminal) {
        TerminalBannerAction.RetryAttach
    } else {
        TerminalBannerAction.Dismiss
    }

internal fun Pane.splitWith(
    selected: String,
    shell: String,
    id: String = "root",
    unknownLayoutMessage: String = "This tab layout needs a newer version of Runner",
): ActionPane = when (this) {
    is Pane.Leaf -> if (session == selected) {
        ActionPane.Split(id, SplitDirection.Row, listOf(50.0, 50.0),
            ActionPane.Leaf("${id}a", session), ActionPane.Leaf("${id}b", shell))
    } else ActionPane.Leaf(id, session)
    is Pane.Split -> ActionPane.Split(id, split, sizes,
        a.splitWith(selected, shell, "${id}a", unknownLayoutMessage),
        b.splitWith(selected, shell, "${id}b", unknownLayoutMessage))
    is Pane.Unknown -> error(unknownLayoutMessage)
}

internal enum class TerminalMenuAction {
    TakeControl,
    Rename,
    Stop,
    Resume,
    ArchiveChat,
    CloseTerminal,
}

internal sealed interface TerminalArchiveDecision {
    data object Ignore : TerminalArchiveDecision
    data class Immediate(val sessionId: String) : TerminalArchiveDecision
    data class Confirm(val confirmation: ActionConfirmation.ArchiveChat) : TerminalArchiveDecision
}

internal sealed interface PostRemovalNavigation {
    data object None : PostRemovalNavigation
    data object PopBack : PostRemovalNavigation
    data class SwitchToPane(val destination: Destination.Terminal) : PostRemovalNavigation
}

internal fun tabAllSessionIds(tab: Tab): List<String> =
    (tab.panes.sessionIds() + tab.shells).distinct()

internal fun liveTabPaneIds(tab: Tab, sessions: Map<String, Session>): List<String> =
    tabAllSessionIds(tab).filter { it in sessions }

internal fun resolveOwningTerminalTab(
    overview: Overview?,
    sessionId: String,
    destinationTabId: String?,
): Tab? {
    val ov = overview ?: return null
    return ov.tabs.firstOrNull { it.id == destinationTabId && sessionId in tabAllSessionIds(it) }
        ?: ov.tabs.firstOrNull { sessionId in tabAllSessionIds(it) }
}

internal fun resolveTerminalTab(
    overview: Overview?,
    sessionId: String,
    destinationTabId: String?,
): Tab? {
    val ov = overview ?: return null
    return resolveOwningTerminalTab(ov, sessionId, destinationTabId)
        ?: destinationTabId?.let { tid ->
            ov.tabs.firstOrNull { it.id == tid && liveTabPaneIds(it, ov.sessions).isNotEmpty() }
        }
}

internal fun paneIdentityTitle(
    session: Session,
    tab: Tab?,
    fallbackTitle: String,
): String {
    val split = tab != null && isSplitTab(tab)
    return if (split) {
        session.title.ifBlank { null }
            ?: tab?.name?.ifBlank { null }
            ?: session.cwd?.ifBlank { null }
            ?: fallbackTitle
    } else {
        tab?.name?.ifBlank { null }
            ?: session.title.ifBlank { null }
            ?: session.cwd?.ifBlank { null }
            ?: fallbackTitle
    }
}

internal data class PinnedTerminalRename(
    val target: ActionTarget,
    val text: String,
)

internal fun resolveTerminalRenameTarget(sessionId: String, tab: Tab?): ActionTarget =
    if (tab == null) ActionTarget(ActionKind.Session, sessionId) else ActionTarget(ActionKind.Tab, tab.id)

internal fun isTerminalRenameTargetValid(
    pinnedTarget: ActionTarget,
    sessionId: String,
    destinationTabId: String?,
    overview: Overview?,
    features: Set<String>,
    online: Boolean,
): Boolean {
    if (!online || overview == null || "rename" !in features) return false
    if (overview.sessions[sessionId] == null) return false
    val currentTab = resolveOwningTerminalTab(overview, sessionId, destinationTabId)
    return resolveTerminalRenameTarget(sessionId, currentTab) == pinnedTarget
}

internal fun validateTerminalRename(
    pinned: PinnedTerminalRename,
    sessionId: String,
    destinationTabId: String?,
    overview: Overview?,
    features: Set<String>,
    online: Boolean,
): ValidatedWireAction.Rename? {
    val trimmed = pinned.text.trim()
    if (trimmed.isEmpty()) return null
    if (!isTerminalRenameTargetValid(pinned.target, sessionId, destinationTabId, overview, features, online)) {
        return null
    }
    return ValidatedWireAction.Rename(pinned.target, trimmed)
}

internal fun canAddPaneToTerminalTab(
    sessionId: String,
    tab: Tab?,
    overview: Overview?,
    features: Set<String>,
    online: Boolean,
): Boolean {
    if (!online || tab == null || overview == null) return false
    if ("layout" !in features || "startShell" !in features) return false
    if (tab.hasLocalFiles || tab.shells.isNotEmpty() || tab.panes.containsUnknown()) return false
    if (overview.sessions[sessionId] == null) return false
    return sessionId in tab.panes.sessionIds()
}

internal data class TerminalMenuPin(
    val sessionId: String,
    val runAction: TerminalMenuAction?,
    val isLive: Boolean,
)

internal fun isTerminalLiveForActions(
    sessionId: String,
    session: Session,
    closedReason: ClosedReason? = null,
    attached: Boolean = false,
    unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
): Boolean {
    val notFound = closedReason == ClosedReason.Archived ||
        unavailableSessions[sessionId] == TerminalUnavailableKind.NotFound
    if (notFound) return false
    val noLiveTerminal = isSessionNoLiveTerminal(sessionId, session, unavailableSessions)
    return !noLiveTerminal || (attached && closedReason == null && session.canResumeConversation())
}

internal fun resolveLiveTerminalMenuRunAction(
    sessionId: String,
    overview: Overview?,
    features: Set<String>,
    online: Boolean,
    closedReason: ClosedReason? = null,
    attached: Boolean = false,
    unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
): TerminalMenuAction? {
    if (!online || overview == null) return null
    val session = overview.sessions[sessionId] ?: return null
    if (session.kind != SessionKind.Chat && session.kind != SessionKind.Agent) return null
    val notFound = closedReason == ClosedReason.Archived ||
        unavailableSessions[sessionId] == TerminalUnavailableKind.NotFound
    if (notFound) return null
    val live = isTerminalLiveForActions(
        sessionId = sessionId,
        session = session,
        closedReason = closedReason,
        attached = attached,
        unavailableSessions = unavailableSessions,
    )
    return when {
        live -> if ("stop" in features) TerminalMenuAction.Stop else null
        canResumeSession(sessionId, session, unavailableSessions) ->
            if ("resume" in features) TerminalMenuAction.Resume else null
        else -> null
    }
}

internal fun isTerminalMenuPinValid(
    pin: TerminalMenuPin,
    sessionId: String,
    overview: Overview?,
    features: Set<String>,
    online: Boolean,
    closedReason: ClosedReason? = null,
    attached: Boolean = false,
    unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
): Boolean {
    if (!online || pin.sessionId != sessionId) return false
    val ov = overview ?: return false
    val session = ov.sessions[sessionId] ?: return false
    val live = isTerminalLiveForActions(
        sessionId = sessionId,
        session = session,
        closedReason = closedReason,
        attached = attached,
        unavailableSessions = unavailableSessions,
    )
    if (live != pin.isLive) return false
    val liveRunAction = resolveLiveTerminalMenuRunAction(
        sessionId = sessionId,
        overview = ov,
        features = features,
        online = true,
        closedReason = closedReason,
        attached = attached,
        unavailableSessions = unavailableSessions,
    )
    return liveRunAction == pin.runAction
}

internal fun resolveTerminalMenuActions(
    sessionId: String,
    overview: Overview?,
    features: Set<String>,
    online: Boolean,
    readOnly: Boolean,
    overlay: TerminalOverlay?,
    closedReason: ClosedReason? = null,
    attached: Boolean = false,
    unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
): List<TerminalMenuAction> {
    val actions = ArrayList<TerminalMenuAction>(4)
    if (readOnly && online) {
        actions.add(TerminalMenuAction.TakeControl)
    }
    val ov = overview ?: return actions
    val session = ov.sessions[sessionId] ?: return actions
    if (!online) return actions

    if ("rename" in features) {
        actions.add(TerminalMenuAction.Rename)
    }

    val notFound = closedReason == ClosedReason.Archived ||
        unavailableSessions[sessionId] == TerminalUnavailableKind.NotFound

    when (session.kind) {
        SessionKind.Shell -> {
            if (!notFound && "close" in features) {
                actions.add(TerminalMenuAction.CloseTerminal)
            }
        }
        SessionKind.Chat -> {
            val isDirect = isDirectChatSession(sessionId, ov)
            if (overlay != TerminalOverlay.Ended) {
                resolveLiveTerminalMenuRunAction(
                    sessionId = sessionId,
                    overview = ov,
                    features = features,
                    online = true,
                    closedReason = closedReason,
                    attached = attached,
                    unavailableSessions = unavailableSessions,
                )?.let(actions::add)
            }
            if (isDirect && !notFound && "archive" in features) {
                actions.add(TerminalMenuAction.ArchiveChat)
            }
        }
        SessionKind.Agent -> {
            if (overlay != TerminalOverlay.Ended) {
                resolveLiveTerminalMenuRunAction(
                    sessionId = sessionId,
                    overview = ov,
                    features = features,
                    online = true,
                    closedReason = closedReason,
                    attached = attached,
                    unavailableSessions = unavailableSessions,
                )?.let(actions::add)
            }
        }
        is SessionKind.Unrecognized -> Unit
    }
    return actions
}

internal fun canDispatchTerminalRunAction(
    action: TerminalMenuAction,
    sessionId: String,
    overview: Overview?,
    features: Set<String>,
    online: Boolean,
    closedReason: ClosedReason? = null,
    attached: Boolean = false,
    unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
    menuPin: TerminalMenuPin? = null,
): Boolean {
    if (menuPin != null && !isTerminalMenuPinValid(
            pin = menuPin,
            sessionId = sessionId,
            overview = overview,
            features = features,
            online = online,
            closedReason = closedReason,
            attached = attached,
            unavailableSessions = unavailableSessions,
        )
    ) {
        return false
    }
    val liveRunAction = resolveLiveTerminalMenuRunAction(
        sessionId = sessionId,
        overview = overview,
        features = features,
        online = online,
        closedReason = closedReason,
        attached = attached,
        unavailableSessions = unavailableSessions,
    )
    return liveRunAction == action && (action == TerminalMenuAction.Stop || action == TerminalMenuAction.Resume)
}

internal fun resolveTerminalArchiveDecision(
    sessionId: String,
    hostFingerprint: String,
    hostName: String,
    tab: Tab?,
    overview: Overview?,
    features: Set<String>,
    online: Boolean,
    fallbackTitle: String,
    closedReason: ClosedReason? = null,
    attached: Boolean = false,
    unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
    menuPin: TerminalMenuPin? = null,
): TerminalArchiveDecision {
    if (menuPin != null && !isTerminalMenuPinValid(
            pin = menuPin,
            sessionId = sessionId,
            overview = overview,
            features = features,
            online = online,
            closedReason = closedReason,
            attached = attached,
            unavailableSessions = unavailableSessions,
        )
    ) {
        return TerminalArchiveDecision.Ignore
    }
    val notFound = closedReason == ClosedReason.Archived ||
        unavailableSessions[sessionId] == TerminalUnavailableKind.NotFound
    if (!online || overview == null || "archive" !in features || notFound) {
        return TerminalArchiveDecision.Ignore
    }
    if (!isDirectChatSession(sessionId, overview)) return TerminalArchiveDecision.Ignore
    val session = overview.sessions[sessionId] ?: return TerminalArchiveDecision.Ignore
    // Share the same live check as run-action eligibility so post-resume attached chats keep the running warning while stale ClosedReason.Stopped cannot skip it.
    if (!isTerminalLiveForActions(
            sessionId = sessionId,
            session = session,
            closedReason = closedReason,
            attached = attached,
            unavailableSessions = unavailableSessions,
        )
    ) {
        return TerminalArchiveDecision.Immediate(sessionId)
    }
    return TerminalArchiveDecision.Confirm(
        ActionConfirmation.ArchiveChat(
            hostFingerprint = hostFingerprint,
            tabId = null,
            sessionId = sessionId,
            titleArg = paneIdentityTitle(session, tab, fallbackTitle),
            runtimeDisplayName = MissionProjector.formatRuntimeDisplay(session.runtime),
            isStopped = false,
            hostName = hostName,
        ),
    )
}

internal fun resolveTerminalCloseConfirmation(
    sessionId: String,
    hostFingerprint: String,
    hostName: String,
    tab: Tab?,
    overview: Overview?,
    features: Set<String>,
    online: Boolean,
    fallbackTitle: String,
    closedReason: ClosedReason? = null,
    attached: Boolean = false,
    unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
    menuPin: TerminalMenuPin? = null,
): ActionConfirmation.CloseTerminal? {
    if (menuPin != null && !isTerminalMenuPinValid(
            pin = menuPin,
            sessionId = sessionId,
            overview = overview,
            features = features,
            online = online,
            closedReason = closedReason,
            attached = attached,
            unavailableSessions = unavailableSessions,
        )
    ) {
        return null
    }
    val notFound = closedReason == ClosedReason.Archived ||
        unavailableSessions[sessionId] == TerminalUnavailableKind.NotFound
    if (!online || overview == null || "close" !in features || notFound) return null
    if (!isShellSession(sessionId, overview)) return null
    val session = overview.sessions[sessionId] ?: return null
    return ActionConfirmation.CloseTerminal(
        hostFingerprint = hostFingerprint,
        tabId = null,
        sessionId = sessionId,
        titleArg = paneIdentityTitle(session, tab, fallbackTitle),
        hostName = hostName,
    )
}

internal fun resolvePostRemovalNavigation(
    currentDestination: Destination,
    originDestination: Destination.Terminal,
    removedSessionId: String,
    originTabId: String?,
    refreshedOverview: Overview?,
): PostRemovalNavigation {
    if (currentDestination != originDestination) return PostRemovalNavigation.None
    val tab = originTabId?.let { tid -> refreshedOverview?.tabs?.firstOrNull { it.id == tid } }
    val remaining = tab?.let { liveTabPaneIds(it, refreshedOverview?.sessions.orEmpty()) }
        .orEmpty()
        .filter { it != removedSessionId }
    return if (remaining.isNotEmpty() && tab != null) {
        PostRemovalNavigation.SwitchToPane(
            originDestination.copy(sessionId = remaining.first(), tabId = tab.id),
        )
    } else {
        PostRemovalNavigation.PopBack
    }
}
