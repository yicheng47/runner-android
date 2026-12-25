package com.wycstudios.runner.android.stores

import com.wycstudios.runner.android.models.Account
import com.wycstudios.runner.android.models.ComputerRoutePolicy
import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.DirectProbeFailureKind
import com.wycstudios.runner.android.models.Fingerprint
import com.wycstudios.runner.android.models.RELAY_CLIENT_SUBPROTOCOL
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.Secret
import com.wycstudios.runner.android.models.companion.Catalog
import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.CompanionJson
import com.wycstudios.runner.android.models.companion.ControlMode
import com.wycstudios.runner.android.models.companion.FeedContent
import com.wycstudios.runner.android.models.companion.FeedEntry
import com.wycstudios.runner.android.models.companion.FeedPage
import com.wycstudios.runner.android.models.companion.HostMessage
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.Pong
import com.wycstudios.runner.android.models.companion.ResultMessage
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SessionStatus
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.Welcome
import com.wycstudios.runner.android.services.account.AccountService
import com.wycstudios.runner.android.services.account.HttpJsonResponse
import com.wycstudios.runner.android.services.account.JsonHttpClient
import com.wycstudios.runner.android.services.channel.X25519KeyPair
import com.wycstudios.runner.android.services.connection.HostClient
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.connection.RouteTarget
import com.wycstudios.runner.android.services.connection.TransportFrame
import com.wycstudios.runner.android.services.connection.WebSocketConnection
import com.wycstudios.runner.android.services.connection.WebSocketDialRequest
import com.wycstudios.runner.android.services.connection.WebSocketDialResult
import com.wycstudios.runner.android.services.connection.WebSocketDialer
import com.wycstudios.runner.android.services.keepalive.KeepAliveController
import com.wycstudios.runner.android.services.keepalive.KeepAliveStatus
import com.wycstudios.runner.android.services.keystore.AccountCredential
import com.wycstudios.runner.android.services.keystore.LocalComputerStore
import com.wycstudios.runner.android.services.keystore.LocalDirectory
import com.wycstudios.runner.android.services.keystore.PairedHostKeys
import com.wycstudios.runner.android.services.keystore.RelayRef
import com.wycstudios.runner.android.services.keystore.SecretStore
import com.wycstudios.runner.android.testsupport.FakeRunnerHost
import com.wycstudios.runner.android.testsupport.InMemorySecretStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class SmoothHostSwitchingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val unusedHttp = object : JsonHttpClient {
        override suspend fun postJson(url: String, bodyJson: String, bearerToken: Secret?): Result<HttpJsonResponse> =
            error("Hosted HTTP should not be invoked")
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

    private fun sampleOverview(title: String): Overview = Overview(
        projects = emptyList(),
        tabs = emptyList(),
        missions = emptyList(),
        sessions = mapOf(
            "s-$title" to Session(
                kind = SessionKind.Chat,
                title = title,
                status = SessionStatus(status = Status.Idle, unread = false),
            ),
        ),
    )

    private fun sampleCatalog(): Catalog = Catalog(
        roles = emptyList(),
        runtimes = emptyList(),
        accounts = emptyList(),
        activeAccount = "",
        crews = emptyList(),
        projects = emptyList(),
        recentFolders = emptyList(),
    )

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun immediateSelectionFlipAvoidsStaleOfflineFlashAndHandlesRapidAtoBtoC() = runTest {
        val hostA = FakeRunnerHost(welcome = Welcome(1, "Host A", "0.22.0", "macos"))
        val hostB = FakeRunnerHost(welcome = Welcome(1, "Host B", "0.22.0", "macos"))
        val hostC = FakeRunnerHost(welcome = Welcome(1, "Host C", "0.22.0", "macos"))
        val hostOff = FakeRunnerHost(welcome = Welcome(1, "Host Off", "0.22.0", "macos"))

        val secrets = InMemorySecretStore().apply {
            putHostKeys(pairKeysFor(hostA))
            putHostKeys(pairKeysFor(hostB))
            putHostKeys(pairKeysFor(hostC))
            putHostKeys(pairKeysFor(hostOff))
        }
        val dir = tempFolder.newFolder("rapid-abc")
        val local = LocalComputerStore(dir, persistScope = backgroundScope, persistDispatcher = StandardTestDispatcher(testScheduler)).apply {
            upsertPaired(hostA.fingerprint, "Host A", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.10", 41920))
            upsertPaired(hostB.fingerprint, "Host B", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.11", 41920))
            upsertPaired(hostC.fingerprint, "Host C", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.12", 41920))
            upsertPaired(hostOff.fingerprint, "Host Off", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.13", 41920))
            setTurnedOff(hostOff.fingerprint, true)
        }
        val gateB = CompletableDeferred<Unit>()
        val dialBStarted = CompletableDeferred<Unit>()
        val gateC = CompletableDeferred<Unit>()
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult = when {
                request.url.contains("192.168.1.10") -> WebSocketDialResult.Connected(hostA.acceptConnection(backgroundScope))
                request.url.contains("192.168.1.11") -> {
                    dialBStarted.complete(Unit)
                    gateB.await()
                    WebSocketDialResult.Connected(hostB.acceptConnection(backgroundScope))
                }
                request.url.contains("192.168.1.12") -> {
                    gateC.await()
                    WebSocketDialResult.Connected(hostC.acceptConnection(backgroundScope))
                }
                else -> WebSocketDialResult.Failed(ConnectException("unexpected"), DirectProbeFailureKind.Unreachable)
            }
        }
        val hosts = Hosts(
            secrets,
            local,
            AccountStore(secrets, AccountService(unusedHttp)),
            PreferencesStore(dir),
            dialer,
            backgroundScope,
            closeSettleTimeoutMs = 500L,
        )

        hosts.openHost(hostA.fingerprint).getOrThrow()
        assertEquals(hostA.fingerprint, hosts.openSessionsHost.value)
        assertTrue(hosts.activeConnectionState.value.second is HostConnectionState.Connected)

        val observedTransitions = CopyOnWriteArrayList<Pair<String?, HostConnectionState>>()
        val collector = backgroundScope.launch {
            hosts.activeConnectionState.collect { observedTransitions.add(it) }
        }
        runCurrent()
        observedTransitions.clear()

        // Tap B: selection & Connecting state flip synchronously on the caller's frame.
        val openB = hosts.requestOpenHost(hostB.fingerprint)
        assertEquals(hostB.fingerprint, hosts.openSessionsHost.value)
        assertEquals(hostB.fingerprint to HostConnectionState.Connecting, hosts.activeConnectionState.value)
        assertTrue(hosts.hostStoreFor(hostB.fingerprint).isLoadingOverview.value)
        assertEquals(hostB.fingerprint, local.current.selectedFingerprint)

        // Let B start dialing (closing A in the process), then tap C before B finishes!
        runCurrent()
        assertTrue(dialBStarted.isCompleted)
        val openC = hosts.requestOpenHost(hostC.fingerprint)
        assertEquals(hostC.fingerprint, hosts.openSessionsHost.value)
        assertEquals(hostC.fingerprint to HostConnectionState.Connecting, hosts.activeConnectionState.value)
        assertTrue(hosts.hostStoreFor(hostC.fingerprint).isLoadingOverview.value)

        // Release both B and C; B's cancelled dial must never overwrite C.
        gateB.complete(Unit)
        gateC.complete(Unit)
        openB.join()
        openC.join()
        runCurrent()

        assertEquals(hostC.fingerprint, hosts.openSessionsHost.value)
        assertEquals(hostC.fingerprint, hosts.activeConnectionState.value.first)
        assertTrue(hosts.activeConnectionState.value.second is HostConnectionState.Connected)
        assertTrue(
            "Must never flash (Host A, Disconnected) or (null, Disconnected) during interactive switch: $observedTransitions",
            observedTransitions.none { (fp, st) ->
                (fp == hostA.fingerprint || fp == null) && st is HostConnectionState.Disconnected
            },
        )

        // Switching to a turned-off host enters immediate terminal state (no Connecting flash or skeleton).
        observedTransitions.clear()
        val openOff = hosts.requestOpenHost(hostOff.fingerprint)
        assertEquals(hostOff.fingerprint, hosts.openSessionsHost.value)
        assertFalse(hosts.hostStoreFor(hostOff.fingerprint).isLoadingOverview.value)
        assertFalse(hosts.activeConnectionState.value.second is HostConnectionState.Connecting)
        openOff.join()
        runCurrent()
        assertEquals(hostOff.fingerprint, hosts.openSessionsHost.value)
        assertFalse(hosts.sessions.value.isLoadingSessions)

        collector.cancel()
        hosts.openHost(null)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun interactiveSwitchSkipsCloseSettleWhenNoTerminalsAttachedAndFlushesDetachWhenAttached() = runTest {
        val hostA = FakeRunnerHost(welcome = Welcome(1, "Host A", "0.22.0", "macos"))
        val hostB = FakeRunnerHost(welcome = Welcome(1, "Host B", "0.22.0", "macos"))
        val secrets = InMemorySecretStore().apply {
            putHostKeys(pairKeysFor(hostA))
            putHostKeys(pairKeysFor(hostB))
        }
        val dir = tempFolder.newFolder("fast-teardown")
        val local = LocalComputerStore(dir, persistScope = backgroundScope, persistDispatcher = StandardTestDispatcher(testScheduler)).apply {
            upsertPaired(hostA.fingerprint, "Host A", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.20", 41920))
            upsertPaired(hostB.fingerprint, "Host B", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.21", 41920))
        }

        class UnresponsiveCloseConnection(private val delegate: WebSocketConnection) : WebSocketConnection {
            private val heldIncoming = Channel<TransportFrame>(Channel.UNLIMITED)
            val cancelled = AtomicBoolean(false)

            init {
                backgroundScope.launch {
                    for (frame in delegate.incoming) {
                        if (frame is TransportFrame.Closed) {
                            // Simulate a silent peer that never replies to the WebSocket Close frame.
                            continue
                        }
                        heldIncoming.trySend(frame)
                    }
                }
            }

            override val incoming: ReceiveChannel<TransportFrame> = heldIncoming
            override suspend fun send(bytes: ByteArray): Boolean = delegate.send(bytes)
            override fun close(code: Int, reason: String) = delegate.close(code, reason)
            override fun cancel() {
                cancelled.set(true)
                delegate.cancel()
                heldIncoming.close()
            }
        }

        val lastConnA = CopyOnWriteArrayList<UnresponsiveCloseConnection>()
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult = when {
                request.url.contains("192.168.1.20") -> {
                    val conn = UnresponsiveCloseConnection(hostA.acceptConnection(backgroundScope))
                    lastConnA.add(conn)
                    WebSocketDialResult.Connected(conn)
                }
                request.url.contains("192.168.1.21") -> WebSocketDialResult.Connected(hostB.acceptConnection(backgroundScope))
                else -> WebSocketDialResult.Failed(ConnectException("unknown"), DirectProbeFailureKind.Unreachable)
            }
        }
        val hosts = Hosts(
            secrets,
            local,
            AccountStore(secrets, AccountService(unusedHttp)),
            PreferencesStore(dir),
            dialer,
            backgroundScope,
            closeSettleTimeoutMs = 2_000L,
            detachFlushTimeoutMs = 250L,
        )

        // 1. Zero attached terminals: interactive switch A -> B skips the 2,000 ms closeSettleTimeoutMs wait!
        hosts.openHost(hostA.fingerprint).getOrThrow()
        val t0 = testScheduler.currentTime
        hosts.openHost(hostB.fingerprint).getOrThrow()
        val elapsedNoTerm = testScheduler.currentTime - t0
        assertEquals("Interactive switch with 0 attached terminals must not wait for closeSettleTimeoutMs", 0L, elapsedNoTerm)
        assertTrue(lastConnA.last().cancelled.get())
        assertTrue(hostA.receivedClientMessages.none { it is ClientMessage.Detach })

        // 2. With an attached terminal on A (Take control + unsent draft): interactive switch A -> B
        //    flushes Detach before closing A while skipping the 2s settle wait, AND returning to A
        //    at Sessions MUST NOT automatically re-Attach A's retired terminal while retaining its draft!
        hosts.openHost(hostA.fingerprint).getOrThrow()
        val storeA = hosts.hostStoreFor(hostA.fingerprint)
        storeA.attachTerminal("s-term", 44, 28, control = ControlMode.Take).getOrThrow()
        storeA.updateDraft("s-term", "keep-after-retire")
        hostA.receivedClientMessages.clear()

        val t1 = testScheduler.currentTime
        hosts.openHost(hostB.fingerprint).getOrThrow()
        val elapsedWithTerm = testScheduler.currentTime - t1
        assertTrue("Switch with attached terminal must skip 2s settle wait (elapsed=$elapsedWithTerm)", elapsedWithTerm < 500L)
        assertTrue(
            "Interactive switch with attached terminal must flush Detach (PR #30 invariant)",
            hostA.receivedClientMessages.any { it is ClientMessage.Detach && it.request.session == "s-term" },
        )
        assertTrue("Retiring A must clear desired terminal attachments", storeA.attachedTerminalIds().isEmpty())
        assertEquals("keep-after-retire", storeA.terminals.value["s-term"]?.draftText)

        // Return to A at Sessions without reopening any terminal -> 0 automatic Attach RPCs!
        hostA.receivedClientMessages.clear()
        hosts.openHost(hostA.fingerprint).getOrThrow()
        runCurrent()
        assertTrue(
            "Returning to retired host at Sessions must never auto-Attach previous terminal",
            hostA.receivedClientMessages.none { it is ClientMessage.Attach },
        )
        assertEquals("keep-after-retire", storeA.terminals.value["s-term"]?.draftText)

        // 3. Explicit disconnectActiveHost still preserves settleClose = true (waits closeSettleTimeoutMs).
        val t2 = testScheduler.currentTime
        hosts.disconnectActiveHost()
        val elapsedExplicitDisconnect = testScheduler.currentTime - t2
        assertEquals("Explicit disconnect must retain closeSettleTimeoutMs wait", 2_000L, elapsedExplicitDisconnect)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun hostSwitchRetiresCachedStateAndResetsLoadingEligibilityAcrossRepeatSwitchesAndRetries() = runTest {
        val hostA = FakeRunnerHost(welcome = Welcome(1, "Host A", "0.22.0", "macos"))
        val hostB = FakeRunnerHost(welcome = Welcome(1, "Host B", "0.22.0", "macos"))
        val ovA = sampleOverview("A")
        val catA = sampleCatalog()
        hostA.onClientMessage = { msg, reply ->
            when (msg) {
                is ClientMessage.Overview -> reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(ovA))))
                is ClientMessage.Action -> reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(catA))))
                is ClientMessage.Feed -> reply(
                    HostMessage.Result(
                        ResultMessage(
                            msg.request.id,
                            CompanionJson.encodeToJsonElement(
                                FeedPage(
                                    entries = listOf(FeedEntry("e1", "2026-12-20T00:00:00Z", "coder", emptyList(), FeedContent.Message("hi"))),
                                    before = null,
                                ),
                            ),
                        ),
                    ),
                )
                else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
            }
        }
        val secrets = InMemorySecretStore().apply {
            putHostKeys(pairKeysFor(hostA))
            putHostKeys(pairKeysFor(hostB))
        }
        val dir = tempFolder.newFolder("retire-loading")
        val local = LocalComputerStore(dir, persistScope = backgroundScope, persistDispatcher = StandardTestDispatcher(testScheduler)).apply {
            upsertPaired(hostA.fingerprint, "Host A", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.30", 41920))
            upsertPaired(hostB.fingerprint, "Host B", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.31", 41920))
        }
        var failB = false
        var gateB: CompletableDeferred<Unit>? = null
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult = when {
                request.url.contains("192.168.1.30") -> WebSocketDialResult.Connected(hostA.acceptConnection(backgroundScope))
                request.url.contains("192.168.1.31") -> {
                    gateB?.await()
                    if (failB) {
                        WebSocketDialResult.Failed(ConnectException("offline"), DirectProbeFailureKind.ConnectionRefused)
                    } else {
                        WebSocketDialResult.Connected(hostB.acceptConnection(backgroundScope))
                    }
                }
                else -> WebSocketDialResult.Failed(ConnectException("unknown"), DirectProbeFailureKind.Unreachable)
            }
        }
        val hosts = Hosts(secrets, local, AccountStore(secrets, AccountService(unusedHttp)), PreferencesStore(dir), dialer, backgroundScope)

        // 1. Load overview, catalog, feed, and drafts on Host A.
        hosts.openHost(hostA.fingerprint).getOrThrow()
        val storeA = hosts.hostStoreFor(hostA.fingerprint)
        storeA.refreshOverview().getOrThrow()
        storeA.refreshCatalog().getOrThrow()
        storeA.loadFeedPage("m1").getOrThrow()
        storeA.updateDraft("s1", "keep-term-draft")
        storeA.updateMissionDraft("m1", "keep-mission-draft", listOf("coder"))
        assertFalse(storeA.isLoadingOverview.value)

        // 2. Switch A -> B: A's transient cache (overview, catalog, feeds) is retired while drafts survive!
        hosts.openHost(hostB.fingerprint).getOrThrow()
        assertNull(storeA.overview.value)
        assertNull(storeA.catalog.value)
        assertTrue(storeA.feeds.value.isEmpty())
        assertEquals("keep-term-draft", storeA.terminals.value["s1"]?.draftText)
        assertEquals("keep-mission-draft", storeA.missionDrafts.value["m1"]?.text)
        assertTrue(hosts.hostStoreFor(hostB.fingerprint).isLoadingOverview.value)

        // 3. Repeat switch back B -> A: A shows loading skeleton again cleanly!
        hosts.openHost(hostA.fingerprint).getOrThrow()
        runCurrent()
        assertTrue(storeA.isLoadingOverview.value)
        assertTrue(hosts.sessions.value.isLoadingSessions)
        storeA.refreshOverview().getOrThrow()
        runCurrent()
        assertFalse(storeA.isLoadingOverview.value)

        // 4. Failed open on B resets isLoadingOverview=false; explicit manual retry shows skeleton again!
        failB = true
        assertTrue(hosts.openHost(hostB.fingerprint).isFailure)
        runCurrent()
        val storeB = hosts.hostStoreFor(hostB.fingerprint)
        assertFalse(storeB.isLoadingOverview.value)
        assertFalse(hosts.sessions.value.isLoadingSessions)

        failB = false
        val manualRetryGate = CompletableDeferred<Unit>()
        gateB = manualRetryGate
        val retryJob = hosts.requestOpenHost(hostB.fingerprint)
        runCurrent()
        assertTrue("Manual retry after failure must show skeleton while connecting", storeB.isLoadingOverview.value)
        assertTrue(hosts.sessions.value.isLoadingSessions)
        manualRetryGate.complete(Unit)
        retryJob.join()
        runCurrent()
        assertTrue(storeB.isLoadingOverview.value)

        hosts.openHost(null)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun asyncSelectionPersistenceDoesNotBlockDialAndNeverClobbersNewerSyncWrites() = runTest {
        val dir = tempFolder.newFolder("async-select")
        val fpA = Fingerprint.derive(ByteArray(32) { 1 })
        val fpB = Fingerprint.derive(ByteArray(32) { 2 })
        val fpC = Fingerprint.derive(ByteArray(32) { 3 })

        val writes = CopyOnWriteArrayList<LocalDirectory>()
        val firstAsyncFlushStarted = CompletableDeferred<Unit>()
        val allowFirstAsyncFlush = CompletableDeferred<Unit>()
        val gateNextWrite = AtomicBoolean(false)

        lateinit var store: LocalComputerStore
        store = LocalComputerStore(
            rootDir = dir,
            persistScope = backgroundScope,
            persistDispatcher = StandardTestDispatcher(testScheduler),
            saveOverride = { snapshot ->
                if (gateNextWrite.compareAndSet(true, false)) {
                    firstAsyncFlushStarted.complete(Unit)
                }
                writes.add(snapshot)
                store.saveAtomic(snapshot)
            },
        )
        store.upsertPaired(fpA, "Host A", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.10", 41920))
        store.upsertPaired(fpB, "Host B", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.11", 41920))
        val writesAfterPair = writes.size

        // 1. selectComputer updates in-memory selection immediately without touching disk yet.
        store.selectComputer(fpA)
        assertEquals(fpA, store.current.selectedFingerprint)
        assertEquals("selectComputer must not synchronously flush to disk", writesAfterPair, writes.size)

        // 2. A newer synchronous mutation (setRoutePolicy + upsertPaired + remove) runs BEFORE the
        //    deferred async selection flush executes -> async flush becomes a no-op and never clobbers!
        val customPolicy = ComputerRoutePolicy(disabled = listOf(RouteKind.Lan))
        store.setRoutePolicy(fpA, customPolicy)
        store.upsertPaired(fpC, "Host C", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.12", 41920))
        store.remove(fpB)
        val writesAfterSyncMutations = writes.size

        // Drain the queued async selection flush coroutine!
        runCurrent()
        assertEquals("Superseded async flush must not overwrite newer sync writes", writesAfterSyncMutations, writes.size)

        val reloaded = LocalComputerStore(dir)
        assertEquals(fpC, reloaded.current.selectedFingerprint)
        assertEquals(customPolicy, reloaded.get(fpA)?.routeOverride)
        assertNull(reloaded.get(fpB))
        assertNotNull(reloaded.get(fpC))

        // 3. Pure async selection flush persists cleanly once drained.
        gateNextWrite.set(true)
        store.selectComputer(fpA)
        assertEquals(fpA, store.current.selectedFingerprint)
        runCurrent()
        assertTrue(firstAsyncFlushStarted.isCompleted)
        allowFirstAsyncFlush.complete(Unit)
        assertEquals(fpA, LocalComputerStore(dir).current.selectedFingerprint)
    }

    @Test
    fun concurrentSelectDuringSlowSyncDiskWritePreservesBothMutations(): Unit = runBlocking {
        val dir = tempFolder.newFolder("concurrent-select-sync")
        val fpA = Fingerprint.derive(ByteArray(32) { 10 })
        val fpB = Fingerprint.derive(ByteArray(32) { 11 })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val syncWriteEntered = CompletableDeferred<Unit>()
            val releaseSyncWrite = CompletableDeferred<Unit>()
            val gateSyncWrite = AtomicBoolean(false)

            lateinit var store: LocalComputerStore
            store = LocalComputerStore(
                rootDir = dir,
                persistScope = scope,
                persistDispatcher = Dispatchers.IO,
                saveOverride = { snapshot ->
                    if (gateSyncWrite.compareAndSet(true, false)) {
                        syncWriteEntered.complete(Unit)
                        runBlocking { releaseSyncWrite.await() }
                    }
                    store.saveAtomic(snapshot)
                },
            )
            store.upsertPaired(fpA, "Host A", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.10", 41920))
            store.upsertPaired(fpB, "Host B", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.11", 41920))

            // Start a slow synchronous route policy write on IO thread.
            gateSyncWrite.set(true)
            val policy = ComputerRoutePolicy(disabled = listOf(RouteKind.Tailscale))
            val policyJob = scope.launch {
                store.setRoutePolicy(fpA, policy)
            }
            syncWriteEntered.await()

            // While diskLock is held by setRoutePolicy, selectComputer(fpA) returns IMMEDIATELY without blocking!
            store.selectComputer(fpA)
            assertEquals(fpA, store.current.selectedFingerprint)

            releaseSyncWrite.complete(Unit)
            policyJob.join()
            store.flushPendingWrites()

            val reloaded = LocalComputerStore(dir)
            assertEquals(fpA, reloaded.current.selectedFingerprint)
            assertEquals(policy, reloaded.get(fpA)?.routeOverride)
        } finally {
            scope.cancel()
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun standbyReachabilityRetainsOutgoingDirectHostCancelsSelectedProbeAndIgnoresLateCompletions() = runTest {
        val hostA = FakeRunnerHost(welcome = Welcome(1, "Host A", "0.22.0", "macos"))
        val hostB = FakeRunnerHost(welcome = Welcome(1, "Host B", "0.22.0", "macos"))
        val hostC = FakeRunnerHost(welcome = Welcome(1, "Host C", "0.22.0", "macos"))
        val secrets = InMemorySecretStore().apply {
            putHostKeys(pairKeysFor(hostA))
            putHostKeys(pairKeysFor(hostB))
            putHostKeys(pairKeysFor(hostC))
        }
        val dir = tempFolder.newFolder("standby-hygiene")
        val local = LocalComputerStore(dir, persistScope = backgroundScope, persistDispatcher = StandardTestDispatcher(testScheduler)).apply {
            upsertPaired(hostA.fingerprint, "Host A", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.40", 41920))
            upsertPaired(hostB.fingerprint, "Host B", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.41", 41920))
            upsertPaired(hostC.fingerprint, "Host C", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.42", 41920))
        }

        val probeBStarted = CompletableDeferred<Unit>()
        val probeBCancelled = AtomicBoolean(false)
        val probeCStarted = CompletableDeferred<Unit>()
        val releaseProbeC = CompletableDeferred<Unit>()
        val standbyProbeBMode = AtomicBoolean(false)
        val probeCDials = AtomicInteger(0)

        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult = when {
                request.url.contains("192.168.1.40") -> WebSocketDialResult.Connected(hostA.acceptConnection(backgroundScope))
                request.url.contains("192.168.1.41") -> {
                    if (standbyProbeBMode.compareAndSet(true, false)) {
                        probeBStarted.complete(Unit)
                        try {
                            CompletableDeferred<Unit>().await()
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            probeBCancelled.set(true)
                            throw ce
                        }
                    }
                    WebSocketDialResult.Connected(hostB.acceptConnection(backgroundScope))
                }
                request.url.contains("192.168.1.42") -> {
                    probeCDials.incrementAndGet()
                    probeCStarted.complete(Unit)
                    releaseProbeC.await()
                    WebSocketDialResult.Connected(hostC.acceptConnection(backgroundScope))
                }
                else -> WebSocketDialResult.Failed(ConnectException("unknown"), DirectProbeFailureKind.Unreachable)
            }
        }
        val hosts = Hosts(
            secrets,
            local,
            AccountStore(secrets, AccountService(unusedHttp)),
            PreferencesStore(dir),
            dialer,
            backgroundScope,
            monotonicMs = { testScheduler.currentTime },
            standbyProbeMinIntervalMs = 10_000L,
        )

        // Connect to Host A over LAN and populate RTT via ping.
        hosts.openHost(hostA.fingerprint).getOrThrow()
        hosts.activeHostClient()!!.ping().getOrThrow()
        runCurrent()

        // Start a standby probe sweep covering B and C while A is active.
        standbyProbeBMode.set(true)
        val sweep = async { hosts.probeStandbyHosts() }
        probeBStarted.await()
        probeCStarted.await()

        // Switch from A -> B while B's standby probe is in flight and C's probe hasn't finished yet!
        val switchToB = hosts.requestOpenHost(hostB.fingerprint)
        runCurrent()

        // B's in-flight standby probe MUST be cancelled immediately so it doesn't race openHost(B).
        assertTrue("Selecting B must cancel its in-flight standby probe", probeBCancelled.get())
        switchToB.join()
        runCurrent()

        // Outgoing direct Host A retains its verified LAN standby reachability!
        val compA = hosts.computers.value.first { it.fingerprint == hostA.fingerprint }
        assertTrue("Outgoing direct host A should remain online in standby", compA.online)
        assertEquals(RouteKind.Lan, compA.activeRoute)

        // Release C's late sweep completion -> MUST NOT wipe A's seeded standby reachability or clobber active B!
        releaseProbeC.complete(Unit)
        val sweepResult = sweep.await()
        runCurrent()
        assertFalse(hostB.fingerprint in sweepResult)
        assertEquals(RouteKind.Lan, hosts.computers.value.first { it.fingerprint == hostA.fingerprint }.activeRoute)
        assertEquals(RouteKind.Lan, hosts.computers.value.first { it.fingerprint == hostC.fingerprint }.activeRoute)

        // Deduplicated/throttled opportunistic requestProbeStandbyHosts skips hammering fresh dials
        // when all standby hosts already have snapshots within standbyProbeMinIntervalMs.
        val dialsBeforeThrottle = probeCDials.get()
        hosts.requestProbeStandbyHosts().join()
        assertEquals("Throttled standby probe should skip redundant dials", dialsBeforeThrottle, probeCDials.get())

        // Network transition invalidates standby cache so A is no longer blindly marked LAN-reachable.
        hosts.handleNetworkTransition(forceReconnect = true)
        runCurrent()
        assertNull(hosts.computers.value.first { it.fingerprint == hostA.fingerprint }.activeRoute)

        hosts.openHost(null)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun hostClientDirectHeadStartEarlyFallbackRelayFirstAndFastDirectBudgets() = runTest {
        val host = FakeRunnerHost()
        val keys = pairKeysFor(host)
        val cred = Secret("rcc_" + "h".repeat(43))
        val lan = RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.50", 41920))
        val ts = RouteTarget.Direct(RouteKind.Tailscale, DirectEndpoint("100.64.0.50", 41920))
        val relay = RouteTarget.Relay("https://runner.example", "42", cred)

        // 1. Direct head-start: [LAN, Tailscale, Relay], LAN succeeds at 150 ms (< 500 ms) -> LAN wins, 0 Relay dials!
        var relayDialCount = 0
        val headStartDialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult = when {
                request.url.contains("192.168.1.50") -> {
                    delay(150)
                    WebSocketDialResult.Connected(host.acceptConnection(backgroundScope))
                }
                request.url.contains("100.64.0.50") -> {
                    delay(300)
                    WebSocketDialResult.Failed(ConnectException("ts down"), DirectProbeFailureKind.ConnectionRefused)
                }
                else -> {
                    relayDialCount++
                    delay(10)
                    WebSocketDialResult.Connected(host.acceptConnection(backgroundScope), RELAY_CLIENT_SUBPROTOCOL)
                }
            }
        }
        val c1 = HostClient(host.fingerprint, headStartDialer, backgroundScope)
        val t1 = testScheduler.currentTime
        c1.connect(listOf(lan, ts, relay), keys).getOrThrow()
        assertEquals(RouteKind.Lan, (c1.state.value as HostConnectionState.Connected).route)
        assertEquals(0, relayDialCount)
        assertEquals(150L, testScheduler.currentTime - t1)
        c1.disconnect()
        c1.close()

        // 2. Early failure fallback: [LAN, Tailscale, Relay], direct routes fail at 20 ms & 30 ms ->
        //    Relay starts IMMEDIATELY at 30 ms (does NOT wait 500 ms)!
        var relayStartedAt = -1L
        val earlyFallbackDialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult = when {
                request.url.contains("192.168.1.50") -> {
                    delay(20)
                    WebSocketDialResult.Failed(ConnectException("lan down"), DirectProbeFailureKind.ConnectionRefused)
                }
                request.url.contains("100.64.0.50") -> {
                    delay(30)
                    WebSocketDialResult.Failed(ConnectException("ts down"), DirectProbeFailureKind.ConnectionRefused)
                }
                else -> {
                    relayStartedAt = testScheduler.currentTime
                    delay(15)
                    WebSocketDialResult.Connected(host.acceptConnection(backgroundScope), RELAY_CLIENT_SUBPROTOCOL)
                }
            }
        }
        val c2 = HostClient(host.fingerprint, earlyFallbackDialer, backgroundScope)
        val t2 = testScheduler.currentTime
        c2.connect(listOf(lan, ts, relay), keys).getOrThrow()
        assertEquals(RouteKind.Relay, (c2.state.value as HostConnectionState.Connected).route)
        assertEquals("Relay must start immediately once direct routes fail early", 30L, relayStartedAt - t2)
        assertEquals(45L, testScheduler.currentTime - t2)
        c2.disconnect()
        c2.close()

        // 3. Explicit Relay-first order [Relay, LAN, Tailscale] -> Relay starts immediately at 0 ms!
        relayStartedAt = -1L
        val relayFirstDialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult = when {
                request.url.contains("/relay/client") -> {
                    relayStartedAt = testScheduler.currentTime
                    delay(10)
                    WebSocketDialResult.Connected(host.acceptConnection(backgroundScope), RELAY_CLIENT_SUBPROTOCOL)
                }
                else -> {
                    delay(100)
                    WebSocketDialResult.Connected(host.acceptConnection(backgroundScope))
                }
            }
        }
        val c3 = HostClient(host.fingerprint, relayFirstDialer, backgroundScope)
        val t3 = testScheduler.currentTime
        c3.connect(listOf(relay, lan, ts), keys).getOrThrow()
        assertEquals(RouteKind.Relay, (c3.state.value as HostConnectionState.Connected).route)
        assertEquals("Explicit Relay-first must dial with zero delay", 0L, relayStartedAt - t3)
        c3.disconnect()
        c3.close()

        // 4. Hung direct routes: Relay kicks in at 500 ms and wins; without Relay, LAN times out at 2 s & Tailscale at 3 s!
        val seenTimeouts = CopyOnWriteArrayList<Pair<String, Long>>()
        relayStartedAt = -1L
        val hungDirectDialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                seenTimeouts.add(request.url to request.connectTimeoutMs)
                return if (request.url.contains("/relay/client")) {
                    relayStartedAt = testScheduler.currentTime
                    delay(25)
                    WebSocketDialResult.Connected(host.acceptConnection(backgroundScope), RELAY_CLIENT_SUBPROTOCOL)
                } else {
                    CompletableDeferred<WebSocketDialResult>().await()
                }
            }
        }
        val c4 = HostClient(host.fingerprint, hungDirectDialer, backgroundScope)
        val t4 = testScheduler.currentTime
        c4.connect(listOf(lan, ts, relay), keys).getOrThrow()
        assertEquals(RouteKind.Relay, (c4.state.value as HostConnectionState.Connected).route)
        assertEquals(HostClient.DEFAULT_DIRECT_HEAD_START_MS, relayStartedAt - t4)
        assertEquals(HostClient.DEFAULT_LAN_CONNECT_TIMEOUT_MS, seenTimeouts.first { it.first.contains("192.168.1.50") }.second)
        assertEquals(HostClient.DEFAULT_TAILSCALE_CONNECT_TIMEOUT_MS, seenTimeouts.first { it.first.contains("100.64.0.50") }.second)
        assertEquals(HostClient.DEFAULT_RELAY_CONNECT_TIMEOUT_MS, seenTimeouts.first { it.first.contains("/relay/client") }.second)
        c4.disconnect()
        c4.close()

        // Direct-only hung endpoints fail cleanly at Tailscale's 3 s budget (not 10 s) with DirectProbeFailureKind.TimedOut.
        val c5 = HostClient(host.fingerprint, hungDirectDialer, backgroundScope)
        val t5 = testScheduler.currentTime
        assertTrue(c5.connect(listOf(lan, ts), keys).isFailure)
        assertEquals(HostClient.DEFAULT_TAILSCALE_CONNECT_TIMEOUT_MS, testScheduler.currentTime - t5)
        assertEquals(
            DirectProbeFailureKind.TimedOut,
            (c5.state.value as HostConnectionState.Error).directFailureKind,
        )
        c5.close()
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun hostStoreRefreshCatalogIgnoresStaleClientCompletionAndCoalescesInFlightRequests() = runTest {
        val host = FakeRunnerHost()
        var catalogGate = CompletableDeferred<Unit>()
        var catalogRequested = CompletableDeferred<Unit>()
        val catalogRpcs = AtomicInteger(0)
        val cat = sampleCatalog()
        host.onClientMessage = { msg, reply ->
            if (msg is ClientMessage.Action) {
                catalogRpcs.incrementAndGet()
                catalogRequested.complete(Unit)
                backgroundScope.launch {
                    catalogGate.await()
                    reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(cat))))
                }
            }
        }
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult =
                WebSocketDialResult.Connected(host.acceptConnection(backgroundScope))
        }
        val target = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.60", 41920)))
        val keys = pairKeysFor(host)
        val client1 = HostClient(host.fingerprint, dialer, backgroundScope)
        val client2 = HostClient(host.fingerprint, dialer, backgroundScope)
        val store = HostStore(host.fingerprint, backgroundScope)

        store.bindClient(client1)
        client1.connect(target, keys).getOrThrow()

        // 1. Concurrent refreshCatalogIfNeeded() calls share a single in-flight RPC.
        val c1 = async { store.refreshCatalogIfNeeded() }
        val c2 = async { store.refreshCatalogIfNeeded() }
        val c3 = async { store.refreshCatalogIfNeeded() }
        catalogRequested.await()
        runCurrent()
        assertEquals("Concurrent refreshCatalogIfNeeded must coalesce into 1 wire RPC", 1, catalogRpcs.get())
        catalogGate.complete(Unit)
        assertEquals(cat, c1.await().getOrThrow())
        assertEquals(cat, c2.await().getOrThrow())
        assertEquals(cat, c3.await().getOrThrow())
        // Cached hit performs 0 additional RPCs.
        assertEquals(cat, store.refreshCatalogIfNeeded().getOrThrow())
        assertEquals(1, catalogRpcs.get())

        // 2. Stale refreshCatalog() completion from a previous HostClient is ignored after rebind/retire.
        store.retire()
        store.bindClient(client1)
        catalogGate = CompletableDeferred()
        catalogRequested = CompletableDeferred()
        val staleFetch = async { store.refreshCatalog() }
        catalogRequested.await()

        store.bindClient(client2)
        catalogGate.complete(Unit)
        staleFetch.await()

        assertNull("Stale catalog completion from previous HostClient must not populate store", store.catalog.value)

        client1.disconnect()
        client1.close()
        client2.close()
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun selectingCDuringBKeyReadNeverFlapsSelectionPersistsBOrRetiresC() = runTest {
        val hostA = FakeRunnerHost(welcome = Welcome(1, "Host A", "0.22.0", "macos"))
        val hostB = FakeRunnerHost(welcome = Welcome(1, "Host B", "0.22.0", "macos"))
        val hostC = FakeRunnerHost(welcome = Welcome(1, "Host C", "0.22.0", "macos"))
        val baseSecrets = InMemorySecretStore().apply {
            putHostKeys(pairKeysFor(hostA))
            putHostKeys(pairKeysFor(hostB))
            putHostKeys(pairKeysFor(hostC))
        }
        lateinit var hosts: Hosts
        val selectCTriggered = AtomicBoolean(false)
        val secrets = object : SecretStore by baseSecrets {
            override fun getHostKeys(fingerprint: String): PairedHostKeys? {
                val res = baseSecrets.getHostKeys(fingerprint)
                if (fingerprint == hostB.fingerprint && selectCTriggered.compareAndSet(false, true)) {
                    // Simulate selecting C while B's openHostLocked is still inside synchronous getHostKeys(B)!
                    hosts.requestOpenHost(hostC.fingerprint)
                }
                return res
            }
        }
        val dir = tempFolder.newFolder("select-c-during-b-keyread")
        val local = LocalComputerStore(dir, persistScope = backgroundScope, persistDispatcher = StandardTestDispatcher(testScheduler)).apply {
            upsertPaired(hostA.fingerprint, "Host A", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.70", 41920))
            upsertPaired(hostB.fingerprint, "Host B", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.71", 41920))
            upsertPaired(hostC.fingerprint, "Host C", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.72", 41920))
        }
        val dialedUrls = CopyOnWriteArrayList<String>()
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                dialedUrls.add(request.url)
                return when {
                    request.url.contains("192.168.1.70") -> WebSocketDialResult.Connected(hostA.acceptConnection(backgroundScope))
                    request.url.contains("192.168.1.71") -> WebSocketDialResult.Connected(hostB.acceptConnection(backgroundScope))
                    request.url.contains("192.168.1.72") -> WebSocketDialResult.Connected(hostC.acceptConnection(backgroundScope))
                    else -> WebSocketDialResult.Failed(ConnectException("unknown"), DirectProbeFailureKind.Unreachable)
                }
            }
        }
        hosts = Hosts(secrets, local, AccountStore(secrets, AccountService(unusedHttp)), PreferencesStore(dir), dialer, backgroundScope)
        hosts.openHost(hostA.fingerprint).getOrThrow()
        runCurrent()
        dialedUrls.clear()

        val observedHosts = CopyOnWriteArrayList<String?>()
        val observer = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            hosts.openSessionsHost.collect { observedHosts.add(it) }
        }
        assertEquals(listOf(hostA.fingerprint), observedHosts.toList())

        val openB = hosts.requestOpenHost(hostB.fingerprint)
        openB.join()
        runCurrent()

        assertTrue("Test must have triggered C during getHostKeys(B)", selectCTriggered.get())
        assertEquals(
            "openSessionsHost must transition strictly [A, B, C] without flapping back to B",
            listOf(hostA.fingerprint, hostB.fingerprint, hostC.fingerprint),
            observedHosts.toList(),
        )
        assertEquals(hostC.fingerprint, hosts.openSessionsHost.value)
        assertEquals(hostC.fingerprint, local.current.selectedFingerprint)
        assertEquals(hostC.fingerprint, hosts.activeConnectionState.value.first)
        assertTrue(hosts.activeConnectionState.value.second is HostConnectionState.Connected)
        assertTrue("Superseded B must never dial", dialedUrls.none { it.contains("192.168.1.71") })

        observer.cancel()
        hosts.openHost(null)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun keepAliveOffBackgroundDuringPendingHostSwitchClearsConnectingAndRecoversOnForeground() = runTest {
        val hostA = FakeRunnerHost(welcome = Welcome(1, "Host A", "0.22.0", "macos"))
        val hostB = FakeRunnerHost(welcome = Welcome(1, "Host B", "0.22.0", "macos"))
        val secrets = InMemorySecretStore().apply {
            putHostKeys(pairKeysFor(hostA))
            putHostKeys(pairKeysFor(hostB))
        }
        val dir = tempFolder.newFolder("bg-during-pending-switch")
        val local = LocalComputerStore(dir, persistScope = backgroundScope, persistDispatcher = StandardTestDispatcher(testScheduler)).apply {
            upsertPaired(hostA.fingerprint, "Host A", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.80", 41920))
            upsertPaired(hostB.fingerprint, "Host B", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.81", 41920))
        }
        val prefs = PreferencesStore(dir) // keepAliveEnabled = false
        val dialedIps = CopyOnWriteArrayList<String>()
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                dialedIps.add(request.url)
                return when {
                    request.url.contains("192.168.1.80") -> WebSocketDialResult.Connected(hostA.acceptConnection(backgroundScope))
                    request.url.contains("192.168.1.81") -> WebSocketDialResult.Connected(hostB.acceptConnection(backgroundScope))
                    else -> WebSocketDialResult.Failed(ConnectException("unknown"), DirectProbeFailureKind.Unreachable)
                }
            }
        }
        var keepAliveRef: KeepAliveController? = null
        val hosts = Hosts(
            secretStore = secrets,
            localStore = local,
            accountStore = AccountStore(secrets, AccountService(unusedHttp)),
            preferencesStore = prefs,
            dialer = dialer,
            scope = backgroundScope,
            closeSettleTimeoutMs = 50L,
            canAutoReconnect = { keepAliveRef?.allowForegroundAutoReconnect ?: true },
        )
        val keepAlive = KeepAliveController(null, backgroundScope, hosts, prefs).also { keepAliveRef = it }

        // 1. Connected on A -> requestOpenHost(B) -> background with Keep-alive OFF BEFORE B's intent drains!
        keepAlive.onForegroundChanged(true)
        hosts.openHost(hostA.fingerprint).getOrThrow()
        assertTrue(hosts.activeConnectionState.value.second is HostConnectionState.Connected)

        hosts.requestOpenHost(hostB.fingerprint)
        assertEquals(hostB.fingerprint, hosts.openSessionsHost.value)
        assertEquals(hostB.fingerprint to HostConnectionState.Connecting, hosts.activeConnectionState.value)

        // Immediately background (before B's queued intent runs!).
        keepAlive.onForegroundChanged(false)
        runCurrent()
        assertNull("A must be closed in background", hosts.activeHostClient())
        assertFalse(
            "Pending B must not stay stuck in Connecting after background suspend",
            hosts.activeConnectionState.value.second is HostConnectionState.Connecting,
        )
        assertFalse("Pending B loading must clear in background", hosts.hostStoreFor(hostB.fingerprint).isLoadingOverview.value)
        assertTrue("B must not dial while backgrounded", dialedIps.none { it.contains("192.168.1.81") })

        // Return to foreground -> B dials and connects cleanly!
        keepAlive.onForegroundChanged(true)
        runCurrent()
        assertEquals(hostB.fingerprint, hosts.openSessionsHost.value)
        assertEquals(hostB.fingerprint, hosts.activeConnectionState.value.first)
        assertTrue("B must connect on foreground return", hosts.activeConnectionState.value.second is HostConnectionState.Connected)
        assertTrue(dialedIps.any { it.contains("192.168.1.81") })

        // 2. Rapid background -> immediate foreground (cancelling suspend mid-flight) during switch B -> A also recovers!
        hosts.requestOpenHost(hostA.fingerprint)
        keepAlive.onForegroundChanged(false)
        keepAlive.onForegroundChanged(true)
        runCurrent()
        assertEquals(hostA.fingerprint, hosts.openSessionsHost.value)
        assertEquals(hostA.fingerprint, hosts.activeConnectionState.value.first)
        assertTrue("Immediate Home/return during switch must recover target host A", hosts.activeConnectionState.value.second is HostConnectionState.Connected)

        hosts.openHost(null)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun forcedNetworkTransitionInvalidatesBeforeProbingStandbysEvenWhenSelectedHostTurnedOff() = runTest {
        val hostA = FakeRunnerHost(welcome = Welcome(1, "Host A", "0.22.0", "macos"))
        val hostB = FakeRunnerHost(welcome = Welcome(1, "Host B", "0.22.0", "macos"))
        val hostC = FakeRunnerHost(welcome = Welcome(1, "Host C", "0.22.0", "macos"))
        val secrets = InMemorySecretStore().apply {
            putHostKeys(pairKeysFor(hostA))
            putHostKeys(pairKeysFor(hostB))
            putHostKeys(pairKeysFor(hostC))
        }
        val dir = tempFolder.newFolder("net-transition-standby")
        val local = LocalComputerStore(dir, persistScope = backgroundScope, persistDispatcher = StandardTestDispatcher(testScheduler)).apply {
            upsertPaired(hostA.fingerprint, "Host A", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.90", 41920))
            upsertPaired(hostB.fingerprint, "Host B", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.91", 41920))
            upsertPaired(hostC.fingerprint, "Host C", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.92", 41920))
        }
        val dialsB = AtomicInteger(0)
        val dialsC = AtomicInteger(0)
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult = when {
                request.url.contains("192.168.1.90") -> WebSocketDialResult.Connected(hostA.acceptConnection(backgroundScope))
                request.url.contains("192.168.1.91") -> {
                    dialsB.incrementAndGet()
                    WebSocketDialResult.Connected(hostB.acceptConnection(backgroundScope))
                }
                request.url.contains("192.168.1.92") -> {
                    dialsC.incrementAndGet()
                    WebSocketDialResult.Connected(hostC.acceptConnection(backgroundScope))
                }
                else -> WebSocketDialResult.Failed(ConnectException("unknown"), DirectProbeFailureKind.Unreachable)
            }
        }
        val hosts = Hosts(
            secrets,
            local,
            AccountStore(secrets, AccountService(unusedHttp)),
            PreferencesStore(dir),
            dialer,
            backgroundScope,
            monotonicMs = { testScheduler.currentTime },
            standbyProbeMinIntervalMs = 60_000L,
        )
        hosts.setForeground(true)
        hosts.openHost(hostA.fingerprint).getOrThrow()

        // Complete a fresh sweep so the throttle window is active on the old network generation.
        hosts.requestProbeStandbyHosts().join()
        runCurrent()
        assertEquals(1, dialsB.get())
        assertEquals(1, dialsC.get())

        // Queued production forced network transition invalidates FIRST, then runs a fresh standby sweep!
        hosts.requestHandleNetworkTransition(forceReconnect = true, probeStandbyAfter = true).join()
        runCurrent()
        assertEquals("Standby B must be re-probed after forced network transition", 2, dialsB.get())
        assertEquals("Standby C must be re-probed after forced network transition", 2, dialsC.get())
        assertTrue(hosts.computers.value.first { it.fingerprint == hostB.fingerprint }.online)
        assertTrue(hosts.computers.value.first { it.fingerprint == hostC.fingerprint }.online)

        // Even when the selected host A is turned off, forced network transition still invalidates and re-probes standbys!
        hosts.requestSetTurnedOff(hostA.fingerprint, true).join()
        hosts.requestHandleNetworkTransition(forceReconnect = true, probeStandbyAfter = true).join()
        runCurrent()
        assertEquals("Standby B must re-probe even with active host turned off", 3, dialsB.get())
        assertEquals("Standby C must re-probe even with active host turned off", 3, dialsC.get())
        assertTrue(hosts.computers.value.first { it.fingerprint == hostB.fingerprint }.online)
        assertTrue(hosts.computers.value.first { it.fingerprint == hostC.fingerprint }.online)

        hosts.openHost(null)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun manualConnectedOverviewRetryShowsLoadingSkeletonWhileBackgroundRefreshDoesNot() = runTest {
        val host = FakeRunnerHost(welcome = Welcome(1, "Host A", "0.22.0", "macos"))
        val gate = CompletableDeferred<Unit>()
        var failOverview = true
        val ov = sampleOverview("Recovered")
        host.onClientMessage = { msg, reply ->
            if (msg is ClientMessage.Overview) {
                backgroundScope.launch {
                    if (!failOverview) gate.await()
                    if (failOverview) {
                        reply(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                    } else {
                        reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(ov))))
                    }
                }
            }
        }
        val secrets = InMemorySecretStore().apply { putHostKeys(pairKeysFor(host)) }
        val dir = tempFolder.newFolder("manual-overview-retry")
        val local = LocalComputerStore(dir, persistScope = backgroundScope, persistDispatcher = StandardTestDispatcher(testScheduler)).apply {
            upsertPaired(host.fingerprint, "Host A", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.95", 41920))
        }
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult =
                WebSocketDialResult.Connected(host.acceptConnection(backgroundScope))
        }
        val hosts = Hosts(secrets, local, AccountStore(secrets, AccountService(unusedHttp)), PreferencesStore(dir), dialer, backgroundScope)
        hosts.openHost(host.fingerprint).getOrThrow()
        val store = hosts.hostStoreFor(host.fingerprint)

        // First overview fails -> overviewLoadFailed = true, isLoadingOverview = false.
        assertTrue(store.refreshOverview().isFailure)
        assertTrue(store.overviewLoadFailed.value)
        assertFalse(store.isLoadingOverview.value)

        // Manual Retry while connected (showLoadingSkeleton = true) clears error and shows skeleton while in flight.
        failOverview = false
        val cancelledRetry = async { store.refreshOverview(showLoadingSkeleton = true) }
        runCurrent()
        assertFalse(store.overviewLoadFailed.value)
        assertTrue("Manual connected Retry with null overview must enable loading skeleton", store.isLoadingOverview.value)

        // Cancelling a direct refreshOverview(showLoadingSkeleton = true) restores retryable error state instead of wedging loading=true.
        cancelledRetry.cancel()
        runCurrent()
        assertFalse("Cancelled manual retry must not leave loading stuck true", store.isLoadingOverview.value)
        assertTrue("Cancelled manual retry must restore retryable overviewLoadFailed", store.overviewLoadFailed.value)

        // HostStore-scoped requestRefreshOverview(showLoadingSkeleton = true) survives caller navigation and completes cleanly.
        val hostScopedRetry = store.requestRefreshOverview(showLoadingSkeleton = true)
        runCurrent()
        assertFalse(store.overviewLoadFailed.value)
        assertTrue(store.isLoadingOverview.value)

        gate.complete(Unit)
        hostScopedRetry.join()
        runCurrent()
        assertEquals(ov, store.overview.value)
        assertFalse(store.isLoadingOverview.value)
        assertFalse(store.overviewLoadFailed.value)

        hosts.openHost(null)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun idleSleptNetworkChangeInvalidatesStandbyWithoutRedialingActiveHost() = runTest {
        val hostA = FakeRunnerHost(welcome = Welcome(1, "Host A", "0.22.0", "macos"))
        val hostB = FakeRunnerHost(welcome = Welcome(1, "Host B", "0.22.0", "macos"))
        val secrets = InMemorySecretStore().apply {
            putHostKeys(pairKeysFor(hostA))
            putHostKeys(pairKeysFor(hostB))
        }
        val dir = tempFolder.newFolder("idle-slept-net-change")
        val local = LocalComputerStore(dir, persistScope = backgroundScope, persistDispatcher = StandardTestDispatcher(testScheduler)).apply {
            upsertPaired(hostA.fingerprint, "Host A", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.96", 41920))
            upsertPaired(hostB.fingerprint, "Host B", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.97", 41920))
        }
        val prefs = PreferencesStore(dir).apply {
            setKeepAliveEnabled(true)
            setIdleAutoSleepMinutes(15)
        }
        val dialsA = AtomicInteger(0)
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult = when {
                request.url.contains("192.168.1.96") -> {
                    dialsA.incrementAndGet()
                    WebSocketDialResult.Connected(hostA.acceptConnection(backgroundScope))
                }
                request.url.contains("192.168.1.97") -> WebSocketDialResult.Connected(hostB.acceptConnection(backgroundScope))
                else -> WebSocketDialResult.Failed(ConnectException("unknown"), DirectProbeFailureKind.Unreachable)
            }
        }
        var keepAliveRef: KeepAliveController? = null
        val hosts = Hosts(
            secretStore = secrets,
            localStore = local,
            accountStore = AccountStore(secrets, AccountService(unusedHttp)),
            preferencesStore = prefs,
            dialer = dialer,
            scope = backgroundScope,
            clockMs = { testScheduler.currentTime },
            monotonicMs = { testScheduler.currentTime },
            canAutoReconnect = { keepAliveRef?.allowForegroundAutoReconnect ?: true },
        )
        val keepAlive = KeepAliveController(
            context = null,
            scope = backgroundScope,
            hosts = hosts,
            preferencesStore = prefs,
            clockMs = { testScheduler.currentTime },
        ).also { keepAliveRef = it }

        keepAlive.start()
        keepAlive.onForegroundChanged(true)
        hosts.openHost(hostA.fingerprint).getOrThrow()
        hosts.probeStandbyHosts()
        runCurrent()
        assertEquals(RouteKind.Lan, hosts.computers.value.first { it.fingerprint == hostB.fingerprint }.activeRoute)
        assertEquals(1, dialsA.get())

        // Background with Keep-alive ON and advance 15 min so idle auto-sleep disconnects A.
        keepAlive.onForegroundChanged(false)
        advanceTimeBy(15 * 60_000L + 500L)
        runCurrent()
        assertEquals(KeepAliveStatus.IdleSlept, keepAlive.status.value)
        assertFalse(keepAlive.allowNetworkAutoReconnect)
        assertEquals(HostConnectionState.Disconnected, hosts.activeConnectionState.value.second)

        // Forced network change while allowNetworkAutoReconnect == false only invalidates standby cache, never redials A.
        hosts.invalidateStandbyProbesForNetworkChange()
        runCurrent()
        assertEquals("IdleSlept host must not be redialed on network change", 1, dialsA.get())
        assertEquals(HostConnectionState.Disconnected, hosts.activeConnectionState.value.second)
        assertNull(hosts.computers.value.first { it.fingerprint == hostB.fingerprint }.activeRoute)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun policyFailoverSupersededByHostSwitchDuringKeyReadNeverRevertsSelectionOrDialsOldHost() = runTest {
        val hostA = FakeRunnerHost(welcome = Welcome(1, "Host A", "0.22.0", "macos"))
        val hostB = FakeRunnerHost(welcome = Welcome(1, "Host B", "0.22.0", "macos"))
        val baseSecrets = InMemorySecretStore().apply {
            putHostKeys(pairKeysFor(hostA))
            putHostKeys(pairKeysFor(hostB))
        }
        lateinit var hosts: Hosts
        val keyReadsA = AtomicInteger(0)
        val switchTriggered = AtomicBoolean(false)
        val secrets = object : SecretStore by baseSecrets {
            override fun getHostKeys(fingerprint: String): PairedHostKeys? {
                val res = baseSecrets.getHostKeys(fingerprint)
                if (fingerprint == hostA.fingerprint &&
                    keyReadsA.incrementAndGet() == 2 &&
                    switchTriggered.compareAndSet(false, true)
                ) {
                    // Second key read for A happens inside reconcileActiveHost() failover -> select B mid-failover!
                    hosts.requestOpenHost(hostB.fingerprint)
                }
                return res
            }
        }
        val dir = tempFolder.newFolder("failover-superseded-by-switch")
        val local = LocalComputerStore(dir, persistScope = backgroundScope, persistDispatcher = StandardTestDispatcher(testScheduler)).apply {
            upsertPaired(
                hostA.fingerprint,
                "Host A",
                "2026-12-20T00:00:00Z",
                lan = DirectEndpoint("192.168.1.98", 41920),
                tailscale = DirectEndpoint("100.64.0.98", 41920),
            )
            upsertPaired(
                hostB.fingerprint,
                "Host B",
                "2026-12-20T00:00:00Z",
                lan = DirectEndpoint("192.168.1.99", 41920),
            )
        }
        val dialedUrls = CopyOnWriteArrayList<String>()
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                dialedUrls.add(request.url)
                return when {
                    request.url.contains("192.168.1.98") -> WebSocketDialResult.Connected(hostA.acceptConnection(backgroundScope))
                    request.url.contains("100.64.0.98") -> WebSocketDialResult.Connected(hostA.acceptConnection(backgroundScope))
                    request.url.contains("192.168.1.99") -> WebSocketDialResult.Connected(hostB.acceptConnection(backgroundScope))
                    else -> WebSocketDialResult.Failed(ConnectException("unknown"), DirectProbeFailureKind.Unreachable)
                }
            }
        }
        hosts = Hosts(secrets, local, AccountStore(secrets, AccountService(unusedHttp)), PreferencesStore(dir), dialer, backgroundScope)
        hosts.openHost(hostA.fingerprint).getOrThrow()
        runCurrent()
        dialedUrls.clear()

        val observedHosts = CopyOnWriteArrayList<String?>()
        val observer = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            hosts.openSessionsHost.collect { observedHosts.add(it) }
        }
        assertEquals(listOf(hostA.fingerprint), observedHosts.toList())

        // Disable A's active LAN route (leaving Tailscale available) -> reconcileActiveHost fails over,
        // during getHostKeys(A) we select B -> must never revert to A or dial A's Tailscale!
        hosts.requestSetRouteEnabled(hostA.fingerprint, RouteKind.Lan, enabled = false).join()
        runCurrent()

        assertTrue("Test must have triggered switch to B during A failover key read", switchTriggered.get())
        assertEquals(
            "openSessionsHost must transition strictly [A, B] without reverting to A",
            listOf(hostA.fingerprint, hostB.fingerprint),
            observedHosts.toList(),
        )
        assertEquals(hostB.fingerprint, hosts.openSessionsHost.value)
        assertEquals(hostB.fingerprint, hosts.activeConnectionState.value.first)
        assertTrue(hosts.activeConnectionState.value.second is HostConnectionState.Connected)
        assertTrue("Superseded failover must never dial A's Tailscale", dialedUrls.none { it.contains("100.64.0.98") })

        observer.cancel()
        hosts.openHost(null)
    }
}
