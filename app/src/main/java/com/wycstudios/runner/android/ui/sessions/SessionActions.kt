package com.wycstudios.runner.android.ui.sessions

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.companion.ActionKind
import com.wycstudios.runner.android.models.companion.ActionTarget
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.Pane
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SidebarNode
import com.wycstudios.runner.android.models.companion.SidebarNodeKind
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.Tab
import com.wycstudios.runner.android.stores.HostStore
import com.wycstudios.runner.android.stores.TerminalUnavailableKind
import com.wycstudios.runner.android.ui.missions.MissionPresentation
import com.wycstudios.runner.android.ui.missions.MissionProjector
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens

enum class SessionRowAction {
    Rename,
    Pin,
    MoveToProject,
    Stop,
    Resume,
    ArchiveChat,
    CloseTerminal,
    ArchiveMission,
}

data class SingleDirectSession(
    val sessionId: String,
    val session: Session,
)

data class PinnedRowTarget(
    val hostFingerprint: String,
    val itemKey: String,
    val expectedSingleSessionId: String? = null,
    val expectedSingleSessionKind: SessionKind? = null,
    val expectedRunAction: SessionRowAction? = null,
    val enforceRunActionPin: Boolean = true,
    val showingMovePicker: Boolean = false,
)

sealed interface ActionConfirmation {
    val hostFingerprint: String
    val titleArg: String
    val hostName: String

    data class ArchiveChat(
        override val hostFingerprint: String,
        val tabId: String?,
        val sessionId: String,
        override val titleArg: String,
        val runtimeDisplayName: String?,
        val isStopped: Boolean,
        override val hostName: String,
    ) : ActionConfirmation

    data class CloseTerminal(
        override val hostFingerprint: String,
        val tabId: String?,
        val sessionId: String,
        override val titleArg: String,
        override val hostName: String,
    ) : ActionConfirmation

    data class ArchiveMission(
        override val hostFingerprint: String,
        val missionId: String,
        override val titleArg: String,
        override val hostName: String,
    ) : ActionConfirmation
}

sealed interface ValidatedWireAction {
    val inFlightKey: String

    data class Rename(
        val target: ActionTarget,
        val name: String,
    ) : ValidatedWireAction {
        override val inFlightKey: String = "${target.kind.name}:${target.id}"
    }

    data class Pin(
        val target: ActionTarget,
        val pinned: Boolean,
    ) : ValidatedWireAction {
        override val inFlightKey: String = "${target.kind.name}:${target.id}"
    }

    data class Move(
        val target: ActionTarget,
        val project: String?,
        val order: List<ActionTarget>,
    ) : ValidatedWireAction {
        override val inFlightKey: String = "${target.kind.name}:${target.id}"
    }

    data class StopSession(
        val sessionId: String,
    ) : ValidatedWireAction {
        override val inFlightKey: String = "Session:$sessionId"
    }

    data class ResumeSession(
        val sessionId: String,
    ) : ValidatedWireAction {
        override val inFlightKey: String = "Session:$sessionId"
    }

    data class ArchiveSession(
        val sessionId: String,
    ) : ValidatedWireAction {
        override val inFlightKey: String = "Session:$sessionId"
    }

    data class CloseShell(
        val sessionId: String,
    ) : ValidatedWireAction {
        override val inFlightKey: String = "Session:$sessionId"
    }

    data class StopMission(
        val missionId: String,
    ) : ValidatedWireAction {
        override val inFlightKey: String = "Mission:$missionId"
    }

    data class ResumeMission(
        val missionId: String,
    ) : ValidatedWireAction {
        override val inFlightKey: String = "Mission:$missionId"
    }

    data class ArchiveMission(
        val missionId: String,
    ) : ValidatedWireAction {
        override val inFlightKey: String = "Mission:$missionId"
    }
}

internal fun Pane.leafCount(): Int = when (this) {
    is Pane.Leaf -> 1
    is Pane.Unknown -> 1
    is Pane.Split -> a.leafCount() + b.leafCount()
}

internal fun Pane.containsUnknown(): Boolean = when (this) {
    is Pane.Unknown -> true
    is Pane.Leaf -> false
    is Pane.Split -> a.containsUnknown() || b.containsUnknown()
}

internal fun isSplitTab(tab: Tab): Boolean {
    if (tab.hasLocalFiles) return true
    if (tab.panes is Pane.Split) return true
    val rawPaneIds = tab.panes.sessionIds()
    if (rawPaneIds.distinct().size > 1) return true
    if (rawPaneIds.isEmpty() && tab.shells.distinct().size > 1) return true
    return false
}

internal fun isChatStoppedForAction(session: Session): Boolean = session.hasNoLiveTerminal()

internal fun isSessionNoLiveTerminal(
    sessionId: String,
    session: Session,
    unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
): Boolean = session.hasNoLiveTerminal() || sessionId in unavailableSessions

internal fun canResumeSession(
    sessionId: String,
    session: Session,
    unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
): Boolean = unavailableSessions[sessionId] != TerminalUnavailableKind.NotFound &&
    session.canResumeConversation()

internal fun resolveSingleDirectSession(
    tab: Tab,
    sessions: Map<String, Session>,
    missionMemberIds: Set<String>,
): SingleDirectSession? {
    if (isSplitTab(tab)) return null
    val leaf = tab.panes as? Pane.Leaf ?: return null
    val candidateId = when {
        leaf.session != null -> leaf.session
        tab.shells.size == 1 -> tab.shells[0]
        else -> return null
    }
    val session = sessions[candidateId] ?: return null
    // Check raw wire kind so unrecognized future kinds are never coerced to direct chat.
    return when (session.kind) {
        SessionKind.Shell -> SingleDirectSession(candidateId, session)
        SessionKind.Chat -> if (candidateId !in missionMemberIds) SingleDirectSession(candidateId, session) else null
        SessionKind.Agent, is SessionKind.Unrecognized -> null
    }
}

internal fun resolveSingleDirectSession(
    tab: Tab,
    overview: Overview,
): SingleDirectSession? {
    val missionMemberIds = HashSet<String>(overview.missions.size * 3)
    for (mission in overview.missions) {
        for (member in mission.members) missionMemberIds.add(member.session)
    }
    return resolveSingleDirectSession(tab, overview.sessions, missionMemberIds)
}

internal fun isDirectChatSession(
    sessionId: String,
    overview: Overview,
): Boolean {
    val session = overview.sessions[sessionId] ?: return false
    if (session.kind != SessionKind.Chat) return false
    return overview.missions.none { mission -> mission.members.any { it.session == sessionId } }
}

internal fun isShellSession(
    sessionId: String,
    overview: Overview,
): Boolean = overview.sessions[sessionId]?.kind == SessionKind.Shell

object SessionRowActions {

    fun expectedRunActionFor(item: SessionListItem): SessionRowAction? = when (item) {
        is SessionListItem.TabRow -> when {
            !item.canStopOrResume -> null
            item.isStoppedForAction -> SessionRowAction.Resume
            else -> SessionRowAction.Stop
        }
        is SessionListItem.MissionRow ->
            if (item.isStoppedForAction) SessionRowAction.Resume else SessionRowAction.Stop
    }

    fun pinTarget(
        hostFingerprint: String,
        item: SessionListItem,
        enforceRunAction: Boolean = true,
    ): PinnedRowTarget = when (item) {
        is SessionListItem.TabRow -> PinnedRowTarget(
            hostFingerprint = hostFingerprint,
            itemKey = item.key,
            expectedSingleSessionId = item.singleSessionId,
            expectedSingleSessionKind = if (item.singleSessionId != null) item.kind else null,
            expectedRunAction = expectedRunActionFor(item),
            enforceRunActionPin = enforceRunAction,
        )
        is SessionListItem.MissionRow -> PinnedRowTarget(
            hostFingerprint = hostFingerprint,
            itemKey = item.key,
            expectedRunAction = expectedRunActionFor(item),
            enforceRunActionPin = enforceRunAction,
        )
    }

    fun resolvePinnedItem(
        pinned: PinnedRowTarget,
        activeHostFingerprint: String?,
        overview: Overview?,
        unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
    ): SessionListItem? {
        if (activeHostFingerprint != pinned.hostFingerprint) return null
        val liveItem = resolveLiveItem(pinned.itemKey, overview, unavailableSessions) ?: return null
        if (liveItem is SessionListItem.TabRow) {
            if (liveItem.singleSessionId != pinned.expectedSingleSessionId) return null
            if (pinned.expectedSingleSessionId != null && liveItem.kind != pinned.expectedSingleSessionKind) {
                return null
            }
        }
        if (pinned.enforceRunActionPin && !pinned.showingMovePicker) {
            if (expectedRunActionFor(liveItem) != pinned.expectedRunAction) {
                return null
            }
        }
        return liveItem
    }

    fun sidebarNodes(overview: Overview): List<SidebarNode> {
        overview.sidebar?.let { return it }
        val result = ArrayList<SidebarNode>(
            overview.projects.size + overview.missions.size + overview.tabs.size,
        )
        overview.projects.forEachIndexed { index, project ->
            result.add(
                SidebarNode(
                    kind = SidebarNodeKind.Project,
                    id = project.id,
                    parent = null,
                    position = index.toLong(),
                    pinnedPosition = null,
                ),
            )
        }
        for (mission in overview.missions) {
            val pos = result.size.toLong()
            result.add(
                SidebarNode(
                    kind = SidebarNodeKind.Mission,
                    id = mission.id,
                    parent = mission.project,
                    position = pos,
                    pinnedPosition = if (mission.pinned) pos else null,
                ),
            )
        }
        for (tab in overview.tabs) {
            val pos = result.size.toLong()
            result.add(
                SidebarNode(
                    kind = SidebarNodeKind.Tab,
                    id = tab.id,
                    parent = tab.project,
                    position = pos,
                    pinnedPosition = if (tab.pinned) pos else null,
                ),
            )
        }
        return result
    }

    fun currentTabProjectId(overview: Overview, tab: Tab): String? {
        val node = overview.sidebar?.firstOrNull {
            it.kind == SidebarNodeKind.Tab && it.id == tab.id
        }
        return if (node != null) node.parent else tab.project
    }

    fun moveOrder(
        overview: Overview,
        target: ActionTarget,
        destinationProjectId: String?,
    ): List<ActionTarget> {
        val nodes = sidebarNodes(overview)
        val ordered = nodes
            .filter { it.parent == destinationProjectId && it.pinnedPosition == null }
            .sortedBy { it.position }
            .filterNot { it.id == target.id && it.kind.toActionKindOrNull() == target.kind }
            .mapNotNull { node ->
                val kind = node.kind.toActionKindOrNull() ?: return@mapNotNull null
                ActionTarget(kind, node.id)
            }
            .toMutableList()
        val matchingNode = nodes.firstOrNull {
            it.id == target.id && it.kind.toActionKindOrNull() == target.kind
        }
        val targetIsUnpinned = when {
            matchingNode != null -> matchingNode.pinnedPosition == null
            target.kind == ActionKind.Tab -> overview.tabs.firstOrNull { it.id == target.id }?.pinned == false
            target.kind == ActionKind.Mission -> overview.missions.firstOrNull { it.id == target.id }?.pinned == false
            else -> false
        }
        if (targetIsUnpinned) {
            ordered.add(target)
        }
        return ordered
    }

    fun resolveLiveItem(
        itemKey: String,
        overview: Overview?,
        unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
    ): SessionListItem? {
        val ov = overview ?: return null
        val projectNames = LinkedHashMap<String, String>(ov.projects.size)
        for (project in ov.projects) projectNames[project.id] = project.name
        return when {
            itemKey.startsWith("tab:") -> {
                val tabId = itemKey.removePrefix("tab:")
                val tab = ov.tabs.firstOrNull { it.id == tabId } ?: return null
                val missionMemberIds = HashSet<String>(ov.missions.size * 3)
                for (m in ov.missions) for (member in m.members) missionMemberIds.add(member.session)
                with(SessionsProjector) {
                    tab.toTabRow(ov.sessions, projectNames, emptyList(), missionMemberIds, unavailableSessions)
                }
            }
            itemKey.startsWith("mission:") -> {
                val missionId = itemKey.removePrefix("mission:")
                val mission = ov.missions.firstOrNull { it.id == missionId } ?: return null
                with(SessionsProjector) {
                    SessionListItem.MissionRow(mission.toMissionItem(ov.sessions, projectNames, unavailableSessions))
                }
            }
            else -> null
        }
    }

    fun resolveActions(
        item: SessionListItem,
        overview: Overview?,
        features: Set<String>,
        online: Boolean,
        unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
    ): List<SessionRowAction> {
        if (!online || overview == null) return emptyList()
        return when (item) {
            is SessionListItem.TabRow -> {
                val tab = overview.tabs.firstOrNull { it.id == item.tabId } ?: return emptyList()
                val candidates = ArrayList<SessionRowAction>(5)
                candidates.add(SessionRowAction.Rename)
                candidates.add(SessionRowAction.Pin)
                candidates.add(SessionRowAction.MoveToProject)
                val single = resolveSingleDirectSession(tab, overview)
                if (single != null) {
                    val notFound = unavailableSessions[single.sessionId] == TerminalUnavailableKind.NotFound
                    when (single.session.kind) {
                        SessionKind.Chat -> if (!notFound) {
                            val noLiveTerminal = isSessionNoLiveTerminal(
                                single.sessionId,
                                single.session,
                                unavailableSessions,
                            )
                            if (!noLiveTerminal) {
                                candidates.add(SessionRowAction.Stop)
                            } else if (canResumeSession(single.sessionId, single.session, unavailableSessions)) {
                                candidates.add(SessionRowAction.Resume)
                            }
                            candidates.add(SessionRowAction.ArchiveChat)
                        }
                        SessionKind.Shell -> if (!notFound) {
                            candidates.add(SessionRowAction.CloseTerminal)
                        }
                        SessionKind.Agent, is SessionKind.Unrecognized -> Unit
                    }
                }
                candidates.filter { featureSupported(it, isMission = false, features = features) }
            }
            is SessionListItem.MissionRow -> {
                val mission = overview.missions.firstOrNull { it.id == item.mission.id } ?: return emptyList()
                val running = MissionPresentation.isMissionRunning(mission, overview.sessions, unavailableSessions)
                val candidates = listOf(
                    SessionRowAction.Rename,
                    SessionRowAction.Pin,
                    if (running) SessionRowAction.Stop else SessionRowAction.Resume,
                    SessionRowAction.ArchiveMission,
                )
                candidates.filter { featureSupported(it, isMission = true, features = features) }
            }
        }
    }

    fun buildConfirmation(
        item: SessionListItem,
        action: SessionRowAction,
        hostFingerprint: String,
        hostName: String,
        overview: Overview?,
        features: Set<String>,
        online: Boolean,
        unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
    ): ActionConfirmation? {
        if (overview == null || action !in resolveActions(item, overview, features, online, unavailableSessions)) {
            return null
        }
        return when (action) {
            SessionRowAction.ArchiveChat -> {
                val tabRow = item as? SessionListItem.TabRow ?: return null
                val expectedSessionId = tabRow.singleSessionId ?: return null
                val tab = overview.tabs.firstOrNull { it.id == tabRow.tabId } ?: return null
                val single = resolveSingleDirectSession(tab, overview) ?: return null
                if (single.sessionId != expectedSessionId || single.session.kind != SessionKind.Chat) return null
                if (unavailableSessions[single.sessionId] == TerminalUnavailableKind.NotFound) return null
                ActionConfirmation.ArchiveChat(
                    hostFingerprint = hostFingerprint,
                    tabId = tab.id,
                    sessionId = single.sessionId,
                    titleArg = tab.name.ifBlank { single.session.title.ifBlank { tabRow.title } },
                    runtimeDisplayName = MissionProjector.formatRuntimeDisplay(single.session.runtime),
                    isStopped = isSessionNoLiveTerminal(single.sessionId, single.session, unavailableSessions),
                    hostName = hostName,
                )
            }
            SessionRowAction.CloseTerminal -> {
                val tabRow = item as? SessionListItem.TabRow ?: return null
                val expectedSessionId = tabRow.singleSessionId ?: return null
                val tab = overview.tabs.firstOrNull { it.id == tabRow.tabId } ?: return null
                val single = resolveSingleDirectSession(tab, overview) ?: return null
                if (single.sessionId != expectedSessionId || single.session.kind != SessionKind.Shell) return null
                if (unavailableSessions[single.sessionId] == TerminalUnavailableKind.NotFound) return null
                ActionConfirmation.CloseTerminal(
                    hostFingerprint = hostFingerprint,
                    tabId = tab.id,
                    sessionId = single.sessionId,
                    titleArg = tab.name.ifBlank { single.session.title.ifBlank { tabRow.title } },
                    hostName = hostName,
                )
            }
            SessionRowAction.ArchiveMission -> {
                val missionRow = item as? SessionListItem.MissionRow ?: return null
                val mission = overview.missions.firstOrNull { it.id == missionRow.mission.id } ?: return null
                ActionConfirmation.ArchiveMission(
                    hostFingerprint = hostFingerprint,
                    missionId = mission.id,
                    titleArg = mission.title.ifBlank { mission.crew },
                    hostName = hostName,
                )
            }
            SessionRowAction.Rename,
            SessionRowAction.Pin,
            SessionRowAction.MoveToProject,
            SessionRowAction.Stop,
            SessionRowAction.Resume,
            -> null
        }
    }

    fun validateConfirmation(
        confirmation: ActionConfirmation,
        activeHostFingerprint: String?,
        overview: Overview?,
        features: Set<String>,
        online: Boolean,
        unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
    ): ValidatedWireAction? {
        if (!online || overview == null || activeHostFingerprint != confirmation.hostFingerprint) return null
        return when (confirmation) {
            is ActionConfirmation.ArchiveChat -> {
                if ("archive" !in features) return null
                if (unavailableSessions[confirmation.sessionId] == TerminalUnavailableKind.NotFound) return null
                val liveSession: Session = if (confirmation.tabId != null) {
                    val tab = overview.tabs.firstOrNull { it.id == confirmation.tabId } ?: return null
                    val single = resolveSingleDirectSession(tab, overview) ?: return null
                    if (single.sessionId != confirmation.sessionId ||
                        single.session.kind != SessionKind.Chat
                    ) {
                        return null
                    }
                    single.session
                } else {
                    if (!isDirectChatSession(confirmation.sessionId, overview)) return null
                    overview.sessions[confirmation.sessionId] ?: return null
                }
                // A stopped-chat dialog omits the stop warning, so invalidate it if the chat resumed.
                if (confirmation.isStopped &&
                    !isSessionNoLiveTerminal(confirmation.sessionId, liveSession, unavailableSessions)
                ) {
                    return null
                }
                ValidatedWireAction.ArchiveSession(confirmation.sessionId)
            }
            is ActionConfirmation.CloseTerminal -> {
                if ("close" !in features) return null
                if (unavailableSessions[confirmation.sessionId] == TerminalUnavailableKind.NotFound) return null
                if (confirmation.tabId != null) {
                    val tab = overview.tabs.firstOrNull { it.id == confirmation.tabId } ?: return null
                    val single = resolveSingleDirectSession(tab, overview) ?: return null
                    if (single.sessionId != confirmation.sessionId ||
                        single.session.kind != SessionKind.Shell
                    ) {
                        return null
                    }
                } else {
                    if (!isShellSession(confirmation.sessionId, overview)) return null
                }
                ValidatedWireAction.CloseShell(confirmation.sessionId)
            }
            is ActionConfirmation.ArchiveMission -> {
                if ("archive" !in features) return null
                if (overview.missions.none { it.id == confirmation.missionId }) return null
                ValidatedWireAction.ArchiveMission(confirmation.missionId)
            }
        }
    }

    fun validateMove(
        tabId: String,
        destinationProjectId: String?,
        hostFingerprint: String,
        activeHostFingerprint: String?,
        overview: Overview?,
        features: Set<String>,
        online: Boolean,
        expectedSingleSessionId: String? = null,
        expectedSingleSessionKind: SessionKind? = null,
        enforceSingleSessionPin: Boolean = false,
    ): ValidatedWireAction.Move? {
        if (!online || overview == null || activeHostFingerprint != hostFingerprint) return null
        if ("move" !in features) return null
        val tab = overview.tabs.firstOrNull { it.id == tabId } ?: return null
        if (enforceSingleSessionPin) {
            val single = resolveSingleDirectSession(tab, overview)
            if (single?.sessionId != expectedSingleSessionId) return null
            if (expectedSingleSessionId != null && single?.session?.kind != expectedSingleSessionKind) {
                return null
            }
        }
        if (destinationProjectId != null && overview.projects.none { it.id == destinationProjectId }) {
            return null
        }
        val currentProject = currentTabProjectId(overview, tab)
        if (currentProject == destinationProjectId) return null
        val target = ActionTarget(ActionKind.Tab, tab.id)
        val order = moveOrder(overview, target, destinationProjectId)
        return ValidatedWireAction.Move(target = target, project = destinationProjectId, order = order)
    }

    fun validateDirectAction(
        pinned: PinnedRowTarget,
        action: SessionRowAction,
        activeHostFingerprint: String?,
        overview: Overview?,
        features: Set<String>,
        online: Boolean,
        newName: String? = null,
        unavailableSessions: Map<String, TerminalUnavailableKind> = emptyMap(),
    ): ValidatedWireAction? {
        if (!online || overview == null || activeHostFingerprint != pinned.hostFingerprint) return null
        val liveItem = resolvePinnedItem(pinned, activeHostFingerprint, overview, unavailableSessions) ?: return null
        if (action !in resolveActions(liveItem, overview, features, online, unavailableSessions)) return null
        return when (liveItem) {
            is SessionListItem.TabRow -> {
                val tab = overview.tabs.firstOrNull { it.id == liveItem.tabId } ?: return null
                when (action) {
                    SessionRowAction.Rename -> {
                        val trimmed = newName?.trim().orEmpty()
                        if (trimmed.isEmpty()) null else ValidatedWireAction.Rename(ActionTarget(ActionKind.Tab, tab.id), trimmed)
                    }
                    SessionRowAction.Pin -> ValidatedWireAction.Pin(ActionTarget(ActionKind.Tab, tab.id), !tab.pinned)
                    SessionRowAction.Stop -> {
                        val single = resolveSingleDirectSession(tab, overview) ?: return null
                        if (single.sessionId != pinned.expectedSingleSessionId ||
                            single.session.kind != SessionKind.Chat ||
                            isSessionNoLiveTerminal(single.sessionId, single.session, unavailableSessions)
                        ) {
                            null
                        } else {
                            ValidatedWireAction.StopSession(single.sessionId)
                        }
                    }
                    SessionRowAction.Resume -> {
                        val single = resolveSingleDirectSession(tab, overview) ?: return null
                        if (single.sessionId != pinned.expectedSingleSessionId ||
                            single.session.kind != SessionKind.Chat ||
                            !isSessionNoLiveTerminal(single.sessionId, single.session, unavailableSessions) ||
                            !canResumeSession(single.sessionId, single.session, unavailableSessions)
                        ) {
                            null
                        } else {
                            ValidatedWireAction.ResumeSession(single.sessionId)
                        }
                    }
                    SessionRowAction.MoveToProject,
                    SessionRowAction.ArchiveChat,
                    SessionRowAction.CloseTerminal,
                    SessionRowAction.ArchiveMission,
                    -> null
                }
            }
            is SessionListItem.MissionRow -> {
                val mission = overview.missions.firstOrNull { it.id == liveItem.mission.id } ?: return null
                val running = MissionPresentation.isMissionRunning(mission, overview.sessions, unavailableSessions)
                when (action) {
                    SessionRowAction.Rename -> {
                        val trimmed = newName?.trim().orEmpty()
                        if (trimmed.isEmpty()) null else ValidatedWireAction.Rename(ActionTarget(ActionKind.Mission, mission.id), trimmed)
                    }
                    SessionRowAction.Pin -> ValidatedWireAction.Pin(ActionTarget(ActionKind.Mission, mission.id), !mission.pinned)
                    SessionRowAction.Stop -> if (running) ValidatedWireAction.StopMission(mission.id) else null
                    SessionRowAction.Resume -> if (!running) ValidatedWireAction.ResumeMission(mission.id) else null
                    SessionRowAction.MoveToProject,
                    SessionRowAction.ArchiveChat,
                    SessionRowAction.CloseTerminal,
                    SessionRowAction.ArchiveMission,
                    -> null
                }
            }
        }
    }

    private fun featureSupported(
        action: SessionRowAction,
        isMission: Boolean,
        features: Set<String>,
    ): Boolean {
        val wire = when (action) {
            SessionRowAction.Rename -> "rename"
            SessionRowAction.Pin -> "pin"
            SessionRowAction.MoveToProject -> "move"
            SessionRowAction.Stop -> if (isMission) "stopMission" else "stop"
            SessionRowAction.Resume -> if (isMission) "resumeMission" else "resume"
            SessionRowAction.ArchiveChat, SessionRowAction.ArchiveMission -> "archive"
            SessionRowAction.CloseTerminal -> "close"
        }
        return wire in features
    }

    private fun SidebarNodeKind.toActionKindOrNull(): ActionKind? = when (this) {
        SidebarNodeKind.Project -> ActionKind.Project
        SidebarNodeKind.Tab -> ActionKind.Tab
        SidebarNodeKind.Mission -> ActionKind.Mission
        is SidebarNodeKind.Unrecognized -> null
    }
}

internal suspend fun HostStore.dispatchValidatedAction(action: ValidatedWireAction): Result<Unit> = when (action) {
    is ValidatedWireAction.Rename -> renameTarget(action.target, action.name)
    is ValidatedWireAction.Pin -> pinTarget(action.target, action.pinned)
    is ValidatedWireAction.Move -> moveTarget(action.target, action.project, action.order)
    is ValidatedWireAction.StopSession -> stopSession(action.sessionId)
    is ValidatedWireAction.ResumeSession -> resumeSession(action.sessionId)
    is ValidatedWireAction.ArchiveSession -> archiveTarget(ActionTarget(ActionKind.Session, action.sessionId), withMissions = false)
    is ValidatedWireAction.CloseShell -> closeSession(action.sessionId)
    is ValidatedWireAction.StopMission -> stopMission(action.missionId)
    is ValidatedWireAction.ResumeMission -> resumeMission(action.missionId).map { }
    is ValidatedWireAction.ArchiveMission -> archiveTarget(ActionTarget(ActionKind.Mission, action.missionId), withMissions = false)
}

internal class ActionInFlightGuard {
    private val lock = Any()
    private val active = HashSet<String>()

    fun tryAcquire(key: String): Boolean = synchronized(lock) { active.add(key) }

    fun release(key: String) = synchronized(lock) { active.remove(key) }
}

@Composable
internal fun ActionConfirmationDialog(
    confirmation: ActionConfirmation,
    confirmEnabled: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val title = when (confirmation) {
        is ActionConfirmation.ArchiveChat,
        is ActionConfirmation.ArchiveMission,
        -> stringResource(R.string.confirm_archive_title, confirmation.titleArg)
        is ActionConfirmation.CloseTerminal ->
            stringResource(R.string.confirm_close_terminal_title, confirmation.titleArg)
    }
    val body = when (confirmation) {
        is ActionConfirmation.ArchiveChat -> when {
            confirmation.isStopped ->
                stringResource(R.string.confirm_archive_chat_stopped_body, confirmation.hostName)
            !confirmation.runtimeDisplayName.isNullOrBlank() ->
                stringResource(
                    R.string.confirm_archive_chat_running_body,
                    confirmation.runtimeDisplayName,
                    confirmation.hostName,
                )
            else ->
                stringResource(R.string.confirm_archive_chat_running_generic_body, confirmation.hostName)
        }
        is ActionConfirmation.CloseTerminal ->
            stringResource(R.string.confirm_close_terminal_body, confirmation.hostName)
        is ActionConfirmation.ArchiveMission ->
            stringResource(R.string.confirm_archive_mission_body, confirmation.hostName)
    }
    val confirmLabel = when (confirmation) {
        is ActionConfirmation.ArchiveChat -> stringResource(R.string.confirm_archive_chat_button)
        is ActionConfirmation.CloseTerminal -> stringResource(R.string.sessions_action_close_terminal)
        is ActionConfirmation.ArchiveMission -> stringResource(R.string.confirm_archive_mission_button)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.panel,
        titleContentColor = colors.fg,
        textContentColor = colors.fg2,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(enabled = confirmEnabled, onClick = onConfirm) {
                Text(confirmLabel, color = if (confirmEnabled) colors.danger else colors.fg3)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel), color = colors.accent)
            }
        },
    )
}
