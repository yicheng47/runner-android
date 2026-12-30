package com.wycstudios.runner.android.terminal

import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.companion.*
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.ui.navigation.AppRouter
import com.wycstudios.runner.android.ui.navigation.Destination
import com.wycstudios.runner.android.ui.terminal.*
import org.junit.Assert.*
import org.junit.Test

class TerminalPresentationTest {
    @Test
    fun reconnectOnlyAfterTransportLoss() {
        val healthy = HostConnectionState.Connected(RouteKind.Lan, Welcome(1, "Host", "1", "macos"))
        assertFalse(healthy.canReconnectTerminal())
        assertFalse(HostConnectionState.Connecting.canReconnectTerminal())
        assertFalse(HostConnectionState.Paused(ClosingReason.Paused).canReconnectTerminal())
        assertFalse(HostConnectionState.Revoked().canReconnectTerminal())
        assertTrue(HostConnectionState.Disconnected.canReconnectTerminal())
        assertTrue(HostConnectionState.Error("Connection aborted").canReconnectTerminal())
    }

    @Test
    fun resolvingTabAfterLaunchKeepsTheSameTerminalDuringRecreation() {
        val opened = Destination.Terminal("host", "shell")
        val resolved = opened.copy(tabId = "tab")
        assertTrue(opened.isSameSession(resolved))
        assertFalse(opened.isSameSession(resolved.copy(hostFingerprint = "another")))
        assertFalse(opened.isSameSession(resolved.copy(sessionId = "another")))
        assertFalse(opened.isSameSession(Destination.Sessions))
    }

    @Test
    fun switchingPanesReplacesTopAndAddingAShellPreservesTheOtherBranch() {
        val router = AppRouter(hasPairedComputers = true, hasSkippedOnboarding = false)
        val first = Destination.Terminal("host", "agent", "tab")
        router.navigate(first)
        val tree = Pane.Split(SplitDirection.Column, listOf(30.0, 70.0), Pane.Leaf("agent"), Pane.Leaf("shell"))
        val second = first.copy(sessionId = tree.sessionIds()[1])
        router.replaceTop(second)
        assertEquals(second, router.state.value.current)
        val changed = tree.splitWith(second.sessionId, "new") as ActionPane.Split
        assertEquals(tree.sizes, changed.sizes)
        assertEquals("agent", (changed.a as ActionPane.Leaf).session)
        val split = changed.b as ActionPane.Split
        assertEquals("shell", (split.a as ActionPane.Leaf).session)
        assertEquals("new", (split.b as ActionPane.Leaf).session)
        router.popBack()
        assertEquals(Destination.Sessions, router.state.value.current)
    }

    @Test
    fun onlyStoppedConversationsOfferResume() {
        fun project(kind: SessionKind, status: Status, resumable: Boolean? = null) = TerminalPresentation.project(
            true,
            "id",
            Session(kind, "Title", status = SessionStatus(status = status, unread = false), resumable = resumable),
            null,
        )
        assertNull(project(SessionKind.Shell, Status.Idle).overlay(null))
        assertEquals(TerminalOverlay.Ended, project(SessionKind.Shell, Status.Idle).overlay(ClosedReason.Exited))
        assertEquals(TerminalOverlay.Ended, project(SessionKind.Shell, Status.Stopped).overlay(null))
        assertEquals(TerminalOverlay.Ended, project(SessionKind.Shell, Status.Error).overlay(null))
        assertEquals(TerminalOverlay.Stopped, project(SessionKind.Chat, Status.Stopped).overlay(null))
        assertEquals(TerminalOverlay.Stopped, project(SessionKind.Agent, Status.Working).overlay(ClosedReason.Stopped))
        assertEquals(TerminalOverlay.Ended, project(SessionKind.Chat, Status.Stopped).overlay(ClosedReason.Archived))
    }

    @Test
    fun freshOverviewErrorConversationsKeepErrorVisibleAndRespectResumability() {
        fun project(kind: SessionKind, status: Status, resumable: Boolean?) = TerminalPresentation.project(
            overviewLoaded = true,
            sessionId = "s-1",
            session = Session(
                kind = kind,
                title = "Conversation",
                status = SessionStatus(status = status, unread = false),
                resumable = resumable,
            ),
            tab = null,
        )

        // Fresh overview with crashed resumable chat or mission agent (no prior ClosedReason):
        // error stays visible, overlay offers Resume, overflow menu offers Resume (never Stop),
        // and error banner offers Dismiss (never RetryAttach).
        for (kind in listOf(SessionKind.Chat, SessionKind.Agent)) {
            val crashed = project(kind, Status.Error, resumable = true)
            assertEquals(Status.Error, crashed.status)
            assertEquals("error", crashed.statusLabel)
            assertFalse(crashed.isStopped)
            assertTrue(crashed.hasNoLiveTerminal)
            assertTrue(crashed.canResume)
            assertTrue(crashed.canToggleRunning)
            val overlay = crashed.overlay(null)
            assertEquals(TerminalOverlay.Stopped, overlay)
            assertEquals(TerminalRunAction.Resume, crashed.runAction(overlay, sessionPresent = true))
            assertEquals(
                TerminalBannerAction.Dismiss,
                crashed.bannerAction(overlay, sessionPresent = true, attached = false),
            )
        }

        // Non-resumable crashed or stopped conversation must not offer Stop or Resume.
        for (status in listOf(Status.Error, Status.Stopped)) {
            val nonResumable = project(SessionKind.Chat, status, resumable = false)
            assertEquals(status, nonResumable.status)
            assertTrue(nonResumable.hasNoLiveTerminal)
            assertFalse(nonResumable.canResume)
            assertFalse(nonResumable.canToggleRunning)
            val overlay = nonResumable.overlay(null)
            assertEquals(TerminalOverlay.Ended, overlay)
            assertEquals(TerminalRunAction.None, nonResumable.runAction(overlay, sessionPresent = true))
            assertEquals(
                TerminalBannerAction.Dismiss,
                nonResumable.bannerAction(overlay, sessionPresent = true, attached = false),
            )
        }

        // Stale live overview with local Exited reason (notRunning + failed refresh):
        // resumable chat offers Resume; non-resumable chat and shell show Ended without Resume or RetryAttach.
        val staleLiveResumable = project(SessionKind.Chat, Status.Working, resumable = true)
        val staleResumableOverlay = staleLiveResumable.overlay(ClosedReason.Exited)
        assertEquals(TerminalOverlay.Stopped, staleResumableOverlay)
        assertEquals(TerminalRunAction.Resume, staleLiveResumable.runAction(staleResumableOverlay, sessionPresent = true))
        assertEquals(
            TerminalBannerAction.Dismiss,
            staleLiveResumable.bannerAction(staleResumableOverlay, sessionPresent = true, attached = false),
        )

        val staleLiveNonResumable = project(SessionKind.Chat, Status.Working, resumable = false)
        assertEquals(TerminalOverlay.Ended, staleLiveNonResumable.overlay(ClosedReason.Exited))
        assertEquals(
            TerminalRunAction.None,
            staleLiveNonResumable.runAction(TerminalOverlay.Ended, sessionPresent = true),
        )

        // NotFound (Archived) always shows Ended with no Resume even for a resumable chat.
        val archivedOverlay = staleLiveResumable.overlay(ClosedReason.Archived)
        assertEquals(TerminalOverlay.Ended, archivedOverlay)
        assertEquals(TerminalRunAction.None, staleLiveResumable.runAction(archivedOverlay, sessionPresent = true))

        // Live attachable session keeps normal Stop action and RetryAttach on transient attach failures.
        val live = project(SessionKind.Chat, Status.Idle, resumable = true)
        assertNull(live.overlay(null))
        assertEquals(TerminalRunAction.Stop, live.runAction(null, sessionPresent = true))
        assertEquals(TerminalBannerAction.RetryAttach, live.bannerAction(null, sessionPresent = true, attached = false))
        assertEquals(TerminalBannerAction.Dismiss, live.bannerAction(null, sessionPresent = true, attached = true))

        // Attached terminal right after explicit resume hides the overlay even before overview refreshes.
        val postResumePendingRefresh = project(SessionKind.Chat, Status.Error, resumable = true)
        assertNull(postResumePendingRefresh.overlay(null, attached = true))
        assertEquals(
            TerminalRunAction.Stop,
            postResumePendingRefresh.runAction(null, sessionPresent = true, attached = true),
        )
        assertEquals(
            TerminalBannerAction.Dismiss,
            postResumePendingRefresh.bannerAction(null, sessionPresent = true, attached = true),
        )

        // Non-resumable crashed chat or ended shell must never hide Ended or offer Stop even if attached=true is passed.
        val nonResumableCrashed = project(SessionKind.Chat, Status.Error, resumable = false)
        assertEquals(TerminalOverlay.Ended, nonResumableCrashed.overlay(null, attached = true))
        assertEquals(
            TerminalRunAction.None,
            nonResumableCrashed.runAction(TerminalOverlay.Ended, sessionPresent = true, attached = true),
        )
        val endedShell = project(SessionKind.Shell, Status.Error, resumable = null)
        assertEquals(TerminalOverlay.Ended, endedShell.overlay(null, attached = true))
        assertEquals(
            TerminalRunAction.None,
            endedShell.runAction(TerminalOverlay.Ended, sessionPresent = true, attached = true),
        )

        // Unrecognized future session kinds must never coerce to resumable Chat even with absent or true resumable flag.
        for (resumable in listOf(null, true, false)) {
            val unknownKind = project(SessionKind.Unrecognized("notebook"), Status.Error, resumable = resumable)
            assertFalse(unknownKind.canResume)
            assertFalse(unknownKind.canToggleRunning)
            assertEquals(TerminalOverlay.Ended, unknownKind.overlay(null))
            assertEquals(TerminalOverlay.Ended, unknownKind.overlay(null, attached = true))
            assertEquals(TerminalRunAction.None, unknownKind.runAction(TerminalOverlay.Ended, sessionPresent = true))
        }

        // Legacy absent resumable flag still permits Resume for raw Chat and Agent kinds.
        for (kind in listOf(SessionKind.Chat, SessionKind.Agent)) {
            val legacy = project(kind, Status.Error, resumable = null)
            assertTrue(legacy.canResume)
            assertEquals(TerminalOverlay.Stopped, legacy.overlay(null))
            assertEquals(TerminalRunAction.Resume, legacy.runAction(TerminalOverlay.Stopped, sessionPresent = true))
        }
    }
}
