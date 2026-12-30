package com.wycstudios.runner.android.ui.sessions

import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.Fingerprint
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.companion.ActionKind
import com.wycstudios.runner.android.models.companion.ActionRequest
import com.wycstudios.runner.android.models.companion.ActionTarget
import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.ClosedReason
import com.wycstudios.runner.android.models.companion.CompanionJson
import com.wycstudios.runner.android.models.companion.ErrorCode
import com.wycstudios.runner.android.models.companion.ErrorMessage
import com.wycstudios.runner.android.models.companion.HostMessage
import com.wycstudios.runner.android.models.companion.LinkedChat
import com.wycstudios.runner.android.models.companion.Member
import com.wycstudios.runner.android.models.companion.Mission
import com.wycstudios.runner.android.models.companion.MissionPhase
import com.wycstudios.runner.android.models.companion.MissionState
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.Pane
import com.wycstudios.runner.android.models.companion.Project
import com.wycstudios.runner.android.models.companion.ResultMessage
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SessionStatus
import com.wycstudios.runner.android.models.companion.SidebarNode
import com.wycstudios.runner.android.models.companion.SidebarNodeKind
import com.wycstudios.runner.android.models.companion.SplitDirection
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.Tab
import com.wycstudios.runner.android.models.companion.Welcome
import com.wycstudios.runner.android.services.channel.X25519KeyPair
import com.wycstudios.runner.android.services.connection.HostClient
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.connection.RouteTarget
import com.wycstudios.runner.android.services.connection.WebSocketDialRequest
import com.wycstudios.runner.android.services.connection.WebSocketDialResult
import com.wycstudios.runner.android.services.connection.WebSocketDialer
import com.wycstudios.runner.android.services.keystore.PairedHostKeys
import com.wycstudios.runner.android.stores.HostStore
import com.wycstudios.runner.android.stores.TerminalUnavailableKind
import com.wycstudios.runner.android.testsupport.FakeRunnerHost
import com.wycstudios.runner.android.ui.navigation.Destination
import com.wycstudios.runner.android.ui.terminal.PinnedTerminalRename
import com.wycstudios.runner.android.ui.terminal.PostRemovalNavigation
import com.wycstudios.runner.android.ui.terminal.TerminalArchiveDecision
import com.wycstudios.runner.android.ui.terminal.TerminalMenuAction
import com.wycstudios.runner.android.ui.terminal.TerminalMenuPin
import com.wycstudios.runner.android.ui.terminal.TerminalOverlay
import com.wycstudios.runner.android.ui.terminal.TerminalPresentation
import com.wycstudios.runner.android.ui.terminal.canAddPaneToTerminalTab
import com.wycstudios.runner.android.ui.terminal.canDispatchTerminalRunAction
import com.wycstudios.runner.android.ui.terminal.isTerminalMenuPinValid
import com.wycstudios.runner.android.ui.terminal.isTerminalRenameTargetValid
import com.wycstudios.runner.android.ui.terminal.overlay
import com.wycstudios.runner.android.ui.terminal.liveTabPaneIds
import com.wycstudios.runner.android.ui.terminal.paneIdentityTitle
import com.wycstudios.runner.android.ui.terminal.resolveOwningTerminalTab
import com.wycstudios.runner.android.ui.terminal.resolvePostRemovalNavigation
import com.wycstudios.runner.android.ui.terminal.resolveTerminalArchiveDecision
import com.wycstudios.runner.android.ui.terminal.resolveTerminalCloseConfirmation
import com.wycstudios.runner.android.ui.terminal.resolveTerminalMenuActions
import com.wycstudios.runner.android.ui.terminal.resolveTerminalRenameTarget
import com.wycstudios.runner.android.ui.terminal.resolveTerminalTab
import com.wycstudios.runner.android.ui.terminal.validateTerminalRename
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class SessionActionsTest {

    private val allFeatures = setOf(
        "rename",
        "pin",
        "move",
        "stop",
        "resume",
        "archive",
        "close",
        "stopMission",
        "resumeMission",
        "layout",
        "startShell",
    )

    private fun fixtureOverview(): Overview {
        val projects = listOf(
            Project("p-runner", "runner"),
            Project("p-docs", "docs"),
        )
        val sessions = mapOf(
            "s-chat-run" to Session(
                kind = SessionKind.Chat,
                title = "Fix tab shortcuts",
                runtime = "codex",
                status = SessionStatus(status = Status.Working, unread = false),
            ),
            "s-chat-idle" to Session(
                kind = SessionKind.Chat,
                title = "Idle chat",
                runtime = "claude",
                status = SessionStatus(status = Status.Idle, unread = false),
            ),
            "s-chat-stop" to Session(
                kind = SessionKind.Chat,
                title = "Stopped chat",
                runtime = "codex",
                status = SessionStatus(status = Status.Stopped, unread = false),
            ),
            "s-chat-generic" to Session(
                kind = SessionKind.Chat,
                title = "No runtime chat",
                runtime = null,
                status = SessionStatus(status = Status.Idle, unread = false),
            ),
            "s-shell-run" to Session(
                kind = SessionKind.Shell,
                title = "Build logs",
                cwd = "/repos/runner",
                status = SessionStatus(status = Status.Idle, unread = false),
            ),
            "s-shell-stop" to Session(
                kind = SessionKind.Shell,
                title = "Exited shell",
                cwd = "/tmp",
                status = SessionStatus(status = Status.Stopped, unread = false),
            ),
            "s-split-chat" to Session(
                kind = SessionKind.Chat,
                title = "Fix tab shortcuts",
                runtime = "codex",
                status = SessionStatus(status = Status.Working, unread = false),
            ),
            "s-split-shell" to Session(
                kind = SessionKind.Shell,
                title = "Build logs",
                cwd = "/repos/runner",
                status = SessionStatus(status = Status.Idle, unread = false),
            ),
            "s-drawer-shell" to Session(
                kind = SessionKind.Shell,
                title = "Drawer shell",
                cwd = "/repos/runner",
                status = SessionStatus(status = Status.Idle, unread = false),
            ),
            "s-m1-coder" to Session(
                kind = SessionKind.Agent,
                title = "coder",
                roleHandle = "coder",
                runtime = "codex",
                status = SessionStatus(status = Status.Working, unread = false),
            ),
            "s-m2-coder" to Session(
                kind = SessionKind.Agent,
                title = "coder",
                roleHandle = "coder",
                runtime = "claude",
                status = SessionStatus(status = Status.Stopped, unread = false),
            ),
        )
        val tabs = listOf(
            Tab("t-chat-run", "p-runner", "Fix tab shortcuts", pinned = false, panes = Pane.Leaf("s-chat-run"), shells = emptyList()),
            Tab("t-chat-stop", "p-runner", "Stopped chat", pinned = false, panes = Pane.Leaf("s-chat-stop"), shells = emptyList()),
            Tab("t-shell-run", "p-runner", "Build logs", pinned = false, panes = Pane.Leaf("s-shell-run"), shells = emptyList()),
            Tab("t-shell-stop", null, "Exited shell", pinned = false, panes = Pane.Leaf("s-shell-stop"), shells = emptyList()),
            Tab(
                id = "t-split",
                project = "p-runner",
                name = "Split workspace",
                pinned = false,
                panes = Pane.Split(
                    split = SplitDirection.Row,
                    sizes = listOf(0.5, 0.5),
                    a = Pane.Leaf("s-split-chat"),
                    b = Pane.Leaf("s-split-shell"),
                ),
                shells = emptyList(),
            ),
            Tab(
                id = "t-pinned",
                project = "p-runner",
                name = "Pinned tab",
                pinned = true,
                panes = Pane.Leaf("s-chat-idle"),
                shells = emptyList(),
            ),
            Tab("t-generic", null, "No runtime chat", pinned = false, panes = Pane.Leaf("s-chat-generic"), shells = emptyList()),
        )
        val missions = listOf(
            Mission(
                id = "m-linked",
                project = "p-runner",
                title = "Linked mission",
                crew = "neon trio",
                state = MissionState.Running,
                pinned = false,
                members = listOf(Member("coder", "s-m1-coder", lead = true)),
                asks = emptyList(),
                shells = emptyList(),
                linkedChat = LinkedChat("s-chat-run", "Fix tab shortcuts", archived = false, reports = true),
                phase = MissionPhase.Working,
            ),
            Mission(
                id = "m-stopped",
                project = "p-docs",
                title = "Stopped mission",
                crew = "neon trio",
                state = MissionState.Stopped,
                pinned = false,
                members = listOf(Member("coder", "s-m2-coder", lead = true)),
                asks = emptyList(),
                shells = emptyList(),
                phase = MissionPhase.Ended,
            ),
        )
        val sidebar = listOf(
            SidebarNode(SidebarNodeKind.Project, "p-runner", null, position = 0),
            SidebarNode(SidebarNodeKind.Project, "p-docs", null, position = 1),
            SidebarNode(SidebarNodeKind.Tab, "t-pinned", "p-runner", position = 0, pinnedPosition = 0),
            SidebarNode(SidebarNodeKind.Tab, "t-chat-run", "p-runner", position = 0),
            SidebarNode(SidebarNodeKind.Tab, "t-chat-stop", "p-runner", position = 1),
            SidebarNode(SidebarNodeKind.Tab, "t-shell-run", "p-runner", position = 2),
            SidebarNode(SidebarNodeKind.Tab, "t-split", "p-runner", position = 3),
            SidebarNode(SidebarNodeKind.Mission, "m-linked", "p-runner", position = 4),
            SidebarNode(SidebarNodeKind.Mission, "m-stopped", "p-docs", position = 0),
            SidebarNode(SidebarNodeKind.Tab, "t-shell-stop", null, position = 2),
            SidebarNode(SidebarNodeKind.Tab, "t-generic", null, position = 3),
        )
        return Overview(projects = projects, tabs = tabs, missions = missions, sessions = sessions, sidebar = sidebar)
    }

    @Test
    fun sessionsMenuDecisionsCoverChatShellSplitMissionAndFeatureGating() {
        val ov = fixtureOverview()

        val runningChat = SessionRowActions.resolveLiveItem("tab:t-chat-run", ov)!!
        assertEquals(
            listOf(
                SessionRowAction.Rename,
                SessionRowAction.Pin,
                SessionRowAction.MoveToProject,
                SessionRowAction.Stop,
                SessionRowAction.ArchiveChat,
            ),
            SessionRowActions.resolveActions(runningChat, ov, allFeatures, online = true),
        )

        val stoppedChat = SessionRowActions.resolveLiveItem("tab:t-chat-stop", ov)!!
        assertEquals(
            listOf(
                SessionRowAction.Rename,
                SessionRowAction.Pin,
                SessionRowAction.MoveToProject,
                SessionRowAction.Resume,
                SessionRowAction.ArchiveChat,
            ),
            SessionRowActions.resolveActions(stoppedChat, ov, allFeatures, online = true),
        )

        // Single shell offers Close terminal and never offers chat Archive, Stop, or Resume.
        for (shellKey in listOf("tab:t-shell-run", "tab:t-shell-stop")) {
            val shellRow = SessionRowActions.resolveLiveItem(shellKey, ov)!!
            assertEquals(
                listOf(
                    SessionRowAction.Rename,
                    SessionRowAction.Pin,
                    SessionRowAction.MoveToProject,
                    SessionRowAction.CloseTerminal,
                ),
                SessionRowActions.resolveActions(shellRow, ov, allFeatures, online = true),
            )
        }

        // Split tab offers ONLY tab actions (Rename, Pin, Move to project).
        val splitRow = SessionRowActions.resolveLiveItem("tab:t-split", ov)!!
        assertEquals(
            listOf(SessionRowAction.Rename, SessionRowAction.Pin, SessionRowAction.MoveToProject),
            SessionRowActions.resolveActions(splitRow, ov, allFeatures, online = true),
        )

        // Mission rows offer Rename, Pin, Stop/Resume, ArchiveMission (no MoveToProject or CloseTerminal).
        val runningMission = SessionRowActions.resolveLiveItem("mission:m-linked", ov)!!
        assertEquals(
            listOf(
                SessionRowAction.Rename,
                SessionRowAction.Pin,
                SessionRowAction.Stop,
                SessionRowAction.ArchiveMission,
            ),
            SessionRowActions.resolveActions(runningMission, ov, allFeatures, online = true),
        )
        val stoppedMission = SessionRowActions.resolveLiveItem("mission:m-stopped", ov)!!
        assertEquals(
            listOf(
                SessionRowAction.Rename,
                SessionRowAction.Pin,
                SessionRowAction.Resume,
                SessionRowAction.ArchiveMission,
            ),
            SessionRowActions.resolveActions(stoppedMission, ov, allFeatures, online = true),
        )

        // Feature gating & offline suppression.
        assertEquals(
            listOf(SessionRowAction.Rename, SessionRowAction.Pin),
            SessionRowActions.resolveActions(splitRow, ov, features = setOf("rename", "pin"), online = true),
        )
        assertEquals(
            emptyList<SessionRowAction>(),
            SessionRowActions.resolveActions(splitRow, ov, features = setOf("stop", "resume", "archive", "close"), online = true),
        )
        assertEquals(
            emptyList<SessionRowAction>(),
            SessionRowActions.resolveActions(runningChat, ov, allFeatures, online = false),
        )
        assertEquals(
            listOf(SessionRowAction.ArchiveMission),
            SessionRowActions.resolveActions(runningMission, ov, features = setOf("archive", "stop"), online = true),
        )
    }

    @Test
    fun incompletePaneInformationNeverInfersPrimaryPaneWhileDrawerFallbackMatchesIos() {
        val base = fixtureOverview()
        val extraTabs = listOf(
            // Split with missing sibling session ID in sessions map.
            Tab(
                id = "t-split-missing-sibling",
                project = "p-runner",
                name = "Partial split",
                pinned = false,
                panes = Pane.Split(SplitDirection.Row, listOf(0.5, 0.5), Pane.Leaf("s-chat-run"), Pane.Leaf("s-not-in-map")),
                shells = emptyList(),
            ),
            // Split with empty slot leaf.
            Tab(
                id = "t-split-empty-leaf",
                project = "p-runner",
                name = "Empty slot split",
                pinned = false,
                panes = Pane.Split(SplitDirection.Column, listOf(0.5, 0.5), Pane.Leaf("s-chat-run"), Pane.Leaf(null)),
                shells = emptyList(),
            ),
            // Split with unknown host-only pane type.
            Tab(
                id = "t-split-unknown-pane",
                project = "p-runner",
                name = "Unknown sibling split",
                pinned = false,
                panes = Pane.Split(SplitDirection.Row, listOf(0.5, 0.5), Pane.Leaf("s-chat-run"), Pane.Unknown(JsonPrimitive("files"))),
                shells = emptyList(),
            ),
            // Root unknown pane.
            Tab(
                id = "t-root-unknown",
                project = "p-runner",
                name = "Unknown root",
                pinned = false,
                panes = Pane.Unknown(JsonPrimitive("future")),
                shells = emptyList(),
            ),
            // Leaf pointing to missing session ID (cannot guess Chat vs Shell).
            Tab(
                id = "t-leaf-missing",
                project = "p-runner",
                name = "Missing metadata",
                pinned = false,
                panes = Pane.Leaf("s-missing-id"),
                shells = emptyList(),
            ),
            // Empty leaf with no shells.
            Tab(
                id = "t-empty",
                project = "p-runner",
                name = "Empty tab",
                pinned = false,
                panes = Pane.Leaf(null),
                shells = emptyList(),
            ),
            // Tab pointing to mission agent session (must never offer direct-chat archive or shell close).
            Tab(
                id = "t-agent-pane",
                project = "p-runner",
                name = "Agent tab",
                pinned = false,
                panes = Pane.Leaf("s-m1-coder"),
                shells = emptyList(),
            ),
            // Single chat with a legacy drawer shell stays a single chat row (matches iOS).
            Tab(
                id = "t-chat-with-drawer",
                project = "p-runner",
                name = "Chat + drawer",
                pinned = false,
                panes = Pane.Leaf("s-chat-run"),
                shells = listOf("s-drawer-shell"),
            ),
            // Empty pane tree with a single live drawer shell falls back to a single shell row (matches iOS).
            Tab(
                id = "t-drawer-only",
                project = "p-runner",
                name = "Drawer only",
                pinned = false,
                panes = Pane.Leaf(null),
                shells = listOf("s-drawer-shell"),
            ),
        )
        val ov = base.copy(tabs = base.tabs + extraTabs)

        val tabOnlyIds = listOf(
            "t-split-missing-sibling",
            "t-split-empty-leaf",
            "t-split-unknown-pane",
            "t-root-unknown",
            "t-leaf-missing",
            "t-empty",
            "t-agent-pane",
        )
        for (tabId in tabOnlyIds) {
            val row = SessionRowActions.resolveLiveItem("tab:$tabId", ov) as SessionListItem.TabRow
            assertNull("Expected no singleSessionId for $tabId", row.singleSessionId)
            assertEquals(
                "Expected tab-only actions for $tabId",
                listOf(SessionRowAction.Rename, SessionRowAction.Pin, SessionRowAction.MoveToProject),
                SessionRowActions.resolveActions(row, ov, allFeatures, online = true),
            )
        }

        val chatWithDrawer = SessionRowActions.resolveLiveItem("tab:t-chat-with-drawer", ov) as SessionListItem.TabRow
        assertFalse(chatWithDrawer.isSplit)
        assertEquals("s-chat-run", chatWithDrawer.singleSessionId)
        assertEquals(
            listOf(
                SessionRowAction.Rename,
                SessionRowAction.Pin,
                SessionRowAction.MoveToProject,
                SessionRowAction.Stop,
                SessionRowAction.ArchiveChat,
            ),
            SessionRowActions.resolveActions(chatWithDrawer, ov, allFeatures, online = true),
        )

        val drawerOnly = SessionRowActions.resolveLiveItem("tab:t-drawer-only", ov) as SessionListItem.TabRow
        assertFalse(drawerOnly.isSplit)
        assertEquals("s-drawer-shell", drawerOnly.singleSessionId)
        assertEquals(SessionKind.Shell, drawerOnly.kind)
        assertEquals(
            listOf(
                SessionRowAction.Rename,
                SessionRowAction.Pin,
                SessionRowAction.MoveToProject,
                SessionRowAction.CloseTerminal,
            ),
            SessionRowActions.resolveActions(drawerOnly, ov, allFeatures, online = true),
        )
    }

    @Test
    fun moveOrderHandlesPinnedUnpinnedRootProjectsNoSidebarAndStaleValidation() {
        val ov = fixtureOverview()

        // Unpinned split tab moved from p-runner to p-docs appends target at end of p-docs's unpinned children.
        val toDocs = SessionRowActions.validateMove(
            tabId = "t-split",
            destinationProjectId = "p-docs",
            hostFingerprint = "fp-1",
            activeHostFingerprint = "fp-1",
            overview = ov,
            features = allFeatures,
            online = true,
        )
        assertNotNull(toDocs)
        assertEquals(ActionTarget(ActionKind.Tab, "t-split"), toDocs!!.target)
        assertEquals("p-docs", toDocs.project)
        assertEquals(
            listOf(
                ActionTarget(ActionKind.Mission, "m-stopped"),
                ActionTarget(ActionKind.Tab, "t-split"),
            ),
            toDocs.order,
        )

        // Unpinned split tab moved to No project (null) includes root Project nodes + unpinned root tabs + target.
        val toRoot = SessionRowActions.validateMove(
            tabId = "t-split",
            destinationProjectId = null,
            hostFingerprint = "fp-1",
            activeHostFingerprint = "fp-1",
            overview = ov,
            features = allFeatures,
            online = true,
        )
        assertNotNull(toRoot)
        assertNull(toRoot!!.project)
        assertEquals(
            listOf(
                ActionTarget(ActionKind.Project, "p-runner"),
                ActionTarget(ActionKind.Project, "p-docs"),
                ActionTarget(ActionKind.Tab, "t-shell-stop"),
                ActionTarget(ActionKind.Tab, "t-generic"),
                ActionTarget(ActionKind.Tab, "t-split"),
            ),
            toRoot.order,
        )

        // Pinned tab moved to p-docs or No project MUST exclude itself from destination unpinned order.
        val pinnedToDocs = SessionRowActions.validateMove(
            tabId = "t-pinned",
            destinationProjectId = "p-docs",
            hostFingerprint = "fp-1",
            activeHostFingerprint = "fp-1",
            overview = ov,
            features = allFeatures,
            online = true,
        )
        assertNotNull(pinnedToDocs)
        assertEquals(listOf(ActionTarget(ActionKind.Mission, "m-stopped")), pinnedToDocs!!.order)

        val pinnedToRoot = SessionRowActions.validateMove(
            tabId = "t-pinned",
            destinationProjectId = null,
            hostFingerprint = "fp-1",
            activeHostFingerprint = "fp-1",
            overview = ov,
            features = allFeatures,
            online = true,
        )
        assertNotNull(pinnedToRoot)
        assertFalse(ActionTarget(ActionKind.Tab, "t-pinned") in pinnedToRoot!!.order)
        assertEquals(
            listOf(
                ActionTarget(ActionKind.Project, "p-runner"),
                ActionTarget(ActionKind.Project, "p-docs"),
                ActionTarget(ActionKind.Tab, "t-shell-stop"),
                ActionTarget(ActionKind.Tab, "t-generic"),
            ),
            pinnedToRoot.order,
        )

        // Overview without sidebar synthesizes fallback ordering and preserves pinned exclusion.
        val noSidebarOv = ov.copy(sidebar = null)
        val noSidebarUnpinned = SessionRowActions.moveOrder(noSidebarOv, ActionTarget(ActionKind.Tab, "t-split"), null)
        assertEquals(ActionTarget(ActionKind.Project, "p-runner"), noSidebarUnpinned[0])
        assertEquals(ActionTarget(ActionKind.Project, "p-docs"), noSidebarUnpinned[1])
        assertEquals(ActionTarget(ActionKind.Tab, "t-split"), noSidebarUnpinned.last())

        val noSidebarPinned = SessionRowActions.moveOrder(noSidebarOv, ActionTarget(ActionKind.Tab, "t-pinned"), null)
        assertFalse(ActionTarget(ActionKind.Tab, "t-pinned") in noSidebarPinned)

        // No-op when moving to already-current project.
        assertNull(
            SessionRowActions.validateMove("t-split", "p-runner", "fp-1", "fp-1", ov, allFeatures, online = true),
        )
        // Rejected when feature missing, offline, host changed, project missing, or tab deleted.
        assertNull(SessionRowActions.validateMove("t-split", "p-docs", "fp-1", "fp-1", ov, setOf("rename", "pin"), online = true))
        assertNull(SessionRowActions.validateMove("t-split", "p-docs", "fp-1", "fp-1", ov, allFeatures, online = false))
        assertNull(SessionRowActions.validateMove("t-split", "p-docs", "fp-1", "fp-2", ov, allFeatures, online = true))
        assertNull(SessionRowActions.validateMove("t-split", "p-deleted", "fp-1", "fp-1", ov, allFeatures, online = true))
        assertNull(SessionRowActions.validateMove("t-gone", "p-docs", "fp-1", "fp-1", ov, allFeatures, online = true))
    }

    @Test
    fun confirmationsFollowIosBuild16RulesAndRejectStaleOrChangedTargets() {
        val ov = fixtureOverview()

        // Sessions ALWAYS confirms Archive for both running and stopped chats.
        val runningChatRow = SessionRowActions.resolveLiveItem("tab:t-chat-run", ov)!!
        val runningChatConfirm = SessionRowActions.buildConfirmation(
            item = runningChatRow,
            action = SessionRowAction.ArchiveChat,
            hostFingerprint = "fp-1",
            hostName = "Mac Studio",
            overview = ov,
            features = allFeatures,
            online = true,
        ) as ActionConfirmation.ArchiveChat
        assertEquals("t-chat-run", runningChatConfirm.tabId)
        assertEquals("s-chat-run", runningChatConfirm.sessionId)
        assertEquals("Fix tab shortcuts", runningChatConfirm.titleArg)
        assertEquals("Codex", runningChatConfirm.runtimeDisplayName)
        assertFalse(runningChatConfirm.isStopped)
        assertEquals("Mac Studio", runningChatConfirm.hostName)

        val stoppedChatRow = SessionRowActions.resolveLiveItem("tab:t-chat-stop", ov)!!
        val stoppedChatConfirm = SessionRowActions.buildConfirmation(
            item = stoppedChatRow,
            action = SessionRowAction.ArchiveChat,
            hostFingerprint = "fp-1",
            hostName = "Mac Studio",
            overview = ov,
            features = allFeatures,
            online = true,
        ) as ActionConfirmation.ArchiveChat
        assertTrue(stoppedChatConfirm.isStopped)
        assertEquals("s-chat-stop", stoppedChatConfirm.sessionId)

        // Sessions ALWAYS confirms Close terminal for shells.
        val shellRow = SessionRowActions.resolveLiveItem("tab:t-shell-run", ov)!!
        val shellConfirm = SessionRowActions.buildConfirmation(
            item = shellRow,
            action = SessionRowAction.CloseTerminal,
            hostFingerprint = "fp-1",
            hostName = "Mac Studio",
            overview = ov,
            features = allFeatures,
            online = true,
        ) as ActionConfirmation.CloseTerminal
        assertEquals("t-shell-run", shellConfirm.tabId)
        assertEquals("s-shell-run", shellConfirm.sessionId)
        assertEquals("Build logs", shellConfirm.titleArg)

        // Sessions ALWAYS confirms Mission archive.
        val missionRow = SessionRowActions.resolveLiveItem("mission:m-linked", ov)!!
        val missionConfirm = SessionRowActions.buildConfirmation(
            item = missionRow,
            action = SessionRowAction.ArchiveMission,
            hostFingerprint = "fp-1",
            hostName = "Mac Studio",
            overview = ov,
            features = allFeatures,
            online = true,
        ) as ActionConfirmation.ArchiveMission
        assertEquals("m-linked", missionConfirm.missionId)

        // Valid live targets pass validation and resolve to the exact session/mission wire action (NEVER tab!).
        assertEquals(
            ValidatedWireAction.ArchiveSession("s-chat-run"),
            SessionRowActions.validateConfirmation(runningChatConfirm, "fp-1", ov, allFeatures, online = true),
        )
        assertEquals(
            ValidatedWireAction.CloseShell("s-shell-run"),
            SessionRowActions.validateConfirmation(shellConfirm, "fp-1", ov, allFeatures, online = true),
        )
        assertEquals(
            ValidatedWireAction.ArchiveMission("m-linked"),
            SessionRowActions.validateConfirmation(missionConfirm, "fp-1", ov, allFeatures, online = true),
        )

        // Stale / changed target cases MUST be rejected:
        // 1. Single chat tab became a split tab while confirmation was open.
        val turnedSplitOv = ov.copy(
            tabs = ov.tabs.map {
                if (it.id == "t-chat-run") {
                    it.copy(panes = Pane.Split(SplitDirection.Row, listOf(0.5, 0.5), Pane.Leaf("s-chat-run"), Pane.Leaf("s-shell-run")))
                } else {
                    it
                }
            },
        )
        assertNull(SessionRowActions.validateConfirmation(runningChatConfirm, "fp-1", turnedSplitOv, allFeatures, online = true))

        // 2. Single chat tab swapped to a different session ID while confirmation was open.
        val swappedSessionOv = ov.copy(
            tabs = ov.tabs.map {
                if (it.id == "t-chat-run") it.copy(panes = Pane.Leaf("s-chat-stop")) else it
            },
        )
        assertNull(SessionRowActions.validateConfirmation(runningChatConfirm, "fp-1", swappedSessionOv, allFeatures, online = true))

        // 3. Session disappeared while confirmation was open.
        val goneSessionOv = ov.copy(sessions = ov.sessions - "s-chat-run")
        assertNull(SessionRowActions.validateConfirmation(runningChatConfirm, "fp-1", goneSessionOv, allFeatures, online = true))

        // 4. Host disconnected or switched.
        assertNull(SessionRowActions.validateConfirmation(runningChatConfirm, "fp-1", ov, allFeatures, online = false))
        assertNull(SessionRowActions.validateConfirmation(runningChatConfirm, "fp-other", ov, allFeatures, online = true))

        // 5. Feature no longer advertised.
        assertNull(SessionRowActions.validateConfirmation(shellConfirm, "fp-1", ov, allFeatures - "close", online = true))
        assertNull(SessionRowActions.validateConfirmation(runningChatConfirm, "fp-1", ov, allFeatures - "archive", online = true))

        // 6. Stale Stop/Resume run-state mismatch rejected.
        val stoppedChatPin = SessionRowActions.pinTarget("fp-1", stoppedChatRow)
        val runningChatPin = SessionRowActions.pinTarget("fp-1", runningChatRow)
        assertNull(
            SessionRowActions.validateDirectAction(stoppedChatPin, SessionRowAction.Stop, "fp-1", ov, allFeatures, online = true),
        )
        assertNull(
            SessionRowActions.validateDirectAction(runningChatPin, SessionRowAction.Resume, "fp-1", ov, allFeatures, online = true),
        )

        // 7. Stopped Sessions confirmation is invalidated if the chat resumes externally (omits stop warning).
        val resumedStopOv = ov.copy(
            sessions = ov.sessions + (
                "s-chat-stop" to ov.sessions["s-chat-stop"]!!.copy(
                    status = SessionStatus(status = Status.Working, unread = false),
                )
            ),
        )
        assertNull(SessionRowActions.validateConfirmation(stoppedChatConfirm, "fp-1", resumedStopOv, allFeatures, online = true))

        // 8. Single chat tab gaining a host-only Files pane invalidates an open single-session confirmation.
        val gainedFilesOv = ov.copy(
            tabs = ov.tabs.map { if (it.id == "t-chat-run") it.copy(hasLocalFiles = true) else it },
        )
        assertNull(SessionRowActions.validateConfirmation(runningChatConfirm, "fp-1", gainedFilesOv, allFeatures, online = true))
    }

    @Test
    fun hasLocalFilesJsonDecodeTreatsMixedFilesTabAsSplitAndPreservesBackwardCompat() {
        val jsonPayload = """
            {
              "projects": [{"id": "p-runner", "name": "runner"}],
              "tabs": [
                {
                  "id": "t-files-chat",
                  "project": "p-runner",
                  "name": "Workspace with files",
                  "pinned": false,
                  "panes": {"session": "s-chat-1"},
                  "shells": [],
                  "hasLocalFiles": true
                },
                {
                  "id": "t-legacy",
                  "project": "p-runner",
                  "name": "Legacy chat",
                  "pinned": false,
                  "panes": {"session": "s-chat-2"},
                  "shells": []
                }
              ],
              "missions": [],
              "sessions": {
                "s-chat-1": {
                  "kind": "chat",
                  "title": "Code review chat",
                  "runtime": "codex",
                  "status": "working",
                  "reason": null,
                  "unread": false
                },
                "s-chat-2": {
                  "kind": "chat",
                  "title": "Legacy chat",
                  "runtime": "claude",
                  "status": "idle",
                  "reason": null,
                  "unread": false
                }
              }
            }
        """.trimIndent()

        val decoded = CompanionJson.decodeFromString<Overview>(jsonPayload)
        val mixedTab = decoded.tabs.first { it.id == "t-files-chat" }
        val legacyTab = decoded.tabs.first { it.id == "t-legacy" }
        assertTrue(mixedTab.hasLocalFiles)
        assertFalse(legacyTab.hasLocalFiles)

        val reencodedMixed = CompanionJson.encodeToString(Tab.serializer(), mixedTab)
        val reencodedLegacy = CompanionJson.encodeToString(Tab.serializer(), legacyTab)
        assertTrue(reencodedMixed.contains("\"hasLocalFiles\":true"))
        assertFalse(reencodedLegacy.contains("hasLocalFiles"))

        val mixedRow = SessionRowActions.resolveLiveItem("tab:t-files-chat", decoded) as SessionListItem.TabRow
        assertTrue(mixedRow.isSplit)
        assertEquals(2, mixedRow.paneCount)
        assertNull(mixedRow.singleSessionId)
        assertFalse(mixedRow.isStoppedForAction)
        assertEquals(
            listOf(SessionRowAction.Rename, SessionRowAction.Pin, SessionRowAction.MoveToProject),
            SessionRowActions.resolveActions(mixedRow, decoded, allFeatures, online = true),
        )
        assertEquals(
            "Code review chat",
            paneIdentityTitle(decoded.sessions["s-chat-1"]!!, mixedTab, "Workspace with files"),
        )
        assertFalse(canAddPaneToTerminalTab("s-chat-1", mixedTab, decoded, allFeatures, online = true))

        val legacyRow = SessionRowActions.resolveLiveItem("tab:t-legacy", decoded) as SessionListItem.TabRow
        assertFalse(legacyRow.isSplit)
        assertEquals("s-chat-2", legacyRow.singleSessionId)
        assertEquals(
            listOf(
                SessionRowAction.Rename,
                SessionRowAction.Pin,
                SessionRowAction.MoveToProject,
                SessionRowAction.Stop,
                SessionRowAction.ArchiveChat,
            ),
            SessionRowActions.resolveActions(legacyRow, decoded, allFeatures, online = true),
        )
        assertTrue(canAddPaneToTerminalTab("s-chat-2", legacyTab, decoded, allFeatures, online = true))
    }

    @Test
    fun sessionReplacementUnrecognizedKindErrorStatusStaleOverlayAndPinnedRenameAreHandledSafely() {
        val ov = fixtureOverview()

        // 1. Replacing session A with B inside the same named tab before action selection rejects retargeting.
        val originalChatRow = SessionRowActions.resolveLiveItem("tab:t-chat-run", ov) as SessionListItem.TabRow
        val pinnedChat = SessionRowActions.pinTarget("fp-1", originalChatRow)
        val replacedChatOv = ov.copy(
            sessions = ov.sessions + (
                "s-chat-replacement" to Session(
                    kind = SessionKind.Chat,
                    title = "Fix tab shortcuts",
                    runtime = "codex",
                    status = SessionStatus(status = Status.Working, unread = false),
                )
            ),
            tabs = ov.tabs.map { if (it.id == "t-chat-run") it.copy(panes = Pane.Leaf("s-chat-replacement")) else it },
        )
        assertNull(SessionRowActions.resolvePinnedItem(pinnedChat, "fp-1", replacedChatOv))
        assertNull(
            SessionRowActions.validateDirectAction(pinnedChat, SessionRowAction.Stop, "fp-1", replacedChatOv, allFeatures, online = true),
        )
        assertNull(
            SessionRowActions.validateDirectAction(pinnedChat, SessionRowAction.Pin, "fp-1", replacedChatOv, allFeatures, online = true),
        )
        assertNull(
            SessionRowActions.validateMove(
                tabId = "t-chat-run",
                destinationProjectId = "p-docs",
                hostFingerprint = "fp-1",
                activeHostFingerprint = "fp-1",
                overview = replacedChatOv,
                features = allFeatures,
                online = true,
                expectedSingleSessionId = pinnedChat.expectedSingleSessionId,
                expectedSingleSessionKind = pinnedChat.expectedSingleSessionKind,
                enforceSingleSessionPin = true,
            ),
        )
        assertNull(
            SessionRowActions.buildConfirmation(
                item = originalChatRow,
                action = SessionRowAction.ArchiveChat,
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                overview = replacedChatOv,
                features = allFeatures,
                online = true,
            ),
        )

        val originalShellRow = SessionRowActions.resolveLiveItem("tab:t-shell-run", ov) as SessionListItem.TabRow
        val replacedShellOv = ov.copy(
            sessions = ov.sessions + (
                "s-shell-replacement" to Session(
                    kind = SessionKind.Shell,
                    title = "Build logs",
                    cwd = "/repos/runner",
                    status = SessionStatus(status = Status.Idle, unread = false),
                )
            ),
            tabs = ov.tabs.map { if (it.id == "t-shell-run") it.copy(panes = Pane.Leaf("s-shell-replacement")) else it },
        )
        assertNull(
            SessionRowActions.buildConfirmation(
                item = originalShellRow,
                action = SessionRowAction.CloseTerminal,
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                overview = replacedShellOv,
                features = allFeatures,
                online = true,
            ),
        )

        // 2. Unrecognized future SessionKind never coerces to Chat in Sessions or Terminal.
        val unknownKindOv = ov.copy(
            sessions = ov.sessions + (
                "s-future" to Session(
                    kind = SessionKind.Unrecognized("notebook"),
                    title = "Future session",
                    status = SessionStatus(status = Status.Working, unread = false),
                )
            ),
            tabs = ov.tabs + Tab("t-future", "p-runner", "Future tab", pinned = false, panes = Pane.Leaf("s-future"), shells = emptyList()),
        )
        val futureRow = SessionRowActions.resolveLiveItem("tab:t-future", unknownKindOv) as SessionListItem.TabRow
        assertNull(futureRow.singleSessionId)
        assertEquals(
            listOf(SessionRowAction.Rename, SessionRowAction.Pin, SessionRowAction.MoveToProject),
            SessionRowActions.resolveActions(futureRow, unknownKindOv, allFeatures, online = true),
        )
        assertEquals(
            listOf(TerminalMenuAction.Rename),
            resolveTerminalMenuActions("s-future", unknownKindOv, allFeatures, online = true, readOnly = false, overlay = null),
        )
        assertEquals(
            TerminalArchiveDecision.Ignore,
            resolveTerminalArchiveDecision(
                sessionId = "s-future",
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                tab = unknownKindOv.tabs.first { it.id == "t-future" },
                overview = unknownKindOv,
                features = allFeatures,
                online = true,
                fallbackTitle = "Future tab",
            ),
        )
        assertNull(
            resolveTerminalCloseConfirmation(
                sessionId = "s-future",
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                tab = unknownKindOv.tabs.first { it.id == "t-future" },
                overview = unknownKindOv,
                features = allFeatures,
                online = true,
                fallbackTitle = "Future tab",
            ),
        )

        // 3. Working chat with stale Stopped overlay still requires confirmation and offers Stop (not Resume).
        assertEquals(
            listOf(TerminalMenuAction.Rename, TerminalMenuAction.Stop, TerminalMenuAction.ArchiveChat),
            resolveTerminalMenuActions(
                sessionId = "s-chat-run",
                overview = ov,
                features = allFeatures,
                online = true,
                readOnly = false,
                overlay = TerminalOverlay.Stopped,
                closedReason = ClosedReason.Stopped,
            ),
        )
        val staleOverlayArchive = resolveTerminalArchiveDecision(
            sessionId = "s-chat-run",
            hostFingerprint = "fp-1",
            hostName = "Mac Studio",
            tab = ov.tabs.first { it.id == "t-chat-run" },
            overview = ov,
            features = allFeatures,
            online = true,
            fallbackTitle = "Fix tab shortcuts",
            closedReason = ClosedReason.Stopped,
        )
        assertTrue(
            "Working chat with stale ClosedReason.Stopped must still confirm before archiving",
            staleOverlayArchive is TerminalArchiveDecision.Confirm,
        )

        // 4. Status.Error chat is treated as stopped for chat actions (iOS build 16 parity).
        val errorChatOv = ov.copy(
            sessions = ov.sessions + (
                "s-chat-err" to Session(
                    kind = SessionKind.Chat,
                    title = "Errored chat",
                    runtime = "codex",
                    status = SessionStatus(status = Status.Error, unread = false),
                )
            ),
            tabs = ov.tabs + Tab("t-chat-err", "p-runner", "Errored chat", pinned = false, panes = Pane.Leaf("s-chat-err"), shells = emptyList()),
        )
        val errorRow = SessionRowActions.resolveLiveItem("tab:t-chat-err", errorChatOv) as SessionListItem.TabRow
        assertTrue(errorRow.isStoppedForAction)
        assertEquals(
            listOf(
                SessionRowAction.Rename,
                SessionRowAction.Pin,
                SessionRowAction.MoveToProject,
                SessionRowAction.Resume,
                SessionRowAction.ArchiveChat,
            ),
            SessionRowActions.resolveActions(errorRow, errorChatOv, allFeatures, online = true),
        )
        val errorSessionsConfirm = SessionRowActions.buildConfirmation(
            item = errorRow,
            action = SessionRowAction.ArchiveChat,
            hostFingerprint = "fp-1",
            hostName = "Mac Studio",
            overview = errorChatOv,
            features = allFeatures,
            online = true,
        ) as ActionConfirmation.ArchiveChat
        assertTrue(errorSessionsConfirm.isStopped)
        assertEquals(
            listOf(TerminalMenuAction.Rename, TerminalMenuAction.Resume, TerminalMenuAction.ArchiveChat),
            resolveTerminalMenuActions("s-chat-err", errorChatOv, allFeatures, online = true, readOnly = false, overlay = null),
        )
        assertEquals(
            TerminalArchiveDecision.Immediate("s-chat-err"),
            resolveTerminalArchiveDecision(
                sessionId = "s-chat-err",
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                tab = errorChatOv.tabs.first { it.id == "t-chat-err" },
                overview = errorChatOv,
                features = allFeatures,
                online = true,
                fallbackTitle = "Errored chat",
            ),
        )

        // 5. Pinned Terminal rename rejects Save if the session moves to another tab or detaches.
        val splitTab = ov.tabs.first { it.id == "t-split" }
        val pinnedRename = PinnedTerminalRename(
            target = resolveTerminalRenameTarget("s-split-chat", splitTab),
            text = "Renamed workspace",
        )
        assertEquals(ActionTarget(ActionKind.Tab, "t-split"), pinnedRename.target)
        assertEquals(
            ValidatedWireAction.Rename(ActionTarget(ActionKind.Tab, "t-split"), "Renamed workspace"),
            validateTerminalRename(pinnedRename, "s-split-chat", "t-split", ov, allFeatures, online = true),
        )
        val movedToOtherTabOv = ov.copy(
            tabs = ov.tabs.map {
                if (it.id == "t-split") it.copy(panes = Pane.Leaf("s-split-shell")) else it
            } + Tab("t-other", "p-runner", "Other tab", pinned = false, panes = Pane.Leaf("s-split-chat"), shells = emptyList()),
        )
        assertFalse(isTerminalRenameTargetValid(pinnedRename.target, "s-split-chat", "t-split", movedToOtherTabOv, allFeatures, online = true))
        assertNull(validateTerminalRename(pinnedRename, "s-split-chat", "t-split", movedToOtherTabOv, allFeatures, online = true))

        val detachedFromTabOv = ov.copy(
            tabs = ov.tabs.map {
                if (it.id == "t-split") it.copy(panes = Pane.Leaf("s-split-shell")) else it
            },
        )
        assertNull(resolveOwningTerminalTab(detachedFromTabOv, "s-split-chat", "t-split"))
        assertFalse(isTerminalRenameTargetValid(pinnedRename.target, "s-split-chat", "t-split", detachedFromTabOv, allFeatures, online = true))
        assertNull(validateTerminalRename(pinnedRename, "s-split-chat", "t-split", detachedFromTabOv, allFeatures, online = true))

        // 6. Add pane gating keeps switching available while blocking external removal, drawer shells, Files, unknown layouts, and missing features.
        assertTrue(canAddPaneToTerminalTab("s-split-chat", splitTab, ov, allFeatures, online = true))
        val externallyRemovedOv = ov.copy(
            tabs = ov.tabs.map { if (it.id == "t-split") it.copy(panes = Pane.Leaf("s-split-chat")) else it },
            sessions = ov.sessions - "s-split-shell",
        )
        val fallbackSwitchTab = resolveTerminalTab(externallyRemovedOv, "s-split-shell", "t-split")
        assertNotNull("Switcher keeps surviving sibling panes reachable", fallbackSwitchTab)
        assertFalse(canAddPaneToTerminalTab("s-split-shell", fallbackSwitchTab, externallyRemovedOv, allFeatures, online = true))

        val drawerOnlyTab = Tab("t-drawer-only", "p-runner", "Drawer", false, Pane.Leaf(null), listOf("s-drawer-shell"))
        assertFalse(canAddPaneToTerminalTab("s-drawer-shell", drawerOnlyTab, ov, allFeatures, online = true))

        val chatWithDrawerTab = Tab("t-chat-drawer", "p-runner", "Chat+drawer", false, Pane.Leaf("s-chat-run"), listOf("s-drawer-shell"))
        assertFalse(canAddPaneToTerminalTab("s-chat-run", chatWithDrawerTab, ov, allFeatures, online = true))

        val unknownLayoutTab = Tab(
            "t-unknown",
            "p-runner",
            "Unknown",
            false,
            Pane.Split(SplitDirection.Row, listOf(0.5, 0.5), Pane.Leaf("s-chat-run"), Pane.Unknown(JsonPrimitive("files"))),
            emptyList(),
        )
        assertFalse(canAddPaneToTerminalTab("s-chat-run", unknownLayoutTab, ov, allFeatures, online = true))
        assertFalse(canAddPaneToTerminalTab("s-split-chat", splitTab, ov, allFeatures - "layout", online = true))
        assertFalse(canAddPaneToTerminalTab("s-split-chat", splitTab, ov, allFeatures - "startShell", online = true))
        assertFalse(canAddPaneToTerminalTab("s-split-chat", splitTab, ov, allFeatures, online = false))
    }

    @Test
    fun terminalMenuConfirmationIdentityAndSplitTabNavigationWorkCorrectly() {
        val ov = fixtureOverview()
        val splitTab = ov.tabs.first { it.id == "t-split" }

        // Direct running chat in Terminal: Archive (never Close), confirms with runtime and host.
        assertEquals(
            listOf(TerminalMenuAction.Rename, TerminalMenuAction.Stop, TerminalMenuAction.ArchiveChat),
            resolveTerminalMenuActions("s-split-chat", ov, allFeatures, online = true, readOnly = false, overlay = null),
        )
        val runningDecision = resolveTerminalArchiveDecision(
            sessionId = "s-split-chat",
            hostFingerprint = "fp-1",
            hostName = "Mac Studio",
            tab = splitTab,
            overview = ov,
            features = allFeatures,
            online = true,
            fallbackTitle = "Split workspace",
        )
        assertTrue(runningDecision is TerminalArchiveDecision.Confirm)
        val confirm = (runningDecision as TerminalArchiveDecision.Confirm).confirmation
        assertNull(confirm.tabId)
        assertEquals("s-split-chat", confirm.sessionId)
        assertEquals("Fix tab shortcuts", confirm.titleArg)
        assertEquals("Codex", confirm.runtimeDisplayName)
        assertEquals("Mac Studio", confirm.hostName)
        assertFalse(confirm.isStopped)

        // Direct stopped chat in Terminal: Archive is IMMEDIATE (no confirmation dialog).
        assertEquals(
            listOf(TerminalMenuAction.Rename, TerminalMenuAction.Resume, TerminalMenuAction.ArchiveChat),
            resolveTerminalMenuActions("s-chat-stop", ov, allFeatures, online = true, readOnly = false, overlay = TerminalOverlay.Stopped),
        )
        val stoppedDecision = resolveTerminalArchiveDecision(
            sessionId = "s-chat-stop",
            hostFingerprint = "fp-1",
            hostName = "Mac Studio",
            tab = ov.tabs.first { it.id == "t-chat-stop" },
            overview = ov,
            features = allFeatures,
            online = true,
            fallbackTitle = "Stopped chat",
        )
        assertEquals(TerminalArchiveDecision.Immediate("s-chat-stop"), stoppedDecision)

        // Already-archived chat does not offer Archive again.
        assertEquals(
            listOf(TerminalMenuAction.Rename),
            resolveTerminalMenuActions(
                "s-chat-stop",
                ov,
                allFeatures,
                online = true,
                readOnly = false,
                overlay = TerminalOverlay.Ended,
                closedReason = ClosedReason.Archived,
            ),
        )

        // Selected shell pane in split tab: Close terminal ONLY (no Stop, Resume, Archive), uses shell pane identity!
        assertEquals(
            listOf(TerminalMenuAction.Rename, TerminalMenuAction.CloseTerminal),
            resolveTerminalMenuActions("s-split-shell", ov, allFeatures, online = true, readOnly = false, overlay = null),
        )
        // Exited shell still present in overview can still be closed with confirmation.
        assertEquals(
            listOf(TerminalMenuAction.Rename, TerminalMenuAction.CloseTerminal),
            resolveTerminalMenuActions(
                "s-shell-stop",
                ov,
                allFeatures,
                online = true,
                readOnly = false,
                overlay = TerminalOverlay.Ended,
                closedReason = ClosedReason.Exited,
            ),
        )
        val shellConfirm = resolveTerminalCloseConfirmation(
            sessionId = "s-split-shell",
            hostFingerprint = "fp-1",
            hostName = "Mac Studio",
            tab = splitTab,
            overview = ov,
            features = allFeatures,
            online = true,
            fallbackTitle = "Split workspace",
        )
        assertNotNull(shellConfirm)
        assertEquals("s-split-shell", shellConfirm!!.sessionId)
        assertEquals("Build logs", shellConfirm.titleArg)
        assertEquals("Mac Studio", shellConfirm.hostName)

        // Single-pane renamed shell tab uses the tab title as its identity.
        val renamedSingleShellTab = Tab("t-renamed-shell", null, "Custom server shell", false, Pane.Leaf("s-shell-run"), emptyList())
        assertEquals(
            "Custom server shell",
            paneIdentityTitle(ov.sessions["s-shell-run"]!!, renamedSingleShellTab, "Terminal"),
        )

        // Mission agent session never offers direct-chat Archive or shell Close.
        val agentActions = resolveTerminalMenuActions("s-m1-coder", ov, allFeatures, online = true, readOnly = true, overlay = null)
        assertTrue(TerminalMenuAction.TakeControl in agentActions)
        assertFalse(TerminalMenuAction.ArchiveChat in agentActions)
        assertFalse(TerminalMenuAction.CloseTerminal in agentActions)

        // Post-removal navigation in split tab switches to surviving sibling pane.
        val originSplitShell = Destination.Terminal("fp-1", "s-split-shell", "t-split")
        val afterShellClosed = ov.copy(
            tabs = ov.tabs.map { if (it.id == "t-split") it.copy(panes = Pane.Leaf("s-split-chat")) else it },
            sessions = ov.sessions - "s-split-shell",
        )
        assertEquals(
            PostRemovalNavigation.SwitchToPane(Destination.Terminal("fp-1", "s-split-chat", "t-split")),
            resolvePostRemovalNavigation(originSplitShell, originSplitShell, "s-split-shell", "t-split", afterShellClosed),
        )

        // External removal of current pane still resolves tab by destinationTabId so remaining pane stays reachable.
        val reachableTab = resolveTerminalTab(afterShellClosed, sessionId = "s-split-shell", destinationTabId = "t-split")
        assertNotNull(reachableTab)
        assertEquals(listOf("s-split-chat"), liveTabPaneIds(reachableTab!!, afterShellClosed.sessions))

        // Single-pane removal (or mixed chat+Files tab omitted after archive) pops back to Sessions.
        val originSingleChat = Destination.Terminal("fp-1", "s-chat-run", "t-chat-run")
        val afterChatArchived = ov.copy(
            tabs = ov.tabs.filterNot { it.id == "t-chat-run" },
            sessions = ov.sessions - "s-chat-run",
        )
        assertEquals(
            PostRemovalNavigation.PopBack,
            resolvePostRemovalNavigation(originSingleChat, originSingleChat, "s-chat-run", "t-chat-run", afterChatArchived),
        )

        // If user already navigated back or switched panes while RPC was in flight, do not navigate again.
        assertEquals(
            PostRemovalNavigation.None,
            resolvePostRemovalNavigation(Destination.Sessions, originSingleChat, "s-chat-run", "t-chat-run", afterChatArchived),
        )
        assertEquals(
            PostRemovalNavigation.None,
            resolvePostRemovalNavigation(
                Destination.Terminal("fp-1", "s-split-chat", "t-split"),
                originSplitShell,
                "s-split-shell",
                "t-split",
                afterShellClosed,
            ),
        )
    }

    @Test
    fun realHostStoreDispatchesExactWireRequestsSurvivesLinkedMissionsPreventsDoubleSubmitAndHandlesFailure() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val initialOverview = fixtureOverview()
            var serverOverview = initialOverview
            val recordedActions = CopyOnWriteArrayList<ActionRequest>()
            var failNextClose = true
            var archiveGate: CompletableDeferred<Unit>? = null

            val fakeHost = FakeRunnerHost(
                welcome = Welcome(
                    version = 1,
                    name = "Mac Studio",
                    runnerVersion = "0.23.0",
                    platform = "macos",
                    features = allFeatures.toList(),
                ),
            )
            fakeHost.onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Overview -> reply(
                        HostMessage.Result(
                            ResultMessage(
                                msg.request.id,
                                CompanionJson.encodeToJsonElement(serverOverview),
                            ),
                        ),
                    )
                    is ClientMessage.Action -> {
                        val req = msg.request
                        recordedActions.add(req)
                        when (req) {
                            is ActionRequest.Archive -> {
                                archiveGate?.await()
                                if (req.target.kind == ActionKind.Tab) {
                                    reply(
                                        HostMessage.Error(
                                            ErrorMessage(id = req.id, code = ErrorCode.Failed, message = "tab ${req.target.id} still has sessions"),
                                        ),
                                    )
                                } else if (req.target.kind == ActionKind.Session) {
                                    val sid = req.target.id
                                    serverOverview = serverOverview.copy(
                                        tabs = serverOverview.tabs.mapNotNull { tab ->
                                            when {
                                                tab.panes is Pane.Leaf && (tab.panes as Pane.Leaf).session == sid -> null
                                                else -> tab
                                            }
                                        },
                                        sessions = serverOverview.sessions - sid,
                                        missions = serverOverview.missions.map { m ->
                                            if (m.linkedChat?.sessionId == sid) {
                                                m.copy(linkedChat = m.linkedChat?.copy(archived = true))
                                            } else {
                                                m
                                            }
                                        },
                                    )
                                    reply(HostMessage.Result(ResultMessage(req.id, JsonNull)))
                                } else if (req.target.kind == ActionKind.Mission) {
                                    serverOverview = serverOverview.copy(
                                        missions = serverOverview.missions.filterNot { it.id == req.target.id },
                                    )
                                    reply(HostMessage.Result(ResultMessage(req.id, JsonNull)))
                                } else {
                                    reply(HostMessage.Result(ResultMessage(req.id, JsonNull)))
                                }
                            }
                            is ActionRequest.Close -> {
                                if (req.session == "s-split-shell" && failNextClose) {
                                    failNextClose = false
                                    reply(
                                        HostMessage.Error(
                                            ErrorMessage(id = req.id, code = ErrorCode.Failed, message = "temporary shell close error"),
                                        ),
                                    )
                                } else {
                                    serverOverview = serverOverview.copy(
                                        tabs = serverOverview.tabs.mapNotNull { tab ->
                                            when {
                                                tab.id == "t-split" && req.session == "s-split-shell" ->
                                                    tab.copy(panes = Pane.Leaf("s-split-chat"))
                                                tab.panes is Pane.Leaf && (tab.panes as Pane.Leaf).session == req.session -> null
                                                else -> tab
                                            }
                                        },
                                        sessions = serverOverview.sessions - req.session,
                                    )
                                    reply(HostMessage.Result(ResultMessage(req.id, JsonNull)))
                                }
                            }
                            is ActionRequest.Pin -> {
                                serverOverview = serverOverview.copy(
                                    tabs = serverOverview.tabs.map { tab ->
                                        if (req.target.kind == ActionKind.Tab && tab.id == req.target.id) {
                                            tab.copy(pinned = req.pinned)
                                        } else {
                                            tab
                                        }
                                    },
                                )
                                reply(HostMessage.Result(ResultMessage(req.id, JsonNull)))
                            }
                            is ActionRequest.Move -> {
                                serverOverview = serverOverview.copy(
                                    tabs = serverOverview.tabs.map { tab ->
                                        if (req.target.kind == ActionKind.Tab && tab.id == req.target.id) {
                                            tab.copy(project = req.project)
                                        } else {
                                            tab
                                        }
                                    },
                                )
                                reply(HostMessage.Result(ResultMessage(req.id, JsonNull)))
                            }
                            else -> reply(HostMessage.Result(ResultMessage(req.id, JsonNull)))
                        }
                    }
                    else -> msg.requestId()?.let { id ->
                        reply(HostMessage.Result(ResultMessage(id, JsonNull)))
                    }
                }
            }

            val clientPair = X25519KeyPair.generate()
            fakeHost.allowedClientKeys.add(Fingerprint.encodeKey(clientPair.publicKeyCopy()))
            val keys = PairedHostKeys.fromRaw(
                fingerprint = fakeHost.fingerprint,
                clientPrivateKey = clientPair.privateKeyCopy(),
                hostPublicKey = fakeHost.hostKeyPair.publicKeyCopy(),
                pairedAt = "2026-12-29T00:00:00Z",
            )
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult =
                    WebSocketDialResult.Connected(fakeHost.acceptConnection(scope))
            }
            val client = HostClient(
                fingerprint = fakeHost.fingerprint,
                dialer = dialer,
                parentScope = scope,
            )
            val store = HostStore(fakeHost.fingerprint, scope)
            store.bindClient(client)
            client.connect(
                routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("127.0.0.1", 41920))),
                keys = keys,
            ).getOrThrow()
            withTimeout(5_000) {
                store.connectionState.first { it is HostConnectionState.Connected }
            }
            assertTrue(store.refreshOverview().isSuccess)

            val features = (store.connectionState.value as HostConnectionState.Connected).welcome.features.toSet()
            val guard = ActionInFlightGuard()

            // 1. Dismissed prompt & changed targets send zero wire requests to the fake host.
            val runningChatRow = SessionRowActions.resolveLiveItem("tab:t-chat-run", store.overview.value)!!
            val runningChatPinned = SessionRowActions.pinTarget(fakeHost.fingerprint, runningChatRow)
            var pendingSessionConfirm: ActionConfirmation? = SessionRowActions.buildConfirmation(
                item = SessionRowActions.resolvePinnedItem(runningChatPinned, fakeHost.fingerprint, store.overview.value)!!,
                action = SessionRowAction.ArchiveChat,
                hostFingerprint = fakeHost.fingerprint,
                hostName = "Mac Studio",
                overview = store.overview.value,
                features = features,
                online = true,
            )
            assertNotNull(pendingSessionConfirm)
            // User taps Cancel / dismiss -> clears pending confirmation without calling dispatch.
            pendingSessionConfirm = null
            assertNull(pendingSessionConfirm)

            // Changed target (host added local Files pane) rejects confirmation -> 0 wire requests.
            val staleIfFilesConfirm = SessionRowActions.buildConfirmation(
                item = runningChatRow,
                action = SessionRowAction.ArchiveChat,
                hostFingerprint = fakeHost.fingerprint,
                hostName = "Mac Studio",
                overview = store.overview.value,
                features = features,
                online = true,
            )!!
            val mutatedWithFiles = store.overview.value!!.copy(
                tabs = store.overview.value!!.tabs.map { if (it.id == "t-chat-run") it.copy(hasLocalFiles = true) else it },
            )
            val rejectedFilesAction = SessionRowActions.validateConfirmation(
                staleIfFilesConfirm,
                fakeHost.fingerprint,
                mutatedWithFiles,
                features,
                online = true,
            )
            if (rejectedFilesAction != null) store.dispatchValidatedAction(rejectedFilesAction)

            // Changed target (session A -> B in same tab) rejects pin/stop/archive -> 0 wire requests.
            val mutatedSwapped = store.overview.value!!.copy(
                tabs = store.overview.value!!.tabs.map { if (it.id == "t-chat-run") it.copy(panes = Pane.Leaf("s-chat-idle")) else it },
            )
            val rejectedSwapAction = SessionRowActions.validateDirectAction(
                runningChatPinned,
                SessionRowAction.Stop,
                fakeHost.fingerprint,
                mutatedSwapped,
                features,
                online = true,
            )
            if (rejectedSwapAction != null) store.dispatchValidatedAction(rejectedSwapAction)
            assertTrue("Cancel and changed-target rejections must send zero wire requests", recordedActions.isEmpty())

            // 2. Sessions single running chat archive sends archive(Session, s-chat-run, withMissions=false),
            //    prevents double submit, refreshes overview, and keeps linked mission alive standalone.
            val chatConfirm = SessionRowActions.buildConfirmation(
                item = SessionRowActions.resolvePinnedItem(runningChatPinned, fakeHost.fingerprint, store.overview.value)!!,
                action = SessionRowAction.ArchiveChat,
                hostFingerprint = fakeHost.fingerprint,
                hostName = "Mac Studio",
                overview = store.overview.value,
                features = features,
                online = true,
            )!!
            val validatedChatArchive = SessionRowActions.validateConfirmation(
                chatConfirm,
                fakeHost.fingerprint,
                store.overview.value,
                features,
                online = true,
            )!!
            val gate = CompletableDeferred<Unit>()
            archiveGate = gate
            assertTrue(guard.tryAcquire(validatedChatArchive.inFlightKey))
            assertFalse("Duplicate submission must be rejected while in-flight", guard.tryAcquire(validatedChatArchive.inFlightKey))
            val firstSubmit = scope.async {
                try {
                    store.dispatchValidatedAction(validatedChatArchive)
                } finally {
                    guard.release(validatedChatArchive.inFlightKey)
                }
            }
            gate.complete(Unit)
            archiveGate = null
            assertTrue(firstSubmit.await().isSuccess)
            assertTrue(store.refreshOverview().isSuccess)

            val chatArchiveReq = recordedActions.filterIsInstance<ActionRequest.Archive>().single()
            assertEquals(ActionTarget(ActionKind.Session, "s-chat-run"), chatArchiveReq.target)
            assertFalse(chatArchiveReq.withMissions)
            val refreshedProjects = SessionsProjector.projectProjects(store.overview.value!!)
            val runnerGroup = refreshedProjects.projects.first { it.id == "p-runner" }
            assertTrue(runnerGroup.items.none { it.key == "tab:t-chat-run" })
            assertTrue(
                "Linked mission must survive as a standalone row after chat archive",
                runnerGroup.items.any { it is SessionListItem.MissionRow && it.mission.id == "m-linked" },
            )

            // 3. Sessions single shell row close flows through buildConfirmation -> validateConfirmation -> Close.
            val singleShellRow = SessionRowActions.resolveLiveItem("tab:t-shell-run", store.overview.value)!!
            val singleShellPin = SessionRowActions.pinTarget(fakeHost.fingerprint, singleShellRow)
            val singleShellConfirm = SessionRowActions.buildConfirmation(
                item = SessionRowActions.resolvePinnedItem(singleShellPin, fakeHost.fingerprint, store.overview.value)!!,
                action = SessionRowAction.CloseTerminal,
                hostFingerprint = fakeHost.fingerprint,
                hostName = "Mac Studio",
                overview = store.overview.value,
                features = features,
                online = true,
            )!!
            val validatedSingleShellClose = SessionRowActions.validateConfirmation(
                singleShellConfirm,
                fakeHost.fingerprint,
                store.overview.value,
                features,
                online = true,
            )!!
            assertTrue(store.dispatchValidatedAction(validatedSingleShellClose).isSuccess)
            assertTrue(store.refreshOverview().isSuccess)
            assertEquals("s-shell-run", recordedActions.filterIsInstance<ActionRequest.Close>().single().session)
            assertFalse("s-shell-run" in store.overview.value!!.sessions)

            // 4. Split tab Move and Pin go through real pinned validation and send exact tab targets/orders.
            val splitRow = SessionRowActions.resolveLiveItem("tab:t-split", store.overview.value)!!
            val splitPin = SessionRowActions.pinTarget(fakeHost.fingerprint, splitRow)
            val moveAction = SessionRowActions.validateMove(
                tabId = "t-split",
                destinationProjectId = "p-docs",
                hostFingerprint = fakeHost.fingerprint,
                activeHostFingerprint = fakeHost.fingerprint,
                overview = store.overview.value,
                features = features,
                online = true,
                expectedSingleSessionId = splitPin.expectedSingleSessionId,
                expectedSingleSessionKind = splitPin.expectedSingleSessionKind,
                enforceSingleSessionPin = true,
            )!!
            assertTrue(store.dispatchValidatedAction(moveAction).isSuccess)
            assertTrue(store.refreshOverview().isSuccess)
            val moveReq = recordedActions.filterIsInstance<ActionRequest.Move>().single()
            assertEquals(ActionTarget(ActionKind.Tab, "t-split"), moveReq.target)
            assertEquals("p-docs", moveReq.project)
            assertEquals(
                listOf(ActionTarget(ActionKind.Mission, "m-stopped"), ActionTarget(ActionKind.Tab, "t-split")),
                moveReq.order,
            )

            val pinAction = SessionRowActions.validateDirectAction(
                pinned = splitPin,
                action = SessionRowAction.Pin,
                activeHostFingerprint = fakeHost.fingerprint,
                overview = store.overview.value,
                features = features,
                online = true,
            )!!
            assertTrue(store.dispatchValidatedAction(pinAction).isSuccess)
            assertTrue(store.refreshOverview().isSuccess)
            val pinReq = recordedActions.filterIsInstance<ActionRequest.Pin>().single()
            assertEquals(ActionTarget(ActionKind.Tab, "t-split"), pinReq.target)
            assertTrue(pinReq.pinned)

            // 5. Terminal non-primary split shell close flows through resolveTerminalCloseConfirmation -> validateConfirmation:
            //    first attempt fails and preserves sibling; retry succeeds and preserves sibling with 0 Layout calls.
            val splitTabLive = resolveOwningTerminalTab(store.overview.value, "s-split-shell", "t-split")!!
            val terminalShellConfirm = resolveTerminalCloseConfirmation(
                sessionId = "s-split-shell",
                hostFingerprint = fakeHost.fingerprint,
                hostName = "Mac Studio",
                tab = splitTabLive,
                overview = store.overview.value,
                features = features,
                online = true,
                fallbackTitle = "Split workspace",
            )!!
            val validatedTerminalShellClose = SessionRowActions.validateConfirmation(
                terminalShellConfirm,
                fakeHost.fingerprint,
                store.overview.value,
                features,
                online = true,
            )!!
            val failedRes = store.dispatchValidatedAction(validatedTerminalShellClose)
            assertTrue(failedRes.isFailure)
            assertEquals("temporary shell close error", failedRes.exceptionOrNull()?.message)
            assertTrue("s-split-chat" in store.overview.value!!.sessions)
            assertTrue("s-split-shell" in store.overview.value!!.sessions)

            val retryTerminalShellConfirm = resolveTerminalCloseConfirmation(
                sessionId = "s-split-shell",
                hostFingerprint = fakeHost.fingerprint,
                hostName = "Mac Studio",
                tab = resolveOwningTerminalTab(store.overview.value, "s-split-shell", "t-split"),
                overview = store.overview.value,
                features = features,
                online = true,
                fallbackTitle = "Split workspace",
            )!!
            val validatedRetryClose = SessionRowActions.validateConfirmation(
                retryTerminalShellConfirm,
                fakeHost.fingerprint,
                store.overview.value,
                features,
                online = true,
            )!!
            assertTrue(store.dispatchValidatedAction(validatedRetryClose).isSuccess)
            assertTrue(store.refreshOverview().isSuccess)
            assertEquals(2, recordedActions.filterIsInstance<ActionRequest.Close>().count { it.session == "s-split-shell" })
            assertTrue("s-split-chat" in store.overview.value!!.sessions)
            assertFalse("s-split-shell" in store.overview.value!!.sessions)
            assertTrue(recordedActions.none { it is ActionRequest.Layout })

            // 6. Terminal stopped chat immediate archive dispatches Archive(Session, s-chat-stop, withMissions=false).
            val stoppedTerminalDecision = resolveTerminalArchiveDecision(
                sessionId = "s-chat-stop",
                hostFingerprint = fakeHost.fingerprint,
                hostName = "Mac Studio",
                tab = resolveOwningTerminalTab(store.overview.value, "s-chat-stop", "t-chat-stop"),
                overview = store.overview.value,
                features = features,
                online = true,
                fallbackTitle = "Stopped chat",
            ) as TerminalArchiveDecision.Immediate
            assertTrue(
                store.dispatchValidatedAction(ValidatedWireAction.ArchiveSession(stoppedTerminalDecision.sessionId)).isSuccess,
            )
            assertTrue(store.refreshOverview().isSuccess)
            assertEquals(
                ActionTarget(ActionKind.Session, "s-chat-stop"),
                recordedActions.filterIsInstance<ActionRequest.Archive>().last().target,
            )
            assertFalse("s-chat-stop" in store.overview.value!!.sessions)

            // 7. Terminal running chat archive confirms then dispatches Archive(Session, s-split-chat, withMissions=false).
            val runningTerminalDecision = resolveTerminalArchiveDecision(
                sessionId = "s-split-chat",
                hostFingerprint = fakeHost.fingerprint,
                hostName = "Mac Studio",
                tab = resolveOwningTerminalTab(store.overview.value, "s-split-chat", "t-split"),
                overview = store.overview.value,
                features = features,
                online = true,
                fallbackTitle = "Split workspace",
            ) as TerminalArchiveDecision.Confirm
            val validatedTerminalChatArchive = SessionRowActions.validateConfirmation(
                runningTerminalDecision.confirmation,
                fakeHost.fingerprint,
                store.overview.value,
                features,
                online = true,
            )!!
            assertTrue(store.dispatchValidatedAction(validatedTerminalChatArchive).isSuccess)
            assertTrue(store.refreshOverview().isSuccess)
            assertEquals(
                ActionTarget(ActionKind.Session, "s-split-chat"),
                recordedActions.filterIsInstance<ActionRequest.Archive>().last().target,
            )
            assertFalse("s-split-chat" in store.overview.value!!.sessions)

            // 8. Sessions mission archive flows through buildConfirmation -> validateConfirmation -> Archive(Mission).
            val missionRow = SessionRowActions.resolveLiveItem("mission:m-linked", store.overview.value)!!
            val missionConfirm = SessionRowActions.buildConfirmation(
                item = missionRow,
                action = SessionRowAction.ArchiveMission,
                hostFingerprint = fakeHost.fingerprint,
                hostName = "Mac Studio",
                overview = store.overview.value,
                features = features,
                online = true,
            )!!
            val missionArchive = SessionRowActions.validateConfirmation(
                confirmation = missionConfirm,
                activeHostFingerprint = fakeHost.fingerprint,
                overview = store.overview.value,
                features = features,
                online = true,
            )!!
            assertTrue(store.dispatchValidatedAction(missionArchive).isSuccess)
            val missionArchiveReq = recordedActions.filterIsInstance<ActionRequest.Archive>().last()
            assertEquals(ActionTarget(ActionKind.Mission, "m-linked"), missionArchiveReq.target)
            assertFalse(missionArchiveReq.withMissions)

            client.disconnect()
            store.unbindClient()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun intersectionOfCrashedRecoveryAndPaneScopedActionsPreservesBothContracts() {
        val ov = fixtureOverview()

        // 1. Split tab and Files tab NEVER acquire Stop, Resume, ArchiveChat, or CloseTerminal after pane crashes or NotRunning/NotFound.
        val crashedSplitOv = ov.copy(
            sessions = ov.sessions + mapOf(
                "s-split-chat" to ov.sessions["s-split-chat"]!!.copy(
                    status = SessionStatus(status = Status.Error, unread = false),
                    resumable = true,
                ),
                "s-split-shell" to ov.sessions["s-split-shell"]!!.copy(
                    status = SessionStatus(status = Status.Error, unread = false),
                ),
                "s-files-chat" to Session(
                    kind = SessionKind.Chat,
                    title = "Files chat",
                    runtime = "codex",
                    status = SessionStatus(status = Status.Error, unread = false),
                    resumable = true,
                ),
            ),
            tabs = ov.tabs + Tab(
                id = "t-files",
                project = "p-runner",
                name = "Files workspace",
                pinned = false,
                panes = Pane.Leaf("s-files-chat"),
                shells = emptyList(),
                hasLocalFiles = true,
            ),
        )
        val crashedUnavailable = mapOf(
            "s-split-chat" to TerminalUnavailableKind.NotRunning,
            "s-files-chat" to TerminalUnavailableKind.NotRunning,
        )
        for (tabKey in listOf("tab:t-split", "tab:t-files")) {
            val row = SessionRowActions.resolveLiveItem(tabKey, crashedSplitOv, crashedUnavailable) as SessionListItem.TabRow
            assertTrue(row.isSplit)
            assertNull(row.singleSessionId)
            assertEquals(
                listOf(SessionRowAction.Rename, SessionRowAction.Pin, SessionRowAction.MoveToProject),
                SessionRowActions.resolveActions(row, crashedSplitOv, allFeatures, online = true, unavailableSessions = crashedUnavailable),
            )
            assertNull(
                SessionRowActions.buildConfirmation(
                    row,
                    SessionRowAction.ArchiveChat,
                    "fp-1",
                    "Mac Studio",
                    crashedSplitOv,
                    allFeatures,
                    online = true,
                    unavailableSessions = crashedUnavailable,
                ),
            )
        }

        // 2. Non-resumable crashed direct chat keeps ArchiveChat (stopped warning) but offers neither Stop nor Resume in Sessions or Terminal.
        val nonResOv = ov.copy(
            sessions = ov.sessions + (
                "s-chat-run" to ov.sessions["s-chat-run"]!!.copy(
                    status = SessionStatus(status = Status.Error, unread = false),
                    resumable = false,
                )
            ),
        )
        val nonResRow = SessionRowActions.resolveLiveItem("tab:t-chat-run", nonResOv) as SessionListItem.TabRow
        assertEquals(
            listOf(
                SessionRowAction.Rename,
                SessionRowAction.Pin,
                SessionRowAction.MoveToProject,
                SessionRowAction.ArchiveChat,
            ),
            SessionRowActions.resolveActions(nonResRow, nonResOv, allFeatures, online = true),
        )
        val nonResConfirm = SessionRowActions.buildConfirmation(
            nonResRow,
            SessionRowAction.ArchiveChat,
            "fp-1",
            "Mac Studio",
            nonResOv,
            allFeatures,
            online = true,
        ) as ActionConfirmation.ArchiveChat
        assertTrue(nonResConfirm.isStopped)
        assertNull(
            SessionRowActions.validateDirectAction(
                SessionRowActions.pinTarget("fp-1", nonResRow),
                SessionRowAction.Resume,
                "fp-1",
                nonResOv,
                allFeatures,
                online = true,
            ),
        )
        assertEquals(
            listOf(TerminalMenuAction.Rename, TerminalMenuAction.ArchiveChat),
            resolveTerminalMenuActions(
                sessionId = "s-chat-run",
                overview = nonResOv,
                features = allFeatures,
                online = true,
                readOnly = false,
                overlay = TerminalOverlay.Ended,
            ),
        )
        assertFalse(
            canDispatchTerminalRunAction(
                TerminalMenuAction.Resume,
                "s-chat-run",
                nonResOv,
                allFeatures,
                online = true,
            ),
        )
        assertFalse(
            canDispatchTerminalRunAction(
                TerminalMenuAction.Stop,
                "s-chat-run",
                nonResOv,
                allFeatures,
                online = true,
            ),
        )
        assertEquals(
            TerminalArchiveDecision.Immediate("s-chat-run"),
            resolveTerminalArchiveDecision(
                sessionId = "s-chat-run",
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                tab = nonResOv.tabs.first { it.id == "t-chat-run" },
                overview = nonResOv,
                features = allFeatures,
                online = true,
                fallbackTitle = "Fix tab shortcuts",
            ),
        )

        // 3. Stale Working overview + host-confirmed NotRunning switches Sessions and Terminal from Stop to Resume and Immediate archive.
        val notRunningMap = mapOf("s-chat-run" to TerminalUnavailableKind.NotRunning)
        val nrRow = SessionRowActions.resolveLiveItem("tab:t-chat-run", ov, notRunningMap) as SessionListItem.TabRow
        assertEquals(
            listOf(
                SessionRowAction.Rename,
                SessionRowAction.Pin,
                SessionRowAction.MoveToProject,
                SessionRowAction.Resume,
                SessionRowAction.ArchiveChat,
            ),
            SessionRowActions.resolveActions(nrRow, ov, allFeatures, online = true, unavailableSessions = notRunningMap),
        )
        val nrConfirm = SessionRowActions.buildConfirmation(
            nrRow,
            SessionRowAction.ArchiveChat,
            "fp-1",
            "Mac Studio",
            ov,
            allFeatures,
            online = true,
            unavailableSessions = notRunningMap,
        ) as ActionConfirmation.ArchiveChat
        assertTrue(nrConfirm.isStopped)
        // If NotRunning clears (external desktop resume back to live), the stopped-chat confirmation is invalidated!
        assertNull(
            SessionRowActions.validateConfirmation(
                nrConfirm,
                "fp-1",
                ov,
                allFeatures,
                online = true,
                unavailableSessions = emptyMap(),
            ),
        )
        assertEquals(
            listOf(TerminalMenuAction.Rename, TerminalMenuAction.Resume, TerminalMenuAction.ArchiveChat),
            resolveTerminalMenuActions(
                sessionId = "s-chat-run",
                overview = ov,
                features = allFeatures,
                online = true,
                readOnly = false,
                overlay = TerminalOverlay.Stopped,
                closedReason = ClosedReason.Exited,
                unavailableSessions = notRunningMap,
            ),
        )
        assertFalse(
            canDispatchTerminalRunAction(
                TerminalMenuAction.Stop,
                "s-chat-run",
                ov,
                allFeatures,
                online = true,
                closedReason = ClosedReason.Exited,
                unavailableSessions = notRunningMap,
            ),
        )
        assertTrue(
            canDispatchTerminalRunAction(
                TerminalMenuAction.Resume,
                "s-chat-run",
                ov,
                allFeatures,
                online = true,
                closedReason = ClosedReason.Exited,
                unavailableSessions = notRunningMap,
            ),
        )
        assertEquals(
            TerminalArchiveDecision.Immediate("s-chat-run"),
            resolveTerminalArchiveDecision(
                sessionId = "s-chat-run",
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                tab = ov.tabs.first { it.id == "t-chat-run" },
                overview = ov,
                features = allFeatures,
                online = true,
                fallbackTitle = "Fix tab shortcuts",
                closedReason = ClosedReason.Exited,
                unavailableSessions = notRunningMap,
            ),
        )

        // 4. Host-confirmed NotFound removes Stop, Resume, ArchiveChat, and CloseTerminal in both Sessions and Terminal.
        val notFoundMap = mapOf(
            "s-chat-run" to TerminalUnavailableKind.NotFound,
            "s-shell-run" to TerminalUnavailableKind.NotFound,
        )
        assertEquals(
            listOf(TerminalMenuAction.Rename),
            resolveTerminalMenuActions(
                sessionId = "s-chat-run",
                overview = ov,
                features = allFeatures,
                online = true,
                readOnly = false,
                overlay = TerminalOverlay.Ended,
                unavailableSessions = notFoundMap,
            ),
        )
        assertEquals(
            TerminalArchiveDecision.Ignore,
            resolveTerminalArchiveDecision(
                sessionId = "s-chat-run",
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                tab = ov.tabs.first { it.id == "t-chat-run" },
                overview = ov,
                features = allFeatures,
                online = true,
                fallbackTitle = "Fix tab shortcuts",
                unavailableSessions = notFoundMap,
            ),
        )
        assertEquals(
            listOf(TerminalMenuAction.Rename),
            resolveTerminalMenuActions(
                sessionId = "s-shell-run",
                overview = ov,
                features = allFeatures,
                online = true,
                readOnly = false,
                overlay = TerminalOverlay.Ended,
                unavailableSessions = notFoundMap,
            ),
        )
        assertNull(
            resolveTerminalCloseConfirmation(
                sessionId = "s-shell-run",
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                tab = ov.tabs.first { it.id == "t-shell-run" },
                overview = ov,
                features = allFeatures,
                online = true,
                fallbackTitle = "Build logs",
                unavailableSessions = notFoundMap,
            ),
        )

        // 5. Post-resume attached window before overview refresh allows Stop (not Resume) and keeps running Archive warning.
        val postResumeErrOv = ov.copy(
            sessions = ov.sessions + (
                "s-chat-stop" to ov.sessions["s-chat-stop"]!!.copy(
                    status = SessionStatus(status = Status.Error, unread = false),
                    resumable = true,
                )
            ),
        )
        assertEquals(
            listOf(TerminalMenuAction.Rename, TerminalMenuAction.Stop, TerminalMenuAction.ArchiveChat),
            resolveTerminalMenuActions(
                sessionId = "s-chat-stop",
                overview = postResumeErrOv,
                features = allFeatures,
                online = true,
                readOnly = false,
                overlay = null,
                attached = true,
            ),
        )
        assertTrue(
            canDispatchTerminalRunAction(
                TerminalMenuAction.Stop,
                "s-chat-stop",
                postResumeErrOv,
                allFeatures,
                online = true,
                attached = true,
            ),
        )
        assertFalse(
            canDispatchTerminalRunAction(
                TerminalMenuAction.Resume,
                "s-chat-stop",
                postResumeErrOv,
                allFeatures,
                online = true,
                attached = true,
            ),
        )
        val postResumeArchive = resolveTerminalArchiveDecision(
            sessionId = "s-chat-stop",
            hostFingerprint = "fp-1",
            hostName = "Mac Studio",
            tab = postResumeErrOv.tabs.first { it.id == "t-chat-stop" },
            overview = postResumeErrOv,
            features = allFeatures,
            online = true,
            fallbackTitle = "Stopped chat",
            attached = true,
        )
        assertTrue(
            "Attached post-resume chat must still show running-chat Archive warning",
            postResumeArchive is TerminalArchiveDecision.Confirm && !postResumeArchive.confirmation.isStopped,
        )

        // 6. Crashed mission agent in Terminal honors resumable flag and never exposes ArchiveChat or CloseTerminal.
        val crashedAgentsOv = ov.copy(
            sessions = ov.sessions + mapOf(
                "s-m1-coder" to ov.sessions["s-m1-coder"]!!.copy(
                    status = SessionStatus(status = Status.Error, unread = false),
                    resumable = true,
                ),
                "s-m2-coder" to ov.sessions["s-m2-coder"]!!.copy(
                    status = SessionStatus(status = Status.Error, unread = false),
                    resumable = false,
                ),
            ),
        )
        assertEquals(
            listOf(TerminalMenuAction.Rename, TerminalMenuAction.Resume),
            resolveTerminalMenuActions("s-m1-coder", crashedAgentsOv, allFeatures, online = true, readOnly = false, overlay = TerminalOverlay.Stopped),
        )
        assertTrue(canDispatchTerminalRunAction(TerminalMenuAction.Resume, "s-m1-coder", crashedAgentsOv, allFeatures, online = true))
        assertEquals(
            listOf(TerminalMenuAction.Rename),
            resolveTerminalMenuActions("s-m2-coder", crashedAgentsOv, allFeatures, online = true, readOnly = false, overlay = TerminalOverlay.Ended),
        )
        assertFalse(canDispatchTerminalRunAction(TerminalMenuAction.Resume, "s-m2-coder", crashedAgentsOv, allFeatures, online = true))

        // 7. Split tab hidden-pane protection: archiving crashed chat from Terminal targets only that chat and switches to surviving shell pane.
        val splitTab = crashedSplitOv.tabs.first { it.id == "t-split" }
        assertEquals(
            TerminalArchiveDecision.Immediate("s-split-chat"),
            resolveTerminalArchiveDecision(
                sessionId = "s-split-chat",
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                tab = splitTab,
                overview = crashedSplitOv,
                features = allFeatures,
                online = true,
                fallbackTitle = "Split workspace",
            ),
        )
        val afterSplitChatArchived = crashedSplitOv.copy(
            sessions = crashedSplitOv.sessions - "s-split-chat",
            tabs = crashedSplitOv.tabs.map { if (it.id == "t-split") it.copy(panes = Pane.Leaf("s-split-shell")) else it },
        )
        val originDest = Destination.Terminal("fp-1", "s-split-chat", "t-split")
        assertEquals(
            PostRemovalNavigation.SwitchToPane(Destination.Terminal("fp-1", "s-split-shell", "t-split")),
            resolvePostRemovalNavigation(originDest, originDest, "s-split-chat", "t-split", afterSplitChatArchived),
        )

        // 8. Rename pin (enforceRunAction = false) and Move picker (showingMovePicker = true) tolerate a status flip while still dismissing on session swap.
        val liveRow = SessionRowActions.resolveLiveItem("tab:t-chat-run", ov) as SessionListItem.TabRow
        val renamePin = SessionRowActions.pinTarget("fp-1", liveRow, enforceRunAction = false)
        val movePickerPin = SessionRowActions.pinTarget("fp-1", liveRow).copy(showingMovePicker = true)
        val crashedSingleOv = ov.copy(
            sessions = ov.sessions + (
                "s-chat-run" to ov.sessions["s-chat-run"]!!.copy(
                    status = SessionStatus(status = Status.Error, unread = false),
                    resumable = true,
                )
            ),
        )
        assertNotNull(SessionRowActions.resolvePinnedItem(renamePin, "fp-1", crashedSingleOv))
        assertNotNull(SessionRowActions.resolvePinnedItem(movePickerPin, "fp-1", crashedSingleOv))
        // Returning from Move picker back to main sheet (showingMovePicker = false) immediately detects the Stop -> Resume flip and dismisses!
        assertNull(SessionRowActions.resolvePinnedItem(movePickerPin.copy(showingMovePicker = false), "fp-1", crashedSingleOv))

        // 9. Terminal overflow menu pin synchronously rejects stale taps after exit before dismissal, while newly opened stopped menu stays immediate.
        val runningMenuPin = TerminalMenuPin("s-chat-run", TerminalMenuAction.Stop, isLive = true)
        assertTrue(isTerminalMenuPinValid(runningMenuPin, "s-chat-run", ov, allFeatures, online = true))
        val livePinnedArchive = resolveTerminalArchiveDecision(
            sessionId = "s-chat-run",
            hostFingerprint = "fp-1",
            hostName = "Mac Studio",
            tab = ov.tabs.first { it.id == "t-chat-run" },
            overview = ov,
            features = allFeatures,
            online = true,
            fallbackTitle = "Fix tab shortcuts",
            menuPin = runningMenuPin,
        )
        assertTrue(livePinnedArchive is TerminalArchiveDecision.Confirm && !livePinnedArchive.confirmation.isStopped)

        // Chat exits to resumable Error while the Stop menu is still open -> stale Archive and Stop taps are ignored.
        assertFalse(isTerminalMenuPinValid(runningMenuPin, "s-chat-run", crashedSingleOv, allFeatures, online = true))
        assertEquals(
            TerminalArchiveDecision.Ignore,
            resolveTerminalArchiveDecision(
                sessionId = "s-chat-run",
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                tab = crashedSingleOv.tabs.first { it.id == "t-chat-run" },
                overview = crashedSingleOv,
                features = allFeatures,
                online = true,
                fallbackTitle = "Fix tab shortcuts",
                menuPin = runningMenuPin,
            ),
        )
        assertFalse(
            canDispatchTerminalRunAction(
                TerminalMenuAction.Stop,
                "s-chat-run",
                crashedSingleOv,
                allFeatures,
                online = true,
                menuPin = runningMenuPin,
            ),
        )
        assertFalse(
            canDispatchTerminalRunAction(
                TerminalMenuAction.Resume,
                "s-chat-run",
                crashedSingleOv,
                allFeatures,
                online = true,
                menuPin = runningMenuPin,
            ),
        )

        // Even when host does not advertise "stop", live -> exited still invalidates the pinned running menu.
        val archiveOnlyFeatures = setOf("rename", "archive")
        val noStopRunningPin = TerminalMenuPin("s-chat-run", null, isLive = true)
        assertFalse(isTerminalMenuPinValid(noStopRunningPin, "s-chat-run", crashedSingleOv, archiveOnlyFeatures, online = true))
        assertEquals(
            TerminalArchiveDecision.Ignore,
            resolveTerminalArchiveDecision(
                sessionId = "s-chat-run",
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                tab = crashedSingleOv.tabs.first { it.id == "t-chat-run" },
                overview = crashedSingleOv,
                features = archiveOnlyFeatures,
                online = true,
                fallbackTitle = "Fix tab shortcuts",
                menuPin = noStopRunningPin,
            ),
        )

        // Newly opened menu after exit (resumable or non-resumable) matches fresh state and archives immediately.
        val stoppedResumablePin = TerminalMenuPin("s-chat-run", TerminalMenuAction.Resume, isLive = false)
        assertTrue(isTerminalMenuPinValid(stoppedResumablePin, "s-chat-run", crashedSingleOv, allFeatures, online = true))
        assertEquals(
            TerminalArchiveDecision.Immediate("s-chat-run"),
            resolveTerminalArchiveDecision(
                sessionId = "s-chat-run",
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                tab = crashedSingleOv.tabs.first { it.id == "t-chat-run" },
                overview = crashedSingleOv,
                features = allFeatures,
                online = true,
                fallbackTitle = "Fix tab shortcuts",
                menuPin = stoppedResumablePin,
            ),
        )
        val nonResumableCrashedOv = ov.copy(
            sessions = ov.sessions + (
                "s-chat-run" to ov.sessions["s-chat-run"]!!.copy(
                    status = SessionStatus(status = Status.Error, unread = false),
                    resumable = false,
                )
            ),
        )
        val stoppedNonResumablePin = TerminalMenuPin("s-chat-run", null, isLive = false)
        assertTrue(isTerminalMenuPinValid(stoppedNonResumablePin, "s-chat-run", nonResumableCrashedOv, allFeatures, online = true))
        assertEquals(
            TerminalArchiveDecision.Immediate("s-chat-run"),
            resolveTerminalArchiveDecision(
                sessionId = "s-chat-run",
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                tab = nonResumableCrashedOv.tabs.first { it.id == "t-chat-run" },
                overview = nonResumableCrashedOv,
                features = allFeatures,
                online = true,
                fallbackTitle = "Fix tab shortcuts",
                menuPin = stoppedNonResumablePin,
            ),
        )

        // External resume while stopped menu is open invalidates both Resume and immediate Archive, and wrong sessionId invalidates all menu actions.
        assertFalse(isTerminalMenuPinValid(stoppedResumablePin, "s-chat-run", ov, allFeatures, online = true))
        assertEquals(
            TerminalArchiveDecision.Ignore,
            resolveTerminalArchiveDecision(
                sessionId = "s-chat-run",
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                tab = ov.tabs.first { it.id == "t-chat-run" },
                overview = ov,
                features = allFeatures,
                online = true,
                fallbackTitle = "Fix tab shortcuts",
                menuPin = stoppedResumablePin,
            ),
        )
        assertNull(
            resolveTerminalCloseConfirmation(
                sessionId = "s-shell-run",
                hostFingerprint = "fp-1",
                hostName = "Mac Studio",
                tab = ov.tabs.first { it.id == "t-shell-run" },
                overview = ov,
                features = allFeatures,
                online = true,
                fallbackTitle = "Build logs",
                menuPin = TerminalMenuPin("s-other", null, isLive = true),
            ),
        )

        // 10. Unrecognized future session kind (e.g. notebook) never coerces to resumable chat in recovery card or menus.
        val notebookSession = Session(
            kind = SessionKind.Unrecognized("notebook"),
            title = "Notebook",
            status = SessionStatus(status = Status.Error, unread = false),
            resumable = null,
        )
        assertFalse(notebookSession.canResumeConversation())
        val notebookOv = ov.copy(
            sessions = ov.sessions + ("s-notebook" to notebookSession),
            tabs = ov.tabs + Tab("t-notebook", null, "Notebook", false, Pane.Leaf("s-notebook"), emptyList()),
        )
        val notebookPres = TerminalPresentation.project(true, "s-notebook", notebookSession, notebookOv.tabs.last())
        assertFalse(notebookPres.canResume)
        assertEquals(TerminalOverlay.Ended, notebookPres.overlay(null))
        assertEquals(
            listOf(TerminalMenuAction.Rename),
            resolveTerminalMenuActions("s-notebook", notebookOv, allFeatures, online = true, readOnly = false, overlay = TerminalOverlay.Ended),
        )
        assertFalse(canDispatchTerminalRunAction(TerminalMenuAction.Resume, "s-notebook", notebookOv, allFeatures, online = true))
    }
}
