package com.wycstudios.runner.android.services.keepalive

import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.companion.Ask
import com.wycstudios.runner.android.models.companion.ClosingReason
import com.wycstudios.runner.android.models.companion.FeedAppended
import com.wycstudios.runner.android.models.companion.FeedContent
import com.wycstudios.runner.android.models.companion.FeedEntry
import com.wycstudios.runner.android.models.companion.Member
import com.wycstudios.runner.android.models.companion.Mission
import com.wycstudios.runner.android.models.companion.MissionPhase
import com.wycstudios.runner.android.models.companion.MissionState
import com.wycstudios.runner.android.models.companion.NeedsYouReason
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.Pane
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SessionStatus
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.Tab
import com.wycstudios.runner.android.models.companion.Welcome
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.stores.AppPreferences
import com.wycstudios.runner.android.stores.PreferencesStore
import com.wycstudios.runner.android.ui.navigation.Destination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeepAliveAndNotificationsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val welcome = Welcome(
        version = 1,
        name = "Mac Studio",
        runnerVersion = "0.9.0",
        platform = "macos",
    )

    @Test
    fun keepAlivePolicyHandlesActiveIdleAutoSleepNeverExplicitDisconnectAndBlips() {
        val base = KeepAliveSnapshot(
            keepAliveEnabled = true,
            idleAutoSleepMinutes = 30,
            openHostFingerprint = "fp-mac",
            openHostName = "Mac Studio",
            openHostTurnedOff = false,
            connectionState = HostConnectionState.Connected(RouteKind.Lan, welcome, rttMs = 2),
            appInForeground = true,
            userDisconnected = false,
            sleptByIdle = false,
            serviceCurrentlyRunning = false,
            lastActivityAtMs = 1_000_000L,
            nowMs = 1_000_000L,
        )

        // Foreground connected -> active service with route + RTT and no idle timer.
        val activeFg = KeepAlivePolicy.evaluate(base)
        assertTrue(activeFg.shouldRunService)
        assertFalse(activeFg.shouldTriggerIdleSleep)
        assertNull(activeFg.nextIdleCheckDelayMs)
        assertEquals("Connected to Mac Studio", activeFg.notificationTitle)
        assertTrue(activeFg.notificationBody.contains("LAN · 2 ms"))

        // Backgrounded 10 min after last activity with 30 min idle sleep -> 20 min remaining.
        val activeBg = KeepAlivePolicy.evaluate(
            base.copy(
                appInForeground = false,
                serviceCurrentlyRunning = true,
                nowMs = 1_000_000L + 10 * 60_000L,
            ),
        )
        assertTrue(activeBg.shouldRunService)
        assertFalse(activeBg.shouldTriggerIdleSleep)
        assertEquals(20 * 60_000L, activeBg.nextIdleCheckDelayMs)

        // Backgrounded >= 30 min -> triggers idle auto-sleep and stops service.
        val idleTriggered = KeepAlivePolicy.evaluate(
            base.copy(
                appInForeground = false,
                serviceCurrentlyRunning = true,
                nowMs = 1_000_000L + 30 * 60_000L,
            ),
        )
        assertFalse(idleTriggered.shouldRunService)
        assertTrue(idleTriggered.shouldTriggerIdleSleep)
        assertEquals(KeepAliveStatus.IdleSlept, idleTriggered.status)

        // Never (0) -> stays running indefinitely in background with no idle timer.
        val neverSleep = KeepAlivePolicy.evaluate(
            base.copy(
                appInForeground = false,
                idleAutoSleepMinutes = AppPreferences.IDLE_AUTO_SLEEP_NEVER,
                serviceCurrentlyRunning = true,
                nowMs = 1_000_000L + 600 * 60_000L,
            ),
        )
        assertTrue(neverSleep.shouldRunService)
        assertFalse(neverSleep.shouldTriggerIdleSleep)
        assertNull(neverSleep.nextIdleCheckDelayMs)

        // Explicit disconnect from notification stops service cleanly.
        val disconnected = KeepAlivePolicy.evaluate(base.copy(userDisconnected = true))
        assertFalse(disconnected.shouldRunService)
        assertEquals(KeepAliveStatus.DisconnectedByUser, disconnected.status)

        // Toggle off stops service cleanly.
        val disabled = KeepAlivePolicy.evaluate(base.copy(keepAliveEnabled = false))
        assertFalse(disabled.shouldRunService)
        assertEquals(KeepAliveStatus.Disabled, disabled.status)

        // Transient network blip holds running service alive for seamless reconnect.
        val blip = KeepAlivePolicy.evaluate(
            base.copy(
                appInForeground = false,
                serviceCurrentlyRunning = true,
                connectionState = HostConnectionState.Error("Network lost"),
            ),
        )
        assertTrue(blip.shouldRunService)
        assertEquals("Reconnecting to Mac Studio…", blip.notificationTitle)

        // Terminal stop states (Paused / Revoked) stop the service.
        val paused = KeepAlivePolicy.evaluate(
            base.copy(
                serviceCurrentlyRunning = true,
                connectionState = HostConnectionState.Paused(ClosingReason.Paused),
            ),
        )
        assertFalse(paused.shouldRunService)
    }

    @Test
    fun preferencesStorePersistsIdleAutoSleepNeverOption() {
        val dir = tempFolder.newFolder("prefs-idle")
        val store = PreferencesStore(dir)
        store.setIdleAutoSleepMinutes(AppPreferences.IDLE_AUTO_SLEEP_NEVER)
        assertEquals(0, store.current.idleAutoSleepMinutes)
        assertEquals("Never", AppPreferences.formatIdleAutoSleepLabel(store.current.idleAutoSleepMinutes))

        val reloaded = PreferencesStore(dir).current
        assertEquals(0, reloaded.idleAutoSleepMinutes)

        store.setIdleAutoSleepMinutes(60)
        assertEquals("60 min", AppPreferences.formatIdleAutoSleepLabel(store.current.idleAutoSleepMinutes))
    }

    @Test
    fun notificationEngineDeduplicatesSuppressesForegroundAndDeepLinksAccurately() {
        val engine = LocalNotificationEngine()
        val fp = "2f4b 9d01 38ac 1232 931f"
        val prefs = AppPreferences(
            notifyNeedsYou = true,
            notifyMissionAsk = true,
            notifyMissionFinished = true,
        )
        val bg = ForegroundView(appInForeground = false)

        val chatSession = Session(
            kind = SessionKind.Chat,
            title = "Fix tab menu",
            runtime = "claude",
            status = SessionStatus(status = Status.Working, unread = false),
        )
        val coderSession = Session(
            kind = SessionKind.Agent,
            title = "Coder",
            runtime = "codex",
            status = SessionStatus(status = Status.Working, unread = false),
        )
        val mission = Mission(
            id = "m-1",
            title = "Search performance",
            crew = "neon trio",
            state = MissionState.Running,
            pinned = false,
            members = listOf(Member(handle = "coder", session = "s-coder", lead = false)),
            asks = emptyList(),
            shells = emptyList(),
            phase = MissionPhase.Working,
        )
        val initialOverview = Overview(
            projects = emptyList(),
            tabs = listOf(Tab(id = "t-1", name = "Tab Menu", pinned = false, panes = Pane.Leaf("s-chat"), shells = emptyList())),
            missions = listOf(mission),
            sessions = mapOf("s-chat" to chatSession, "s-coder" to coderSession),
        )

        // 1. Initial baseline does not emit notifications.
        assertTrue(engine.onOverview(fp, "Mac Studio", initialOverview, prefs, bg).isEmpty())

        // 2. Chat transitions to NeedsYou while viewing that exact terminal in foreground -> suppressed!
        val chatNeedsYouOverview = initialOverview.copy(
            sessions = initialOverview.sessions + (
                "s-chat" to chatSession.copy(
                    status = SessionStatus(status = Status.NeedsYou, reason = NeedsYouReason.Approval, unread = true),
                )
                ),
        )
        val viewingChat = ForegroundView(appInForeground = true, hostFingerprint = fp, terminalSessionId = "s-chat")
        assertTrue(engine.onOverview(fp, "Mac Studio", chatNeedsYouOverview, prefs, viewingChat).isEmpty())

        // Repeated push for same NeedsYou stays deduplicated even after backgrounding.
        assertTrue(engine.onOverview(fp, "Mac Studio", chatNeedsYouOverview, prefs, bg).isEmpty())

        // Leaving NeedsYou and re-entering NeedsYou in background fires a new Terminal deep-link alert!
        assertTrue(engine.onOverview(fp, "Mac Studio", initialOverview, prefs, bg).isEmpty())
        val firedChat = engine.onOverview(fp, "Mac Studio", chatNeedsYouOverview, prefs, bg)
        assertEquals(1, firedChat.size)
        assertEquals(NotificationChannels.CHANNEL_NEEDS_YOU, firedChat[0].channelId)
        assertEquals(NotificationDeepLink.Terminal(fp, "s-chat", "t-1"), firedChat[0].deepLink)

        // Returning to view s-chat cancels ALL prior active notifications for s-chat (even across reasons).
        val chatAnswerOverview = initialOverview.copy(
            sessions = initialOverview.sessions + (
                "s-chat" to chatSession.copy(
                    status = SessionStatus(status = Status.NeedsYou, reason = NeedsYouReason.Answer, unread = true),
                )
                ),
        )
        val firedChatAnswer = engine.onOverview(fp, "Mac Studio", chatAnswerOverview, prefs, bg)
        assertEquals(1, firedChatAnswer.size)
        val cancelledIds = engine.notificationIdsToCancelFor(viewingChat).toSet()
        assertEquals(setOf(firedChat[0].notificationId, firedChatAnswer[0].notificationId), cancelledIds)

        // 3. Mission agent NeedsYou deep-links directly to Mission with agentSessionId!
        val coderNeedsYouOverview = initialOverview.copy(
            sessions = initialOverview.sessions + (
                "s-coder" to coderSession.copy(
                    status = SessionStatus(status = Status.NeedsYou, reason = NeedsYouReason.Approval, unread = true),
                )
                ),
        )
        val firedAgent = engine.onOverview(fp, "Mac Studio", coderNeedsYouOverview, prefs, bg)
        assertEquals(1, firedAgent.size)
        assertEquals(NotificationDeepLink.Mission(fp, "m-1", "s-coder"), firedAgent[0].deepLink)

        // 4. Live FeedAppended Ask fires once; subsequent OverviewPush with the same Ask is deduplicated!
        val askEntry = FeedEntry(
            id = "e-ask",
            ts = "2026-10-20T09:44:00Z",
            from = "lead",
            to = emptyList(),
            content = FeedContent.Ask("q-99", "Enable fastSearch?", listOf("Enable it")),
        )
        val fromFeed = engine.onFeedAppended(
            hostFingerprint = fp,
            hostName = "Mac Studio",
            mission = mission,
            appended = FeedAppended("m-1", listOf(askEntry)),
            prefs = prefs,
            foreground = bg,
        )
        assertEquals(1, fromFeed.size)
        assertEquals(NotificationDeepLink.Mission(fp, "m-1", null), fromFeed[0].deepLink)

        val overviewWithSameAsk = initialOverview.copy(
            missions = listOf(mission.copy(asks = listOf(Ask("q-99", "lead", "Enable fastSearch?", listOf("Enable it"))))),
        )
        assertTrue(engine.onOverview(fp, "Mac Studio", overviewWithSameAsk, prefs, bg).isEmpty())

        // 5. Mission reply mentioning @human fires when not on Feed, suppressed when on Feed.
        val mentionEntry = FeedEntry(
            id = "e-reply-1",
            ts = "2026-10-20T09:45:00Z",
            from = "reviewer",
            to = listOf("human"),
            content = FeedContent.Message("Review complete, ready for merge."),
        )
        val viewingMissionFeed = ForegroundView(appInForeground = true, hostFingerprint = fp, missionId = "m-1", missionAgentSessionId = null)
        assertTrue(
            engine.onFeedAppended(fp, "Mac Studio", mission, FeedAppended("m-1", listOf(mentionEntry)), prefs, viewingMissionFeed).isEmpty(),
        )
        val mentionEntry2 = mentionEntry.copy(id = "e-reply-2")
        val replyFired = engine.onFeedAppended(fp, "Mac Studio", mission, FeedAppended("m-1", listOf(mentionEntry2)), prefs, bg)
        assertEquals(1, replyFired.size)
        assertEquals("Mission reply", replyFired[0].categoryLabel)

        // 6. Mission finished fires once on CHANNEL_MISSION_DONE.
        val settledMission = mission.copy(phase = MissionPhase.Settled)
        val settledOverview = initialOverview.copy(
            missions = listOf(settledMission),
            sessions = initialOverview.sessions + (
                "s-coder" to coderSession.copy(status = SessionStatus(status = Status.Idle, unread = false))
                ),
        )
        val doneEvents = engine.onOverview(fp, "Mac Studio", settledOverview, prefs, bg)
        assertEquals(1, doneEvents.size)
        assertEquals(NotificationChannels.CHANNEL_MISSION_DONE, doneEvents[0].channelId)
        assertEquals(NotificationDeepLink.Mission(fp, "m-1", null), doneEvents[0].deepLink)

        // Repeated settled overview does not re-fire.
        assertTrue(engine.onOverview(fp, "Mac Studio", settledOverview, prefs, bg).isEmpty())

        // 7. Muting host suppresses alerts until unmuted.
        engine.muteHost(fp)
        assertTrue(engine.isHostMuted(fp))
        val mutedAsk = askEntry.copy(id = "e-ask-2", content = FeedContent.Ask("q-100", "Muted?", null))
        assertTrue(engine.onFeedAppended(fp, "Mac Studio", mission, FeedAppended("m-1", listOf(mutedAsk)), prefs, bg).isEmpty())
        engine.unmuteHost(fp)
        assertFalse(engine.isHostMuted(fp))
    }

    @Test
    fun networkTransitionClassifierDetectsWifiCellularVpnHandoffsAndRecovery() {
        val classifier = NetworkTransitionClassifier()
        val wifi = NetworkSnapshot(networkId = 10L, transports = setOf(NetworkTransport.Wifi), validated = true)
        val cell = NetworkSnapshot(networkId = 20L, transports = setOf(NetworkTransport.Cellular), validated = true)
        val wifiVpn = NetworkSnapshot(networkId = 10L, transports = setOf(NetworkTransport.Wifi, NetworkTransport.Vpn), validated = true)

        // First network callback on app launch is ignored.
        assertEquals(NetworkTransition.None, classifier.onNetworkAvailable(wifi))

        // Identical capabilities update is a no-op.
        assertEquals(NetworkTransition.None, classifier.onNetworkAvailable(wifi))

        // VPN appears on same underlying network -> forces reconnect to pick up Tailscale/direct route.
        assertEquals(NetworkTransition.Switched(forceReconnect = true), classifier.onNetworkAvailable(wifiVpn))

        // Wi-Fi -> Cellular switch -> forces reconnect.
        assertEquals(NetworkTransition.Switched(forceReconnect = true), classifier.onNetworkAvailable(cell))

        // Network lost -> Lost, then next available -> Recovered.
        assertEquals(NetworkTransition.Lost, classifier.onNetworkLost(20L))
        assertEquals(NetworkTransition.Recovered, classifier.onNetworkAvailable(wifi))
    }

    @Test
    fun networkHandoffCoalescerLatchesForceReconnectAcrossFollowUpCapabilitiesChange() {
        val coalescer = NetworkHandoffCoalescer()
        val wifi = NetworkSnapshot(networkId = 10L, transports = setOf(NetworkTransport.Wifi), validated = true)
        val cellInitial = NetworkSnapshot(networkId = 20L, transports = setOf(NetworkTransport.Other), validated = false)
        val cellCaps = NetworkSnapshot(networkId = 20L, transports = setOf(NetworkTransport.Cellular), validated = true)

        // Initial network registration does not schedule reconnect.
        assertNull(coalescer.onSnapshot(wifi))
        assertNull(coalescer.consumePending())

        // onAvailable with new handle latches forceReconnect = true; immediate onCapabilitiesChanged
        // (same handle, {Other} -> {Cellular}, which produces Switched(false)) MUST NOT downgrade it.
        assertEquals(true, coalescer.onSnapshot(cellInitial))
        assertEquals(true, coalescer.onSnapshot(cellCaps))
        assertEquals(true, coalescer.consumePending())
        assertNull(coalescer.consumePending())

        // onLost cancels latched reconnect state.
        assertEquals(true, coalescer.onSnapshot(wifi))
        assertTrue(coalescer.onLost(10L))
        assertNull(coalescer.consumePending())
    }

    @Test
    fun pausingActivityOnMissionFeedImmediatelyAllowsNextAskNotification() {
        val engine = LocalNotificationEngine()
        val fp = "2f4b 9d01 38ac 1232 931f"
        val prefs = AppPreferences(notifyMissionAsk = true)
        val mission = Mission(
            id = "m-1",
            title = "M4QA",
            crew = "duo",
            state = MissionState.Running,
            pinned = false,
            members = listOf(Member("beta", "s-beta", lead = true)),
            asks = emptyList(),
            shells = emptyList(),
            phase = MissionPhase.Working,
        )
        val missionDest = Destination.Mission(hostFingerprint = fp, missionId = "m-1")

        // While Activity is resumed on Mission Feed, an Ask is suppressed.
        val resumedFg = NotificationDispatcher.computeForegroundView(
            activityResumed = true,
            destination = missionDest,
            activeMissionAgentSessionId = null,
        )
        assertTrue(resumedFg.isViewingMissionFeed(fp, "m-1"))
        val oldAsk = FeedEntry(
            id = "e-old",
            ts = "2026-10-20T09:44:00Z",
            from = "router",
            to = emptyList(),
            content = FeedContent.Ask("q-old", "Old question", listOf("OK")),
        )
        assertTrue(
            engine.onFeedAppended(fp, "Mac Studio", mission, FeedAppended("m-1", listOf(oldAsk)), prefs, resumedFg).isEmpty(),
        )

        // Immediately upon Activity.onPause() (before onStop()), activityResumed flips false -> next Ask alerts!
        val pausedFg = NotificationDispatcher.computeForegroundView(
            activityResumed = false,
            destination = missionDest,
            activeMissionAgentSessionId = null,
        )
        assertFalse(pausedFg.isViewingMissionFeed(fp, "m-1"))
        val immediateAsk = FeedEntry(
            id = "e-next",
            ts = "2026-10-20T09:44:01Z",
            from = "router",
            to = emptyList(),
            content = FeedContent.Ask("q-immediate", "Immediate after Home", listOf("OK")),
        )
        val fired = engine.onFeedAppended(
            fp,
            "Mac Studio",
            mission,
            FeedAppended("m-1", listOf(immediateAsk)),
            prefs,
            pausedFg,
        )
        assertEquals(1, fired.size)
        assertEquals(NotificationChannels.CHANNEL_NEEDS_YOU, fired[0].channelId)
        assertEquals(NotificationDeepLink.Mission(fp, "m-1", null), fired[0].deepLink)
    }
}
