package com.wycstudios.runner.android.ui.sessions

import com.wycstudios.runner.android.models.Computer
import com.wycstudios.runner.android.models.ComputerRoutePolicy
import com.wycstudios.runner.android.models.DirectProbeFailureKind
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.stores.TerminalUnavailableKind
import com.wycstudios.runner.android.ui.missions.MissionPresentation
import com.wycstudios.runner.android.ui.navigation.SessionsView
import com.wycstudios.runner.android.ui.terminal.TerminalPresentation
import com.wycstudios.runner.android.models.companion.Ask
import com.wycstudios.runner.android.models.companion.Catalog
import com.wycstudios.runner.android.models.companion.CatalogCrew
import com.wycstudios.runner.android.models.companion.CatalogRole
import com.wycstudios.runner.android.models.companion.CatalogSlot
import com.wycstudios.runner.android.models.companion.Checkout
import com.wycstudios.runner.android.models.companion.CheckoutKind
import com.wycstudios.runner.android.models.companion.LinkedChat
import com.wycstudios.runner.android.models.companion.Member
import com.wycstudios.runner.android.models.companion.Mission
import com.wycstudios.runner.android.models.companion.MissionPhase
import com.wycstudios.runner.android.models.companion.MissionState
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.Pane
import com.wycstudios.runner.android.models.companion.Project
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SessionStatus
import com.wycstudios.runner.android.models.companion.SidebarNode
import com.wycstudios.runner.android.models.companion.SidebarNodeKind
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionsProjectionTest {

    private fun sampleOverview(): Overview {
        val projects = listOf(
            Project("p-runner", "runner"),
            Project("p-quill", "quill"),
        )
        val sessions = mapOf(
            "s-pin" to Session(
                kind = SessionKind.Chat,
                title = "Release coordinator",
                roleHandle = "ops",
                runtime = "codex",
                status = SessionStatus(status = Status.Idle, unread = false),
            ),
            "s-frontman" to Session(
                kind = SessionKind.Chat,
                title = "Frontman",
                roleHandle = "frontman",
                runtime = "claude",
                status = SessionStatus(status = Status.Idle, unread = false),
            ),
            "s-auth" to Session(
                kind = SessionKind.Chat,
                title = "Auth & relay hardening",
                roleHandle = "architect",
                runtime = "codex",
                checkout = Checkout.Git(
                    top = "/repos/runner",
                    mainCheckout = "/repos/runner",
                    kind = CheckoutKind.Linked,
                    managed = true,
                    branch = "feat-auth",
                ),
                status = SessionStatus(status = Status.Working, unread = false),
            ),
            "s-shell-active" to Session(
                kind = SessionKind.Shell,
                title = "~/repos/runner",
                cwd = "/repos/runner",
                status = SessionStatus(status = Status.Idle, unread = false),
            ),
            "s-shell-stopped" to Session(
                kind = SessionKind.Shell,
                title = "~/Downloads",
                cwd = "/Downloads",
                status = SessionStatus(status = Status.Stopped, unread = false),
            ),
            "s-quill" to Session(
                kind = SessionKind.Chat,
                title = "EPUB import crash",
                runtime = "codex",
                status = SessionStatus(status = Status.Working, unread = true),
            ),
            "s-m1-coder" to Session(
                kind = SessionKind.Agent,
                title = "coder",
                roleHandle = "coder",
                status = SessionStatus(status = Status.NeedsYou, unread = true),
            ),
            "s-m2-coder" to Session(
                kind = SessionKind.Agent,
                title = "coder",
                roleHandle = "coder",
                status = SessionStatus(status = Status.Working, unread = false),
            ),
        )
        val tabs = listOf(
            Tab("t-pin", null, "Release coordinator", pinned = true, panes = Pane.Leaf("s-pin"), shells = emptyList()),
            Tab("t-frontman", "p-runner", "Frontman", pinned = false, panes = Pane.Leaf("s-frontman"), shells = emptyList()),
            Tab("t-auth", "p-runner", "Auth & relay hardening", pinned = false, panes = Pane.Leaf("s-auth"), shells = emptyList()),
            Tab("t-shell-active", "p-runner", "~/repos/runner", pinned = false, panes = Pane.Leaf("s-shell-active"), shells = emptyList()),
            Tab("t-quill", "p-quill", "EPUB import crash", pinned = false, panes = Pane.Leaf("s-quill"), shells = emptyList()),
            Tab("t-recent-stopped", null, "~/Downloads", pinned = false, panes = Pane.Leaf("s-shell-stopped"), shells = emptyList()),
        )
        val missions = listOf(
            Mission(
                id = "m-search",
                project = "p-runner",
                title = "Search performance",
                crew = "neon trio",
                state = MissionState.Running,
                pinned = false,
                members = listOf(Member("coder", "s-m1-coder", lead = true)),
                asks = listOf(Ask("q1", "coder", "Approve benchmark?")),
                shells = emptyList(),
                linkedChat = LinkedChat("s-frontman", "Frontman", archived = false, reports = true),
                phase = MissionPhase.NeedsYou,
                checkout = Checkout.Git("/repos/runner", "/repos/runner", CheckoutKind.Linked, true, branch = "feat-search-perf"),
            ),
            Mission(
                id = "m-repaint",
                project = "p-runner",
                title = "#1025 Repaint fix",
                crew = "neon trio",
                state = MissionState.Running,
                pinned = false,
                members = listOf(Member("coder", "s-m2-coder", lead = true)),
                asks = emptyList(),
                shells = emptyList(),
                linkedChat = LinkedChat("s-frontman", "Frontman", archived = false, reports = true),
                phase = MissionPhase.Working,
            ),
            Mission(
                id = "m-standalone",
                project = "p-runner",
                title = "Standalone release",
                crew = "release crew",
                state = MissionState.Running,
                pinned = false,
                members = emptyList(),
                asks = emptyList(),
                shells = emptyList(),
                linkedChat = LinkedChat("s-frontman", "Frontman", archived = true, reports = false),
                phase = MissionPhase.Working,
            ),
        )
        val sidebar = listOf(
            SidebarNode(SidebarNodeKind.Project, "p-runner", null, position = 0),
            SidebarNode(SidebarNodeKind.Project, "p-quill", null, position = 1),
            SidebarNode(SidebarNodeKind.Tab, "t-pin", null, position = 0, pinnedPosition = 0),
            SidebarNode(SidebarNodeKind.Tab, "t-frontman", "p-runner", position = 0),
            SidebarNode(SidebarNodeKind.Tab, "t-auth", "p-runner", position = 1),
            SidebarNode(SidebarNodeKind.Mission, "m-standalone", "p-runner", position = 2),
            SidebarNode(SidebarNodeKind.Tab, "t-shell-active", "p-runner", position = 3),
        )
        return Overview(projects = projects, tabs = tabs, missions = missions, sessions = sessions, sidebar = sidebar)
    }

    @Test
    fun projectsProjectionGroupsPinnedProjectsRollupsAndRecents() {
        val proj = SessionsProjector.projectProjects(
            overview = sampleOverview(),
            collapsedProjects = setOf("p-quill"),
        )

        assertEquals(listOf("Release coordinator"), proj.pinned.map { it.title })
        assertEquals(listOf("runner", "quill"), proj.projects.map { it.name })
        assertEquals(listOf("~/Downloads"), proj.recents.map { it.title })

        val runner = proj.projects[0]
        assertEquals(
            listOf("Frontman", "Auth & relay hardening", "Standalone release", "~/repos/runner"),
            runner.items.map { it.title },
        )

        val frontman = runner.items[0] as SessionListItem.TabRow
        assertEquals(2, frontman.linkedMissions.size)
        assertEquals(listOf("Search performance", "#1025 Repaint fix"), frontman.linkedMissions.map { it.title })
        assertNotNull(frontman.rollup)
        assertEquals(2, frontman.rollup!!.count)
        assertEquals(RollupTone.NeedsYou, frontman.rollup!!.tone)

        val auth = runner.items[1] as SessionListItem.TabRow
        assertEquals("feat-auth", auth.branch)
        assertEquals("architect", auth.roleHandle)

        // Archived linkedChat mission stays standalone rather than rolling up under Frontman.
        assertTrue(runner.items[2] is SessionListItem.MissionRow)

        val quill = proj.projects[1]
        assertTrue(quill.collapsed)
        assertEquals(Status.Working, quill.summaryStatus)
    }

    @Test
    fun activeProjectionPreservesPinnedOrderWithoutDuplicatesAndExcludesStopped() {
        val active = SessionsProjector.projectActive(sampleOverview())

        // Pinned tab appears in dedicated pinned group and is NOT duplicated in active or terminals.
        assertEquals(listOf("Release coordinator"), active.pinned.map { it.title })
        assertTrue(active.active.none { it.title == "Release coordinator" })
        assertTrue(active.terminals.none { it.title == "Release coordinator" })

        // Stopped ~/Downloads shell is excluded; live ~/repos/runner shell goes to terminals.
        assertEquals(listOf("~/repos/runner"), active.terminals.map { it.title })
        assertTrue(active.active.none { it.title == "~/Downloads" })
        // Working items sort ahead of idle items.
        assertEquals(Status.Working, active.active.first().status)
    }

    @Test
    fun stoppedFailedMissionAndSplitTabUseTargetedActionState() {
        val sessions = mapOf(
            "s-pane-a-stopped" to Session(
                kind = SessionKind.Chat,
                title = "Pane A",
                status = SessionStatus(status = Status.Stopped, unread = false),
            ),
            "s-pane-b-working" to Session(
                kind = SessionKind.Chat,
                title = "Pane B",
                status = SessionStatus(status = Status.Working, unread = false),
            ),
        )
        val splitTab = Tab(
            id = "t-split",
            project = null,
            name = "Split workspace",
            pinned = false,
            panes = Pane.Split(
                split = com.wycstudios.runner.android.models.companion.SplitDirection.Row,
                sizes = listOf(0.5, 0.5),
                a = Pane.Leaf("s-pane-a-stopped"),
                b = Pane.Leaf("s-pane-b-working"),
            ),
            shells = emptyList(),
        )
        val stoppedFailedMission = Mission(
            id = "m-failed",
            project = null,
            title = "Failed mission",
            crew = "neon trio",
            state = MissionState.Stopped,
            pinned = false,
            members = emptyList(),
            asks = emptyList(),
            shells = emptyList(),
            phase = MissionPhase.Failed,
        )
        val ov = Overview(
            projects = emptyList(),
            tabs = listOf(splitTab),
            missions = listOf(stoppedFailedMission),
            sessions = sessions,
        )

        val proj = SessionsProjector.projectProjects(ov)
        val tabRow = proj.recents.first { it is SessionListItem.TabRow } as SessionListItem.TabRow
        // Split tab reflects worst tab-wide badge visually, and never infers a primary pane for row actions.
        assertEquals(Status.Working, tabRow.status)
        assertEquals(Status.Stopped, tabRow.primarySessionStatus)
        assertTrue(tabRow.isSplit)
        assertEquals(null, tabRow.singleSessionId)
        assertFalse(tabRow.isStoppedForAction)
        assertEquals(
            listOf(SessionRowAction.Rename, SessionRowAction.Pin, SessionRowAction.MoveToProject),
            SessionRowActions.resolveActions(
                item = tabRow,
                overview = ov,
                features = setOf("rename", "pin", "move", "stop", "resume", "archive", "close"),
                online = true,
            ),
        )

        val missionRow = proj.recents.first { it is SessionListItem.MissionRow } as SessionListItem.MissionRow
        // Stopped mission with Failed phase renders Error visually, yet action state is stopped -> Resume.
        assertEquals(Status.Error, missionRow.status)
        assertEquals(false, missionRow.mission.running)
        assertTrue(missionRow.isStoppedForAction)
    }

    @Test
    fun chatSelectionResolverResetsModelAndEffortAcrossRuntimeChanges() {
        val runtimes = listOf(
            com.wycstudios.runner.android.models.companion.CatalogRuntime(
                name = "claude",
                label = "Claude Code",
                available = true,
                nativeFork = true,
                defaultModel = "opus-4.5",
                defaultEffort = "high",
                models = listOf(
                    com.wycstudios.runner.android.models.companion.CatalogOption("opus-4.5", "Opus 4.5", listOf("low", "high")),
                    com.wycstudios.runner.android.models.companion.CatalogOption("haiku", "Haiku", listOf("low")),
                ),
                efforts = listOf(
                    com.wycstudios.runner.android.models.companion.CatalogOption("low", "Low"),
                    com.wycstudios.runner.android.models.companion.CatalogOption("high", "High"),
                ),
                speeds = emptyList(),
            ),
            com.wycstudios.runner.android.models.companion.CatalogRuntime(
                name = "codex",
                label = "Codex",
                available = true,
                nativeFork = false,
                defaultModel = "gpt-5.4",
                defaultEffort = "medium",
                models = listOf(
                    com.wycstudios.runner.android.models.companion.CatalogOption("gpt-5.4", "GPT-5.4", listOf("medium", "xhigh")),
                ),
                efforts = listOf(
                    com.wycstudios.runner.android.models.companion.CatalogOption("medium", "Medium"),
                    com.wycstudios.runner.android.models.companion.CatalogOption("xhigh", "XHigh"),
                ),
                speeds = emptyList(),
            ),
        )

        val claudeState = CreateChatSelectionResolver.applyRuntime(runtimes, "claude", roleId = null)
        assertEquals("opus-4.5", claudeState.model)
        assertEquals("high", claudeState.effort)

        // Switching to a Codex role that omits model/effort resets to Codex defaults instead of keeping Claude's.
        val codexRole = CatalogRole("r-rev", "Reviewer", "reviewer", runtime = "codex", model = null, effort = null)
        val afterRole = CreateChatSelectionResolver.applyRole(runtimes, codexRole, claudeState)
        assertEquals("codex", afterRole.runtime)
        assertEquals("gpt-5.4", afterRole.model)
        assertEquals("medium", afterRole.effort)

        // Switching to a model with narrower supportedEfforts adjusts effort to a supported value.
        val adjustedEffort = CreateChatSelectionResolver.applyModel(runtimes[0], "haiku", currentEffort = "high")
        assertEquals("low", adjustedEffort)
    }

    @Test
    fun searchProjectionMatchesAcrossSessionsMissionsBranchesAndProjects() {
        val ov = sampleOverview()
        val byProject = SessionsProjector.projectSearch(ov, "runner")
        assertTrue(byProject.results.any { it is SearchResultItem.ProjectMatch && it.name == "runner" })
        assertTrue(byProject.results.any { it is SearchResultItem.SessionMatch && it.item.title == "Frontman" })

        val byBranch = SessionsProjector.projectSearch(ov, "feat-search-perf")
        assertEquals(1, byBranch.totalCount)
        assertEquals("Search performance", (byBranch.results.first() as SearchResultItem.SessionMatch).item.title)

        val byRole = SessionsProjector.projectSearch(ov, "architect")
        assertEquals(1, byRole.totalCount)
        assertEquals("Auth & relay hardening", (byRole.results.first() as SearchResultItem.SessionMatch).item.title)
    }

    @Test
    fun crewsAndRolesFilterMatchesNameSlotsAndRuntime() {
        val catalog = Catalog(
            roles = listOf(
                CatalogRole("r1", "Coder", "coder", "claude", "opus-4.5", "high"),
                CatalogRole("r2", "Reviewer", "reviewer", "codex", "gpt-5.4", "high"),
            ),
            runtimes = emptyList(),
            accounts = emptyList(),
            activeAccount = "",
            crews = listOf(
                CatalogCrew("c1", "neon trio", listOf(CatalogSlot("coder", "r1", true), CatalogSlot("reviewer", "r2", false))),
                CatalogCrew("c2", "solo ops", listOf(CatalogSlot("ops", "r3", true))),
            ),
            projects = emptyList(),
            recentFolders = emptyList(),
        )

        assertEquals(listOf("neon trio"), SessionsProjector.projectCrews(catalog, "reviewer").map { it.name })
        assertEquals(listOf("Reviewer"), SessionsProjector.projectRoles(catalog, "codex").map { it.name })
    }

    @Test
    fun sessionAndMissionStubPresentationHandlesStaleCreateAndEndedTransitionsTruthfully() {
        val shellId = "s-zsh-1"
        val liveShell = Session(
            kind = SessionKind.Shell,
            title = "zsh",
            status = SessionStatus(status = Status.Idle, unread = false),
            cwd = "/tmp/work",
        )

        // 1. Stale loaded overview right after creating a shell must stay neutral (not "Session ended").
        val staleAfterCreate = TerminalPresentation.project(
            overviewLoaded = true,
            sessionId = shellId,
            session = null,
            tab = null,
            lastKnownSession = null,
            confirmedAbsent = false,
            refreshFailed = false,
        )
        assertEquals("Loading session…", staleAfterCreate.title)
        assertEquals("loading", staleAfterCreate.statusLabel)
        assertTrue(staleAfterCreate.isLoading)
        assertEquals(false, staleAfterCreate.isEnded)
        assertEquals(false, staleAfterCreate.canToggleRunning)

        // 2. Created shell appears in the refreshed overview.
        val livePres = TerminalPresentation.project(
            overviewLoaded = true,
            sessionId = shellId,
            session = liveShell,
            tab = null,
            lastKnownSession = liveShell,
        )
        assertEquals("zsh", livePres.title)
        assertEquals("shell", livePres.kindLabel)
        assertEquals("idle", livePres.statusLabel)
        assertEquals(false, livePres.isEnded)
        assertEquals(false, livePres.isLoading)
        assertTrue(livePres.canToggleRunning)

        // 3. When a previously live shell disappears after Stop, retain known metadata and render ended.
        val endedWithCache = TerminalPresentation.project(
            overviewLoaded = true,
            sessionId = shellId,
            session = null,
            tab = null,
            lastKnownSession = liveShell,
        )
        assertEquals("zsh", endedWithCache.title)
        assertEquals("shell", endedWithCache.kindLabel)
        assertEquals(Status.Stopped, endedWithCache.status)
        assertEquals("ended", endedWithCache.statusLabel)
        assertTrue(endedWithCache.isEnded)
        assertEquals(false, endedWithCache.canToggleRunning)

        // 4. Cold unseen ID confirmed absent after destination refresh renders ended without raw ID / unknown / idle.
        val endedCold = TerminalPresentation.project(
            overviewLoaded = true,
            sessionId = "s-ended-cold-1",
            session = null,
            tab = null,
            lastKnownSession = null,
            confirmedAbsent = true,
        )
        assertEquals("Ended session", endedCold.title)
        assertEquals(null, endedCold.kindLabel)
        assertEquals(Status.Stopped, endedCold.status)
        assertEquals("ended", endedCold.statusLabel)
        assertTrue(endedCold.isEnded)
        assertEquals(false, endedCold.canToggleRunning)

        // 5. Cold unseen ID when destination refresh fails stays neutral (does not falsely declare ended).
        val refreshErr = TerminalPresentation.project(
            overviewLoaded = true,
            sessionId = "s-offline-1",
            session = null,
            tab = null,
            lastKnownSession = null,
            confirmedAbsent = false,
            refreshFailed = true,
        )
        assertEquals("Session unavailable", refreshErr.title)
        assertEquals("unavailable", refreshErr.statusLabel)
        assertEquals(false, refreshErr.isEnded)
        assertEquals(false, refreshErr.isLoading)
        assertEquals(false, refreshErr.canToggleRunning)

        // 6. Stopped agent chat that stays in overview remains resumable.
        val stoppedChat = Session(
            kind = SessionKind.Chat,
            title = "Frontman",
            status = SessionStatus(status = Status.Stopped, unread = false),
        )
        val stoppedChatPres = TerminalPresentation.project(
            overviewLoaded = true,
            sessionId = "s-chat-1",
            session = stoppedChat,
            tab = null,
        )
        assertEquals(false, stoppedChatPres.isEnded)
        assertTrue(stoppedChatPres.isStopped)
        assertTrue(stoppedChatPres.canToggleRunning)

        // 7. Mission presentation: stale overview after create stays neutral; confirmed absence or failed refresh behaves truthfully.
        val missionStaleCreate = MissionPresentation.project(
            overviewLoaded = true,
            missionId = "m-new-1",
            mission = null,
            lastKnownMission = null,
            confirmedAbsent = false,
        )
        assertEquals("Loading mission…", missionStaleCreate.title)
        assertEquals("loading", missionStaleCreate.stateLabel)
        assertTrue(missionStaleCreate.isLoading)
        assertEquals(false, missionStaleCreate.isEnded)
        assertEquals(false, missionStaleCreate.canToggleRunning)

        val missionRefreshErr = MissionPresentation.project(
            overviewLoaded = true,
            missionId = "m-offline-1",
            mission = null,
            lastKnownMission = null,
            confirmedAbsent = false,
            refreshFailed = true,
        )
        assertEquals("Mission unavailable", missionRefreshErr.title)
        assertEquals("unavailable", missionRefreshErr.stateLabel)
        assertEquals(false, missionRefreshErr.isEnded)

        val removedMission = MissionPresentation.project(
            overviewLoaded = true,
            missionId = "m-gone-1",
            mission = null,
            lastKnownMission = null,
            confirmedAbsent = true,
        )
        assertEquals("Ended mission", removedMission.title)
        assertEquals("ended", removedMission.stateLabel)
        assertTrue(removedMission.isEnded)
        assertEquals(false, removedMission.canToggleRunning)
    }

    @Test
    fun hostSwitcherOrderIsDeterministicAndStableAcrossActiveAndOnlineChanges() {
        val alphaLow = Computer(id = "fp-b", fingerprint = "fp-b", name = "alpha", paired = true, online = false)
        val alphaHigh = Computer(id = "fp-a", fingerprint = "fp-a", name = "Alpha", paired = true, online = true)
        val studio = Computer(id = "fp-s", fingerprint = "fp-s", name = "Mac Studio", paired = true, online = true)
        val work = Computer(id = "fp-w", fingerprint = "fp-w", name = "Workstation", paired = true, online = false)
        val unpaired = Computer(id = "fp-u", fingerprint = "fp-u", name = "Aardvark", paired = false, online = true)

        val initial = stablePairedHostOrder(listOf(work, unpaired, alphaLow, studio, alphaHigh))
        assertEquals(listOf("fp-a", "fp-b", "fp-s", "fp-w"), initial.map { it.fingerprint })

        // Flipping online status and list input order never shifts row positions.
        val afterProbes = stablePairedHostOrder(
            listOf(
                studio.copy(online = false),
                work.copy(online = true),
                alphaLow.copy(online = true),
                alphaHigh.copy(online = false),
            ),
        )
        assertEquals(listOf("fp-a", "fp-b", "fp-s", "fp-w"), afterProbes.map { it.fingerprint })
    }

    @Test
    fun reconnectingBannerIsReservedForAlreadyLoadedViewsWhileErrorBannersStayIntact() {
        val comp = Computer(
            id = "fp-1",
            fingerprint = "fp-1",
            name = "Mac Studio",
            paired = true,
            availableRoutes = listOf(RouteKind.Lan),
        )
        val emptyOverview = Overview(emptyList(), emptyList(), emptyList(), emptyMap())
        val emptyCatalog = Catalog(emptyList(), emptyList(), emptyList(), "", emptyList(), emptyList(), emptyList())

        assertFalse(hasLoadedViewContent(SessionsView.Projects, overview = null, catalog = emptyCatalog))
        assertTrue(hasLoadedViewContent(SessionsView.Projects, overview = emptyOverview, catalog = null))
        assertFalse(hasLoadedViewContent(SessionsView.Crews, overview = emptyOverview, catalog = null))
        assertTrue(hasLoadedViewContent(SessionsView.Roles, overview = null, catalog = emptyCatalog))

        // Connecting without loaded view content during explicit switch/open shows no banner (skeleton / team loader handles it).
        assertEquals(
            ConnectionBannerKind.None,
            classifyConnectionBanner(
                computer = comp,
                state = HostConnectionState.Connecting,
                overviewUnavailable = false,
                hasLoadedContent = false,
                isLoadingSessions = true,
                hideLanPermissionError = false,
            ),
        )
        assertFalse(
            shouldShowConnectionBanner(
                computer = comp,
                state = HostConnectionState.Connecting,
                overviewUnavailable = false,
                hasLoadedContent = false,
                isLoadingSessions = true,
                hideLanPermissionError = false,
            ),
        )
        // Silent background auto-retry on a failed-first-dial offline host (Connecting + no content + loading=false)
        // keeps Retry and Edit routes available instead of rendering a blank screen.
        assertEquals(
            ConnectionBannerKind.Offline,
            classifyConnectionBanner(
                computer = comp,
                state = HostConnectionState.Connecting,
                overviewUnavailable = false,
                hasLoadedContent = false,
                isLoadingSessions = false,
                hideLanPermissionError = false,
            ),
        )
        // Connecting with already-loaded view content shows Reconnecting banner.
        assertEquals(
            ConnectionBannerKind.Reconnecting,
            classifyConnectionBanner(
                computer = comp,
                state = HostConnectionState.Connecting,
                overviewUnavailable = false,
                hasLoadedContent = true,
                isLoadingSessions = false,
                hideLanPermissionError = false,
            ),
        )
        // Explicit failure / action banners remain visible even before content loads.
        for (state in listOf(
            HostConnectionState.Revoked(),
            HostConnectionState.RelaySignedOut(),
            HostConnectionState.RouteDisabled(RouteKind.Lan),
            HostConnectionState.Error("Unreachable"),
            HostConnectionState.Disconnected,
        )) {
            assertTrue(
                "Expected banner for $state",
                shouldShowConnectionBanner(
                    computer = comp,
                    state = state,
                    overviewUnavailable = false,
                    hasLoadedContent = false,
                    isLoadingSessions = false,
                    hideLanPermissionError = false,
                ),
            )
        }
        assertTrue(
            shouldShowConnectionBanner(
                computer = comp.copy(routeOverride = ComputerRoutePolicy(turnedOff = true)),
                state = HostConnectionState.Disconnected,
                overviewUnavailable = false,
                hasLoadedContent = false,
                isLoadingSessions = false,
                hideLanPermissionError = false,
            ),
        )
        // Saved-host cold start before openHostFp initializes uses sessionsLoadingFallback so there is no false Offline frame.
        assertTrue(
            computeSessionsLoading(
                activeComputer = comp,
                openHostFingerprint = null,
                sessionsLoadingFallback = true,
                storeLoadingOverview = false,
                overview = null,
            ),
        )
        assertFalse(
            computeSessionsLoading(
                activeComputer = comp,
                openHostFingerprint = comp.fingerprint,
                sessionsLoadingFallback = true,
                storeLoadingOverview = false,
                overview = null,
            ),
        )
        assertTrue(
            computeSessionsLoading(
                activeComputer = comp,
                openHostFingerprint = comp.fingerprint,
                sessionsLoadingFallback = false,
                storeLoadingOverview = true,
                overview = null,
            ),
        )
        // Direct timeout errors map to the localized resource string rather than an English literal.
        assertEquals(
            "超时",
            resolveConnectionErrorMessage(
                state = HostConnectionState.Error("Connection timed out.", directFailureKind = DirectProbeFailureKind.TimedOut),
                timedOutLabel = "超时",
            ),
        )
        assertEquals(
            "Connection refused",
            resolveConnectionErrorMessage(
                state = HostConnectionState.Error("Connection refused", directFailureKind = DirectProbeFailureKind.ConnectionRefused),
                timedOutLabel = "超时",
            ),
        )
    }

    @Test
    fun crashedSessionsKeepErrorVisibleOfferResumeAndHandleActiveProjectsUnreadPinnedAndNonResumable() {
        val projects = listOf(Project("p-main", "runner"))
        val sessions = mapOf(
            "s-err-open" to Session(
                kind = SessionKind.Chat,
                title = "Crashed open",
                status = SessionStatus(status = Status.Error, unread = false, errorAcknowledged = false),
                resumable = true,
            ),
            "s-err-ack" to Session(
                kind = SessionKind.Chat,
                title = "Crashed acknowledged",
                status = SessionStatus(status = Status.Error, unread = false, errorAcknowledged = true),
                resumable = true,
            ),
            "s-err-ack-unread" to Session(
                kind = SessionKind.Chat,
                title = "Crashed ack unread",
                status = SessionStatus(status = Status.Error, unread = true, errorAcknowledged = true),
                resumable = true,
            ),
            "s-err-pinned" to Session(
                kind = SessionKind.Chat,
                title = "Crashed pinned",
                status = SessionStatus(status = Status.Error, unread = false, errorAcknowledged = true),
                resumable = true,
            ),
            "s-err-nonresumable" to Session(
                kind = SessionKind.Chat,
                title = "Crashed non-resumable",
                status = SessionStatus(status = Status.Error, unread = false, errorAcknowledged = false),
                resumable = false,
            ),
            "s-shell-stopped" to Session(
                kind = SessionKind.Shell,
                title = "Ended shell",
                status = SessionStatus(status = Status.Stopped, unread = false),
            ),
            "s-shell-err-open" to Session(
                kind = SessionKind.Shell,
                title = "Crashed shell open",
                status = SessionStatus(status = Status.Error, unread = false, errorAcknowledged = false),
            ),
            "s-shell-err-ack" to Session(
                kind = SessionKind.Shell,
                title = "Crashed shell ack",
                status = SessionStatus(status = Status.Error, unread = false, errorAcknowledged = true),
            ),
            "s-split-err" to Session(
                kind = SessionKind.Chat,
                title = "Split crashed pane",
                status = SessionStatus(status = Status.Error, unread = false, errorAcknowledged = true),
                resumable = true,
            ),
            "s-split-live" to Session(
                kind = SessionKind.Chat,
                title = "Split live pane",
                status = SessionStatus(status = Status.Idle, unread = false),
                resumable = true,
            ),
            "s-mission-crashed" to Session(
                kind = SessionKind.Agent,
                title = "coder",
                status = SessionStatus(status = Status.Error, unread = false, errorAcknowledged = false),
                resumable = true,
            ),
            "s-mission-ack" to Session(
                kind = SessionKind.Agent,
                title = "coder",
                status = SessionStatus(status = Status.Error, unread = false, errorAcknowledged = true),
                resumable = true,
            ),
        )
        val tabs = listOf(
            Tab("t-err-open", "p-main", "Crashed open", pinned = false, panes = Pane.Leaf("s-err-open"), shells = emptyList()),
            Tab("t-err-ack", "p-main", "Crashed acknowledged", pinned = false, panes = Pane.Leaf("s-err-ack"), shells = emptyList()),
            Tab("t-err-ack-unread", "p-main", "Crashed ack unread", pinned = false, panes = Pane.Leaf("s-err-ack-unread"), shells = emptyList()),
            Tab("t-err-pinned", "p-main", "Crashed pinned", pinned = true, panes = Pane.Leaf("s-err-pinned"), shells = emptyList()),
            Tab("t-err-nonres", "p-main", "Crashed non-resumable", pinned = false, panes = Pane.Leaf("s-err-nonresumable"), shells = emptyList()),
            Tab("t-shell-stopped", "p-main", "Ended shell", pinned = false, panes = Pane.Leaf("s-shell-stopped"), shells = emptyList()),
            Tab("t-shell-err-open", "p-main", "Crashed shell open", pinned = false, panes = Pane.Leaf("s-shell-err-open"), shells = emptyList()),
            Tab("t-shell-err-ack", "p-main", "Crashed shell ack", pinned = false, panes = Pane.Leaf("s-shell-err-ack"), shells = emptyList()),
            Tab(
                "t-split",
                "p-main",
                "Split mixed",
                pinned = false,
                panes = Pane.Split(
                    com.wycstudios.runner.android.models.companion.SplitDirection.Row,
                    listOf(0.5, 0.5),
                    Pane.Leaf("s-split-err"),
                    Pane.Leaf("s-split-live"),
                ),
                shells = emptyList(),
            ),
        )
        val missions = listOf(
            Mission(
                id = "m-all-crashed",
                project = "p-main",
                title = "All crashed mission",
                crew = "neon trio",
                state = MissionState.Running,
                pinned = false,
                members = listOf(Member("coder", "s-mission-crashed", lead = true)),
                asks = emptyList(),
                shells = emptyList(),
                phase = MissionPhase.Ended,
            ),
            Mission(
                id = "m-all-crashed-ack",
                project = "p-main",
                title = "All crashed ack mission",
                crew = "neon trio",
                state = MissionState.Running,
                pinned = false,
                members = listOf(Member("coder", "s-mission-ack", lead = true)),
                asks = emptyList(),
                shells = emptyList(),
                phase = MissionPhase.Ended,
            ),
        )
        val ov = Overview(projects = projects, tabs = tabs, missions = missions, sessions = sessions)

        val proj = SessionsProjector.projectProjects(ov)
        val allProjectItems = proj.pinned + proj.projects.single().items
        val byKey = allProjectItems.associateBy { it.key }

        // Unacknowledged and acknowledged resumable crashed chats preserve Error status and offer Resume (never Stop).
        val errOpen = byKey["tab:t-err-open"] as SessionListItem.TabRow
        assertEquals(Status.Error, errOpen.status)
        assertTrue(errOpen.isStoppedForAction)
        assertTrue(errOpen.canStopOrResume)

        val errAck = byKey["tab:t-err-ack"] as SessionListItem.TabRow
        assertEquals(Status.Error, errAck.status)
        assertTrue(errAck.isStoppedForAction)
        assertTrue(errAck.canStopOrResume)

        // Non-resumable crashed chat keeps Error visible and hides Stop/Resume.
        val errNonRes = byKey["tab:t-err-nonres"] as SessionListItem.TabRow
        assertEquals(Status.Error, errNonRes.status)
        assertTrue(errNonRes.isStoppedForAction)
        assertFalse(errNonRes.canStopOrResume)

        val allFeatures = setOf("rename", "pin", "move", "stop", "resume", "archive", "close", "stopMission", "resumeMission")

        // Ended and crashed shells hide Stop/Resume and offer only tab actions + Close terminal.
        for (shellKey in listOf("tab:t-shell-stopped", "tab:t-shell-err-open", "tab:t-shell-err-ack")) {
            val shellRow = byKey[shellKey] as SessionListItem.TabRow
            assertFalse(shellRow.canStopOrResume)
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

        // Split tab with acknowledged Error pane and live Idle sibling keeps Error badge visually and stays tab-only (never acquires primary-session actions).
        val splitRow = byKey["tab:t-split"] as SessionListItem.TabRow
        assertEquals(Status.Error, splitRow.status)
        assertEquals(Status.Error, splitRow.primarySessionStatus)
        assertTrue(splitRow.isSplit)
        assertNull(splitRow.singleSessionId)
        assertFalse(splitRow.isStoppedForAction)
        assertFalse(splitRow.canStopOrResume)
        assertEquals(
            listOf(SessionRowAction.Rename, SessionRowAction.Pin, SessionRowAction.MoveToProject),
            SessionRowActions.resolveActions(splitRow, ov, allFeatures, online = true),
        )

        // All-crashed mission with phase=Ended keeps Error visible and treats mission as stopped (Resume mission).
        val crashedMission = byKey["mission:m-all-crashed"] as SessionListItem.MissionRow
        assertEquals(Status.Error, crashedMission.status)
        assertFalse(crashedMission.mission.running)
        assertTrue(crashedMission.isStoppedForAction)
        assertTrue(crashedMission.canStopOrResume)

        // Active projection checks:
        val active = SessionsProjector.projectActive(ov)
        assertEquals(listOf("tab:t-err-pinned"), active.pinned.map { it.key })

        val activeKeys = active.active.map { it.key }.toSet()
        // Open error, unread ack'd error, split tab with live sibling, and open-error mission stay visible in Active.
        assertTrue("tab:t-err-open" in activeKeys)
        assertTrue("tab:t-err-ack-unread" in activeKeys)
        assertTrue("tab:t-err-nonres" in activeKeys)
        assertTrue("tab:t-split" in activeKeys)
        assertTrue("mission:m-all-crashed" in activeKeys)
        // Acknowledged read unpinned errors are NOT treated as running in Active (preserved in Projects).
        assertFalse("tab:t-err-ack" in activeKeys)
        assertFalse("mission:m-all-crashed-ack" in activeKeys)
        // Pinned item is not duplicated in Active.
        assertFalse("tab:t-err-pinned" in activeKeys)

        // Terminals in Active include unacknowledged crashed shell, but exclude stopped and acknowledged crashed shells.
        assertEquals(listOf("tab:t-shell-err-open"), active.terminals.map { it.key })
    }

    @Test
    fun integratedRowActionSheetDismissesAndRejectsOnActionOrIdentityOrHostChange() {
        val hostA = "host-a"
        val hostB = "host-b"
        val allFeatures = setOf("rename", "pin", "move", "stop", "resume", "archive", "close", "stopMission", "resumeMission")
        val projects = listOf(Project("p-main", "runner"))
        val liveA = Session(
            kind = SessionKind.Chat,
            title = "Chat A",
            status = SessionStatus(status = Status.Working, unread = false),
            resumable = true,
        )
        val liveB = Session(
            kind = SessionKind.Chat,
            title = "Chat B",
            status = SessionStatus(status = Status.Idle, unread = false),
            resumable = true,
        )
        val liveMissionAgent = Session(
            kind = SessionKind.Agent,
            title = "coder",
            status = SessionStatus(status = Status.Working, unread = false),
            resumable = true,
        )
        val tabSingle = Tab("t1", "p-main", "Chat A", pinned = false, panes = Pane.Leaf("sA"), shells = emptyList())
        val tabSplitAB = Tab(
            "t-split",
            "p-main",
            "Split",
            pinned = false,
            panes = Pane.Split(
                com.wycstudios.runner.android.models.companion.SplitDirection.Row,
                listOf(0.5, 0.5),
                Pane.Leaf("sA"),
                Pane.Leaf("sB"),
            ),
            shells = emptyList(),
        )
        val tabFiles = Tab(
            "t-files",
            "p-main",
            "Files tab",
            pinned = false,
            panes = Pane.Leaf("sA"),
            shells = emptyList(),
            hasLocalFiles = true,
        )
        val mission = Mission(
            id = "m1",
            project = "p-main",
            title = "Fix #36",
            crew = "neon trio",
            state = MissionState.Running,
            pinned = false,
            members = listOf(Member("coder", "s-agent", lead = true)),
            asks = emptyList(),
            shells = emptyList(),
            phase = MissionPhase.Working,
        )
        val liveOverview = Overview(
            projects = projects,
            tabs = listOf(tabSingle, tabSplitAB, tabFiles),
            missions = listOf(mission),
            sessions = mapOf("sA" to liveA, "sB" to liveB, "s-agent" to liveMissionAgent),
        )

        // 1. Live single chat starts stoppable on original host/tab/session/action.
        val liveRow = SessionRowActions.resolveLiveItem("tab:t1", liveOverview) as SessionListItem.TabRow
        val livePin = SessionRowActions.pinTarget(hostA, liveRow)
        assertEquals("sA", livePin.expectedSingleSessionId)
        assertEquals(SessionRowAction.Stop, livePin.expectedRunAction)
        assertNotNull(SessionRowActions.resolvePinnedItem(livePin, hostA, liveOverview))
        assertEquals(
            ValidatedWireAction.StopSession("sA"),
            SessionRowActions.validateDirectAction(livePin, SessionRowAction.Stop, hostA, liveOverview, allFeatures, online = true),
        )

        // 2. Exit while sheet is open (Stop -> Resume): sheet dismisses and stale Stop tap is rejected; reopening offers Resume.
        val crashedOverview = liveOverview.copy(
            sessions = liveOverview.sessions + (
                "sA" to liveA.copy(status = SessionStatus(status = Status.Error, unread = false))
            ),
        )
        assertNull(SessionRowActions.resolvePinnedItem(livePin, hostA, crashedOverview))
        assertNull(
            SessionRowActions.validateDirectAction(livePin, SessionRowAction.Stop, hostA, crashedOverview, allFeatures, online = true),
        )
        val reopenedCrashedRow = SessionRowActions.resolveLiveItem("tab:t1", crashedOverview) as SessionListItem.TabRow
        val crashedPin = SessionRowActions.pinTarget(hostA, reopenedCrashedRow)
        assertEquals(SessionRowAction.Resume, crashedPin.expectedRunAction)
        assertEquals(
            ValidatedWireAction.ResumeSession("sA"),
            SessionRowActions.validateDirectAction(crashedPin, SessionRowAction.Resume, hostA, crashedOverview, allFeatures, online = true),
        )

        // 3. External resume while crashed sheet is open (Resume -> Stop): dismisses and rejects stale Resume tap.
        assertNull(SessionRowActions.resolvePinnedItem(crashedPin, hostA, liveOverview))
        assertNull(
            SessionRowActions.validateDirectAction(crashedPin, SessionRowAction.Resume, hostA, liveOverview, allFeatures, online = true),
        )

        // 4. Split and Files tabs stay tab-only even after pane crashes (never acquire Stop, Resume, ArchiveChat, or CloseTerminal).
        val bothCrashedOverview = liveOverview.copy(
            sessions = liveOverview.sessions + mapOf(
                "sA" to liveA.copy(status = SessionStatus(status = Status.Error, unread = false)),
                "sB" to liveB.copy(status = SessionStatus(status = Status.Error, unread = false)),
            ),
        )
        for (tabKey in listOf("tab:t-split", "tab:t-files")) {
            val row = SessionRowActions.resolveLiveItem(tabKey, bothCrashedOverview) as SessionListItem.TabRow
            assertTrue(row.isSplit)
            assertNull(row.singleSessionId)
            assertEquals(
                listOf(SessionRowAction.Rename, SessionRowAction.Pin, SessionRowAction.MoveToProject),
                SessionRowActions.resolveActions(row, bothCrashedOverview, allFeatures, online = true),
            )
            val pin = SessionRowActions.pinTarget(hostA, row)
            assertNull(
                SessionRowActions.validateDirectAction(pin, SessionRowAction.Resume, hostA, bothCrashedOverview, allFeatures, online = true),
            )
            assertNull(
                SessionRowActions.buildConfirmation(row, SessionRowAction.ArchiveChat, hostA, "Host A", bothCrashedOverview, allFeatures, online = true),
            )
        }

        // 5. Persisted NotRunning vs NotFound overrides stale Working overview in Sessions actions & dismissal.
        val notRunningMap = mapOf("sA" to TerminalUnavailableKind.NotRunning)
        assertNull(SessionRowActions.resolvePinnedItem(livePin, hostA, liveOverview, notRunningMap))
        assertNull(
            SessionRowActions.validateDirectAction(
                livePin,
                SessionRowAction.Stop,
                hostA,
                liveOverview,
                allFeatures,
                online = true,
                unavailableSessions = notRunningMap,
            ),
        )
        val reopenedNotRunningRow = SessionRowActions.resolveLiveItem("tab:t1", liveOverview, notRunningMap) as SessionListItem.TabRow
        assertEquals(Status.Error, reopenedNotRunningRow.status)
        assertEquals(
            ValidatedWireAction.ResumeSession("sA"),
            SessionRowActions.validateDirectAction(
                SessionRowActions.pinTarget(hostA, reopenedNotRunningRow),
                SessionRowAction.Resume,
                hostA,
                liveOverview,
                allFeatures,
                online = true,
                unavailableSessions = notRunningMap,
            ),
        )

        val notFoundMap = mapOf("sA" to TerminalUnavailableKind.NotFound)
        val notFoundRow = SessionRowActions.resolveLiveItem("tab:t1", liveOverview, notFoundMap) as SessionListItem.TabRow
        assertFalse(notFoundRow.canStopOrResume)
        assertEquals(
            listOf(SessionRowAction.Rename, SessionRowAction.Pin, SessionRowAction.MoveToProject),
            SessionRowActions.resolveActions(notFoundRow, liveOverview, allFeatures, online = true, unavailableSessions = notFoundMap),
        )
        assertNull(
            SessionRowActions.validateDirectAction(
                SessionRowActions.pinTarget(hostA, notFoundRow),
                SessionRowAction.Resume,
                hostA,
                liveOverview,
                allFeatures,
                online = true,
                unavailableSessions = notFoundMap,
            ),
        )

        // 6. Non-resumable crash (Stop -> None), host switch (hostA -> hostB), session swap, and tab removal all dismiss and reject dispatch.
        val nonResCrashed = crashedOverview.copy(
            sessions = crashedOverview.sessions + (
                "sA" to liveA.copy(status = SessionStatus(status = Status.Error, unread = false), resumable = false)
            ),
        )
        assertNull(SessionRowActions.resolvePinnedItem(livePin, hostA, nonResCrashed))
        assertNull(SessionRowActions.resolvePinnedItem(livePin, hostB, liveOverview))
        assertNull(
            SessionRowActions.validateDirectAction(livePin, SessionRowAction.Stop, hostB, liveOverview, allFeatures, online = true),
        )
        val swappedSessionOverview = liveOverview.copy(
            tabs = liveOverview.tabs.map { if (it.id == "t1") it.copy(panes = Pane.Leaf("sB")) else it },
        )
        assertNull(SessionRowActions.resolvePinnedItem(livePin, hostA, swappedSessionOverview))
        assertNull(
            SessionRowActions.validateDirectAction(livePin, SessionRowAction.Stop, hostA, swappedSessionOverview, allFeatures, online = true),
        )
        val removedTabOverview = liveOverview.copy(tabs = listOf(tabSplitAB, tabFiles))
        assertNull(SessionRowActions.resolvePinnedItem(livePin, hostA, removedTabOverview))

        // 7. Mission row live -> all members NotRunning dismisses original Stop sheet; reopened offers ResumeMission.
        val liveMissionRow = SessionRowActions.resolveLiveItem("mission:m1", liveOverview) as SessionListItem.MissionRow
        val liveMissionPin = SessionRowActions.pinTarget(hostA, liveMissionRow)
        val missionUnavailable = mapOf("s-agent" to TerminalUnavailableKind.NotRunning)
        assertNull(SessionRowActions.resolvePinnedItem(liveMissionPin, hostA, liveOverview, missionUnavailable))
        assertNull(
            SessionRowActions.validateDirectAction(
                liveMissionPin,
                SessionRowAction.Stop,
                hostA,
                liveOverview,
                allFeatures,
                online = true,
                unavailableSessions = missionUnavailable,
            ),
        )
        val reopenedMissionRow = SessionRowActions.resolveLiveItem("mission:m1", liveOverview, missionUnavailable) as SessionListItem.MissionRow
        assertEquals(
            ValidatedWireAction.ResumeMission("m1"),
            SessionRowActions.validateDirectAction(
                SessionRowActions.pinTarget(hostA, reopenedMissionRow),
                SessionRowAction.Resume,
                hostA,
                liveOverview,
                allFeatures,
                online = true,
                unavailableSessions = missionUnavailable,
            ),
        )
    }
}
