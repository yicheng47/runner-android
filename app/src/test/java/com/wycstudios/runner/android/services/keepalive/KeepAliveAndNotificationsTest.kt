package com.wycstudios.runner.android.services.keepalive

import com.wycstudios.runner.android.models.Account
import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.DirectProbeFailureKind
import com.wycstudios.runner.android.models.Fingerprint
import com.wycstudios.runner.android.models.RELAY_CLIENT_SUBPROTOCOL
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.Secret
import com.wycstudios.runner.android.models.companion.Ask
import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.Closing
import com.wycstudios.runner.android.models.companion.ClosingReason
import com.wycstudios.runner.android.models.companion.CompanionJson
import com.wycstudios.runner.android.models.companion.ControlMode
import com.wycstudios.runner.android.models.companion.Controller
import com.wycstudios.runner.android.models.companion.FeedAppended
import com.wycstudios.runner.android.models.companion.FeedContent
import com.wycstudios.runner.android.models.companion.FeedEntry
import com.wycstudios.runner.android.models.companion.HostMessage
import com.wycstudios.runner.android.models.companion.Member
import com.wycstudios.runner.android.models.companion.Mission
import com.wycstudios.runner.android.models.companion.MissionPhase
import com.wycstudios.runner.android.models.companion.MissionState
import com.wycstudios.runner.android.models.companion.NeedsYouReason
import com.wycstudios.runner.android.models.companion.Output
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.Pane
import com.wycstudios.runner.android.models.companion.Pong
import com.wycstudios.runner.android.models.companion.Resized
import com.wycstudios.runner.android.models.companion.ResultMessage
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SessionStatus
import com.wycstudios.runner.android.models.companion.Snapshot
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.StatusPush
import com.wycstudios.runner.android.models.companion.Tab
import com.wycstudios.runner.android.models.companion.TerminalBytes
import com.wycstudios.runner.android.models.companion.Welcome
import com.wycstudios.runner.android.services.account.AccountService
import com.wycstudios.runner.android.services.account.HttpJsonResponse
import com.wycstudios.runner.android.services.account.JsonHttpClient
import com.wycstudios.runner.android.services.channel.ChannelReject
import com.wycstudios.runner.android.services.channel.X25519KeyPair
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.connection.TransportFrame
import com.wycstudios.runner.android.services.connection.WebSocketConnection
import com.wycstudios.runner.android.services.connection.WebSocketDialRequest
import com.wycstudios.runner.android.services.connection.WebSocketDialResult
import com.wycstudios.runner.android.services.connection.WebSocketDialer
import com.wycstudios.runner.android.services.keystore.AccountCredential
import com.wycstudios.runner.android.services.keystore.LocalComputerStore
import com.wycstudios.runner.android.services.keystore.PairedHostKeys
import com.wycstudios.runner.android.services.keystore.RelayRef
import com.wycstudios.runner.android.stores.AccountStore
import com.wycstudios.runner.android.stores.AppPreferences
import com.wycstudios.runner.android.stores.Hosts
import com.wycstudios.runner.android.stores.LOCAL_NETWORK_PERMISSION_ERROR
import com.wycstudios.runner.android.stores.PreferencesStore
import com.wycstudios.runner.android.terminal.Grid
import com.wycstudios.runner.android.testsupport.FakeRunnerHost
import com.wycstudios.runner.android.testsupport.InMemorySecretStore
import com.wycstudios.runner.android.ui.navigation.Destination
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.ConnectException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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

    private fun pairKeysFor(host: FakeRunnerHost): PairedHostKeys {
        val clientPair = X25519KeyPair.generate()
        host.allowedClientKeys.add(Fingerprint.encodeKey(clientPair.publicKeyCopy()))
        return PairedHostKeys.fromRaw(
            fingerprint = host.fingerprint,
            clientPrivateKey = clientPair.privateKeyCopy(),
            hostPublicKey = host.hostKeyPair.publicKeyCopy(),
            pairedAt = "2026-12-20T00:00:00Z",
        )
    }

    private val unusedHttp = object : JsonHttpClient {
        override suspend fun postJson(url: String, bodyJson: String, bearerToken: Secret?): Result<HttpJsonResponse> =
            error("Unexpected HTTP call")
    }

    @Test
    fun foregroundReturnRecoversDroppedOrDeadSocketRefreshesHealthyAndRespectsUserDisconnect(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val answerPong = AtomicBoolean(true)
            val lanUp = AtomicBoolean(false)
            val overviewObj = Overview(
                projects = emptyList(),
                tabs = emptyList(),
                missions = emptyList(),
                sessions = mapOf(
                    "s-fg" to Session(SessionKind.Chat, "Recovered", status = SessionStatus(status = Status.Idle, unread = false)),
                ),
            )
            val lanHost = FakeRunnerHost(
                onClientMessage = { msg, reply ->
                    when (msg) {
                        is ClientMessage.Ping -> if (answerPong.get()) reply(HostMessage.PongMessage(Pong(msg.request.id)))
                        is ClientMessage.Overview -> reply(
                            HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(overviewObj))),
                        )
                        else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                    }
                },
            )
            val relayHost = FakeRunnerHost(
                hostKeyPair = lanHost.hostKeyPair,
                onClientMessage = lanHost.onClientMessage,
            )
            val keys = pairKeysFor(lanHost)
            relayHost.allowedClientKeys.addAll(lanHost.allowedClientKeys)

            val cred = Secret("rhc_" + "f".repeat(43))
            val secrets = InMemorySecretStore().apply {
                putHostKeys(keys)
                putAccountCredential(AccountCredential("https://runner.example", "1", cred, Account("jason", "Jason")))
            }
            val dir = tempFolder.newFolder("fg-recovery")
            val localStore = LocalComputerStore(dir).apply {
                upsertPaired(
                    fingerprint = lanHost.fingerprint,
                    name = "Mac Studio",
                    pairedAt = "2026-12-20T00:00:00Z",
                    relay = RelayRef("42", "https://runner.example"),
                    lan = DirectEndpoint("192.168.1.42", 41920),
                )
            }
            val prefs = PreferencesStore(dir)
            val account = AccountStore(secrets, AccountService(unusedHttp))
            val dialCount = AtomicInteger(0)
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    dialCount.incrementAndGet()
                    return if (request.url.contains("192.168.1.42")) {
                        if (lanUp.get()) {
                            WebSocketDialResult.Connected(lanHost.acceptConnection(scope))
                        } else {
                            WebSocketDialResult.Failed(ConnectException("lan down"), DirectProbeFailureKind.ConnectionRefused)
                        }
                    } else {
                        WebSocketDialResult.Connected(relayHost.acceptConnection(scope), RELAY_CLIENT_SUBPROTOCOL)
                    }
                }
            }
            var keepAliveRef: KeepAliveController? = null
            val hosts = Hosts(
                secretStore = secrets,
                localStore = localStore,
                accountStore = account,
                preferencesStore = prefs,
                dialer = dialer,
                scope = scope,
                closeSettleTimeoutMs = 50L,
                canAutoReconnect = { keepAliveRef?.allowForegroundAutoReconnect ?: true },
                networkHandoffPingTimeoutMs = 150L,
                autoReconnectBaseDelayMs = 40L,
                autoReconnectMaxDelayMs = 160L,
            )
            val keepAlive = KeepAliveController(
                context = null,
                scope = scope,
                hosts = hosts,
                preferencesStore = prefs,
            ).also { keepAliveRef = it }

            // 1. Connect over Relay (LAN down), background with Keep-Alive OFF -> clean close with no background dial.
            keepAlive.onForegroundChanged(true)
            hosts.openHost(lanHost.fingerprint).getOrThrow()
            waitUntil { (hosts.activeConnectionState.value.second as? HostConnectionState.Connected)?.route == RouteKind.Relay }
            val dialsBeforeBg = dialCount.get()
            keepAlive.onForegroundChanged(false)
            waitUntil { hosts.activeConnectionState.value.second !is HostConnectionState.Connected }
            delay(150)
            assertEquals("Must not reconnect while backgrounded", dialsBeforeBg, dialCount.get())

            // 2. Return to foreground -> automatically reconnects across all screens without tapping Retry.
            keepAlive.onForegroundChanged(true)
            waitUntil { hosts.activeConnectionState.value.second is HostConnectionState.Connected }
            assertEquals(RouteKind.Relay, (hosts.activeConnectionState.value.second as HostConnectionState.Connected).route)

            // 3. With Keep-Alive ON, socket stays live in background; foreground return pings, upgrades LAN, and refreshes overview!
            prefs.setKeepAliveEnabled(true)
            lanUp.set(true)
            keepAlive.onForegroundChanged(false)
            waitUntil { hosts.activeConnectionState.value.second is HostConnectionState.Connected }
            keepAlive.onForegroundChanged(true)
            waitUntil {
                (hosts.activeConnectionState.value.second as? HostConnectionState.Connected)?.route == RouteKind.Lan &&
                    hosts.hostStoreFor(lanHost.fingerprint).overview.value?.sessions?.containsKey("s-fg") == true
            }

            // 4. Dead/half-open Keep-Alive socket (no pong reply) on foreground return -> ping times out and reconnects!
            answerPong.set(false)
            val dialsBeforeDeadPing = dialCount.get()
            keepAlive.onForegroundChanged(false)
            keepAlive.onForegroundChanged(true)
            waitUntil { dialCount.get() > dialsBeforeDeadPing }
            answerPong.set(true)
            waitUntil { hosts.activeConnectionState.value.second is HostConnectionState.Connected }

            // 5. Explicit user disconnect via KeepAlive notification -> foreground return must NOT reconnect!
            keepAlive.onNotificationDisconnect()
            waitUntil { hosts.activeConnectionState.value.second is HostConnectionState.Disconnected }
            val dialsAfterUserDisconnect = dialCount.get()
            keepAlive.onForegroundChanged(false)
            keepAlive.onForegroundChanged(true)
            delay(150)
            assertEquals("User-disconnected host must stay disconnected on foreground return", dialsAfterUserDisconnect, dialCount.get())

            hosts.disconnectActiveHost()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun boundedForegroundAutoReconnectHonorsBackoffRetryAfterCancellationAndTerminalStates(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val hostA = FakeRunnerHost()
            val hostB = FakeRunnerHost()
            val keysA = pairKeysFor(hostA)
            val keysB = pairKeysFor(hostB)

            val cred = Secret("rhc_" + "b".repeat(43))
            val secrets = InMemorySecretStore().apply {
                putHostKeys(keysA)
                putHostKeys(keysB)
                putAccountCredential(AccountCredential("https://runner.example", "1", cred, Account("jason", "Jason")))
            }
            val dir = tempFolder.newFolder("auto-reconnect")
            val localStore = LocalComputerStore(dir).apply {
                upsertPaired(
                    fingerprint = hostA.fingerprint,
                    name = "Host A",
                    pairedAt = "2026-12-20T00:00:00Z",
                    lan = DirectEndpoint("192.168.1.50", 41920),
                )
                upsertPaired(
                    fingerprint = hostB.fingerprint,
                    name = "Host B",
                    pairedAt = "2026-12-20T00:00:00Z",
                    lan = DirectEndpoint("192.168.1.51", 41920),
                )
            }
            val prefs = PreferencesStore(dir)
            val account = AccountStore(secrets, AccountService(unusedHttp))

            val hostADownCount = AtomicInteger(0)
            val dialTimesA = CopyOnWriteArrayList<Long>()
            val lanPermissionGranted = AtomicBoolean(true)
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    return when {
                        request.url.contains("192.168.1.50") -> {
                            dialTimesA.add(System.currentTimeMillis())
                            if (hostADownCount.getAndDecrement() > 0) {
                                WebSocketDialResult.Failed(ConnectException("transient"), DirectProbeFailureKind.ConnectionRefused)
                            } else {
                                WebSocketDialResult.Connected(hostA.acceptConnection(scope))
                            }
                        }
                        request.url.contains("192.168.1.51") -> WebSocketDialResult.Connected(hostB.acceptConnection(scope))
                        else -> WebSocketDialResult.HttpRefused(429, retryAfterSeconds = 1L)
                    }
                }
            }

            val hosts = Hosts(
                secretStore = secrets,
                localStore = localStore,
                accountStore = account,
                preferencesStore = prefs,
                dialer = dialer,
                scope = scope,
                closeSettleTimeoutMs = 50L,
                canUseLan = { lanPermissionGranted.get() },
                autoReconnectBaseDelayMs = 40L,
                autoReconnectMaxDelayMs = 160L,
                autoReconnectMaxAttempts = 3,
            )

            // 1. Foreground transient drop with 2 failed retries then success on attempt 3 -> exponential backoff + recovery.
            hosts.setForeground(true)
            hosts.openHost(hostA.fingerprint).getOrThrow()
            dialTimesA.clear()
            hostADownCount.set(2)
            hostA.activeServerSessions.forEach { it.closeWithCode(1006, "drop") }
            waitUntil(timeoutMs = 3_000L) {
                hosts.activeConnectionState.value.second is HostConnectionState.Connected && dialTimesA.size == 3
            }
            val gap1 = dialTimesA[1] - dialTimesA[0]
            val gap2 = dialTimesA[2] - dialTimesA[1]
            assertTrue("Expected second backoff gap ($gap2 ms) >= first ($gap1 ms) - tolerance", gap2 >= gap1 - 20L)

            // 2. Bounded maxAttempts (3): stays down forever -> stops after exactly 3 auto-reconnect attempts!
            dialTimesA.clear()
            hostADownCount.set(100)
            hostA.activeServerSessions.forEach { it.closeWithCode(1006, "offline") }
            waitUntil(timeoutMs = 3_000L) { dialTimesA.size == 3 }
            delay(350)
            assertEquals("Auto-reconnect must stop after maxAttempts", 3, dialTimesA.size)

            // 3. Manual reconnect resets attempts; switching host cancels old host's pending retry!
            hostADownCount.set(100)
            dialTimesA.clear()
            assertTrue(hosts.openHost(hostA.fingerprint).isFailure)
            assertEquals(1, dialTimesA.size)
            hosts.openHost(hostB.fingerprint).getOrThrow()
            delay(250)
            assertEquals("Host switch must cancel pending retry for Host A", 1, dialTimesA.size)
            assertEquals(hostB.fingerprint, hosts.openSessionsHost.value)

            // 4. Background cancels pending auto-reconnect; explicit disconnectActiveHost cancels too.
            hostADownCount.set(0)
            hosts.openHost(hostA.fingerprint).getOrThrow()
            dialTimesA.clear()
            hostADownCount.set(100)
            hosts.setForeground(false)
            hostA.activeServerSessions.forEach { it.closeWithCode(1006, "drop in bg") }
            delay(250)
            assertEquals("Background must not auto-reconnect", 0, dialTimesA.size)

            hosts.setForeground(true)
            hostADownCount.set(0)
            hosts.openHost(hostA.fingerprint).getOrThrow()
            dialTimesA.clear()
            hosts.disconnectActiveHost()
            delay(250)
            assertEquals("Explicit disconnect must not auto-reconnect", 0, dialTimesA.size)

            // 5. Terminal states must NEVER auto-reconnect: Paused, RouteDisabled, Revoked, LOCAL_NETWORK_PERMISSION_ERROR, turnedOff.
            // 5a. Paused
            hostADownCount.set(0)
            hosts.openHost(hostA.fingerprint).getOrThrow()
            dialTimesA.clear()
            hostA.activeServerSessions.last().sendMessage(HostMessage.ClosingNotice(Closing(ClosingReason.Paused)))
            waitUntil { hosts.activeConnectionState.value.second is HostConnectionState.Paused }
            delay(250)
            assertEquals("Paused must not auto-reconnect", 0, dialTimesA.size)

            // 5b. RouteDisabled
            hosts.openHost(hostA.fingerprint).getOrThrow()
            dialTimesA.clear()
            hostA.activeServerSessions.last().sendMessage(HostMessage.ClosingNotice(Closing(ClosingReason.RouteDisabled)))
            waitUntil { hosts.activeConnectionState.value.second is HostConnectionState.RouteDisabled }
            delay(250)
            assertEquals("RouteDisabled must not auto-reconnect", 0, dialTimesA.size)

            // 5c. Revoked
            hosts.disconnectActiveHost()
            hostA.rejectAllConnectsWith = ChannelReject.UnknownDevice
            dialTimesA.clear()
            assertTrue(hosts.openHost(hostA.fingerprint).isFailure)
            waitUntil { hosts.activeConnectionState.value.second is HostConnectionState.Revoked }
            val revokedDials = dialTimesA.size
            delay(250)
            assertEquals("Revoked must not auto-reconnect", revokedDials, dialTimesA.size)
            hostA.rejectAllConnectsWith = null

            // 5d. LOCAL_NETWORK_PERMISSION_ERROR
            lanPermissionGranted.set(false)
            dialTimesA.clear()
            assertTrue(hosts.openHost(hostA.fingerprint).isFailure)
            waitUntil {
                (hosts.activeConnectionState.value.second as? HostConnectionState.Error)?.message == LOCAL_NETWORK_PERMISSION_ERROR
            }
            delay(250)
            assertEquals("LOCAL_NETWORK_PERMISSION_ERROR must not auto-reconnect", 0, dialTimesA.size)
            lanPermissionGranted.set(true)

            // 5e. Turned off
            hosts.openHost(hostA.fingerprint).getOrThrow()
            dialTimesA.clear()
            hosts.setTurnedOff(hostA.fingerprint, turnedOff = true)
            delay(250)
            assertEquals("Turned off host must not auto-reconnect", 0, dialTimesA.size)
            hosts.setTurnedOff(hostA.fingerprint, turnedOff = false)

            // 6. RelaySignedOut (4401) must NOT auto-reconnect, and Retry-After (429) must be honored!
            val hostRelay = FakeRunnerHost()
            val keysRelay = pairKeysFor(hostRelay)
            secrets.putHostKeys(keysRelay)
            val relayDials = CopyOnWriteArrayList<Long>()
            val return429 = AtomicBoolean(true)
            val relayDialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    relayDials.add(System.currentTimeMillis())
                    return if (return429.getAndSet(false)) {
                        WebSocketDialResult.HttpRefused(429, retryAfterSeconds = 1L)
                    } else {
                        WebSocketDialResult.Connected(hostRelay.acceptConnection(scope), RELAY_CLIENT_SUBPROTOCOL)
                    }
                }
            }
            val relayDir = tempFolder.newFolder("relay-auto")
            val relayLocal = LocalComputerStore(relayDir).apply {
                upsertPaired(
                    fingerprint = hostRelay.fingerprint,
                    name = "Relay Box",
                    pairedAt = "2026-12-20T00:00:00Z",
                    relay = RelayRef("77", "https://runner.example"),
                )
            }
            val relayAccount = AccountStore(secrets, AccountService(unusedHttp))
            val relayHosts = Hosts(
                secretStore = secrets,
                localStore = relayLocal,
                accountStore = relayAccount,
                preferencesStore = PreferencesStore(relayDir),
                dialer = relayDialer,
                scope = scope,
                closeSettleTimeoutMs = 50L,
                autoReconnectBaseDelayMs = 40L,
                autoReconnectMaxDelayMs = 160L,
                autoReconnectMaxAttempts = 3,
            )
            relayHosts.setForeground(true)
            assertTrue(relayHosts.openHost(hostRelay.fingerprint).isFailure)
            assertEquals(1, relayDials.size)
            waitUntil {
                (relayHosts.activeConnectionState.value.second as? HostConnectionState.Error)?.retryAfterSeconds == 1L
            }

            // Retry must wait ~1s (honoring Retry-After = 1s) instead of 40ms base backoff, then connect!
            delay(400)
            assertEquals("Must wait for Retry-After before retrying", 1, relayDials.size)
            waitUntil(timeoutMs = 2_500L) {
                relayHosts.activeConnectionState.value.second is HostConnectionState.Connected
            }
            assertTrue("Retry-After delay must be >= 900ms", relayDials[1] - relayDials[0] >= 900L)

            // Now close Relay with 4401 (RelaySignedOut) -> must NOT auto-reconnect!
            val dialsBefore4401 = relayDials.size
            hostRelay.activeServerSessions.last().closeWithCode(4401, "unauthenticated")
            waitUntil { relayAccount.state.value is com.wycstudios.runner.android.stores.AccountState.SignedOut }
            delay(250)
            assertEquals("RelaySignedOut must not auto-reconnect", dialsBefore4401, relayDials.size)

            relayHosts.disconnectActiveHost()
            hosts.disconnectActiveHost()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun startedKeepAliveControllerRetainsNotificationDisconnectAcrossDelayedCloseAndForeground(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            class DelayedCloseConnection(
                private val delegate: WebSocketConnection,
                val closeStarted: CompletableDeferred<Unit> = CompletableDeferred(),
                val releaseClose: CompletableDeferred<Unit> = CompletableDeferred(),
            ) : WebSocketConnection {
                private val gatedIncoming = Channel<TransportFrame>(Channel.UNLIMITED)

                init {
                    scope.launch {
                        for (frame in delegate.incoming) {
                            if (frame is TransportFrame.Closed) {
                                releaseClose.await()
                            }
                            gatedIncoming.trySend(frame)
                        }
                        releaseClose.await()
                        gatedIncoming.close()
                    }
                }

                override val incoming: ReceiveChannel<TransportFrame> = gatedIncoming
                override suspend fun send(bytes: ByteArray): Boolean = delegate.send(bytes)
                override fun close(code: Int, reason: String) {
                    closeStarted.complete(Unit)
                    delegate.close(code, reason)
                }

                override fun cancel() {
                    releaseClose.complete(Unit)
                    delegate.cancel()
                }
            }

            val host = FakeRunnerHost()
            val standbyHost = FakeRunnerHost()
            val keys = pairKeysFor(host)
            val standbyKeys = pairKeysFor(standbyHost)
            val secrets = InMemorySecretStore().apply {
                putHostKeys(keys)
                putHostKeys(standbyKeys)
            }
            val dir = tempFolder.newFolder("delayed-disconnect-ka")
            val localStore = LocalComputerStore(dir).apply {
                upsertPaired(
                    fingerprint = host.fingerprint,
                    name = "Mac Studio",
                    pairedAt = "2026-12-20T00:00:00Z",
                    lan = DirectEndpoint("192.168.1.42", 41920),
                )
                upsertPaired(
                    fingerprint = standbyHost.fingerprint,
                    name = "Standby Box",
                    pairedAt = "2026-12-20T00:00:00Z",
                    lan = DirectEndpoint("192.168.1.43", 41920),
                )
            }
            val prefs = PreferencesStore(dir).apply { setKeepAliveEnabled(true) }
            val account = AccountStore(secrets, AccountService(unusedHttp))
            val dialCount = AtomicInteger(0)
            var gatedConn: DelayedCloseConnection? = null
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    val count = dialCount.incrementAndGet()
                    val raw = host.acceptConnection(scope)
                    val conn = if (count == 1) DelayedCloseConnection(raw).also { gatedConn = it } else raw
                    return WebSocketDialResult.Connected(conn)
                }
            }
            var keepAliveRef: KeepAliveController? = null
            val hosts = Hosts(
                secretStore = secrets,
                localStore = localStore,
                accountStore = account,
                preferencesStore = prefs,
                dialer = dialer,
                scope = scope,
                closeSettleTimeoutMs = 1_500L,
                canAutoReconnect = { keepAliveRef?.allowForegroundAutoReconnect ?: true },
            )
            val keepAlive = KeepAliveController(
                context = null,
                scope = scope,
                hosts = hosts,
                preferencesStore = prefs,
            ).also { keepAliveRef = it }

            // Start the real KeepAliveController collector (matching production RunnerApp).
            keepAlive.start()
            keepAlive.onForegroundChanged(true)
            hosts.openHost(host.fingerprint).getOrThrow()
            waitUntil { hosts.activeConnectionState.value.second is HostConnectionState.Connected }
            waitUntil { keepAlive.status.value is KeepAliveStatus.Active }
            assertEquals(1, dialCount.get())

            // Trigger notification Disconnect while close settle is delayed (socket still Connected during settle!).
            keepAlive.onNotificationDisconnect()
            gatedConn!!.closeStarted.await()
            delay(60)
            assertFalse("Started collector must NOT clear userDisconnected while old close settles", keepAlive.allowForegroundAutoReconnect)
            assertEquals(KeepAliveStatus.DisconnectedByUser, keepAlive.status.value)

            // Foregrounding while close is still settling MUST NOT redial!
            keepAlive.onForegroundChanged(false)
            keepAlive.onForegroundChanged(true)
            delay(60)
            assertEquals(1, dialCount.get())

            // Finish delayed close settle, then background & foreground again -> STILL zero redials!
            gatedConn!!.releaseClose.complete(Unit)
            waitUntil { hosts.activeConnectionState.value.second is HostConnectionState.Disconnected }
            keepAlive.onForegroundChanged(false)
            keepAlive.onForegroundChanged(true)
            delay(150)
            assertFalse(keepAlive.allowForegroundAutoReconnect)
            assertEquals("Notification disconnect must survive delayed close + foreground return", 1, dialCount.get())

            // Turning standby computer B off and back on without switching hosts must NOT clear A's disconnect!
            hosts.requestSetTurnedOff(standbyHost.fingerprint, turnedOff = true).join()
            hosts.requestSetTurnedOff(standbyHost.fingerprint, turnedOff = false).join()
            hosts.setTurnedOff(standbyHost.fingerprint, turnedOff = true)
            hosts.setTurnedOff(standbyHost.fingerprint, turnedOff = false)
            keepAlive.onForegroundChanged(false)
            keepAlive.onForegroundChanged(true)
            delay(150)
            assertFalse("Toggling standby host must not clear active host disconnect", keepAlive.allowForegroundAutoReconnect)
            assertEquals("Standby host toggle + foreground return must not redial disconnected active host", 1, dialCount.get())

            // Explicit user connect/retry clears userDisconnected and reconnects cleanly.
            hosts.requestOpenHost(host.fingerprint)
            waitUntil { hosts.activeConnectionState.value.second is HostConnectionState.Connected }
            assertTrue(keepAlive.allowForegroundAutoReconnect)
            assertEquals(2, dialCount.get())

            hosts.disconnectActiveHost()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun backgroundingDuringInFlightAutoReconnectCancelsAutoDialButNotManualDial(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val host = FakeRunnerHost()
            val keys = pairKeysFor(host)
            val secrets = InMemorySecretStore().apply { putHostKeys(keys) }
            val dir = tempFolder.newFolder("bg-inflight-auto")
            val localStore = LocalComputerStore(dir).apply {
                upsertPaired(
                    fingerprint = host.fingerprint,
                    name = "Mac Studio",
                    pairedAt = "2026-12-20T00:00:00Z",
                    lan = DirectEndpoint("192.168.1.42", 41920),
                )
            }
            val prefs = PreferencesStore(dir)
            val account = AccountStore(secrets, AccountService(unusedHttp))

            val autoDialStarted = CompletableDeferred<Unit>()
            val autoDialRelease = CompletableDeferred<Unit>()
            val manualDialStarted = CompletableDeferred<Unit>()
            val manualDialRelease = CompletableDeferred<Unit>()
            val dialAttempt = AtomicInteger(0)

            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    return when (dialAttempt.incrementAndGet()) {
                        1 -> WebSocketDialResult.Connected(host.acceptConnection(scope))
                        2 -> {
                            autoDialStarted.complete(Unit)
                            autoDialRelease.await()
                            WebSocketDialResult.Connected(host.acceptConnection(scope))
                        }
                        else -> {
                            manualDialStarted.complete(Unit)
                            manualDialRelease.await()
                            WebSocketDialResult.Connected(host.acceptConnection(scope))
                        }
                    }
                }
            }

            val hosts = Hosts(
                secretStore = secrets,
                localStore = localStore,
                accountStore = account,
                preferencesStore = prefs,
                dialer = dialer,
                scope = scope,
                closeSettleTimeoutMs = 50L,
                autoReconnectBaseDelayMs = 30L,
                autoReconnectMaxDelayMs = 120L,
                autoReconnectMaxAttempts = 3,
            )

            // 1. Connect in foreground, drop socket so AutoReconnect enters dial #2, background mid-dial, then release!
            hosts.setForeground(true)
            hosts.openHost(host.fingerprint).getOrThrow()
            waitUntil { hosts.activeConnectionState.value.second is HostConnectionState.Connected }

            host.activeServerSessions.forEach { it.closeWithCode(1006, "drop") }
            autoDialStarted.await()

            // Lock/background while AutoReconnect dial is in flight!
            hosts.setForeground(false)
            delay(40)
            autoDialRelease.complete(Unit)
            delay(150)
            assertFalse(
                "Backgrounded AutoReconnect dial must NOT publish Connected",
                hosts.activeConnectionState.value.second is HostConnectionState.Connected,
            )
            waitUntil { host.activeServerSessions.isEmpty() }

            // 2. Manual dial (requestOpenHost) must NOT be cancelled by setForeground(false).
            hosts.setForeground(true)
            hosts.requestOpenHost(host.fingerprint)
            manualDialStarted.await()
            hosts.setForeground(false)
            delay(40)
            manualDialRelease.complete(Unit)
            waitUntil { hosts.activeConnectionState.value.second is HostConnectionState.Connected }

            hosts.disconnectActiveHost()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun keepAliveOffBackgroundCleanClosePreservesTerminalResumeAndReattachesIfFreeWithoutControllerFlash(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var replyResumed = false
            val host = FakeRunnerHost(
                onClientMessage = { msg, reply ->
                    when (msg) {
                        is ClientMessage.Attach -> reply(
                            HostMessage.Result(
                                ResultMessage(
                                    msg.request.id,
                                    CompanionJson.parseToJsonElement("""{"resumed":$replyResumed}"""),
                                ),
                            ),
                        )
                        is ClientMessage.Ping -> reply(HostMessage.PongMessage(Pong(msg.request.id)))
                        else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                    }
                },
            )
            val keys = pairKeysFor(host)
            val secrets = InMemorySecretStore().apply { putHostKeys(keys) }
            val dir = tempFolder.newFolder("ka-off-bg")
            val localStore = LocalComputerStore(dir).apply {
                upsertPaired(host.fingerprint, "Mac Studio", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.42", 41920))
            }
            val prefs = PreferencesStore(dir) // keepAliveEnabled = false (default)
            val account = AccountStore(secrets, AccountService(unusedHttp))
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest) =
                    WebSocketDialResult.Connected(host.acceptConnection(scope))
            }
            var keepAliveRef: KeepAliveController? = null
            val hosts = Hosts(
                secretStore = secrets,
                localStore = localStore,
                accountStore = account,
                preferencesStore = prefs,
                dialer = dialer,
                scope = scope,
                closeSettleTimeoutMs = 50L,
                canAutoReconnect = { keepAliveRef?.allowForegroundAutoReconnect ?: true },
            )
            val keepAlive = KeepAliveController(null, scope, hosts, prefs).also { keepAliveRef = it }

            keepAlive.onForegroundChanged(true)
            hosts.openHost(host.fingerprint).getOrThrow()
            val store = hosts.hostStoreFor(host.fingerprint)
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            val ctrl = store.openTerminal("s1")
            ctrl.viewport(Grid(44, 28, 9, 18))
            ctrl.attach()
            waitUntil { store.terminals.value["s1"]?.attached == true }

            val server1 = host.activeServerSessions.single()
            server1.sendMessage(
                HostMessage.SnapshotPush(Snapshot("s1", seq = 12L, cols = 44, rows = 28, data = TerminalBytes("hi".toByteArray()), more = false)),
            )
            server1.sendMessage(
                HostMessage.ResizedPush(Resized("s1", seq = 12L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You)),
            )
            waitUntil { store.terminals.value["s1"]?.controller == Controller.You && store.terminals.value["s1"]?.hasCompleteSnapshot == true }
            assertTrue(ctrl.interactive)
            store.updateDraft("s1", "keep-alive-off draft")

            // True background with Keep-alive OFF -> closes socket cleanly WITHOUT sending Detach!
            host.receivedClientMessages.clear()
            keepAlive.onForegroundChanged(false)
            waitUntil { hosts.activeConnectionState.value.second is HostConnectionState.Disconnected }
            waitUntil { host.activeServerSessions.isEmpty() }
            assertTrue(
                "Keep-alive OFF background close must NOT send Detach so desktop keeps terminalResume",
                host.receivedClientMessages.none { it is ClientMessage.Detach },
            )
            val bgState = store.terminals.value["s1"]!!
            assertFalse(bgState.attached)
            assertEquals(Controller.None, bgState.controller)
            assertEquals(12L, bgState.lastSeq)
            assertTrue(bgState.hasCompleteSnapshot)
            assertEquals("keep-alive-off draft", bgState.draftText)
            assertEquals(listOf("s1"), store.attachedTerminalIds())

            // Return to foreground within 60 s -> reconnects and reattaches with IfFree + resume=12!
            // Host replies resumed=true BEFORE Resized -> MUST NOT flash Controller.You / interactive!
            replyResumed = true
            host.receivedClientMessages.clear()
            keepAlive.onForegroundChanged(true)
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Attach && it.request.session == "s1" } }
            waitUntil { store.terminals.value["s1"]?.attached == true }

            val reattach = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().single()
            assertEquals(ControlMode.IfFree, reattach.request.control)
            assertEquals(12L, reattach.request.resume)
            assertEquals(Controller.None, store.terminals.value["s1"]?.controller)
            assertFalse("Must not flash interactive before host Resized arrives", ctrl.interactive)

            // Host reports Desktop reclaimed control while Android was backgrounded -> read-only, draft preserved.
            val server2 = host.activeServerSessions.single()
            server2.sendMessage(
                HostMessage.ResizedPush(Resized("s1", seq = 13L, cols = 120, rows = 40, cellWidth = 9, cellHeight = 18, controller = Controller.Desktop)),
            )
            waitUntil { store.terminals.value["s1"]?.controller == Controller.Desktop }
            assertFalse(ctrl.interactive)
            assertEquals("keep-alive-off draft", store.terminals.value["s1"]?.draftText)

            store.releaseTerminal("s1")
            hosts.disconnectActiveHost()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun keepAliveOnBackgroundDetachesTerminalsKeepsSocketForAlertsAndReattachesIfFreeOnReturn(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val host = FakeRunnerHost()
            val keys = pairKeysFor(host)
            val secrets = InMemorySecretStore().apply { putHostKeys(keys) }
            val dir = tempFolder.newFolder("ka-on-bg")
            val localStore = LocalComputerStore(dir).apply {
                upsertPaired(host.fingerprint, "Mac Studio", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.42", 41920))
            }
            val prefs = PreferencesStore(dir).apply { setKeepAliveEnabled(true) }
            val account = AccountStore(secrets, AccountService(unusedHttp))
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest) =
                    WebSocketDialResult.Connected(host.acceptConnection(scope))
            }
            var keepAliveRef: KeepAliveController? = null
            val hosts = Hosts(
                secretStore = secrets,
                localStore = localStore,
                accountStore = account,
                preferencesStore = prefs,
                dialer = dialer,
                scope = scope,
                closeSettleTimeoutMs = 50L,
                canAutoReconnect = { keepAliveRef?.allowForegroundAutoReconnect ?: true },
            )
            val keepAlive = KeepAliveController(null, scope, hosts, prefs).also { keepAliveRef = it }

            keepAlive.onForegroundChanged(true)
            hosts.openHost(host.fingerprint).getOrThrow()
            val store = hosts.hostStoreFor(host.fingerprint)
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            val ctrl = store.openTerminal("s1")
            ctrl.viewport(Grid(44, 28, 9, 18))
            ctrl.attach()
            waitUntil { store.terminals.value["s1"]?.attached == true }

            val server = host.activeServerSessions.single()
            server.sendMessage(
                HostMessage.OverviewPush(
                    Overview(
                        emptyList(),
                        emptyList(),
                        emptyList(),
                        mapOf("s1" to Session(SessionKind.Chat, "Chat", status = SessionStatus(status = Status.Working, unread = false))),
                    ),
                ),
            )
            server.sendMessage(
                HostMessage.ResizedPush(Resized("s1", seq = 1L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You)),
            )
            waitUntil { store.terminals.value["s1"]?.controller == Controller.You }
            store.updateDraft("s1", "keep-alive-on draft")

            // True background with Keep-alive ON: socket stays Connected, Detach is sent immediately, draft kept!
            host.receivedClientMessages.clear()
            keepAlive.onForegroundChanged(false)
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Detach && it.request.session == "s1" } }
            assertTrue("Keep-alive ON must keep socket Connected", hosts.activeConnectionState.value.second is HostConnectionState.Connected)
            assertFalse(store.terminals.value["s1"]!!.attached)
            assertEquals(Controller.None, store.terminals.value["s1"]!!.controller)
            assertEquals("keep-alive-on draft", store.terminals.value["s1"]!!.draftText)
            assertFalse(ctrl.interactive)

            // Notifications/status pushes continue arriving while backgrounded!
            server.sendMessage(
                HostMessage.Status(StatusPush("s1", SessionStatus(status = Status.NeedsYou, reason = NeedsYouReason.Approval, unread = true))),
            )
            waitUntil { store.overview.value?.sessions?.get("s1")?.status?.status == Status.NeedsYou }

            // Even if network reconnects while still backgrounded, suspended terminal MUST NOT reattach!
            host.receivedClientMessages.clear()
            hosts.handleNetworkTransition(forceReconnect = true)
            delay(80)
            assertTrue(
                "Suspended terminal must not reattach while backgrounded",
                host.receivedClientMessages.none { it is ClientMessage.Attach },
            )

            // Foreground return reattaches still-mounted terminal with ControlMode.IfFree!
            host.receivedClientMessages.clear()
            keepAlive.onForegroundChanged(true)
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Attach && it.request.session == "s1" } }
            val reattach = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().single()
            assertEquals(ControlMode.IfFree, reattach.request.control)
            assertEquals("keep-alive-on draft", store.terminals.value["s1"]!!.draftText)

            // If desktop took control -> stays read-only; if free -> regains control on Resized(You).
            host.activeServerSessions.last().sendMessage(
                HostMessage.ResizedPush(Resized("s1", seq = 5L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You)),
            )
            waitUntil { ctrl.interactive }

            // Mid-foreground route drop MUST still preserve ControlMode.Take!
            host.receivedClientMessages.clear()
            hosts.handleNetworkTransition(forceReconnect = true)
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Attach && it.request.session == "s1" } }
            val fgReattach = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().single()
            assertEquals(ControlMode.Take, fgReattach.request.control)

            store.releaseTerminal("s1")
            hosts.disconnectActiveHost()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun keepAliveOffBlocksNetworkTransitionWhileBackgroundSuspendedAndResetsControlAfterClose(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val host = FakeRunnerHost()
            val keys = pairKeysFor(host)
            val secrets = InMemorySecretStore().apply { putHostKeys(keys) }
            val dir = tempFolder.newFolder("ka-off-net-gate")
            val localStore = LocalComputerStore(dir).apply {
                upsertPaired(host.fingerprint, "Mac Studio", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.42", 41920))
            }
            val prefs = PreferencesStore(dir) // keepAliveEnabled = false
            val account = AccountStore(secrets, AccountService(unusedHttp))
            val dialCount = AtomicInteger(0)
            val closeDelayRelease = CompletableDeferred<Unit>()
            val firstCloseStarted = CompletableDeferred<Unit>()
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    val n = dialCount.incrementAndGet()
                    val raw = host.acceptConnection(scope)
                    if (n == 1) {
                        val gatedIncoming = Channel<TransportFrame>(Channel.UNLIMITED)
                        scope.launch {
                            for (frame in raw.incoming) {
                                if (frame is TransportFrame.Closed) {
                                    closeDelayRelease.await()
                                }
                                gatedIncoming.trySend(frame)
                            }
                            closeDelayRelease.await()
                            gatedIncoming.close()
                        }
                        val wrapped = object : WebSocketConnection by raw {
                            override val incoming: ReceiveChannel<TransportFrame> = gatedIncoming
                            override fun close(code: Int, reason: String) {
                                firstCloseStarted.complete(Unit)
                                raw.close(code, reason)
                            }
                        }
                        return WebSocketDialResult.Connected(wrapped)
                    }
                    return WebSocketDialResult.Connected(raw)
                }
            }
            var keepAliveRef: KeepAliveController? = null
            val hosts = Hosts(
                secretStore = secrets,
                localStore = localStore,
                accountStore = account,
                preferencesStore = prefs,
                dialer = dialer,
                scope = scope,
                closeSettleTimeoutMs = 400L,
                canAutoReconnect = { keepAliveRef?.allowForegroundAutoReconnect ?: true },
            )
            val keepAlive = KeepAliveController(null, scope, hosts, prefs).also { keepAliveRef = it }

            keepAlive.onForegroundChanged(true)
            assertTrue(keepAlive.allowNetworkAutoReconnect)
            hosts.openHost(host.fingerprint).getOrThrow()
            val store = hosts.hostStoreFor(host.fingerprint)
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            val ctrl = store.openTerminal("s1")
            ctrl.viewport(Grid(44, 28, 9, 18))
            ctrl.attach()
            waitUntil { store.terminals.value["s1"]?.attached == true }
            val server1 = host.activeServerSessions.single()
            server1.sendMessage(
                HostMessage.SnapshotPush(Snapshot("s1", seq = 5L, cols = 44, rows = 28, data = TerminalBytes("ok".toByteArray()), more = false)),
            )
            server1.sendMessage(
                HostMessage.ResizedPush(Resized("s1", seq = 5L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You)),
            )
            waitUntil { store.terminals.value["s1"]?.controller == Controller.You }

            // Background with Keep-alive OFF: while old socket close settles, host delivers a late Resized(You)!
            host.receivedClientMessages.clear()
            keepAlive.onForegroundChanged(false)
            assertFalse("Keep-alive OFF background must disable network auto-reconnect", keepAlive.allowNetworkAutoReconnect)
            firstCloseStarted.await()
            server1.sendMessage(
                HostMessage.ResizedPush(Resized("s1", seq = 6L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You)),
            )
            delay(30)
            closeDelayRelease.complete(Unit)
            waitUntil { hosts.activeConnectionState.value.second is HostConnectionState.Disconnected }
            val dialsAfterBgClose = dialCount.get()

            // Force a queued NetworkTransition while background-suspended and wait for the intent to complete!
            hosts.requestHandleNetworkTransition(forceReconnect = true).join()
            delay(80)
            assertEquals("Background-suspended OFF must perform ZERO dials on network transition", dialsAfterBgClose, dialCount.get())
            assertTrue("Background-suspended OFF must send ZERO attaches on network transition", host.receivedClientMessages.none { it is ClientMessage.Attach })

            // Foreground return reconnects once and MUST still reattach with ControlMode.IfFree (late Resized(You) did NOT re-arm Take)!
            keepAlive.onForegroundChanged(true)
            assertTrue(keepAlive.allowNetworkAutoReconnect)
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Attach && it.request.session == "s1" } }
            assertEquals(dialsAfterBgClose + 1, dialCount.get())
            val reattach = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().single()
            assertEquals(ControlMode.IfFree, reattach.request.control)

            store.releaseTerminal("s1")
            hosts.disconnectActiveHost()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun keepAliveOnIgnoresLateInFlightTerminalFramesAroundDetachOnSameSocketWhileKeepingStatusAndFeedFlowing(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val detachReceived = CompletableDeferred<Unit>()
            val releaseDetachReply = CompletableDeferred<Unit>()
            var holdDetach = true
            val delayedTakeReceived = CompletableDeferred<Unit>()
            val releaseDelayedTake = CompletableDeferred<Unit>()
            var holdTakeControl = false
            val host = FakeRunnerHost(
                onClientMessage = { msg, reply ->
                    when (msg) {
                        is ClientMessage.Detach -> {
                            detachReceived.complete(Unit)
                            if (holdDetach) {
                                scope.launch {
                                    releaseDetachReply.await()
                                    reply(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                                }
                            } else {
                                reply(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                            }
                        }
                        is ClientMessage.TakeControl -> {
                            if (holdTakeControl) {
                                delayedTakeReceived.complete(Unit)
                                scope.launch {
                                    releaseDelayedTake.await()
                                    reply(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                                }
                            } else {
                                reply(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                            }
                        }
                        is ClientMessage.Attach -> reply(
                            HostMessage.Result(
                                ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}""")),
                            ),
                        )
                        is ClientMessage.Ping -> reply(HostMessage.PongMessage(Pong(msg.request.id)))
                        else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                    }
                },
            )
            val keys = pairKeysFor(host)
            val secrets = InMemorySecretStore().apply { putHostKeys(keys) }
            val dir = tempFolder.newFolder("ka-on-late-frames")
            val localStore = LocalComputerStore(dir).apply {
                upsertPaired(host.fingerprint, "Mac Studio", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.42", 41920))
            }
            val prefs = PreferencesStore(dir).apply { setKeepAliveEnabled(true) }
            val account = AccountStore(secrets, AccountService(unusedHttp))
            val dialCount = AtomicInteger(0)
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    dialCount.incrementAndGet()
                    return WebSocketDialResult.Connected(host.acceptConnection(scope))
                }
            }
            var keepAliveRef: KeepAliveController? = null
            val hosts = Hosts(
                secretStore = secrets,
                localStore = localStore,
                accountStore = account,
                preferencesStore = prefs,
                dialer = dialer,
                scope = scope,
                closeSettleTimeoutMs = 50L,
                canAutoReconnect = { keepAliveRef?.allowForegroundAutoReconnect ?: true },
            )
            val keepAlive = KeepAliveController(null, scope, hosts, prefs).also { keepAliveRef = it }

            keepAlive.onForegroundChanged(true)
            hosts.openHost(host.fingerprint).getOrThrow()
            val store = hosts.hostStoreFor(host.fingerprint)
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            val ctrl = store.openTerminal("s1")
            ctrl.viewport(Grid(44, 28, 9, 18))
            ctrl.attach()
            waitUntil { store.terminals.value["s1"]?.attached == true }

            val server = host.activeServerSessions.single()
            server.sendMessage(
                HostMessage.OverviewPush(
                    Overview(
                        emptyList(),
                        emptyList(),
                        emptyList(),
                        mapOf("s1" to Session(SessionKind.Chat, "Chat", status = SessionStatus(status = Status.Working, unread = false))),
                    ),
                ),
            )
            server.sendMessage(
                HostMessage.ResizedPush(Resized("s1", seq = 1L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You)),
            )
            waitUntil { store.terminals.value["s1"]?.controller == Controller.You }

            // Background with Keep-alive ON (same socket, Detach reply held).
            host.receivedClientMessages.clear()
            keepAlive.onForegroundChanged(false)
            assertTrue("Keep-alive ON keeps network auto-reconnect enabled", keepAlive.allowNetworkAutoReconnect)
            detachReceived.await()

            // Late in-flight Output + Resized(You) arrive BEFORE Detach reply, followed by Status + Feed!
            server.sendMessage(HostMessage.OutputPush(Output("s1", seq = 2L, data = TerminalBytes("late-bg".toByteArray()))))
            server.sendMessage(
                HostMessage.ResizedPush(Resized("s1", seq = 3L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You)),
            )
            server.sendMessage(
                HostMessage.Status(StatusPush("s1", SessionStatus(status = Status.NeedsYou, reason = NeedsYouReason.Approval, unread = true))),
            )
            server.sendMessage(
                HostMessage.Feed(
                    FeedAppended(
                        "m1",
                        listOf(FeedEntry("e-bg", "2026-10-20T09:00:00Z", "coder", emptyList(), FeedContent.Message("bg feed"))),
                    ),
                ),
            )
            // Status & Feed MUST keep flowing (receipts settled even though Output was ignored)!
            waitUntil {
                store.overview.value?.sessions?.get("s1")?.status?.status == Status.NeedsYou &&
                    store.feeds.value["m1"]?.entries?.any { it.id == "e-bg" } == true
            }
            // Late Output + Resized(You) MUST NOT restore attached or Controller.You while suspended!
            assertFalse(store.terminals.value["s1"]!!.attached)
            assertEquals(Controller.None, store.terminals.value["s1"]!!.controller)
            assertFalse(ctrl.interactive)

            // Return to foreground ON THE SAME SOCKET (no forced reconnect!) while Detach reply is STILL pending!
            // Send another late pre-Detach Resized(You), then release Detach reply!
            keepAlive.onForegroundChanged(true)
            server.sendMessage(HostMessage.OutputPush(Output("s1", seq = 4L, data = TerminalBytes("pre-detach".toByteArray()))))
            server.sendMessage(
                HostMessage.ResizedPush(Resized("s1", seq = 5L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You)),
            )
            delay(40)
            assertEquals("Pre-detach Resized(You) must never leak into resumed controller", Controller.None, store.terminals.value["s1"]!!.controller)
            assertFalse(ctrl.interactive)

            // Release Detach reply -> Attach(IfFree) proceeds on the SAME socket (dialCount still 1)!
            releaseDetachReply.complete(Unit)
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Attach && it.request.session == "s1" } }
            waitUntil { store.terminals.value["s1"]?.attached == true }
            assertEquals("Must stay on the same socket without replacement", 1, dialCount.get())
            val resumedAttach = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().single()
            assertEquals(ControlMode.IfFree, resumedAttach.request.control)
            assertEquals("Controller must stay None until fresh post-Attach Resized confirms ownership", Controller.None, store.terminals.value["s1"]!!.controller)
            assertFalse(ctrl.interactive)

            // Fresh post-Attach Resized(Desktop) is accepted cleanly.
            server.sendMessage(
                HostMessage.ResizedPush(Resized("s1", seq = 6L, cols = 120, rows = 40, cellWidth = 9, cellHeight = 18, controller = Controller.Desktop)),
            )
            waitUntil { store.terminals.value["s1"]?.controller == Controller.Desktop }
            assertFalse(ctrl.interactive)

            // Delay a manual TakeControl reply from desktop-owned state (youTransitions=0), suspend & resume on
            // the SAME socket, receive fresh Resized(Desktop), then complete the old TakeControl success.
            // It MUST NOT rewrite the new control state to Take, so the next foreground handoff stays IfFree!
            holdDetach = false
            holdTakeControl = true
            host.receivedClientMessages.clear()
            val delayedTakeJob = scope.launch { ctrl.takeControl() }
            delayedTakeReceived.await()

            keepAlive.onForegroundChanged(false)
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Detach && it.request.session == "s1" } }
            val suspendedTake = ctrl.takeControl()
            assertTrue("Suspended manual takeControl must fail", suspendedTake.isFailure)
            assertNull("Suspended takeControl must leave message null for localized fallback", suspendedTake.exceptionOrNull()?.message)
            assertEquals("Suspended takeControl must not enqueue on wire", 1, host.receivedClientMessages.count { it is ClientMessage.TakeControl })

            host.receivedClientMessages.clear()
            keepAlive.onForegroundChanged(true)
            waitUntil {
                host.receivedClientMessages.any { it is ClientMessage.Attach && it.request.session == "s1" } &&
                    store.terminals.value["s1"]?.attached == true
            }
            assertEquals("Resume must still reuse the same socket", 1, dialCount.get())
            server.sendMessage(
                HostMessage.ResizedPush(Resized("s1", seq = 7L, cols = 120, rows = 40, cellWidth = 9, cellHeight = 18, controller = Controller.Desktop)),
            )
            waitUntil { store.terminals.value["s1"]?.controller == Controller.Desktop }

            // Now complete the stale pre-suspend TakeControl reply cleanly.
            releaseDelayedTake.complete(Unit)
            delayedTakeJob.join()

            // Next foreground handoff MUST stay IfFree with zero TakeControl frames!
            holdTakeControl = false
            host.receivedClientMessages.clear()
            hosts.handleNetworkTransition(forceReconnect = true)
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Attach && it.request.session == "s1" } }
            delay(50)
            val handoffAttach = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().single()
            assertEquals(ControlMode.IfFree, handoffAttach.request.control)
            assertTrue("Stale delayed TakeControl must never arm Take on next foreground handoff", host.receivedClientMessages.none { it is ClientMessage.TakeControl })

            store.releaseTerminal("s1")
            host.receivedClientMessages.clear()
            val retiredTake = store.takeControl("s1", 44, 28, 9, 18)
            assertTrue("Retired manual takeControl must fail", retiredTake.isFailure)
            assertNull("Retired takeControl must leave message null for localized fallback", retiredTake.exceptionOrNull()?.message)
            assertTrue("Retired takeControl must not enqueue on wire", host.receivedClientMessages.none { it is ClientMessage.TakeControl })
            hosts.disconnectActiveHost()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun foregroundRouteHandoffRecoversControlAcrossResumeIfFreeDowngradeAndPreservesBackgroundIfFree(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var handoffMode = "initial"
            var nextSeq = 12L
            lateinit var host: FakeRunnerHost
            host = FakeRunnerHost(
                onClientMessage = { msg, reply ->
                    when (msg) {
                        is ClientMessage.Ping -> reply(HostMessage.PongMessage(Pong(msg.request.id)))
                        is ClientMessage.Attach -> {
                            val req = msg.request
                            // Model runnerd >= v0.22.3: any Attach with resume != null is downgraded to IfFree.
                            val resumed = req.resume != null && handoffMode != "half_open_own_socket"
                            reply(
                                HostMessage.Result(
                                    ResultMessage(
                                        req.id,
                                        CompanionJson.parseToJsonElement("""{"resumed":$resumed}"""),
                                    ),
                                ),
                            )
                            val server = host.activeServerSessions.last()
                            when (handoffMode) {
                                "half_open_own_socket" -> {
                                    // Old Wi-Fi channel still holds control as this Android device's own name.
                                    nextSeq += 1L
                                    server.sendMessage(
                                        HostMessage.SnapshotPush(
                                            Snapshot("s1", seq = nextSeq, cols = 39, rows = 35, cellWidth = 9, cellHeight = 18, data = TerminalBytes("cold".toByteArray()), more = false),
                                        ),
                                    )
                                    server.sendMessage(
                                        HostMessage.ResizedPush(
                                            Resized("s1", seq = nextSeq, cols = 39, rows = 35, cellWidth = 9, cellHeight = 18, controller = Controller.Browser("sdk_gphone16k_arm64")),
                                        ),
                                    )
                                }
                                "desktop_reclaimed_during_handoff", "desktop_owns_settled", "bg_return_desktop_owns" -> {
                                    nextSeq += 1L
                                    server.sendMessage(
                                        HostMessage.ResizedPush(
                                            Resized("s1", seq = nextSeq, cols = 90, rows = 30, cellWidth = 9, cellHeight = 18, controller = Controller.Desktop),
                                        ),
                                    )
                                }
                            }
                        }
                        is ClientMessage.TakeControl -> {
                            val req = msg.request
                            val server = host.activeServerSessions.last()
                            nextSeq += 1L
                            server.sendMessage(
                                HostMessage.ResizedPush(
                                    Resized(req.session, seq = nextSeq, cols = req.cols, rows = req.rows, cellWidth = req.cellWidth ?: 9, cellHeight = req.cellHeight ?: 18, controller = Controller.You),
                                ),
                            )
                            reply(HostMessage.Result(ResultMessage(req.id, JsonNull)))
                        }
                        else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                    }
                },
            )
            val keys = pairKeysFor(host)
            val secrets = InMemorySecretStore().apply { putHostKeys(keys) }
            val dir = tempFolder.newFolder("fg-handoff-take")
            val localStore = LocalComputerStore(dir).apply {
                upsertPaired(host.fingerprint, "Mac Studio", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.42", 41920))
            }
            val prefs = PreferencesStore(dir) // keepAliveEnabled = false
            val account = AccountStore(secrets, AccountService(unusedHttp))
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest) =
                    WebSocketDialResult.Connected(host.acceptConnection(scope))
            }
            val hosts = Hosts(secrets, localStore, account, prefs, dialer, scope, closeSettleTimeoutMs = 40L)
            val keepAlive = KeepAliveController(null, scope, hosts, prefs)

            keepAlive.onForegroundChanged(true)
            hosts.openHost(host.fingerprint).getOrThrow()
            val store = hosts.hostStoreFor(host.fingerprint)
            val ctrl = store.openTerminal("s1")
            ctrl.viewport(Grid(39, 35, 9, 18))
            ctrl.attach()
            waitUntil { store.terminals.value["s1"]?.attached == true }
            val initialServer = host.activeServerSessions.last()
            initialServer.sendMessage(
                HostMessage.SnapshotPush(
                    Snapshot("s1", seq = 12L, cols = 39, rows = 35, cellWidth = 9, cellHeight = 18, data = TerminalBytes("wifi> ".toByteArray()), more = false),
                ),
            )
            initialServer.sendMessage(
                HostMessage.ResizedPush(
                    Resized("s1", seq = 12L, cols = 39, rows = 35, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                ),
            )
            waitUntil { ctrl.interactive && store.terminals.value["s1"]?.cols == 39 }

            // 1. Foreground Wi-Fi -> 5G handoff while old Wi-Fi channel is still half-open holding control.
            handoffMode = "half_open_own_socket"
            host.receivedClientMessages.clear()
            hosts.handleNetworkTransition(forceReconnect = true)
            waitUntil {
                host.receivedClientMessages.any { it is ClientMessage.TakeControl && it.request.session == "s1" } &&
                    store.terminals.value["s1"]?.controller == Controller.You &&
                    ctrl.interactive
            }
            val handoffAttach = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().single()
            assertEquals(ControlMode.Take, handoffAttach.request.control)
            assertEquals(12L, handoffAttach.request.resume)
            val handoffTake = host.receivedClientMessages.filterIsInstance<ClientMessage.TakeControl>().single()
            assertEquals(39, handoffTake.request.cols)
            assertEquals(35, handoffTake.request.rows)

            // 2. Foreground handoff where prior socket closed cleanly (resumed=true) but Desktop auto-reclaimed.
            handoffMode = "desktop_reclaimed_during_handoff"
            host.receivedClientMessages.clear()
            hosts.handleNetworkTransition(forceReconnect = true)
            waitUntil {
                host.receivedClientMessages.any { it is ClientMessage.TakeControl && it.request.session == "s1" } &&
                    store.terminals.value["s1"]?.controller == Controller.You &&
                    ctrl.interactive
            }
            assertEquals(39, store.terminals.value["s1"]!!.cols)
            assertEquals(35, store.terminals.value["s1"]!!.rows)

            // 3. Desktop explicitly takes control while settled -> later foreground handoff MUST stay IfFree (no TakeControl).
            nextSeq += 1L
            host.activeServerSessions.last().sendMessage(
                HostMessage.ResizedPush(
                    Resized("s1", seq = nextSeq, cols = 90, rows = 30, cellWidth = 9, cellHeight = 18, controller = Controller.Desktop),
                ),
            )
            waitUntil { store.terminals.value["s1"]?.controller == Controller.Desktop && !ctrl.interactive }

            handoffMode = "desktop_owns_settled"
            host.receivedClientMessages.clear()
            hosts.handleNetworkTransition(forceReconnect = true)
            waitUntil {
                host.receivedClientMessages.any { it is ClientMessage.Attach && it.request.session == "s1" } &&
                    store.terminals.value["s1"]?.controller == Controller.Desktop
            }
            delay(50)
            val settledAttach = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().single()
            assertEquals(ControlMode.IfFree, settledAttach.request.control)
            assertTrue("Desktop-owned foreground handoff must send zero TakeControl", host.receivedClientMessages.none { it is ClientMessage.TakeControl })
            assertFalse(ctrl.interactive)

            // 4. Manual TakeControl regains You -> Keep-alive OFF true background + foreground return MUST NOT send TakeControl.
            assertTrue(ctrl.takeControl().isSuccess)
            waitUntil { store.terminals.value["s1"]?.controller == Controller.You && ctrl.interactive }

            handoffMode = "bg_return_desktop_owns"
            host.receivedClientMessages.clear()
            keepAlive.onForegroundChanged(false)
            waitUntil { hosts.activeConnectionState.value.second == HostConnectionState.Disconnected }
            assertTrue(host.receivedClientMessages.none { it is ClientMessage.Detach })

            host.receivedClientMessages.clear()
            keepAlive.onForegroundChanged(true)
            waitUntil {
                host.receivedClientMessages.any { it is ClientMessage.Attach && it.request.session == "s1" } &&
                    store.terminals.value["s1"]?.controller == Controller.Desktop
            }
            delay(50)
            val bgReturnAttach = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().single()
            assertEquals(ControlMode.IfFree, bgReturnAttach.request.control)
            assertTrue("Keep-alive OFF background return must never send TakeControl", host.receivedClientMessages.none { it is ClientMessage.TakeControl })
            assertFalse(ctrl.interactive)

            store.releaseTerminal("s1")
            hosts.disconnectActiveHost()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun foregroundRouteHandoffDoubleDropMidTakeControlRetainsTakeRecovery(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val takeAttempts = AtomicInteger(0)
            var dropOnSecondAttach = false
            var nextSeq = 20L
            lateinit var host: FakeRunnerHost
            host = FakeRunnerHost(
                onClientMessage = { msg, reply ->
                    when (msg) {
                        is ClientMessage.Ping -> reply(HostMessage.PongMessage(Pong(msg.request.id)))
                        is ClientMessage.Attach -> {
                            reply(
                                HostMessage.Result(
                                    ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}""")),
                                ),
                            )
                            if (dropOnSecondAttach) {
                                val server = host.activeServerSessions.last()
                                nextSeq += 1L
                                server.sendMessage(
                                    HostMessage.SnapshotPush(
                                        Snapshot("s1", seq = nextSeq, cols = 39, rows = 35, cellWidth = 9, cellHeight = 18, data = TerminalBytes("snap".toByteArray()), more = false),
                                    ),
                                )
                                server.sendMessage(
                                    HostMessage.ResizedPush(
                                        Resized("s1", seq = nextSeq, cols = 39, rows = 35, cellWidth = 9, cellHeight = 18, controller = Controller.Browser("sdk_gphone16k_arm64")),
                                    ),
                                )
                            }
                        }
                        is ClientMessage.TakeControl -> {
                            val attempt = takeAttempts.incrementAndGet()
                            val server = host.activeServerSessions.last()
                            if (attempt == 1) {
                                // Drop connection right after stale Browser Resized arrived and before TakeControl succeeds.
                                delay(25)
                                server.closeWithCode(1001, "dropped mid takeControl")
                            } else {
                                nextSeq += 1L
                                server.sendMessage(
                                    HostMessage.ResizedPush(
                                        Resized("s1", seq = nextSeq, cols = msg.request.cols, rows = msg.request.rows, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                                    ),
                                )
                                reply(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                            }
                        }
                        else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                    }
                },
            )
            val keys = pairKeysFor(host)
            val secrets = InMemorySecretStore().apply { putHostKeys(keys) }
            val dir = tempFolder.newFolder("fg-handoff-double-drop")
            val localStore = LocalComputerStore(dir).apply {
                upsertPaired(host.fingerprint, "Mac Studio", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.42", 41920))
            }
            val prefs = PreferencesStore(dir)
            val account = AccountStore(secrets, AccountService(unusedHttp))
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest) =
                    WebSocketDialResult.Connected(host.acceptConnection(scope))
            }
            val hosts = Hosts(
                secrets,
                localStore,
                account,
                prefs,
                dialer,
                scope,
                closeSettleTimeoutMs = 40L,
                autoReconnectBaseDelayMs = 30L,
                autoReconnectMaxDelayMs = 60L,
            )
            val keepAlive = KeepAliveController(null, scope, hosts, prefs)

            keepAlive.onForegroundChanged(true)
            hosts.openHost(host.fingerprint).getOrThrow()
            val store = hosts.hostStoreFor(host.fingerprint)
            val ctrl = store.openTerminal("s1")
            ctrl.viewport(Grid(39, 35, 9, 18))
            ctrl.attach()
            waitUntil { store.terminals.value["s1"]?.attached == true }
            host.activeServerSessions.last().sendMessage(
                HostMessage.SnapshotPush(
                    Snapshot("s1", seq = 20L, cols = 39, rows = 35, cellWidth = 9, cellHeight = 18, data = TerminalBytes("init".toByteArray()), more = false),
                ),
            )
            host.activeServerSessions.last().sendMessage(
                HostMessage.ResizedPush(
                    Resized("s1", seq = 20L, cols = 39, rows = 35, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                ),
            )
            waitUntil { ctrl.interactive }

            // Trigger foreground handoff -> C2 drops mid-TakeControl after stale Browser Resized -> C3 auto-reconnects and MUST still recover You!
            dropOnSecondAttach = true
            host.receivedClientMessages.clear()
            hosts.handleNetworkTransition(forceReconnect = true)
            waitUntil(timeoutMs = 5_000L) {
                takeAttempts.get() >= 2 &&
                    store.terminals.value["s1"]?.controller == Controller.You &&
                    ctrl.interactive
            }
            val reattaches = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>()
            assertTrue("Expected at least 2 reattaches across double drop, got ${reattaches.size}", reattaches.size >= 2)
            assertTrue("Every foreground reattach across double drop must stay ControlMode.Take", reattaches.all { it.request.control == ControlMode.Take })

            store.releaseTerminal("s1")
            hosts.disconnectActiveHost()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun foregroundRestoreOverlappingSuspendReleaseOrReopenNeverQueuesStaleAttachAfterDetach(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var followGate: CompletableDeferred<Unit>? = null
            var followSeen: CompletableDeferred<Unit>? = null
            val host = FakeRunnerHost(
                onClientMessage = { msg, reply ->
                    when (msg) {
                        is ClientMessage.Ping -> reply(HostMessage.PongMessage(Pong(msg.request.id)))
                        is ClientMessage.Follow -> {
                            val gate = followGate
                            if (gate != null) {
                                followSeen?.complete(Unit)
                                scope.launch {
                                    gate.await()
                                    reply(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                                }
                            } else {
                                reply(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                            }
                        }
                        is ClientMessage.Attach -> reply(
                            HostMessage.Result(
                                ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}""")),
                            ),
                        )
                        else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                    }
                },
            )
            val keys = pairKeysFor(host)
            val secrets = InMemorySecretStore().apply { putHostKeys(keys) }
            val dir = tempFolder.newFolder("fg-restore-overlap")
            val localStore = LocalComputerStore(dir).apply {
                upsertPaired(host.fingerprint, "Mac Studio", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.42", 41920))
            }
            val prefs = PreferencesStore(dir).apply { setKeepAliveEnabled(true) }
            val account = AccountStore(secrets, AccountService(unusedHttp))
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest) =
                    WebSocketDialResult.Connected(host.acceptConnection(scope))
            }
            val hosts = Hosts(secrets, localStore, account, prefs, dialer, scope, closeSettleTimeoutMs = 40L)
            val keepAlive = KeepAliveController(null, scope, hosts, prefs)

            keepAlive.onForegroundChanged(true)
            hosts.openHost(host.fingerprint).getOrThrow()
            val store = hosts.hostStoreFor(host.fingerprint)
            store.followMission("m1").getOrThrow()

            // Helper to put s1 into controlled You state.
            suspend fun openControlledS1() {
                val ctrl = store.openTerminal("s1")
                ctrl.viewport(Grid(44, 28, 9, 18))
                ctrl.attach()
                waitUntil { store.terminals.value["s1"]?.attached == true }
                host.activeServerSessions.last().sendMessage(
                    HostMessage.SnapshotPush(
                        Snapshot("s1", seq = 10L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, data = TerminalBytes("ok".toByteArray()), more = false),
                    ),
                )
                host.activeServerSessions.last().sendMessage(
                    HostMessage.ResizedPush(
                        Resized("s1", seq = 10L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                    ),
                )
                waitUntil { ctrl.interactive }
            }

            // 1. Restore paused on Follow(m1) overlaps Keep-alive ON Home suspend: last terminal frame MUST be Detach.
            openControlledS1()
            followSeen = CompletableDeferred()
            followGate = CompletableDeferred()
            host.receivedClientMessages.clear()
            hosts.handleNetworkTransition(forceReconnect = true)
            followSeen!!.await()

            keepAlive.onForegroundChanged(false)
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Detach && it.request.session == "s1" } }
            followGate!!.complete(Unit)
            delay(80)
            val case1Frames = host.receivedClientMessages.filter {
                (it is ClientMessage.Attach && it.request.session == "s1") ||
                    (it is ClientMessage.Detach && it.request.session == "s1") ||
                    (it is ClientMessage.TakeControl && it.request.session == "s1")
            }
            assertEquals("Only Detach should be sent when Keep-alive ON suspend wins before restore", listOf(ClientMessage.Detach::class), case1Frames.map { it::class })
            assertFalse(store.terminals.value["s1"]!!.attached)

            // Return to foreground and regain control for case 2.
            followGate = null
            host.receivedClientMessages.clear()
            keepAlive.onForegroundChanged(true)
            waitUntil {
                host.receivedClientMessages.any { it is ClientMessage.Attach && it.request.session == "s1" } &&
                    store.terminals.value["s1"]?.attached == true
            }
            host.activeServerSessions.last().sendMessage(
                HostMessage.ResizedPush(
                    Resized("s1", seq = 11L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                ),
            )
            waitUntil { store.terminals.value["s1"]?.controller == Controller.You }

            // 2. Restore paused on Follow(m1) overlaps Keep-alive ON suspend + reopen with fresh IfFree state:
            //    releasing Follow(m1) MUST skip the superseded Take restore!
            followSeen = CompletableDeferred()
            followGate = CompletableDeferred()
            host.receivedClientMessages.clear()
            hosts.handleNetworkTransition(forceReconnect = true)
            followSeen!!.await()

            keepAlive.onForegroundChanged(false)
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Detach && it.request.session == "s1" } }
            keepAlive.onForegroundChanged(true)
            waitUntil {
                host.receivedClientMessages.any { it is ClientMessage.Attach && it.request.session == "s1" } &&
                    store.terminals.value["s1"]?.attached == true
            }
            host.activeServerSessions.last().sendMessage(
                HostMessage.ResizedPush(
                    Resized("s1", seq = 12L, cols = 120, rows = 40, cellWidth = 9, cellHeight = 18, controller = Controller.Desktop),
                ),
            )
            waitUntil { store.terminals.value["s1"]?.controller == Controller.Desktop }

            followGate!!.complete(Unit)
            delay(80)
            val case2Attaches = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().filter { it.request.session == "s1" }
            assertEquals("Superseded restore must not queue a second Attach", 1, case2Attaches.size)
            assertEquals(ControlMode.IfFree, case2Attaches.single().request.control)
            assertTrue("Superseded restore must never send TakeControl", host.receivedClientMessages.none { it is ClientMessage.TakeControl })
            assertEquals(Controller.Desktop, store.terminals.value["s1"]?.controller)

            // 3. Restore paused on Follow(m1) overlaps mission slot release (releaseTerminal): last terminal frame MUST be Detach.
            followGate = null
            store.releaseTerminal("s1")
            openControlledS1()
            followSeen = CompletableDeferred()
            followGate = CompletableDeferred()
            host.receivedClientMessages.clear()
            hosts.handleNetworkTransition(forceReconnect = true)
            followSeen!!.await()

            store.releaseTerminal("s1")
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Detach && it.request.session == "s1" } }
            followGate!!.complete(Unit)
            delay(80)
            val case3Frames = host.receivedClientMessages.filter {
                (it is ClientMessage.Attach && it.request.session == "s1") ||
                    (it is ClientMessage.Detach && it.request.session == "s1") ||
                    (it is ClientMessage.TakeControl && it.request.session == "s1")
            }
            assertEquals("Only Detach should be sent when releaseTerminal wins before restore", listOf(ClientMessage.Detach::class), case3Frames.map { it::class })
            assertTrue(store.terminals.value["s1"]?.attached != true)

            hosts.disconnectActiveHost()
        } finally {
            scope.cancel()
        }
    }

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("Condition was not met within ${timeoutMs}ms")
            }
            delay(10)
        }
    }
}
