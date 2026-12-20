package com.wycstudios.runner.android.stores

import com.wycstudios.runner.android.models.Account
import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.DirectEndpointTestResult
import com.wycstudios.runner.android.models.Fingerprint
import com.wycstudios.runner.android.models.PairingLink
import com.wycstudios.runner.android.models.RELAY_CLIENT_SUBPROTOCOL
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.Secret
import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.ClipboardPush
import com.wycstudios.runner.android.models.companion.Closing
import com.wycstudios.runner.android.models.companion.ClosingReason
import com.wycstudios.runner.android.models.companion.CompanionJson
import com.wycstudios.runner.android.models.companion.ControlMode
import com.wycstudios.runner.android.models.companion.FeedAppended
import com.wycstudios.runner.android.models.companion.FeedContent
import com.wycstudios.runner.android.models.companion.FeedEntry
import com.wycstudios.runner.android.models.companion.FeedPage
import com.wycstudios.runner.android.models.companion.HostMessage
import com.wycstudios.runner.android.models.companion.NeedsYouReason
import com.wycstudios.runner.android.models.companion.Output
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.ResultMessage
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SessionStatus
import com.wycstudios.runner.android.models.companion.Snapshot
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.StatusPush
import com.wycstudios.runner.android.models.companion.TerminalBytes
import com.wycstudios.runner.android.models.companion.Welcome
import com.wycstudios.runner.android.services.account.AccountService
import com.wycstudios.runner.android.services.account.HttpJsonResponse
import com.wycstudios.runner.android.services.account.JsonHttpClient
import com.wycstudios.runner.android.services.account.OkHttpJsonHttpClient
import com.wycstudios.runner.android.services.channel.X25519KeyPair
import com.wycstudios.runner.android.services.connection.HostClient
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.connection.OkHttpWebSocketDialer
import com.wycstudios.runner.android.services.connection.RelayCooldownTracker
import com.wycstudios.runner.android.services.connection.RouteTarget
import com.wycstudios.runner.android.services.connection.WebSocketDialRequest
import com.wycstudios.runner.android.services.connection.WebSocketDialResult
import com.wycstudios.runner.android.services.connection.WebSocketDialer
import com.wycstudios.runner.android.services.keystore.AccountCredential
import com.wycstudios.runner.android.services.keystore.LocalComputerStore
import com.wycstudios.runner.android.services.keystore.PairedHostKeys
import com.wycstudios.runner.android.services.keystore.RelayRef
import com.wycstudios.runner.android.testsupport.FakeRunnerHost
import com.wycstudios.runner.android.testsupport.FakeWebSocketPair
import com.wycstudios.runner.android.testsupport.InMemorySecretStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.ConnectException
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ReviewRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun testScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val unusedHttp = object : JsonHttpClient {
        override suspend fun postJson(url: String, bodyJson: String, bearerToken: Secret?): Result<HttpJsonResponse> =
            error("Should not invoke hosted HTTP")
    }

    private fun makePairingSecret(): Secret =
        Secret(Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(24) { 0x44 }))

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

    @Test
    fun finding1_relayCredentialsAreStrictlyOriginScopedAcrossLinkPinAndReconnect(): Unit = runBlocking {
        val scope = testScope()
        try {
            val secretStore = InMemorySecretStore()
            val cred = Secret("rhc_" + "k".repeat(43))
            secretStore.putAccountCredential(
                AccountCredential("https://trusted.example", "1", cred, Account("jason", "Jason")),
            )
            val localStore = LocalComputerStore(tempFolder.newFolder("origin-local"))
            val prefs = PreferencesStore(tempFolder.newFolder("origin-prefs"))
            val accountStore = AccountStore(secretStore, AccountService(unusedHttp))

            val pairingSecret = makePairingSecret()
            val host = FakeRunnerHost(pairingSecret = pairingSecret.value, pairingPin = "654321")
            val dialed = CopyOnWriteArrayList<WebSocketDialRequest>()
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    dialed.add(request)
                    return WebSocketDialResult.Connected(host.acceptConnection(scope))
                }
            }
            val hosts = Hosts(secretStore, localStore, accountStore, prefs, dialer, scope, closeSettleTimeoutMs = 50L)

            // 1. Relay-only link with attacker origin fails immediately with ZERO dials (credential never leaked).
            val evilRelayOnly = PairingLink(
                fingerprint = host.fingerprint,
                secret = pairingSecret,
                relayHostId = "999",
                origin = "https://evil.example",
            )
            assertTrue(hosts.pairWithLink(evilRelayOnly).isFailure)
            assertTrue("Must not dial attacker origin", dialed.isEmpty())

            // 2. Link with attacker relay origin + LAN skips evil Relay and dials LAN only.
            val evilPlusLan = PairingLink(
                fingerprint = host.fingerprint,
                secret = pairingSecret,
                lan = "192.168.1.42",
                relayHostId = "999",
                origin = "https://evil.example",
            )
            hosts.pairWithLink(evilPlusLan).getOrThrow()
            assertEquals(1, dialed.size)
            assertTrue(dialed.single().url.startsWith("ws://192.168.1.42:"))
            assertNull(dialed.single().headers["Authorization"])
            hosts.openHost(null)
            dialed.clear()

            // 3. Reconnect with saved foreign-origin relay ref must NOT send trusted account's Bearer token to evil.example!
            val projected = hosts.computers.value.first { it.fingerprint == host.fingerprint }
            assertFalse(projected.relayConfigured)
            assertFalse(RouteKind.Relay in projected.availableRoutes)
            localStore.setRouteEnabled(host.fingerprint, RouteKind.Lan, enabled = false)
            assertTrue(hosts.openHost(host.fingerprint).isFailure)
            assertTrue("Must not dial foreign saved relay origin", dialed.isEmpty())

            // 4. PIN pairing with mismatched origin override fails with ZERO dials.
            val badPin = hosts.pairWithRelayPin(
                fingerprint = host.fingerprint,
                relayHostId = "42",
                pin = "654321",
                origin = "https://evil.example",
            )
            assertTrue(badPin.isFailure)
            assertTrue("Must not dial mismatched PIN origin", dialed.isEmpty())

            // 5. Defense-in-depth: OkHttp transports refuse Bearer headers on cleartext non-localhost URLs.
            val cleartextHttp = OkHttpJsonHttpClient().postJson(
                url = "http://evil.example/rpc",
                bodyJson = "{}",
                bearerToken = cred,
            )
            assertTrue(cleartextHttp.isFailure)
            val cleartextWs = OkHttpWebSocketDialer().connect(
                WebSocketDialRequest(
                    url = "ws://evil.example/relay/client?host=1",
                    headers = mapOf("Authorization" to "Bearer ${cred.value}"),
                ),
            )
            assertTrue(cleartextWs is WebSocketDialResult.Failed)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun finding4_burstOver256EventsStaleAckDuplicateSettleAndManualReceiptsThroughHosts(): Unit = runBlocking {
        val scope = testScope()
        try {
            val host = FakeRunnerHost()
            val keys = pairKeysFor(host)
            val secretStore = InMemorySecretStore().apply { putHostKeys(keys) }
            val localStore = LocalComputerStore(tempFolder.newFolder("f4-local")).apply {
                upsertPaired(host.fingerprint, "Studio", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.42", 41920))
            }
            val prefs = PreferencesStore(tempFolder.newFolder("f4-prefs"))
            val accountStore = AccountStore(secretStore, AccountService(unusedHttp))
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest) =
                    WebSocketDialResult.Connected(host.acceptConnection(scope))
            }

            // Use default Hosts (deferTerminalHandled = true in production!).
            val hosts = Hosts(secretStore, localStore, accountStore, prefs, dialer, scope, closeSettleTimeoutMs = 50L)
            val store = hosts.hostStoreFor(host.fingerprint)
            hosts.openHost(host.fingerprint).getOrThrow()
            val server = host.activeServerSessions.single()

            // 1. Burst > 256 events (300 StatusPushes + 50 OutputPushes) delivered without drops in order!
            server.sendMessage(
                HostMessage.OverviewPush(
                    Overview(
                        emptyList(),
                        emptyList(),
                        emptyList(),
                        mapOf("s1" to Session(SessionKind.Chat, "Main", status = SessionStatus(status = Status.Idle, unread = false))),
                    ),
                ),
            )
            for (i in 1..300) {
                server.sendMessage(
                    HostMessage.Status(
                        StatusPush("s1", SessionStatus(status = if (i % 2 == 0) Status.Working else Status.Idle, unread = i == 300)),
                    ),
                )
            }
            for (seq in 1L..50L) {
                server.sendMessage(HostMessage.OutputPush(Output("s1", seq, TerminalBytes("$seq,".toByteArray()))))
            }
            waitUntil(timeoutMs = 5_000L) {
                store.terminals.value["s1"]?.lastSeq == 50L &&
                    store.overview.value?.sessions?.get("s1")?.status?.unread == true
            }
            val expectedText = (1..50).joinToString(",") + ","
            assertEquals(expectedText, store.terminals.value["s1"]!!.flattenedReplayBytes().toString(Charsets.UTF_8))

            // 2. Manual receipt mode through Hosts: stale/wrong-session ack must NOT release s1's frame,
            // and duplicate OutputPush (seq <= lastSeq) must settle immediately so seq 52 still arrives!
            store.setManualReceiptMode("s1", enabled = true)
            server.sendMessage(HostMessage.OutputPush(Output("s1", 51L, TerminalBytes("A".toByteArray()))))
            server.sendMessage(HostMessage.OutputPush(Output("s1", 51L, TerminalBytes("DUP".toByteArray()))))
            server.sendMessage(HostMessage.OutputPush(Output("s1", 52L, TerminalBytes("B".toByteArray()))))

            waitUntil { store.terminals.value["s1"]?.lastSeq == 51L }
            // Wrong-session ack must NOT unblock s1!
            store.acknowledgeTerminalParsed("other-session", 1)
            delay(40)
            assertEquals(51L, store.terminals.value["s1"]?.lastSeq)
            assertEquals(1, store.terminals.value["s1"]?.unackedReceipts)

            // Acking s1 releases seq 51 -> duplicate seq 51 settles automatically -> seq 52 arrives!
            store.acknowledgeTerminalParsed("s1", 1)
            waitUntil { store.terminals.value["s1"]?.lastSeq == 52L }
            // Stale extra ack after s1 is acked is ignored safely.
            store.acknowledgeTerminalParsed("s1", 1)
            store.acknowledgeTerminalParsed("s1", 99)
            assertEquals(expectedText + "AB", store.terminals.value["s1"]!!.flattenedReplayBytes().toString(Charsets.UTF_8))

            hosts.openHost(null)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun finding5_disconnectDuringDelayedHigherRouteUpgradeClosesOrphanSocketWithoutHanging(): Unit = runBlocking {
        val scope = testScope()
        try {
            val host = FakeRunnerHost()
            val keys = pairKeysFor(host)
            val probeStarted = CompletableDeferred<Unit>()
            val probeRelease = CompletableDeferred<Unit>()
            var probePair: FakeWebSocketPair? = null

            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    return if (request.url.contains("/relay/client")) {
                        WebSocketDialResult.Connected(host.acceptConnection(scope), RELAY_CLIENT_SUBPROTOCOL)
                    } else {
                        probeStarted.complete(Unit)
                        probeRelease.await()
                        val pair = FakeWebSocketPair()
                        probePair = pair
                        val conn = host.acceptConnection(scope)
                        // Proxy pair isn't needed; track closure directly by wrapping host socket or checking host sessions!
                        WebSocketDialResult.Connected(conn)
                    }
                }
            }
            val cred = Secret("rhc_" + "m".repeat(43))
            val client = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
            val targets = listOf(
                RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)),
                RouteTarget.Relay("https://runner.example", "42", cred),
            )
            // Connect Relay only first
            client.connect(listOf(targets[1]), keys).getOrThrow()

            // Start higher-route probe on LAN, then disconnect BEFORE LAN probe finishes!
            val upgradeDeferred = async { client.probeHigherPriorityRoutes(targets, keys) }
            probeStarted.await()
            client.disconnect()
            assertEquals(HostConnectionState.Disconnected, client.state.value)

            // Release delayed probe -> must complete promptly with null AND close the orphan LAN socket!
            probeRelease.complete(Unit)
            assertNull(upgradeDeferred.await())
            waitUntil { host.activeServerSessions.isEmpty() }

            // Late request/ping after disconnect fail cleanly without hanging.
            assertTrue(client.ping().isFailure)
            client.close()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun finding6_disablingActiveRouteFailsOverAndSignOutClosesRelayWhileKeepingLan(): Unit = runBlocking {
        val scope = testScope()
        try {
            val host = FakeRunnerHost()
            val keys = pairKeysFor(host)
            val cred = Secret("rhc_" + "n".repeat(43))
            val secretStore = InMemorySecretStore().apply {
                putHostKeys(keys)
                putAccountCredential(AccountCredential("https://runner.example", "1", cred, Account("jason", "Jason")))
            }
            val localStore = LocalComputerStore(tempFolder.newFolder("f6-local")).apply {
                upsertPaired(
                    fingerprint = host.fingerprint,
                    name = "Studio",
                    pairedAt = "2026-12-20T00:00:00Z",
                    relay = RelayRef("42", "https://runner.example"),
                    lan = DirectEndpoint("192.168.1.42", 41920),
                    tailscale = DirectEndpoint("100.64.0.9", 41920),
                )
            }
            val prefs = PreferencesStore(tempFolder.newFolder("f6-prefs"))
            // Failing signOut HTTP RPC so we verify Relay still closes even if revocation fails!
            val failingSignOutHttp = object : JsonHttpClient {
                override suspend fun postJson(url: String, bodyJson: String, bearerToken: Secret?) =
                    Result.failure<HttpJsonResponse>(RuntimeException("offline"))
            }
            val accountStore = AccountStore(secretStore, AccountService(failingSignOutHttp))
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    if (request.url.contains("100.64.0.9")) delay(30)
                    if (request.url.contains("/relay/client")) delay(60)
                    return WebSocketDialResult.Connected(
                        host.acceptConnection(scope),
                        if (request.url.contains("/relay/client")) RELAY_CLIENT_SUBPROTOCOL else null,
                    )
                }
            }
            val hosts = Hosts(secretStore, localStore, accountStore, prefs, dialer, scope, closeSettleTimeoutMs = 50L)

            // 1. Connect on LAN -> disable LAN -> must fail over to Tailscale!
            hosts.openHost(host.fingerprint).getOrThrow()
            assertEquals(RouteKind.Lan, (hosts.activeHostClient()?.state?.value as HostConnectionState.Connected).route)
            hosts.setRouteEnabled(host.fingerprint, RouteKind.Lan, enabled = false)
            assertEquals(RouteKind.Tailscale, (hosts.activeHostClient()?.state?.value as HostConnectionState.Connected).route)

            // 2. Disable Tailscale -> fails over to Relay!
            hosts.setRouteEnabled(host.fingerprint, RouteKind.Tailscale, enabled = false)
            assertEquals(RouteKind.Relay, (hosts.activeHostClient()?.state?.value as HostConnectionState.Connected).route)

            // 3. Sign out while connected on Relay (even though SignOutClient RPC fails!) -> active Relay MUST close!
            assertTrue(accountStore.signOut().isFailure)
            waitUntil { hosts.activeHostClient() == null }
            assertNotNull("Direct paired keys must remain intact", secretStore.getHostKeys(host.fingerprint))

            // 4. Re-enable LAN, sign back in, connect on LAN -> sign out keeps LAN open!
            secretStore.putAccountCredential(AccountCredential("https://runner.example", "2", cred, Account("jason", "Jason")))
            val accountStore2 = AccountStore(secretStore, AccountService(failingSignOutHttp))
            localStore.setRouteEnabled(host.fingerprint, RouteKind.Lan, enabled = true)
            val hosts2 = Hosts(secretStore, localStore, accountStore2, prefs, dialer, scope, closeSettleTimeoutMs = 50L)
            hosts2.openHost(host.fingerprint).getOrThrow()
            assertEquals(RouteKind.Lan, (hosts2.activeHostClient()?.state?.value as HostConnectionState.Connected).route)
            accountStore2.signOut()
            delay(50)
            assertEquals(RouteKind.Lan, (hosts2.activeHostClient()?.state?.value as HostConnectionState.Connected).route)
            hosts2.openHost(null)

            // 5. Close code 4401 on active Relay signs AccountStore out cleanly.
            val cred3 = Secret("rhc_" + "p".repeat(43))
            secretStore.putAccountCredential(AccountCredential("https://runner.example", "3", cred3, Account("jason", "Jason")))
            val accountStore3 = AccountStore(secretStore, AccountService(failingSignOutHttp))
            localStore.setRouteEnabled(host.fingerprint, RouteKind.Lan, enabled = false)
            localStore.setRouteEnabled(host.fingerprint, RouteKind.Tailscale, enabled = false)
            val hosts3 = Hosts(secretStore, localStore, accountStore3, prefs, dialer, scope, closeSettleTimeoutMs = 50L)
            hosts3.openHost(host.fingerprint).getOrThrow()
            host.activeServerSessions.last().closeWithCode(4401, "unauthenticated")
            waitUntil { accountStore3.state.value is AccountState.SignedOut }
            waitUntil { hosts3.activeHostClient() == null }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun finding7_routeUpgradeResubscribesTerminalsAndFeedsAndFallsBackMidSnapshot(): Unit = runBlocking {
        val scope = testScope()
        try {
            val relayHost = FakeRunnerHost()
            val lanHost = FakeRunnerHost(hostKeyPair = relayHost.hostKeyPair)
            val keys = pairKeysFor(relayHost)
            lanHost.allowedClientKeys.addAll(relayHost.allowedClientKeys)

            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult =
                    if (request.url.contains("/relay/client")) {
                        WebSocketDialResult.Connected(relayHost.acceptConnection(scope), RELAY_CLIENT_SUBPROTOCOL)
                    } else {
                        WebSocketDialResult.Connected(lanHost.acceptConnection(scope))
                    }
            }
            val cred = Secret("rhc_" + "q".repeat(43))
            val client = HostClient(relayHost.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
            val store = HostStore(relayHost.fingerprint, scope)
            store.bindClient(client)

            val orderedTargets = listOf(
                RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)),
                RouteTarget.Relay("https://runner.example", "42", cred),
            )
            client.connect(listOf(orderedTargets[1]), keys).getOrThrow()
            val relayServer = relayHost.activeServerSessions.single()

            // Follow m1, attach sComplete (complete snapshot seq=10), attach sMidSnap (incomplete more=true seq=5).
            store.followMission("m1").getOrThrow()
            store.attachTerminal("sComplete", 80, 24, control = ControlMode.Take).getOrThrow()
            store.attachTerminal("sMidSnap", 80, 24, control = ControlMode.IfFree).getOrThrow()

            relayServer.sendMessage(
                HostMessage.SnapshotPush(
                    Snapshot("sComplete", seq = 10, cols = 80, rows = 24, data = TerminalBytes("base:".toByteArray()), more = false),
                ),
            )
            relayServer.sendMessage(
                HostMessage.SnapshotPush(
                    Snapshot("sMidSnap", seq = 5, cols = 80, rows = 24, data = TerminalBytes("partial".toByteArray()), more = true),
                ),
            )
            waitUntil {
                store.terminals.value["sComplete"]?.hasCompleteSnapshot == true &&
                    store.terminals.value["sMidSnap"]?.snapshotInProgress == true
            }

            // Upgrade Relay -> LAN!
            assertEquals(RouteKind.Lan, client.probeHigherPriorityRoutes(orderedTargets, keys))

            // Verify LAN host received Follow(m1), Attach(sComplete, resume=10), and Attach(sMidSnap, resume=null)!
            waitUntil {
                lanHost.receivedClientMessages.any { it is ClientMessage.Follow && it.request.mission == "m1" } &&
                    lanHost.receivedClientMessages.count { it is ClientMessage.Attach } == 2
            }
            val attaches = lanHost.receivedClientMessages.filterIsInstance<ClientMessage.Attach>()
            val completeAttach = attaches.single { it.request.session == "sComplete" }
            val midSnapAttach = attaches.single { it.request.session == "sMidSnap" }
            assertEquals(10L, completeAttach.request.resume)
            assertNull("Mid-snapshot terminal must fall back to fresh snapshot (resume=null)", midSnapAttach.request.resume)

            // Deliver live output and feed push on the NEW LAN socket!
            val lanServer = lanHost.activeServerSessions.single()
            lanServer.sendMessage(HostMessage.OutputPush(Output("sComplete", 11L, TerminalBytes("live".toByteArray()))))
            lanServer.sendMessage(
                HostMessage.SnapshotPush(
                    Snapshot("sMidSnap", seq = 20, cols = 80, rows = 24, data = TerminalBytes("fresh".toByteArray()), more = false),
                ),
            )
            lanServer.sendMessage(
                HostMessage.Feed(
                    FeedAppended("m1", listOf(FeedEntry("e1", "2026-12-20T00:00:00Z", "coder", emptyList(), FeedContent.Message("on-lan")))),
                ),
            )
            waitUntil {
                store.terminals.value["sComplete"]?.lastSeq == 11L &&
                    store.terminals.value["sMidSnap"]?.lastSeq == 20L &&
                    store.feeds.value["m1"]?.entries?.size == 1
            }
            assertEquals("base:live", store.terminals.value["sComplete"]!!.flattenedReplayBytes().toString(Charsets.UTF_8))
            assertEquals("fresh", store.terminals.value["sMidSnap"]!!.flattenedReplayBytes().toString(Charsets.UTF_8))

            client.disconnect()
            client.close()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun finding9_rejectsNonV1WelcomeAndIgnoresUnknownClosingReason(): Unit = runBlocking {
        val scope = testScope()
        try {
            // 1. Welcome v2 rejected in both HostClient.connect and verified Test & Save!
            val v2Host = FakeRunnerHost(
                welcome = Welcome(version = 2, name = "Future", runnerVersion = "2.0.0", platform = "macos"),
            )
            val v2Keys = pairKeysFor(v2Host)
            val v2Dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest) =
                    WebSocketDialResult.Connected(v2Host.acceptConnection(scope))
            }
            val secretStore = InMemorySecretStore().apply { putHostKeys(v2Keys) }
            val localStore = LocalComputerStore(tempFolder.newFolder("v2-local")).apply {
                upsertPaired(v2Host.fingerprint, "Future", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.1", 41920))
            }
            val prefs = PreferencesStore(tempFolder.newFolder("v2-prefs"))
            val hosts = Hosts(secretStore, localStore, AccountStore(secretStore, AccountService(unusedHttp)), prefs, v2Dialer, scope, closeSettleTimeoutMs = 50L)

            assertTrue(hosts.openHost(v2Host.fingerprint).isFailure)
            val saveRes = hosts.testAndSaveDirectEndpoint(v2Host.fingerprint, RouteKind.Lan, "192.168.1.9", 41920)
            assertTrue(saveRes is DirectEndpointTestResult.Failed)
            assertEquals(DirectEndpoint("192.168.1.1", 41920), localStore.get(v2Host.fingerprint)?.lan?.endpoint)

            // 2. Unknown closing reason ("hostRestarting") keeps socket open and delivers subsequent StatusPush!
            val v1Host = FakeRunnerHost()
            val v1Keys = pairKeysFor(v1Host)
            val v1Dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest) =
                    WebSocketDialResult.Connected(v1Host.acceptConnection(scope))
            }
            val client = HostClient(v1Host.fingerprint, v1Dialer, scope, closeSettleTimeoutMs = 50L)
            val store = HostStore(v1Host.fingerprint, scope)
            store.bindClient(client)
            client.connect(listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920))), v1Keys).getOrThrow()

            val server = v1Host.activeServerSessions.single()
            server.sendMessage(
                HostMessage.OverviewPush(
                    Overview(
                        emptyList(),
                        emptyList(),
                        emptyList(),
                        mapOf("s1" to Session(SessionKind.Chat, "Chat", status = SessionStatus(status = Status.Idle, unread = false))),
                    ),
                ),
            )
            server.sendMessage(HostMessage.ClosingNotice(Closing(ClosingReason.Unrecognized("hostRestarting"))))
            server.sendMessage(
                HostMessage.Status(
                    StatusPush("s1", SessionStatus(status = Status.NeedsYou, reason = NeedsYouReason.Answer, unread = true)),
                ),
            )
            waitUntil { store.overview.value?.sessions?.get("s1")?.status?.status == Status.NeedsYou }
            assertTrue(client.state.value is HostConnectionState.Connected)

            client.disconnect()
            client.close()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun finding10_overlappingStandbySweepsShare4PermitsAndRelayCooldownPersistsAcrossReconnects(): Unit = runBlocking {
        val scope = testScope()
        try {
            val secretStore = InMemorySecretStore()
            val localStore = LocalComputerStore(tempFolder.newFolder("f10-local"))
            val prefs = PreferencesStore(tempFolder.newFolder("f10-prefs"))
            val fakeHosts = (0 until 8).map { idx ->
                FakeRunnerHost().also { h ->
                    secretStore.putHostKeys(pairKeysFor(h))
                    localStore.upsertPaired(h.fingerprint, "H$idx", "2026-12-20T00:00:00Z", lan = DirectEndpoint("10.0.0.${idx + 1}", 41920))
                }
            }
            val hostByIp = fakeHosts.mapIndexed { idx, h -> "10.0.0.${idx + 1}" to h }.toMap()
            val activeProbes = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val sweepDialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    val cur = activeProbes.incrementAndGet()
                    maxConcurrent.accumulateAndGet(cur, ::maxOf)
                    try {
                        delay(40)
                        val ip = hostByIp.keys.first { request.url.contains(it) }
                        return WebSocketDialResult.Connected(hostByIp[ip]!!.acceptConnection(scope))
                    } finally {
                        activeProbes.decrementAndGet()
                    }
                }
            }
            val hosts = Hosts(secretStore, localStore, AccountStore(secretStore, AccountService(unusedHttp)), prefs, sweepDialer, scope)

            // Launch TWO overlapping standby sweeps concurrently -> combined concurrency must STILL stay <= 4!
            val sweep1 = async { hosts.probeStandbyHosts() }
            val sweep2 = async { hosts.probeStandbyHosts() }
            sweep1.await()
            sweep2.await()
            assertTrue("Overlapping sweeps exceeded 4 permits: ${maxConcurrent.get()}", maxConcurrent.get() <= 4)

            // Relay Retry-After cooldown persists across reconnects even when slower direct route fails last!
            val clock = AtomicLong(10_000L)
            val cooldown = RelayCooldownTracker { clock.get() }
            val relayDials = AtomicInteger(0)
            val directDials = AtomicInteger(0)
            var directUp = false
            val targetHost = fakeHosts[0]
            val targetKeys = secretStore.getHostKeys(targetHost.fingerprint)!!
            val cred = Secret("rhc_" + "r".repeat(43))

            val cooldownDialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    return if (request.url.contains("/relay/client")) {
                        relayDials.incrementAndGet()
                        if (clock.get() < 40_000L) {
                            WebSocketDialResult.HttpRefused(429, retryAfterSeconds = 30L)
                        } else {
                            WebSocketDialResult.Connected(targetHost.acceptConnection(scope), RELAY_CLIENT_SUBPROTOCOL)
                        }
                    } else {
                        directDials.incrementAndGet()
                        delay(30) // Slower than Relay 429!
                        if (directUp) {
                            WebSocketDialResult.Connected(targetHost.acceptConnection(scope))
                        } else {
                            WebSocketDialResult.Failed(ConnectException("down"), com.wycstudios.runner.android.models.DirectProbeFailureKind.ConnectionRefused)
                        }
                    }
                }
            }
            val targets = listOf(
                RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("10.0.0.1", 41920)),
                RouteTarget.Relay("https://runner.example", "42", cred),
            )
            val c1 = HostClient(targetHost.fingerprint, cooldownDialer, scope, clockMs = { clock.get() }, relayCooldown = cooldown, closeSettleTimeoutMs = 50L)
            assertTrue(c1.connect(targets, targetKeys).isFailure)
            assertEquals(1, relayDials.get())
            assertEquals(1, directDials.get())
            assertEquals(30L, (c1.state.value as HostConnectionState.Error).retryAfterSeconds)

            // Immediate redial during cooldown: 0 new Relay dials, while Direct still dials and succeeds!
            directUp = true
            c1.connect(targets, targetKeys).getOrThrow()
            assertEquals("Relay must not be redialed during cooldown", 1, relayDials.get())
            assertEquals(2, directDials.get())
            assertEquals(RouteKind.Lan, (c1.state.value as HostConnectionState.Connected).route)
            c1.disconnect()

            // Advance fake clock past 30s cooldown -> Relay is allowed again!
            directUp = false
            clock.set(40_000L)
            c1.connect(listOf(targets[1]), targetKeys).getOrThrow()
            assertEquals(2, relayDials.get())
            assertEquals(RouteKind.Relay, (c1.state.value as HostConnectionState.Connected).route)
            c1.disconnect()
            c1.close()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun finding11And12_feedPaginationChronologicalOrderAndStrictClipboardValidation(): Unit = runBlocking {
        val scope = testScope()
        try {
            fun entry(id: String, text: String) = FeedEntry(id, "2026-12-20T00:00:00Z", "coder", emptyList(), FeedContent.Message(text))

            val host = FakeRunnerHost(
                onClientMessage = { msg, reply ->
                    when (msg) {
                        is ClientMessage.Feed -> {
                            val page = when (msg.request.before) {
                                null -> {
                                    // Wire result_feed is newest-first!
                                    if (msg.request.limit == 2L) {
                                        FeedPage(entries = listOf(entry("e5", "five"), entry("e4", "four")), before = "c1")
                                    } else {
                                        FeedPage(entries = listOf(entry("e6", "six"), entry("e5", "five")), before = "c2")
                                    }
                                }
                                "c1" -> FeedPage(entries = listOf(entry("e3", "three"), entry("e2", "two")), before = "c0")
                                else -> FeedPage(entries = emptyList(), before = null)
                            }
                            reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(page))))
                        }
                        else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                    }
                },
            )
            val keys = pairKeysFor(host)
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest) =
                    WebSocketDialResult.Connected(host.acceptConnection(scope))
            }
            val client = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
            val store = HostStore(host.fingerprint, scope)
            store.bindClient(client)
            client.connect(listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920))), keys).getOrThrow()
            val server = host.activeServerSessions.single()

            // Finding 11: Load newest-first page 1 [e5, e4], paginate older page 2 [e3, e2],
            // receive overlapping oldest-first live append [e5, e6], then refresh latest page [e6, e5].
            store.loadFeedPage("m1", before = null, limit = 2L).getOrThrow()
            assertEquals(listOf("e4", "e5"), store.feeds.value["m1"]?.entries?.map { it.id })
            assertEquals("c1", store.feeds.value["m1"]?.beforeCursor)

            store.loadFeedPage("m1", before = "c1", limit = 2L).getOrThrow()
            assertEquals(listOf("e2", "e3", "e4", "e5"), store.feeds.value["m1"]?.entries?.map { it.id })
            assertEquals("c0", store.feeds.value["m1"]?.beforeCursor)

            server.sendMessage(HostMessage.Feed(FeedAppended("m1", listOf(entry("e5", "five"), entry("e6", "six")))))
            waitUntil { store.feeds.value["m1"]?.entries?.size == 5 }
            assertEquals(listOf("e2", "e3", "e4", "e5", "e6"), store.feeds.value["m1"]?.entries?.map { it.id })

            // Refreshing latest page preserves older history AND older beforeCursor c0!
            store.loadFeedPage("m1", before = null, limit = 3L).getOrThrow()
            assertEquals(listOf("e2", "e3", "e4", "e5", "e6"), store.feeds.value["m1"]?.entries?.map { it.id })
            assertEquals("c0", store.feeds.value["m1"]?.beforeCursor)

            // Finding 12: Multi-byte UTF-8 byte-offset clipboard validation + 1 MiB cap + drop across disconnect.
            // "你好" is 6 UTF-8 bytes (2 UTF-16 chars). Wrong offset (2) drops write; right offset (6) succeeds!
            server.sendMessage(HostMessage.Clipboard(ClipboardPush("s1", "clipboard", "你好", offset = 0, more = true)))
            server.sendMessage(HostMessage.Clipboard(ClipboardPush("s1", "clipboard", "WRONG", offset = 2, more = false)))
            delay(40)
            assertNull("Mismatched UTF-8 byte offset must drop clipboard write", store.terminals.value["s1"]?.clipboardText)

            server.sendMessage(HostMessage.Clipboard(ClipboardPush("s1", "clipboard", "你好", offset = 0, more = true)))
            server.sendMessage(HostMessage.Clipboard(ClipboardPush("s1", "clipboard", "世界", offset = 6, more = false)))
            waitUntil { store.terminals.value["s1"]?.clipboardText == "你好世界" }

            // Oversized (> 1 MiB) clipboard write (5 * 220 KiB > 1 MiB) is dropped and does not overwrite valid clipboard.
            val chunkSize = 220 * 1024
            val chunkText = "a".repeat(chunkSize)
            for (i in 0 until 5) {
                val more = i < 4
                server.sendMessage(
                    HostMessage.Clipboard(
                        ClipboardPush("s1", "clipboard", chunkText, offset = i.toLong() * chunkSize, more = more),
                    ),
                )
                delay(20)
            }
            delay(40)
            assertEquals("你好世界", store.terminals.value["s1"]?.clipboardText)

            // Abandoned partial write before disconnect must NOT complete on next socket!
            server.sendMessage(HostMessage.Clipboard(ClipboardPush("s1", "clipboard", "stale-", offset = 0, more = true)))
            delay(30)
            client.disconnect()
            client.connect(listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920))), keys).getOrThrow()
            host.activeServerSessions.last().sendMessage(
                HostMessage.Clipboard(ClipboardPush("s1", "clipboard", "tail", offset = 6, more = false)),
            )
            delay(40)
            assertEquals("你好世界", store.terminals.value["s1"]?.clipboardText)

            client.disconnect()
            client.close()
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
