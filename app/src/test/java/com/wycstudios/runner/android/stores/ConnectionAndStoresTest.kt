package com.wycstudios.runner.android.stores

import com.wycstudios.runner.android.models.Account
import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.DirectEndpointTestResult
import com.wycstudios.runner.android.models.DirectProbeFailureKind
import com.wycstudios.runner.android.models.Fingerprint
import com.wycstudios.runner.android.models.PairingLink
import com.wycstudios.runner.android.models.RELAY_CLIENT_SUBPROTOCOL
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.Secret
import com.wycstudios.runner.android.models.companion.ActionRequest
import com.wycstudios.runner.android.models.companion.Catalog
import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.ClipboardPush
import com.wycstudios.runner.android.models.companion.Closed
import com.wycstudios.runner.android.models.companion.ClosedReason
import com.wycstudios.runner.android.models.companion.Closing
import com.wycstudios.runner.android.models.companion.ClosingReason
import com.wycstudios.runner.android.models.companion.CompanionJson
import com.wycstudios.runner.android.models.companion.ControlMode
import com.wycstudios.runner.android.models.companion.Controller
import com.wycstudios.runner.android.models.companion.FeedAppended
import com.wycstudios.runner.android.models.companion.FeedContent
import com.wycstudios.runner.android.models.companion.FeedEntry
import com.wycstudios.runner.android.models.companion.FeedPage
import com.wycstudios.runner.android.models.companion.HostMessage
import com.wycstudios.runner.android.models.companion.InputRequest
import com.wycstudios.runner.android.models.companion.Pong
import com.wycstudios.runner.android.models.companion.ResultMessage
import com.wycstudios.runner.android.models.companion.NeedsYouReason
import com.wycstudios.runner.android.models.companion.Output
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.Pane
import com.wycstudios.runner.android.models.companion.Resized
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SessionStatus
import com.wycstudios.runner.android.models.companion.Snapshot
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.StatusPush
import com.wycstudios.runner.android.models.companion.Tab
import com.wycstudios.runner.android.models.companion.TerminalBytes
import com.wycstudios.runner.android.ForegroundLifecycleTracker
import com.wycstudios.runner.android.observeActiveHost
import com.wycstudios.runner.android.services.account.AccountService
import com.wycstudios.runner.android.services.account.HttpJsonResponse
import com.wycstudios.runner.android.services.account.JsonHttpClient
import com.wycstudios.runner.android.services.channel.ChannelReject
import com.wycstudios.runner.android.services.channel.FrameKind
import com.wycstudios.runner.android.services.channel.HostFingerprintMismatchException
import com.wycstudios.runner.android.services.channel.X25519KeyPair
import com.wycstudios.runner.android.services.connection.DirectRoute
import com.wycstudios.runner.android.services.connection.HostClient
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.connection.HostEvent
import com.wycstudios.runner.android.services.connection.RelayCloseCode
import com.wycstudios.runner.android.services.connection.RelayRoute
import com.wycstudios.runner.android.services.connection.RouteDialFailure
import com.wycstudios.runner.android.services.connection.RouteDialResult
import com.wycstudios.runner.android.services.connection.RouteTarget
import com.wycstudios.runner.android.services.connection.TransportFrame
import com.wycstudios.runner.android.services.connection.WebSocketConnection
import com.wycstudios.runner.android.services.connection.WebSocketDialRequest
import com.wycstudios.runner.android.services.connection.WebSocketDialResult
import com.wycstudios.runner.android.services.connection.WebSocketDialer
import com.wycstudios.runner.android.services.keepalive.KeepAliveController
import com.wycstudios.runner.android.services.keystore.AccountCredential
import com.wycstudios.runner.android.services.keystore.LocalComputerStore
import com.wycstudios.runner.android.services.keystore.PairedHostKeys
import com.wycstudios.runner.android.services.keystore.RelayRef
import com.wycstudios.runner.android.services.keystore.SecretStore
import com.wycstudios.runner.android.services.keystore.SecretStoreUnavailableException
import com.wycstudios.runner.android.terminal.Grid
import com.wycstudios.runner.android.terminal.TerminalKey
import com.wycstudios.runner.android.ui.missions.switchMissionAgentSession
import com.wycstudios.runner.android.ui.navigation.AppRouter
import com.wycstudios.runner.android.ui.navigation.Destination
import com.wycstudios.runner.android.testsupport.FakeRunnerHost
import com.wycstudios.runner.android.testsupport.FakeWebSocketPair
import com.wycstudios.runner.android.testsupport.InMemorySecretStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ConnectionAndStoresTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val unusedHttp = object : JsonHttpClient {
        override suspend fun postJson(url: String, bodyJson: String, bearerToken: Secret?): Result<HttpJsonResponse> =
            error("Hosted HTTP should not be invoked in offline direct tests")
    }

    private fun testScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun makePairingSecret(): Secret =
        Secret(Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(24) { 0x33 }))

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
    @OptIn(ExperimentalCoroutinesApi::class)
    fun sessionsWaitOnlyForTheFirstDirectorySyncAndSettleOnEmptyUnpairedOrError() = runTest {
        val unpaired = """{"hosts":[{"id":"42","name":"Studio","fingerprint":"630d cd29 66c4 3366 9112"}]}"""
        for (response in listOf("{}", unpaired, null)) {
            val secrets = InMemorySecretStore()
            secrets.putAccountCredential(AccountCredential("https://runner.example", "1", Secret("test")))
            var gate = CompletableDeferred<Unit>()
            val http = object : JsonHttpClient {
                override suspend fun postJson(url: String, bodyJson: String, bearerToken: Secret?): Result<HttpJsonResponse> {
                    gate.await()
                    return if (response == null) Result.failure(ConnectException("offline"))
                    else Result.success(HttpJsonResponse(200, response))
                }
            }
            val account = AccountStore(secrets, AccountService(http))
            val hosts = sessionsHosts(backgroundScope, secrets, account)
            assertEquals("Finding computers…", hosts.sessions.value.sessionsComputerName)
            assertTrue(hosts.sessions.value.isLoadingSessions)
            val sync = hosts.requestSyncAccountHosts()
            runCurrent()
            assertTrue(hosts.sessions.value.isLoadingSessions)
            gate.complete(Unit)
            sync.join()
            runCurrent()
            assertFalse(hosts.sessions.value.isLoadingSessions)
            assertEquals(response == null, hosts.sessions.value.directoryUnavailable)
            assertEquals("No computer", hosts.sessions.value.sessionsComputerName)
            assertEquals(response == unpaired, hosts.computers.value.any { !it.paired })
            gate = CompletableDeferred()
            val refresh = hosts.requestSyncAccountHosts()
            runCurrent()
            assertFalse(hosts.sessions.value.isLoadingSessions)
            assertEquals(response == null, hosts.sessions.value.directoryUnavailable)
            gate.complete(Unit)
            refresh.join()
            account.signOut()
            runCurrent()
            assertFalse(hosts.sessions.value.isLoadingSessions)
            assertFalse(hosts.sessions.value.directoryUnavailable)
        }
    }

    private fun sessionsHosts(
        scope: CoroutineScope,
        secrets: SecretStore,
        account: AccountStore = AccountStore(secrets, AccountService(unusedHttp)),
        connect: suspend () -> WebSocketDialResult = { error("Unexpected dial") },
    ): Hosts {
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest) = connect()
        }
        return Hosts(secrets, LocalComputerStore(tempFolder.root), account, PreferencesStore(tempFolder.root), dialer, scope)
    }

    private fun saveComputer(host: FakeRunnerHost, secrets: InMemorySecretStore, name: String = "Studio") {
        val keys = pairKeysFor(host)
        secrets.putHostKeys(keys)
        LocalComputerStore(tempFolder.root).upsertPaired(
            host.fingerprint, name, keys.pairedAt, lan = DirectEndpoint("192.168.1.42", 41920),
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun sessionsRememberSelectionAndKeepRowsThroughDisconnectAndReconnect() = runTest {
        val host = FakeRunnerHost()
        val secrets = InMemorySecretStore()
        saveComputer(host, secrets, "Old name")
        saveComputer(FakeRunnerHost(), secrets, "Other computer")
        val previous = sessionsHosts(backgroundScope, secrets) {
            WebSocketDialResult.Connected(host.acceptConnection(backgroundScope))
        }
        previous.openHost(host.fingerprint).getOrThrow()
        previous.disconnectActiveHost()

        var gate = CompletableDeferred<Unit>()
        val hosts = sessionsHosts(backgroundScope, secrets) {
            gate.await()
            WebSocketDialResult.Connected(host.acceptConnection(backgroundScope))
        }
        val store = hosts.hostStoreFor(host.fingerprint)
        assertEquals("Studio", hosts.sessions.value.sessionsComputerName)
        assertTrue(hosts.sessions.value.isLoadingSessions)
        val opening = hosts.requestEnsureOpenHost()
        runCurrent()
        assertEquals(host.fingerprint, hosts.openSessionsHost.value)
        assertEquals(HostConnectionState.Connecting, store.connectionState.value)
        assertTrue(store.isLoadingOverview.value)
        assertTrue(hosts.sessions.value.isLoadingSessions)
        gate.complete(Unit)
        opening.join()
        runCurrent()
        assertTrue(store.connectionState.value is HostConnectionState.Connected)
        assertTrue(store.isLoadingOverview.value)
        assertTrue(hosts.sessions.value.isLoadingSessions)

        val overview = Overview(
            projects = emptyList(),
            tabs = listOf(Tab("t1", name = "Main", pinned = true, panes = Pane.Leaf("s1"), shells = emptyList())),
            missions = emptyList(),
            sessions = mapOf(
                "s1" to Session(kind = SessionKind.Chat, title = "Main", status = SessionStatus(status = Status.Idle, unread = false)),
            ),
        )
        host.onClientMessage = { msg, reply ->
            reply(HostMessage.Result(ResultMessage(msg.requestId()!!, CompanionJson.encodeToJsonElement(overview))))
        }
        store.refreshOverview().getOrThrow()
        runCurrent()
        assertFalse(store.isLoadingOverview.value)
        assertFalse(hosts.sessions.value.isLoadingSessions)
        hosts.disconnectActiveHost()
        runCurrent()
        assertFalse(hosts.sessions.value.isLoadingSessions)
        assertEquals(overview, store.overview.value)
        gate = CompletableDeferred()
        val retry = hosts.requestOpenHost(host.fingerprint)
        runCurrent()
        assertEquals(HostConnectionState.Connecting, store.connectionState.value)
        assertFalse(hosts.sessions.value.isLoadingSessions)
        assertEquals(overview, store.overview.value)
        gate.complete(Unit)
        retry.join()
        runCurrent()
        assertFalse(hosts.sessions.value.isLoadingSessions)
        assertEquals(overview, store.overview.value)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun pausedOrFailedFirstOverviewEndsLoadingAndAPushCanStillPopulateTheList() = runTest {
        val host = FakeRunnerHost()
        val secrets = InMemorySecretStore()
        saveComputer(host, secrets)
        fun newHosts() = sessionsHosts(backgroundScope, secrets) {
            WebSocketDialResult.Connected(host.acceptConnection(backgroundScope))
        }
        val paused = newHosts()
        paused.openHost(host.fingerprint).getOrThrow()
        runCurrent()
        assertTrue(paused.sessions.value.isLoadingSessions)
        host.activeServerSessions.last().sendMessage(HostMessage.ClosingNotice(Closing(ClosingReason.Paused)))
        runCurrent()
        assertTrue(paused.activeConnectionState.value.second is HostConnectionState.Paused)
        assertFalse(paused.sessions.value.isLoadingSessions)
        paused.disconnectActiveHost()

        val hosts = newHosts()
        hosts.openHost(host.fingerprint).getOrThrow()
        val store = hosts.hostStoreFor(host.fingerprint)
        assertTrue(store.isLoadingOverview.value)
        assertFalse(store.overviewLoadFailed.value)
        assertTrue(store.refreshOverview().isFailure)
        runCurrent()
        assertTrue(store.connectionState.value is HostConnectionState.Connected)
        assertTrue(store.overviewLoadFailed.value)
        assertFalse(hosts.sessions.value.isLoadingSessions)
        val empty = Overview(emptyList(), emptyList(), emptyList(), emptyMap())
        host.activeServerSessions.last().sendMessage(HostMessage.OverviewPush(empty))
        runCurrent()
        assertEquals(empty, store.overview.value)
        assertFalse(store.overviewLoadFailed.value)
        assertTrue(store.refreshOverview().isFailure)
        assertFalse(store.overviewLoadFailed.value)
        assertEquals(empty, store.overview.value)
        assertFalse(hosts.sessions.value.isLoadingSessions)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun failedFirstDialEndsLoadingDuringBackoffAndAutomaticRetry() = runTest {
        val host = FakeRunnerHost()
        val secrets = InMemorySecretStore()
        saveComputer(host, secrets)
        var attempts = 0
        val hosts = sessionsHosts(backgroundScope, secrets) {
            if (++attempts > 1) delay(100)
            WebSocketDialResult.Failed(ConnectException("offline"), DirectProbeFailureKind.ConnectionRefused)
        }
        hosts.setForeground(true)
        hosts.requestEnsureOpenHost().join()
        runCurrent()
        assertTrue(hosts.activeConnectionState.value.second is HostConnectionState.Error)
        assertFalse(hosts.sessions.value.isLoadingSessions)
        advanceTimeBy(Hosts.DEFAULT_AUTO_RECONNECT_BASE_DELAY_MS)
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(HostConnectionState.Connecting, hosts.activeConnectionState.value.second)
        assertFalse(hosts.sessions.value.isLoadingSessions)
        advanceTimeBy(101)
        assertFalse(hosts.sessions.value.isLoadingSessions)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun disabledRoutesAndTurnedOffComputerSettleWithoutADial() = runTest {
        val host = FakeRunnerHost()
        val secrets = InMemorySecretStore()
        saveComputer(host, secrets)
        val local = LocalComputerStore(tempFolder.root)
        local.setRouteEnabled(host.fingerprint, RouteKind.Lan, false)
        val hosts = sessionsHosts(backgroundScope, secrets)
        assertFalse(hosts.sessions.value.isLoadingSessions)
        hosts.requestEnsureOpenHost().join()
        runCurrent()
        assertFalse(hosts.sessions.value.isLoadingSessions)
        local.setRouteEnabled(host.fingerprint, RouteKind.Lan, true)
        local.setTurnedOff(host.fingerprint, true)
        val cold = sessionsHosts(backgroundScope, secrets) {
            WebSocketDialResult.Connected(host.acceptConnection(backgroundScope))
        }
        assertFalse(cold.sessions.value.isLoadingSessions)
        cold.requestEnsureOpenHost().join()
        runCurrent()
        assertTrue(cold.sessions.value.computer!!.isTurnedOff)
        assertFalse(cold.sessions.value.isLoadingSessions)
        cold.requestSetTurnedOff(host.fingerprint, false).join()
        runCurrent()
        assertTrue(cold.activeConnectionState.value.second is HostConnectionState.Connected)
        assertTrue(cold.sessions.value.isLoadingSessions)
        assertFalse(cold.hostStoreFor(host.fingerprint).overviewLoadFailed.value)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recoveryShowsOverviewFailureOnlyAfterTheRequestFailsAndClearsItOnRetry() = runTest {
        val host = FakeRunnerHost()
        val secrets = InMemorySecretStore()
        saveComputer(host, secrets)
        val hosts = sessionsHosts(backgroundScope, secrets) {
            WebSocketDialResult.Connected(host.acceptConnection(backgroundScope))
        }
        val store = hosts.hostStoreFor(host.fingerprint)
        hosts.openHost(host.fingerprint).getOrThrow()
        assertTrue(store.refreshOverview().isFailure)
        assertTrue(store.overviewLoadFailed.value)
        hosts.disconnectActiveHost()
        assertFalse(store.overviewLoadFailed.value)
        hosts.openHost(host.fingerprint).getOrThrow()
        runCurrent()
        assertTrue(hosts.sessions.value.isLoadingSessions)
        assertFalse(store.overviewLoadFailed.value)

        val empty = Overview(emptyList(), emptyList(), emptyList(), emptyMap())
        var response = CompletableDeferred<JsonElement>()
        host.onClientMessage = { msg, reply ->
            reply(HostMessage.Result(ResultMessage(msg.requestId()!!, response.await())))
        }
        val failed = async { store.refreshOverview() }
        runCurrent()
        assertFalse(store.overviewLoadFailed.value)
        response.complete(JsonNull)
        assertTrue(failed.await().isFailure)
        assertTrue(store.overviewLoadFailed.value)

        response = CompletableDeferred()
        val retry = async { store.refreshOverview() }
        runCurrent()
        assertFalse(store.overviewLoadFailed.value)
        assertFalse(hosts.sessions.value.isLoadingSessions)
        response.complete(CompanionJson.encodeToJsonElement(empty))
        assertEquals(empty, retry.await().getOrThrow())
        assertFalse(store.overviewLoadFailed.value)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun abortedFirstPairingDoesNotConsumeTheFirstOverviewLoad() = runTest {
        val host = FakeRunnerHost()
        val secret = makePairingSecret()
        val link = PairingLink(host.fingerprint, secret, name = "Studio", lan = "192.168.1.42")
        val hosts = sessionsHosts(backgroundScope, InMemorySecretStore()) {
            WebSocketDialResult.Connected(host.acceptConnection(backgroundScope))
        }
        assertTrue(hosts.pairWithLink(link).isFailure)
        host.pairingSecret = secret.value
        hosts.pairWithLink(link).getOrThrow()
        runCurrent()
        assertTrue(hosts.sessions.value.isLoadingSessions)
        assertFalse(hosts.hostStoreFor(host.fingerprint).overviewLoadFailed.value)
    }

    @Test
    fun relayPinRepairReusesTrustedKeyAndKeepsSavedRoutesAndPairingTime() = runTest {
        val host = FakeRunnerHost(pairingPin = "123456")
        val secrets = signedInSecrets()
        val keys = pairKeysFor(host)
        val trustedKey = host.allowedClientKeys.single()
        secrets.putHostKeys(keys)
        val local = LocalComputerStore(tempFolder.root)
        local.upsertPaired(
            host.fingerprint, "Studio", keys.pairedAt,
            lan = DirectEndpoint("192.168.1.42", 41920),
            tailscale = DirectEndpoint("studio.ts.net", 41920),
        )
        local.setRouteEnabled(host.fingerprint, RouteKind.Lan, enabled = false)
        val before = local.get(host.fingerprint)!!
        val hosts = sessionsHosts(backgroundScope, secrets) {
            WebSocketDialResult.Connected(host.acceptConnection(backgroundScope), RELAY_CLIENT_SUBPROTOCOL)
        }

        hosts.pairWithRelayPin(host.fingerprint, "42", "123456").getOrThrow()

        assertEquals(setOf(trustedKey), host.allowedClientKeys)
        assertEquals(keys, secrets.getHostKeys(host.fingerprint))
        val after = LocalComputerStore(tempFolder.root).get(host.fingerprint)!!
        assertEquals(before.pairedAt, after.pairedAt)
        assertEquals(before.lan, after.lan)
        assertEquals(before.tailscale, after.tailscale)
        assertEquals(before.routeOverride, after.routeOverride)
        assertEquals(RouteKind.Relay, (hosts.activeHostClient()!!.state.value as HostConnectionState.Connected).route)

        val secret = makePairingSecret()
        host.pairingSecret = secret.value
        hosts.pairWithLink(PairingLink(host.fingerprint, secret, tailscale = "studio.ts.net")).getOrThrow()
        assertEquals(setOf(trustedKey), host.allowedClientKeys)
        assertEquals(keys, secrets.getHostKeys(host.fingerprint))
    }

    @Test
    fun relayPinRepairAfterUnknownDeviceRestoresTheSameIdentity() = runTest {
        val host = FakeRunnerHost(pairingPin = "123456")
        val secrets = signedInSecrets()
        saveComputer(host, secrets)
        val keys = secrets.getHostKeys(host.fingerprint)!!
        val trustedKey = host.allowedClientKeys.single()
        host.allowedClientKeys.clear()
        host.rejectAllConnectsWith = ChannelReject.UnknownDevice
        val hosts = sessionsHosts(backgroundScope, secrets) {
            WebSocketDialResult.Connected(host.acceptConnection(backgroundScope), RELAY_CLIENT_SUBPROTOCOL)
        }
        assertTrue(hosts.openHost(host.fingerprint).isFailure)
        assertTrue(hosts.activeHostClient()!!.state.value is HostConnectionState.Revoked)
        assertEquals(keys, secrets.getHostKeys(host.fingerprint))

        host.rejectAllConnectsWith = null
        hosts.pairWithRelayPin(host.fingerprint, "42", "123456").getOrThrow()
        assertEquals(setOf(trustedKey), host.allowedClientKeys)
        assertEquals(keys, secrets.getHostKeys(host.fingerprint))
        assertTrue(hosts.activeHostClient()!!.state.value is HostConnectionState.Connected)
        hosts.openHost(null)
        hosts.openHost(host.fingerprint).getOrThrow()
    }

    @Test
    fun relayPinFirstPairingSavesAFreshKeyForThisHost() = runTest {
        val secrets = signedInSecrets()
        val other = FakeRunnerHost()
        saveComputer(other, secrets)
        val host = FakeRunnerHost(pairingPin = "123456")
        val hosts = sessionsHosts(backgroundScope, secrets) {
            WebSocketDialResult.Connected(host.acceptConnection(backgroundScope), RELAY_CLIENT_SUBPROTOCOL)
        }
        assertNull(secrets.getHostKeys(host.fingerprint))
        hosts.pairWithRelayPin(host.fingerprint, "42", "123456").getOrThrow()
        val saved = secrets.getHostKeys(host.fingerprint)!!.clientKeyPair()
        assertEquals(Fingerprint.encodeKey(saved.publicKeyCopy()), host.allowedClientKeys.single())
        saved.zeroize()
        assertNotEquals(other.allowedClientKeys.single(), host.allowedClientKeys.single())
    }

    @Test
    fun relayPinKeyReadFailureKeepsActiveClientAndDoesNotDial() = runTest {
        val host = FakeRunnerHost(pairingPin = "123456")
        val secrets = signedInSecrets()
        saveComputer(host, secrets)
        val saved = secrets.getHostKeys(host.fingerprint)!!
        val unavailable = SecretStoreUnavailableException("Vault unavailable")
        var failRead = false
        val store = object : SecretStore by secrets {
            override fun getHostKeys(fingerprint: String): PairedHostKeys? {
                if (failRead) throw unavailable
                return secrets.getHostKeys(fingerprint)
            }
        }
        var dials = 0
        val hosts = sessionsHosts(backgroundScope, store) {
            dials++
            WebSocketDialResult.Connected(host.acceptConnection(backgroundScope))
        }
        hosts.openHost(host.fingerprint).getOrThrow()
        val active = hosts.activeHostClient()!!
        failRead = true
        assertSame(unavailable, hosts.pairWithRelayPin(host.fingerprint, "42", "123456").exceptionOrNull())
        assertEquals(saved, secrets.getHostKeys(host.fingerprint))

        failRead = false
        val corrupt = saved.copy(clientPrivateKeyBase64 = "invalid")
        secrets.putHostKeys(corrupt)
        val link = PairingLink(host.fingerprint, makePairingSecret(), lan = "192.168.1.42")
        assertTrue(hosts.pairWithRelayPin(host.fingerprint, "42", "123456").exceptionOrNull() is IllegalStateException)
        assertTrue(hosts.pairWithLink(link).exceptionOrNull() is IllegalStateException)
        assertEquals(corrupt, secrets.getHostKeys(host.fingerprint))
        assertEquals(1, dials)
        assertSame(active, hosts.activeHostClient())
        assertTrue(active.state.value is HostConnectionState.Connected)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun failedAndCancelledRelayPinRepairKeepKeysAndRestoreActiveHost() = runTest {
        val host = FakeRunnerHost()
        val secrets = signedInSecrets()
        saveComputer(host, secrets)
        val saved = secrets.getHostKeys(host.fingerprint)!!
        var pending: FakeWebSocketPair? = null
        val hosts = sessionsHosts(backgroundScope, secrets) {
            WebSocketDialResult.Connected(pending?.client ?: host.acceptConnection(backgroundScope))
        }
        hosts.openHost(host.fingerprint).getOrThrow()
        assertTrue(hosts.pairWithRelayPin(host.fingerprint, "42", "123456").isFailure)
        runCurrent()
        assertEquals(saved, secrets.getHostKeys(host.fingerprint))
        assertEquals(host.fingerprint, hosts.openSessionsHost.value)
        assertTrue(hosts.activeHostClient()!!.state.value is HostConnectionState.Connected)

        val socket = FakeWebSocketPair()
        pending = socket
        val pairing = async { hosts.pairWithRelayPin(host.fingerprint, "42", "123456") }
        runCurrent()
        assertTrue(socket.server.incoming.tryReceive().isSuccess)
        pending = null
        pairing.cancelAndJoin()
        runCurrent()
        assertTrue(socket.closed.get())
        assertEquals(saved, secrets.getHostKeys(host.fingerprint))
        assertEquals(host.fingerprint, hosts.openSessionsHost.value)
        assertTrue(hosts.activeHostClient()!!.state.value is HostConnectionState.Connected)
    }

    private fun signedInSecrets() = InMemorySecretStore().apply {
        putAccountCredential(AccountCredential("https://runner.example", "1", Secret("test")))
    }

    @Test
    fun directAndRelayRouteFormattingHeadersRetryAfterAndCloseCodes(): Unit = runBlocking {
        assertEquals("ws://192.168.1.42:41920/runner/v1/channel", DirectRoute.buildRequest(DirectEndpoint("192.168.1.42", 41920)).url)
        assertEquals("ws://[fd7a:115c:a1e0::1]:41920/runner/v1/channel", DirectRoute.buildRequest(DirectEndpoint("fd7a:115c:a1e0::1", 41920)).url)

        val cred = Secret("rcc_" + "x".repeat(43))
        val relayReq = RelayRoute.buildRequest("https://runner.example", "42", cred).getOrThrow()
        assertEquals("wss://runner.example/relay/client?host=42", relayReq.url)
        assertEquals(RELAY_CLIENT_SUBPROTOCOL, relayReq.subprotocol)
        assertEquals("Bearer ${cred.value}", relayReq.headers["Authorization"])
        assertFalse(relayReq.toString().contains(cred.value))

        // HTTP 429 honors Retry-After (and defaults to 60s when absent).
        val rateLimited = RelayRoute.classifyHttpRefusal(429, 17L)
        assertEquals(17L, rateLimited.retryAfterSeconds)
        assertEquals("rate_limited", rateLimited.code)
        assertEquals(60L, RelayRoute.classifyHttpRefusal(429, null).retryAfterSeconds)

        // Relay close codes 4401, 4404, 4409, 4426, 4429 classify cleanly.
        val scope = testScope()
        try {
            val expectedCodes = listOf(
                4401 to RelayCloseCode.Unauthenticated,
                4404 to RelayCloseCode.NotFound,
                4409 to RelayCloseCode.Offline,
                4426 to RelayCloseCode.UnsupportedVersion,
                4429 to RelayCloseCode.ChannelLimit,
            )
            for ((code, expected) in expectedCodes) {
                assertEquals(expected, RelayCloseCode.fromCode(code))
                val dialer = object : WebSocketDialer {
                    override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                        val pair = FakeWebSocketPair()
                        pair.server.close(code, "")
                        return WebSocketDialResult.Connected(pair.client, RELAY_CLIENT_SUBPROTOCOL)
                    }
                }
                val host = FakeRunnerHost()
                val keys = pairKeysFor(host)
                val client = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
                val res = client.connect(
                    listOf(RouteTarget.Relay("https://runner.example", "42", cred)),
                    keys,
                )
                assertTrue("Expected failure for close code $code", res.isFailure)
                val state = client.state.value
                if (code == 4401) {
                    assertTrue(state is HostConnectionState.RelaySignedOut)
                } else {
                    assertEquals(expected, (state as HostConnectionState.Error).relayCloseCode)
                }
                client.close()
            }

            // Relay dialer HTTP refusal propagation
            val refusedDialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest) = WebSocketDialResult.HttpRefused(429, 30L)
            }
            val refused = RelayRoute.dial(refusedDialer, "https://runner.example", "42", cred) as RouteDialResult.Failed
            assertEquals(30L, (refused.failure as RouteDialFailure.RelayHttpRefused).retryAfterSeconds)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sequentialPairingVersusConcurrentReconnectRaceAndHigherRouteUpgrade(): Unit = runBlocking {
        val scope = testScope()
        try {
            val secret = makePairingSecret()
            val host = FakeRunnerHost(pairingSecret = secret.value)
            val dialOrder = CopyOnWriteArrayList<String>()
            val concurrentActive = AtomicInteger(0)
            val maxConcurrentDuringPair = AtomicInteger(0)

            val pairDialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    val now = concurrentActive.incrementAndGet()
                    maxConcurrentDuringPair.accumulateAndGet(now, ::maxOf)
                    dialOrder.add(request.url)
                    try {
                        return if (request.url.contains("192.168.1.42")) {
                            delay(40)
                            WebSocketDialResult.Failed(SocketTimeoutException("lan down"), DirectProbeFailureKind.TimedOut)
                        } else {
                            WebSocketDialResult.Connected(host.acceptConnection(scope))
                        }
                    } finally {
                        concurrentActive.decrementAndGet()
                    }
                }
            }

            val secretStore = InMemorySecretStore()
            val localStore = LocalComputerStore(tempFolder.newFolder("pair-seq"))
            val prefs = PreferencesStore(tempFolder.newFolder("pair-prefs"))
            val accountStore = AccountStore(secretStore, AccountService(unusedHttp))
            val hosts = Hosts(secretStore, localStore, accountStore, prefs, pairDialer, scope, closeSettleTimeoutMs = 50L)

            val link = PairingLink(
                fingerprint = host.fingerprint,
                secret = secret,
                name = "Studio",
                lan = "192.168.1.42",
                tailscale = "100.64.0.9",
            )
            val paired = hosts.pairWithLink(link).getOrThrow()
            assertEquals(host.fingerprint, paired.fingerprint)
            assertEquals(1, maxConcurrentDuringPair.get())
            assertEquals(
                listOf("ws://192.168.1.42:41920/runner/v1/channel", "ws://100.64.0.9:41920/runner/v1/channel"),
                dialOrder.toList(),
            )
            assertEquals(RouteKind.Tailscale, (hosts.activeHostClient()?.state?.value as HostConnectionState.Connected).route)
            assertNull((hosts.activeHostClient()?.state?.value as HostConnectionState.Connected).rttMs)
            assertNotNull(secretStore.getHostKeys(host.fingerprint))

            // Verify fingerprint mismatch fails pairing and does not overwrite keys.
            val impostor = FakeRunnerHost(pairingSecret = secret.value)
            val impostorDialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest) =
                    WebSocketDialResult.Connected(impostor.acceptConnection(scope))
            }
            val mismatchClient = HostClient(host.fingerprint, impostorDialer, scope, closeSettleTimeoutMs = 50L)
            val mismatchErr = mismatchClient.pair(
                routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920))),
                keys = X25519KeyPair.generate(),
                mode = com.wycstudios.runner.android.services.channel.PairMode.Link,
                secret = secret,
                deviceName = "Pixel",
                expectedHostFingerprint = host.fingerprint,
            ).exceptionOrNull()
            assertTrue(mismatchErr is HostFingerprintMismatchException)
            mismatchClient.close()

            // Now test concurrent reconnect race: LAN slow (300ms), Relay fast (10ms) -> Relay wins first.
            val cred = Secret("rcc_" + "b".repeat(43))
            val raceConcurrent = AtomicInteger(0)
            val maxRaceConcurrent = AtomicInteger(0)
            var lanFast = false
            val raceDialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    val now = raceConcurrent.incrementAndGet()
                    maxRaceConcurrent.accumulateAndGet(now, ::maxOf)
                    try {
                        return when {
                            request.url.contains("192.168.1.42") -> {
                                if (!lanFast) delay(300)
                                WebSocketDialResult.Connected(host.acceptConnection(scope))
                            }
                            request.url.contains("/relay/client") -> {
                                delay(10)
                                WebSocketDialResult.Connected(host.acceptConnection(scope), RELAY_CLIENT_SUBPROTOCOL)
                            }
                            else -> {
                                delay(300)
                                WebSocketDialResult.Failed(ConnectException("refused"), DirectProbeFailureKind.ConnectionRefused)
                            }
                        }
                    } finally {
                        raceConcurrent.decrementAndGet()
                    }
                }
            }

            val keys = secretStore.getHostKeys(host.fingerprint)!!
            val clock = AtomicLong(1_000L)
            val client = HostClient(
                fingerprint = host.fingerprint,
                dialer = raceDialer,
                parentScope = scope,
                directHeadStartMs = 50L,
                monotonicMs = { clock.get() },
                closeSettleTimeoutMs = 50L,
            )
            val orderedTargets = listOf(
                RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)),
                RouteTarget.Direct(RouteKind.Tailscale, DirectEndpoint("100.64.0.9", 41920)),
                RouteTarget.Relay("https://runner.example", "42", cred),
            )
            client.connect(orderedTargets, keys).getOrThrow()
            assertTrue("Reconnect race should dial concurrently", maxRaceConcurrent.get() >= 2)
            assertEquals(RouteKind.Relay, (client.state.value as HostConnectionState.Connected).route)

            // Ping RTT measurement with controlled clock
            val pingDeferred = scope.run {
                clock.set(2_000L)
                val origHandler = host.onClientMessage
                host.onClientMessage = { msg, reply ->
                    if (msg is ClientMessage.Ping) clock.set(2_014L)
                    origHandler(msg, reply)
                }
                client.ping()
            }
            assertEquals(14, pingDeferred.getOrThrow())
            assertEquals(14, (client.state.value as HostConnectionState.Connected).rttMs)

            // Bind a HostStore with a draft and attached terminal, then verify higher-route upgrade
            // preserves HostStore state AND updates activeConnectionId so post-upgrade detach +
            // same-route reattach delivers fresh Snapshot, Output, and Resized without discarding them.
            val hostStore = HostStore(host.fingerprint, scope, viewportDebounceMs = 30L)
            hostStore.bindClient(client)
            hostStore.updateDraft("s1", "unsent CJK draft 你好")
            hostStore.attachTerminal("s1", 44, 28, 9, 18, control = ControlMode.Take).getOrThrow()
            host.activeServerSessions.last().sendMessage(
                HostMessage.ResizedPush(Resized("s1", seq = 1L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You)),
            )
            waitUntil { hostStore.terminals.value["s1"]?.controller == Controller.You }

            // LAN recovers -> higher-route probe upgrades Relay -> LAN seamlessly.
            host.receivedClientMessages.clear()
            lanFast = true
            val upgraded = client.probeHigherPriorityRoutes(orderedTargets, keys)
            assertEquals(RouteKind.Lan, upgraded)
            assertEquals(RouteKind.Lan, (client.state.value as HostConnectionState.Connected).route)
            assertNull((client.state.value as HostConnectionState.Connected).rttMs)
            assertEquals("unsent CJK draft 你好", hostStore.terminals.value["s1"]?.draftText)
            waitUntil {
                host.receivedClientMessages.any { it is ClientMessage.Attach && it.request.session == "s1" } &&
                    hostStore.terminals.value["s1"]?.attached == true
            }

            // Detach and reattach on the SAME upgraded LAN route (both explicit detach and Keep-alive ON suspend/resume).
            val lanServer = host.activeServerSessions.last()
            hostStore.detachTerminal("s1").getOrThrow()
            assertEquals(false, hostStore.terminals.value["s1"]?.attached)
            hostStore.attachTerminal("s1", 44, 28, 9, 18, control = ControlMode.IfFree).getOrThrow()
            lanServer.sendMessage(
                HostMessage.SnapshotPush(
                    Snapshot("s1", seq = 10L, cols = 44, rows = 28, data = TerminalBytes("lan-snap ".toByteArray()), more = false),
                ),
            )
            lanServer.sendMessage(
                HostMessage.OutputPush(
                    Output("s1", seq = 11L, data = TerminalBytes("lan-out".toByteArray())),
                ),
            )
            lanServer.sendMessage(
                HostMessage.ResizedPush(
                    Resized("s1", seq = 12L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                ),
            )
            waitUntil {
                val term = hostStore.terminals.value["s1"]
                term != null && term.lastSeq == 12L && term.controller == Controller.You
            }
            assertEquals("lan-snap lan-out", hostStore.terminals.value["s1"]?.flattenedReplayBytes()?.decodeToString())

            // Keep-alive ON background suspend -> foreground resume on the same upgraded LAN route also works.
            hostStore.suspendTerminalsForBackground().join()
            hostStore.resumeBackgroundSuspendedTerminals().join()
            lanServer.sendMessage(
                HostMessage.OutputPush(
                    Output("s1", seq = 20L, data = TerminalBytes("post-bg".toByteArray())),
                ),
            )
            lanServer.sendMessage(
                HostMessage.ResizedPush(
                    Resized("s1", seq = 21L, cols = 120, rows = 40, cellWidth = 9, cellHeight = 18, controller = Controller.Desktop),
                ),
            )
            waitUntil {
                val term = hostStore.terminals.value["s1"]
                term != null && term.lastSeq == 21L && term.controller == Controller.Desktop
            }

            client.disconnect()
            assertEquals(HostConnectionState.Disconnected, client.state.value)
            client.close()
            hosts.openHost(null)
        } finally {
            scope.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun delayedConnectStandbyAndManualProbeOnlyReportMatchingWirePong() = runTest {
        val host = FakeRunnerHost()
        val fp = host.fingerprint
        val secrets = InMemorySecretStore().apply { putHostKeys(pairKeysFor(host)) }
        val local = LocalComputerStore(tempFolder.newFolder())
        val endpoint = DirectEndpoint("192.168.1.42", 41920)
        local.upsertPaired(fp, "Studio", "2026-12-20T00:00:00Z", lan = endpoint)
        var wall = 0L
        var wireMs = 5L
        host.onClientMessage = { msg, reply ->
            if (msg is ClientMessage.Ping) {
                reply(HostMessage.PongMessage(Pong(msg.request.id + 1)))
                wall -= 60_000L
                delay(wireMs)
                reply(HostMessage.PongMessage(Pong(msg.request.id)))
            }
        }
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                delay(250)
                wall += 250L
                return WebSocketDialResult.Connected(host.acceptConnection(backgroundScope))
            }
        }
        val hosts = Hosts(
            secrets, local, AccountStore(secrets, AccountService(unusedHttp)), PreferencesStore(tempFolder.newFolder()),
            dialer, backgroundScope, clockMs = { wall }, monotonicMs = { testScheduler.currentTime }, handshakeTimeoutMs = 500L,
        )
        assertEquals(5, hosts.probeStandbyHosts().getValue(fp).rttMs)
        wireMs = 600L
        val result = hosts.testAndSaveDirectEndpoint(fp, RouteKind.Lan, "192.168.1.43", 41920)
        assertEquals(DirectProbeFailureKind.TimedOut, (result as DirectEndpointTestResult.Failed).kind)
        assertEquals(endpoint, local.get(fp)?.lan?.endpoint)
        wireMs = 7L
        assertEquals(
            DirectEndpointTestResult.Reachable(7),
            hosts.testAndSaveDirectEndpoint(fp, RouteKind.Lan, "192.168.1.43", 41920),
        )
        runCurrent()
        assertEquals(7, hosts.computers.value.single().activeRttMs)
        hosts.openHost(fp).getOrThrow()
        val client = hosts.activeHostClient()!!
        assertNull((client.state.value as HostConnectionState.Connected).rttMs)
        val cancelledPing = async { client.ping() }
        runCurrent()
        cancelledPing.cancel()
        advanceTimeBy(10)
        assertNull((client.state.value as HostConnectionState.Connected).rttMs)
        wireMs = 5L
        assertEquals(5, client.ping().getOrThrow())
        assertEquals(5, (client.state.value as HostConnectionState.Connected).rttMs)
        hosts.openHost(null)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun TestScope.connectWithDelayedCredit(): Pair<HostClient, Channel<TransportFrame>> {
        val host = FakeRunnerHost()
        val respond = host.onClientMessage
        host.onClientMessage = { msg, reply ->
            if (msg is ClientMessage.Ping) delay(5)
            respond(msg, reply)
        }
        val delayed = Channel<TransportFrame>(Channel.UNLIMITED)
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                val socket = host.acceptConnection(backgroundScope)
                backgroundScope.launch {
                    var frameCount = 0
                    for (frame in socket.incoming) {
                        // Hold the first credit grant after Accept and Welcome.
                        if (++frameCount == 3) delay(250)
                        delayed.send(frame)
                    }
                }
                return WebSocketDialResult.Connected(object : WebSocketConnection by socket {
                    override val incoming = delayed
                })
            }
        }
        val client = HostClient(host.fingerprint, dialer, backgroundScope, monotonicMs = { testScheduler.currentTime })
        val target = RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920))
        client.connect(listOf(target), pairKeysFor(host)).getOrThrow()
        return client to delayed
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun pingExcludesTimeQueuedBehindCreditBlockedInput() = runTest {
        val (client, _) = connectWithDelayedCredit()
        val input = async {
            client.request { ClientMessage.Input(InputRequest(it, "s", TerminalBytes(ByteArray(420_000)))) }
        }
        val cancelled = async { client.ping() }
        val ping = async { client.ping() }
        advanceTimeBy(200)
        cancelled.cancel()
        assertFalse(input.isCompleted)
        assertFalse(ping.isCompleted)
        assertEquals(5, ping.await().getOrThrow())
        input.await().getOrThrow()
        client.disconnect()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun explicitDisconnectFlushesCreditBlockedQueuedDetachAndRetiresReadAheadSlots() = runTest {
        val host = FakeRunnerHost()
        val respond = host.onClientMessage
        host.onClientMessage = { msg, reply ->
            if (msg is ClientMessage.Ping) delay(5)
            respond(msg, reply)
        }
        val delayed = Channel<TransportFrame>(Channel.UNLIMITED)
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                val socket = host.acceptConnection(backgroundScope)
                backgroundScope.launch {
                    var frameCount = 0
                    for (frame in socket.incoming) {
                        // Delay the credit grant after Accept(1), Welcome(2), Output(3), Pong(4) by 120 ms
                        // (strictly inside the 250 ms detachFlushTimeoutMs budget!).
                        if (++frameCount == 5) delay(120)
                        delayed.send(frame)
                    }
                }
                return WebSocketDialResult.Connected(object : WebSocketConnection by socket {
                    override val incoming = delayed
                })
            }
        }
        val keys = pairKeysFor(host)
        val secrets = InMemorySecretStore().apply { putHostKeys(keys) }
        val dir = tempFolder.newFolder("credit-blocked-detach")
        val local = LocalComputerStore(dir).apply {
            upsertPaired(host.fingerprint, "Studio", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.42", 41920))
        }
        val hosts = Hosts(
            secretStore = secrets,
            localStore = local,
            accountStore = AccountStore(secrets, AccountService(unusedHttp)),
            preferencesStore = PreferencesStore(dir),
            dialer = dialer,
            scope = backgroundScope,
            closeSettleTimeoutMs = 50L,
            detachFlushTimeoutMs = 250L,
            monotonicMs = { testScheduler.currentTime },
        )
        hosts.openHost(host.fingerprint).getOrThrow()
        val store = hosts.hostStoreFor(host.fingerprint)
        val server = host.activeServerSessions.single()

        // 1. Leave an unacked terminal output + read-ahead Pong sitting in Records.handling / incomingMessages!
        store.setManualReceiptMode("s-readahead", enabled = true)
        server.sendMessage(HostMessage.OutputPush(Output("s-readahead", 1L, TerminalBytes(ByteArray(32)))))
        runCurrent()
        assertEquals(1, store.terminals.value["s-readahead"]?.unackedReceipts)
        val client = hosts.activeHostClient()!!
        val pingJob = async { client.ping() }
        advanceTimeBy(10)
        assertTrue(pingJob.await().isSuccess)

        // 2. Exhaust send credit with a 420 KB Input, then releaseTerminal("s1") (which removes s1 from
        // desiredAttachments BEFORE queueing Detach — so Detach is credit-blocked in outboundQueue!).
        val ctrl = store.openTerminal("s1")
        ctrl.viewport(Grid(44, 28, 9, 18))
        ctrl.attach()
        runCurrent()
        val bigInput = async {
            client.request { ClientMessage.Input(InputRequest(it, "s1", TerminalBytes(ByteArray(420_000)))) }
        }
        runCurrent()
        assertFalse(bigInput.isCompleted)

        // Release s1 (removes desiredAttachments["s1"] and queues Detach("s1") behind credit-blocked Input)
        // and IMMEDIATELY call disconnectActiveHost()!
        store.releaseTerminal("s1")
        runCurrent()
        assertTrue(store.attachedTerminalIds().isEmpty())
        assertTrue("Detach must still be credit-blocked before disconnect", host.receivedClientMessages.none { it is ClientMessage.Detach && it.request.session == "s1" })

        val disconnectJob = async { hosts.disconnectActiveHost() }
        advanceTimeBy(300)
        disconnectJob.await()
        assertTrue(
            "Explicit disconnect must flush already-queued credit-blocked Detach once delayed credit arrives within budget",
            host.receivedClientMessages.any { it is ClientMessage.Detach && it.request.session == "s1" },
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun closingClientWithOutstandingPingSettlesTheActor() = runTest(UnconfinedTestDispatcher()) {
        val (client, _) = connectWithDelayedCredit()
        val ping = async { client.ping() }
        runCurrent()
        assertFalse(ping.isCompleted)
        client.close()
        assertTrue(ping.await().isFailure)
        assertEquals(HostConnectionState.Disconnected, client.state.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun channelFailureWhilePingIsQueuedFailsBothCallsWithoutWritingToClosedChannel() = runTest {
        for (reject in listOf(true, false)) {
            val (client, incoming) = connectWithDelayedCredit()
            val input = async {
                client.request { ClientMessage.Input(InputRequest(it, "s", TerminalBytes(ByteArray(420_000)))) }
            }
            val ping = async { client.ping() }
            runCurrent()
            assertFalse(input.isCompleted)
            assertFalse(ping.isCompleted)
            val frame = if (reject) ChannelReject.UnknownDevice.frame() else byteArrayOf(FrameKind.Data.code, 0)
            incoming.send(TransportFrame.Binary(frame))
            assertTrue(input.await().isFailure)
            assertTrue(ping.await().isFailure)
            if (reject) {
                assertTrue(client.state.value is HostConnectionState.Revoked)
            } else {
                assertTrue(client.state.value is HostConnectionState.Error)
            }
            client.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun pongPassesUnparsedOutputWithoutReleasingItsCreditOrDeliveringLaterOutput() = runTest {
        val host = FakeRunnerHost()
        var writes = 0
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                val socket = host.acceptConnection(backgroundScope)
                return WebSocketDialResult.Connected(object : WebSocketConnection by socket {
                    override suspend fun send(bytes: ByteArray): Boolean {
                        writes++
                        return socket.send(bytes)
                    }
                })
            }
        }
        val client = HostClient(host.fingerprint, dialer, backgroundScope, monotonicMs = { testScheduler.currentTime })
        val target = RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920))
        client.connect(listOf(target), pairKeysFor(host)).getOrThrow()
        assertTrue(client.eventChannel.receive() is HostEvent.Connected)
        val server = host.activeServerSessions.single()
        server.sendMessage(HostMessage.OutputPush(Output("s", 1, TerminalBytes(ByteArray(40_000)))))
        val receipt = (client.eventChannel.receive() as HostEvent.Message).receipt!!
        val before = writes
        host.onClientMessage = { msg, reply ->
            if (msg is ClientMessage.Ping) {
                reply(HostMessage.OutputPush(Output("s", 2, TerminalBytes(ByteArray(60_000)))))
                delay(5)
                reply(HostMessage.PongMessage(Pong(msg.request.id)))
            }
        }
        assertEquals(5, withTimeout(100L) { client.ping() }.getOrThrow())
        client.acknowledgeReceipt(receipt.copy(frameId = -1))
        advanceTimeBy(250)
        assertEquals("Only the ping, no credit grant", before + 1, writes)
        assertTrue(client.eventChannel.tryReceive().isFailure)
        client.acknowledgeReceipt(receipt)
        val second = (client.eventChannel.receive() as HostEvent.Message).receipt!!
        assertEquals(2L, second.seq)
        assertEquals(before + 2, writes)
        client.acknowledgeReceipt(second)
        client.disconnect()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun foregroundAndUpgradesRefreshAfterSyncWithOnePeriodicPingLoop() = runTest {
        val host = FakeRunnerHost()
        val fp = host.fingerprint
        val secrets = InMemorySecretStore().apply { putHostKeys(pairKeysFor(host)) }
        val local = LocalComputerStore(tempFolder.newFolder())
        val prefs = PreferencesStore(tempFolder.newFolder())
        local.upsertPaired(
            fp, "Studio", "2026-12-20T00:00:00Z",
            lan = DirectEndpoint("192.168.1.42", 41920), tailscale = DirectEndpoint("100.64.0.9", 41920),
        )
        var lanAvailable = false
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                if (!lanAvailable && request.url.contains("192.168.1.42")) {
                    return WebSocketDialResult.Failed(ConnectException(), DirectProbeFailureKind.Unreachable)
                }
                return WebSocketDialResult.Connected(host.acceptConnection(backgroundScope))
            }
        }
        val hosts = Hosts(
            secrets, local, AccountStore(secrets, AccountService(unusedHttp)), prefs, dialer, backgroundScope,
            monotonicMs = { testScheduler.currentTime },
        )
        val keepAlive = KeepAliveController(null, backgroundScope, hosts, prefs)
        val store = hosts.hostStoreFor(fp)
        val overview = Overview(emptyList(), emptyList(), emptyList(), emptyMap())
        val catalog = Catalog(emptyList(), emptyList(), emptyList(), "", emptyList(), emptyList(), emptyList())
        var pings = 0
        var nextRtt = 5L
        host.onClientMessage = { msg, reply ->
            when (msg) {
                is ClientMessage.Overview -> reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(overview))))
                is ClientMessage.Action -> {
                    delay(800)
                    reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(catalog))))
                }
                is ClientMessage.Ping -> {
                    pings++
                    delay(nextRtt)
                    nextRtt = 5L
                    reply(HostMessage.PongMessage(Pong(msg.request.id)))
                }
                else -> Unit
            }
        }
        backgroundScope.launch { observeActiveHost(hosts, keepAlive.appInForeground) }
        keepAlive.onForegroundChanged(true)
        runCurrent()
        hosts.openHost(fp).getOrThrow()
        // Overview and initial ping run concurrently immediately without waiting for catalog or a 500 ms delay.
        advanceTimeBy(10)
        assertEquals(overview, store.overview.value)
        assertNull("Catalog must load lazily rather than on every host connect", store.catalog.value)
        assertEquals(1, pings)
        assertEquals(5, (store.connectionState.value as HostConnectionState.Connected).rttMs)

        // Lazy catalog request still loads cleanly when requested explicitly.
        val catalogDeferred = async { store.refreshCatalogIfNeeded() }
        advanceTimeBy(850)
        assertEquals(catalog, catalogDeferred.await().getOrThrow())
        assertEquals(catalog, store.catalog.value)

        lanAvailable = true
        nextRtt = 150L
        assertEquals(RouteKind.Lan, hosts.probeHigherRouteForActiveHost())
        advanceTimeBy(200)
        assertEquals(150, (store.connectionState.value as HostConnectionState.Connected).rttMs)
        assertEquals(2, pings)
        advanceTimeBy(1_100)
        assertEquals(5, (store.connectionState.value as HostConnectionState.Connected).rttMs)
        assertEquals(3, pings)

        prefs.setKeepAliveEnabled(true)
        repeat(2) {
            keepAlive.onForegroundChanged(false)
            val before = pings
            advanceTimeBy(60_000)
            assertEquals(before, pings)
            nextRtt = 150L
            keepAlive.onForegroundChanged(true)
            advanceTimeBy(1_000)
            assertEquals(5, (store.connectionState.value as HostConnectionState.Connected).rttMs)
            assertEquals(before + 2, pings)
            advanceTimeBy(30_000)
            assertEquals(before + 3, pings)
        }
        hosts.openHost(null)
        val before = pings
        advanceTimeBy(60_000)
        assertEquals(before, pings)
    }

    @Test
    fun closingTransitionsAndPlaintextRejectNonWipe(): Unit = runBlocking {
        val scope = testScope()
        try {
            val host = FakeRunnerHost()
            val keys = pairKeysFor(host)
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest) =
                    WebSocketDialResult.Connected(host.acceptConnection(scope))
            }

            // 1. Closing(Paused) transitions to Paused
            val clientPaused = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
            clientPaused.connect(listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920))), keys).getOrThrow()
            host.activeServerSessions.last().sendMessage(HostMessage.ClosingNotice(Closing(ClosingReason.Paused)))
            waitUntil { clientPaused.state.value is HostConnectionState.Paused }
            assertEquals(ClosingReason.Paused, (clientPaused.state.value as HostConnectionState.Paused).reason)
            clientPaused.close()

            // 2. Closing(RouteDisabled) transitions to RouteDisabled(Lan)
            val clientDisabled = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
            clientDisabled.connect(listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920))), keys).getOrThrow()
            host.activeServerSessions.last().sendMessage(HostMessage.ClosingNotice(Closing(ClosingReason.RouteDisabled)))
            waitUntil { clientDisabled.state.value is HostConnectionState.RouteDisabled }
            assertEquals(RouteKind.Lan, (clientDisabled.state.value as HostConnectionState.RouteDisabled).route)
            clientDisabled.close()

            // 3. Plaintext reject (UnknownDevice) surfaces Revoked and NEVER wipes saved keys in SecretStore!
            val secretStore = InMemorySecretStore()
            secretStore.putHostKeys(keys)
            val localStore = LocalComputerStore(tempFolder.newFolder("reject-dir"))
            localStore.upsertPaired(host.fingerprint, "Studio", "2026-12-20T00:00:00Z", lan = DirectEndpoint("192.168.1.42", 41920))
            val prefs = PreferencesStore(tempFolder.newFolder("reject-prefs"))
            val hosts = Hosts(secretStore, localStore, AccountStore(secretStore, AccountService(unusedHttp)), prefs, dialer, scope, closeSettleTimeoutMs = 50L)

            host.rejectAllConnectsWith = ChannelReject.UnknownDevice
            val openRes = hosts.openHost(host.fingerprint)
            assertTrue(openRes.isFailure)
            assertTrue(hosts.activeHostClient()?.state?.value is HostConnectionState.Revoked)
            // Saved keys MUST still be present!
            assertNotNull(secretStore.getHostKeys(host.fingerprint))
            assertNotNull(localStore.get(host.fingerprint))
            hosts.openHost(null)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun singleActiveHostStandby4SlotCapZeroRelayProbesAndVerifiedTestAndSave(): Unit = runBlocking {
        val scope = testScope()
        try {
            val secretStore = InMemorySecretStore()
            val cred = Secret("rcc_" + "c".repeat(43))
            secretStore.putAccountCredential(
                AccountCredential("https://runner.example", "10", cred, Account("jason", "Jason")),
            )
            val localStore = LocalComputerStore(tempFolder.newFolder("hosts-dir"))
            val prefs = PreferencesStore(tempFolder.newFolder("hosts-prefs"))
            val accountStore = AccountStore(secretStore, AccountService(unusedHttp))

            // Create 9 computers: 1 active + 8 standby (all have LAN + Relay configured).
            val fakeHosts = (0 until 9).map { idx ->
                val h = FakeRunnerHost(
                    welcome = com.wycstudios.runner.android.models.companion.Welcome(
                        version = 1,
                        name = "Host-$idx",
                        runnerVersion = "0.22.0",
                        platform = "macos",
                    ),
                )
                val k = pairKeysFor(h)
                secretStore.putHostKeys(k)
                localStore.upsertPaired(
                    fingerprint = h.fingerprint,
                    name = "Host-$idx",
                    pairedAt = "2026-12-20T00:00:00Z",
                    relay = RelayRef(hostId = "${100 + idx}", origin = "https://runner.example"),
                    lan = DirectEndpoint("192.168.1.${10 + idx}", 41920),
                )
                h
            }
            val hostByIp = fakeHosts.mapIndexed { idx, h -> "192.168.1.${10 + idx}" to h }.toMap()
            val impostor = FakeRunnerHost()

            val activeProbes = AtomicInteger(0)
            val maxConcurrentProbes = AtomicInteger(0)
            val relayDialsDuringStandby = AtomicInteger(0)
            var probingStandby = false

            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    if (probingStandby && request.url.contains("/relay/client")) {
                        relayDialsDuringStandby.incrementAndGet()
                    }
                    if (request.url.contains("192.168.99.99")) {
                        return WebSocketDialResult.Connected(impostor.acceptConnection(scope))
                    }
                    if (request.url.contains("192.168.88.88")) {
                        return WebSocketDialResult.Connected(fakeHosts[0].acceptConnection(scope))
                    }
                    val ip = hostByIp.keys.firstOrNull { request.url.contains(it) }
                        ?: return WebSocketDialResult.Failed(ConnectException("unknown"), DirectProbeFailureKind.ConnectionRefused)
                    if (probingStandby) {
                        val cur = activeProbes.incrementAndGet()
                        maxConcurrentProbes.accumulateAndGet(cur, ::maxOf)
                        try {
                            delay(50)
                            return WebSocketDialResult.Connected(hostByIp[ip]!!.acceptConnection(scope))
                        } finally {
                            activeProbes.decrementAndGet()
                        }
                    }
                    return WebSocketDialResult.Connected(hostByIp[ip]!!.acceptConnection(scope))
                }
            }

            val hosts = Hosts(
                secretStore = secretStore,
                localStore = localStore,
                accountStore = accountStore,
                preferencesStore = prefs,
                dialer = dialer,
                scope = scope,
                closeSettleTimeoutMs = 50L,
            )

            // Single-active-host enforcement: open Host 0, then switch to Host 1.
            hosts.openHost(fakeHosts[0].fingerprint).getOrThrow()
            assertEquals(fakeHosts[0].fingerprint, hosts.openSessionsHost.value)
            val client0 = hosts.activeHostClient()!!
            assertTrue(client0.state.value is HostConnectionState.Connected)

            hosts.hostStoreFor(fakeHosts[0].fingerprint).updateDraft("term-a", "keep-my-draft")

            hosts.openHost(fakeHosts[1].fingerprint).getOrThrow()
            assertEquals(fakeHosts[1].fingerprint, hosts.openSessionsHost.value)
            // Previous Host 0 client MUST be closed (single active host invariant), while HostStore persists!
            assertEquals(HostConnectionState.Disconnected, client0.state.value)
            assertEquals("keep-my-draft", hosts.hostStoreFor(fakeHosts[0].fingerprint).terminals.value["term-a"]?.draftText)

            // Standby probes across the 8 non-active hosts: max 4 concurrent, 0 Relay dials!
            probingStandby = true
            val standbyResults = hosts.probeStandbyHosts()
            probingStandby = false
            assertEquals(8, standbyResults.size)
            assertFalse(fakeHosts[1].fingerprint in standbyResults)
            assertTrue("Standby probes must never exceed 4 concurrent slots, was ${maxConcurrentProbes.get()}", maxConcurrentProbes.get() <= 4)
            assertEquals("Standby probes must make 0 Relay dials", 0, relayDialsDuringStandby.get())
            assertTrue(standbyResults.values.all { it.reachableRoute == RouteKind.Lan })

            // Verified Test & Save: impostor IP fails with HostMismatch and does NOT overwrite saved endpoint.
            val badSave = hosts.testAndSaveDirectEndpoint(
                fingerprint = fakeHosts[0].fingerprint,
                route = RouteKind.Lan,
                address = "192.168.99.99",
                port = 41920,
            )
            assertTrue(badSave is DirectEndpointTestResult.Failed)
            assertEquals(DirectProbeFailureKind.HostMismatch, (badSave as DirectEndpointTestResult.Failed).kind)
            assertEquals(DirectEndpoint("192.168.1.10", 41920), localStore.get(fakeHosts[0].fingerprint)?.lan?.endpoint)

            // Verified Test & Save: real host on new IP succeeds and persists!
            val goodSave = hosts.testAndSaveDirectEndpoint(
                fingerprint = fakeHosts[0].fingerprint,
                route = RouteKind.Lan,
                address = "192.168.88.88",
                port = 41920,
            )
            assertTrue(goodSave is DirectEndpointTestResult.Reachable)
            assertEquals(DirectEndpoint("192.168.88.88", 41920), localStore.get(fakeHosts[0].fingerprint)?.lan?.endpoint)

            hosts.openHost(null)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun liveTerminalParsesBeforeCreditAndKeepsDraftAcrossViewReplacement(): Unit = runBlocking {
        val scope = testScope()
        val host = FakeRunnerHost()
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest) =
                WebSocketDialResult.Connected(host.acceptConnection(scope))
        }
        val client = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
        val store = HostStore(host.fingerprint, scope, viewportDebounceMs = 50)
        try {
            store.bindClient(client)
            val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
            val keys = pairKeysFor(host)
            client.connect(routes, keys).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            val terminal = store.openTerminal("s1")
            val original = Grid(40, 30, 10, 20)
            terminal.viewport(original)
            terminal.attach()
            waitUntil { store.terminals.value["s1"]?.attached == true }
            val server = host.activeServerSessions.single()
            val first = "abc\u001b[?20".encodeToByteArray()
            val second = "04h\u001b[6n".encodeToByteArray()
            server.sendMessage(HostMessage.SnapshotPush(Snapshot("s1", 1, 40, 30,
                data = TerminalBytes(first), more = true)))
            waitUntil { store.terminals.value["s1"]?.ackedCreditBytes == first.size.toLong() }
            assertTrue(terminal.engine.frame() == null)
            server.sendMessage(HostMessage.SnapshotPush(Snapshot("s1", 1, 40, 30,
                data = TerminalBytes(second), more = false)))
            waitUntil { store.terminals.value["s1"]?.ackedCreditBytes == (first.size + second.size).toLong() }
            assertTrue(terminal.engine.mode(2004))
            server.sendMessage(HostMessage.OutputPush(Output("s1", 2, TerminalBytes("X\u001b[c".encodeToByteArray()))))
            server.sendMessage(HostMessage.ResizedPush(Resized("s1", 3, 40, 30, 10, 20, Controller.Desktop)))
            waitUntil { store.terminals.value["s1"]?.lastSeq == 3L }
            assertEquals(4, terminal.engine.frame(true)!![0]!![2])
            assertEquals(0, store.terminals.value["s1"]?.unackedReceipts)
            assertTrue(store.terminals.value["s1"]!!.replayChunks.all { it.receipt != null })
            terminal.send("ignored".encodeToByteArray())
            store.updateDraft("s1", "你好\nsecond")
            val replacement = store.openTerminal("s1")
            assertTrue(terminal === replacement)
            assertEquals("你好\nsecond", store.terminals.value["s1"]?.draftText)
            replacement.attach()
            replacement.viewport(original.copy(rows = 28))
            replacement.viewport(original.copy(rows = 24))
            replacement.viewport(original.copy(rows = 24))
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Viewport } }
            assertEquals(24, host.receivedClientMessages.filterIsInstance<ClientMessage.Viewport>().single().request.rows)
            assertEquals(1, host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().size)
            assertTrue(host.receivedClientMessages.none { it is ClientMessage.Input })
            client.disconnect()
            waitUntil { store.terminals.value["s1"]?.attached == false }
            client.connect(routes, keys).getOrThrow()
            waitUntil { store.terminals.value["s1"]?.attached == true }
            assertTrue(terminal === store.openTerminal("s1"))
            assertEquals("你好\nsecond", store.terminals.value["s1"]?.draftText)
            assertEquals(2, host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().size)
            host.activeServerSessions.last().sendMessage(
                HostMessage.ResizedPush(Resized("s1", 4, 40, 24, 10, 20, Controller.You)))
            waitUntil { terminal.interactive }
            val draft = store.terminals.value.getValue("s1").draftText
            terminal.send(terminal.engine.paste(draft) + terminal.engine.key(TerminalKey.Enter), draft)
            waitUntil { store.terminals.value["s1"]?.draftText == "" }
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Input } }
            assertEquals("\u001b[200~你好\nsecond\u001b[201~\r",
                host.receivedClientMessages.filterIsInstance<ClientMessage.Input>().single().request.data.bytes.decodeToString())
        } finally {
            store.releaseTerminal("s1")
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun hostStoreContinuityReplayCreditReceiptsClipboardAndDebouncedViewport(): Unit = runBlocking {
        val scope = testScope()
        try {
            val host = FakeRunnerHost()
            val keys = pairKeysFor(host)
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest) =
                    WebSocketDialResult.Connected(host.acceptConnection(scope))
            }
            val client = HostClient(
                fingerprint = host.fingerprint,
                dialer = dialer,
                parentScope = scope,
                closeSettleTimeoutMs = 50L,
                deferTerminalHandled = true,
            )
            val store = HostStore(host.fingerprint, scope, viewportDebounceMs = 60L)
            store.bindClient(client)
            store.setManualReceiptMode("s1", enabled = true)

            client.connect(listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920))), keys).getOrThrow()
            val serverSession = host.activeServerSessions.single()

            // Overview + Status update + Feed dedup
            val overview = Overview(
                projects = emptyList(),
                tabs = emptyList(),
                missions = emptyList(),
                sessions = mapOf(
                    "s1" to Session(
                        kind = SessionKind.Chat,
                        title = "Main",
                        status = SessionStatus(status = Status.Idle, unread = false),
                    ),
                ),
            )
            serverSession.sendMessage(HostMessage.OverviewPush(overview))
            serverSession.sendMessage(
                HostMessage.Status(
                    StatusPush("s1", SessionStatus(status = Status.NeedsYou, reason = NeedsYouReason.Approval, unread = true)),
                ),
            )
            serverSession.sendMessage(
                HostMessage.Feed(
                    FeedAppended(
                        mission = "m1",
                        entries = listOf(
                            FeedEntry("e1", "2026-12-20T00:00:00Z", "coder", emptyList(), FeedContent.Message("hello")),
                            FeedEntry("e1", "2026-12-20T00:00:00Z", "coder", emptyList(), FeedContent.Message("hello")),
                        ),
                    ),
                ),
            )
            waitUntil {
                store.overview.value?.sessions?.get("s1")?.status?.status == Status.NeedsYou &&
                    store.feeds.value["m1"]?.entries?.size == 1
            }

            // Snapshot + manual receipt backpressure -> Output arrives only after ack!
            store.updateDraft("s1", "draft-survives-reconnect")
            serverSession.sendMessage(
                HostMessage.SnapshotPush(
                    Snapshot(
                        session = "s1",
                        seq = 10,
                        cols = 100,
                        rows = 30,
                        data = TerminalBytes("hello ".toByteArray()),
                        more = false,
                        precedingChar = "a",
                        unfinishedLen = 1,
                    ),
                ),
            )
            serverSession.sendMessage(
                HostMessage.OutputPush(
                    Output(session = "s1", seq = 11, data = TerminalBytes("world".toByteArray())),
                ),
            )
            waitUntil { store.terminals.value["s1"]?.lastSeq == 10L }
            assertEquals(1, store.terminals.value["s1"]?.unackedReceipts)
            val snapReceipt = store.terminals.value["s1"]!!.pendingReceipts.single()
            assertEquals(snapReceipt, store.terminals.value["s1"]!!.replayChunks.last().receipt)
            // Because deferTerminalHandled=true paused incoming reads, seq 11 waits until seq 10 is parsed!
            delay(40)
            assertEquals(10L, store.terminals.value["s1"]?.lastSeq)
            assertTrue(store.acknowledgeTerminalParsed(snapReceipt, 6))

            waitUntil { store.terminals.value["s1"]?.lastSeq == 11L }
            val outReceipt = store.terminals.value["s1"]!!.pendingReceipts.single()
            assertTrue(store.acknowledgeTerminalParsed(outReceipt, 5))
            val term = store.terminals.value["s1"]!!
            assertEquals("hello world", term.flattenedReplayBytes().toString(Charsets.UTF_8))
            assertEquals(11L, term.ackedCreditBytes)
            assertEquals("a", term.precedingChar)
            assertEquals(1, term.unfinishedLen)

            // Resized + chunked Clipboard + Closed
            serverSession.sendMessage(HostMessage.ResizedPush(Resized("s1", 12, 120, 40, 10, 20, Controller.You)))
            serverSession.sendMessage(HostMessage.Clipboard(ClipboardPush("s1", "clipboard", "part1-", offset = 0, more = true)))
            serverSession.sendMessage(HostMessage.Clipboard(ClipboardPush("s1", "clipboard", "part2", offset = 6, more = false)))
            waitUntil { store.terminals.value["s1"]?.clipboardText == "part1-part2" }
            assertEquals(120, store.terminals.value["s1"]?.cols)
            assertEquals(Controller.You, store.terminals.value["s1"]?.controller)

            // Rotation can lay out the new width once before the IME returns.
            store.scheduleViewportResize("s1", 80, 24)
            store.scheduleViewportResize("s1", 112, 13)
            delay(120) // Longer than the 60 ms keyboard debounce.
            store.scheduleViewportResize("s1", 112, 8)
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Viewport && it.request.rows == 8 } }
            val viewports = host.receivedClientMessages.filterIsInstance<ClientMessage.Viewport>()
            assertEquals(1, viewports.size)
            assertEquals(112, viewports.single().request.cols)
            assertEquals(8, viewports.single().request.rows)

            // Closed preserves draftText & replay buffer
            serverSession.sendMessage(HostMessage.ClosedPush(Closed("s1", ClosedReason.Stopped)))
            waitUntil { store.terminals.value["s1"]?.closedReason == ClosedReason.Stopped }
            assertFalse(store.terminals.value["s1"]!!.attached)
            assertEquals("draft-survives-reconnect", store.terminals.value["s1"]!!.draftText)

            client.disconnect()
            client.close()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun hostStoreLoadOlderFeedAnswerPostAndHostsNetworkHandoffPreserveDrafts(): Unit = runBlocking {
        val scope = testScope()
        try {
            val host = FakeRunnerHost()
            host.onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Feed -> {
                        val page = if (msg.request.before == null) {
                            FeedPage(
                                entries = listOf(
                                    FeedEntry("e4", "2026-10-20T09:04:00Z", "reviewer", emptyList(), FeedContent.Message("newest")),
                                    FeedEntry("e3", "2026-10-20T09:03:00Z", "coder", emptyList(), FeedContent.Message("third")),
                                ),
                                before = "e3",
                            )
                        } else {
                            FeedPage(
                                entries = listOf(
                                    FeedEntry("e2", "2026-10-20T09:02:00Z", "coder", emptyList(), FeedContent.Message("second")),
                                    FeedEntry("e1", "2026-10-20T09:01:00Z", "human", emptyList(), FeedContent.Message("oldest")),
                                ),
                                before = null,
                            )
                        }
                        reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(page))))
                    }
                    is ClientMessage.Answer, is ClientMessage.Post, is ClientMessage.Follow -> {
                        reply(HostMessage.Result(ResultMessage(msg.requestId()!!, JsonNull)))
                    }
                    else -> Unit
                }
            }
            val keys = pairKeysFor(host)
            val secrets = InMemorySecretStore()
            secrets.putHostKeys(keys)
            val dataDir = tempFolder.newFolder("handoff-hosts")
            val localStore = LocalComputerStore(dataDir)
            localStore.upsertPaired(
                fingerprint = host.fingerprint,
                name = "Mac Studio",
                pairedAt = "2026-12-20T00:00:00Z",
                lan = DirectEndpoint("192.168.1.50", 41920),
            )
            val prefs = PreferencesStore(dataDir)
            val account = AccountStore(secrets, AccountService(unusedHttp))
            val dialCount = AtomicInteger(0)
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult {
                    dialCount.incrementAndGet()
                    return WebSocketDialResult.Connected(host.acceptConnection(scope))
                }
            }
            val activityHits = AtomicInteger(0)
            val hosts = Hosts(
                secretStore = secrets,
                localStore = localStore,
                accountStore = account,
                preferencesStore = prefs,
                dialer = dialer,
                scope = scope,
                onHostActivity = { activityHits.incrementAndGet() },
            )

            assertTrue(hosts.openHost(host.fingerprint).isSuccess)
            val store = hosts.hostStoreFor(host.fingerprint)
            assertTrue(store.loadFeedPage("m1").isSuccess)
            assertEquals(listOf("e3", "e4"), store.feeds.value["m1"]?.entries?.map { it.id })
            assertEquals("e3", store.feeds.value["m1"]?.beforeCursor)

            val older = store.loadOlderFeed("m1").getOrThrow()
            assertNotNull(older)
            assertEquals(listOf("e1", "e2", "e3", "e4"), store.feeds.value["m1"]?.entries?.map { it.id })
            assertEquals(null, store.feeds.value["m1"]?.beforeCursor)
            // No more history returns null cleanly without another wire request.
            assertEquals(null, store.loadOlderFeed("m1").getOrThrow())

            // Answer ask and post targeted message touch activity and send expected wire messages.
            assertTrue(store.answerMission("m1", "q-1", "Enable it").isSuccess)
            assertTrue(store.postMissionMessage("m1", listOf("coder"), "Please benchmark").isSuccess)
            assertTrue(activityHits.get() >= 2)
            assertTrue(host.receivedClientMessages.any { it is ClientMessage.Answer && it.request.question == "q-1" && it.request.text == "Enable it" })
            assertTrue(host.receivedClientMessages.any { it is ClientMessage.Post && it.request.to == listOf("coder") && it.request.text == "Please benchmark" })

            // Retain both terminal draft and mission draft across disconnect and network handoff reconnect.
            store.updateDraft("s1", "unsent terminal draft")
            store.updateMissionDraft("m1", "unsent mission reply", listOf("reviewer"))

            hosts.disconnectActiveHost()
            assertEquals(HostConnectionState.Disconnected, hosts.activeConnectionState.value.second)
            assertEquals(host.fingerprint, hosts.openSessionsHost.value)

            val beforeHandoffDials = dialCount.get()
            hosts.handleNetworkTransition(forceReconnect = true)
            assertTrue(dialCount.get() > beforeHandoffDials)
            assertTrue(hosts.activeConnectionState.value.second is HostConnectionState.Connected)
            assertEquals("unsent terminal draft", store.terminals.value["s1"]?.draftText)
            assertEquals("unsent mission reply", store.missionDrafts.value["m1"]?.text)
            assertEquals(listOf("reviewer"), store.missionDrafts.value["m1"]?.recipients)

            hosts.disconnectActiveHost()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun hostStoreFeedReopenReconnectBackfillOfflineUnfollowAndLargeGapRefresh(): Unit = runBlocking {
        val scope = testScope()
        try {
            val host = FakeRunnerHost()
            val allEntries = CopyOnWriteArrayList<FeedEntry>(
                listOf(
                    FeedEntry("e1", "2026-10-20T09:01:00Z", "human", emptyList(), FeedContent.Message("first")),
                    FeedEntry("e2", "2026-10-20T09:02:00Z", "coder", emptyList(), FeedContent.Message("second")),
                ),
            )
            var feedDelayMs = 0L
            var onFeedRequested: (() -> Unit)? = null
            host.onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Feed -> {
                        onFeedRequested?.invoke()
                        val limit = msg.request.limit.toInt()
                        val snapshot = allEntries.toList()
                        val slice = snapshot.takeLast(limit)
                        val beforeCursor = if (snapshot.size > slice.size) slice.first().id else null
                        val page = FeedPage(entries = slice.asReversed(), before = beforeCursor)
                        val delayMs = feedDelayMs
                        if (delayMs > 0L) {
                            scope.launch {
                                delay(delayMs)
                                reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(page))))
                            }
                        } else {
                            reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(page))))
                        }
                    }
                    is ClientMessage.Follow, is ClientMessage.Unfollow -> {
                        reply(HostMessage.Result(ResultMessage(msg.requestId()!!, JsonNull)))
                    }
                    else -> Unit
                }
            }

            val keys = pairKeysFor(host)
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult =
                    WebSocketDialResult.Connected(host.acceptConnection(scope))
            }
            val target = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.50", 41920)))

            val client1 = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
            val store = HostStore(host.fingerprint, scope)
            store.bindClient(client1)
            client1.connect(target, keys).getOrThrow()

            // 1. Initial open: follow + loadFeedPage -> [e1, e2]
            store.followMission("m1").getOrThrow()
            store.loadFeedPage("m1", limit = 2L).getOrThrow()
            assertEquals(listOf("e1", "e2"), store.feeds.value["m1"]?.entries?.map { it.id })
            assertEquals(null, store.feeds.value["m1"]?.beforeCursor)

            // 2. Reopen backfill: unfollow, post e3 while closed, follow + loadFeedPage backfills e3.
            store.unfollowMission("m1").getOrThrow()
            allEntries.add(FeedEntry("e3", "2026-10-20T09:03:00Z", "reviewer", emptyList(), FeedContent.Message("while closed")))
            store.followMission("m1").getOrThrow()
            store.loadFeedPage("m1", limit = 50L).getOrThrow()
            assertEquals(listOf("e1", "e2", "e3"), store.feeds.value["m1"]?.entries?.map { it.id })

            // 3. Reconnect backfill: disconnect, post e4 while offline, reconnect restores Follow AND loads e4!
            client1.disconnect()
            client1.close()
            allEntries.add(FeedEntry("e4", "2026-10-20T09:04:00Z", "coder", emptyList(), FeedContent.Message("while disconnected")))

            val client2 = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
            store.bindClient(client2)
            client2.connect(target, keys).getOrThrow()
            waitUntil { store.feeds.value["m1"]?.entries?.map { it.id } == listOf("e1", "e2", "e3", "e4") }
            assertTrue(store.feeds.value["m1"]!!.following)

            // 4. Discontinuous >1-page gap refresh drops stale entries, keeps in-flight live append, and adopts page.before.
            for (i in 5..10) {
                allEntries.add(FeedEntry("e$i", "2026-10-20T09:%02d:00Z".format(i), "coder", emptyList(), FeedContent.Message("msg $i")))
            }
            val server2 = host.activeServerSessions.last()
            feedDelayMs = 60L
            onFeedRequested = {
                scope.launch {
                    server2.sendMessage(
                        HostMessage.Feed(
                            FeedAppended(
                                "m1",
                                listOf(FeedEntry("e11", "2026-10-20T09:11:00Z", "reviewer", emptyList(), FeedContent.Message("in-flight live"))),
                            ),
                        ),
                    )
                }
            }
            store.loadFeedPage("m1", before = null, limit = 3L).getOrThrow()
            feedDelayMs = 0L
            onFeedRequested = null
            // Stale [e1..e4] dropped (no silent gap between e4 and e8), new page [e8, e9, e10] + in-flight e11 kept, cursor = e8!
            assertEquals(listOf("e8", "e9", "e10", "e11"), store.feeds.value["m1"]?.entries?.map { it.id })
            assertEquals("e8", store.feeds.value["m1"]?.beforeCursor)

            // 5. Offline unfollowMission clears desiredFollows so later reconnect does NOT re-follow m1.
            client2.disconnect()
            client2.close()
            store.unbindClient(preserveState = true)
            assertTrue(store.unfollowMission("m1").isFailure)
            assertFalse(store.feeds.value["m1"]!!.following)

            val followCountBeforeReconnect = host.receivedClientMessages.count { it is ClientMessage.Follow && it.request.mission == "m1" }
            val client3 = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
            store.bindClient(client3)
            client3.connect(target, keys).getOrThrow()
            delay(80)
            assertEquals(
                followCountBeforeReconnect,
                host.receivedClientMessages.count { it is ClientMessage.Follow && it.request.mission == "m1" },
            )
            assertFalse(store.feeds.value["m1"]!!.following)

            client3.disconnect()
            client3.close()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun terminalAttachAndResumePassTakeControlAndConvergePostResizedViewport(): Unit = runBlocking {
        val scope = testScope()
        val host = FakeRunnerHost()
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest) =
                WebSocketDialResult.Connected(host.acceptConnection(scope))
        }
        val client = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
        val store = HostStore(host.fingerprint, scope, viewportDebounceMs = 40L)
        try {
            store.bindClient(client)
            val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
            client.connect(routes, pairKeysFor(host)).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }

            val terminal = store.openTerminal("s1")
            val phoneGrid = Grid(cols = 44, rows = 28, cellWidth = 9, cellHeight = 18)
            terminal.viewport(phoneGrid)
            terminal.attach()
            waitUntil { store.terminals.value["s1"]?.attached == true }

            val firstAttach = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().single()
            assertEquals(ControlMode.Take, firstAttach.request.control)
            assertEquals(44, firstAttach.request.cols)
            assertEquals(28, firstAttach.request.rows)
            assertEquals(9, firstAttach.request.cellWidth)
            assertEquals(18, firstAttach.request.cellHeight)

            val server = host.activeServerSessions.single()
            // Host delivers Controller.You with stale desktop dimensions -> HostStore schedules convergence Viewport!
            server.sendMessage(
                HostMessage.ResizedPush(
                    Resized("s1", seq = 2L, cols = 120, rows = 40, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                ),
            )
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Viewport } }
            val convergeViewport = host.receivedClientMessages.filterIsInstance<ClientMessage.Viewport>().single()
            assertEquals(44, convergeViewport.request.cols)
            assertEquals(28, convergeViewport.request.rows)
            assertEquals(9, convergeViewport.request.cellWidth)
            assertEquals(18, convergeViewport.request.cellHeight)

            // Once host echoes phone size, no further spurious Viewport resize is scheduled.
            server.sendMessage(
                HostMessage.ResizedPush(
                    Resized("s1", seq = 3L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                ),
            )
            delay(150)
            assertEquals(1, host.receivedClientMessages.count { it is ClientMessage.Viewport })

            // Stopped session resumed via TerminalController re-attaches with ControlMode.Take.
            server.sendMessage(HostMessage.ClosedPush(Closed("s1", ClosedReason.Stopped)))
            waitUntil { store.terminals.value["s1"]?.closedReason == ClosedReason.Stopped }
            assertTrue(terminal.resume().isSuccess)
            waitUntil { host.receivedClientMessages.count { it is ClientMessage.Attach } == 2 }
            assertTrue(host.receivedClientMessages.any { it is ClientMessage.Action && it.request is ActionRequest.Resume })
            val resumeAttach = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().last()
            assertEquals(ControlMode.Take, resumeAttach.request.control)
            assertEquals(44, resumeAttach.request.cols)
            assertEquals(28, resumeAttach.request.rows)
        } finally {
            store.releaseTerminal("s1")
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun newerMeasuredViewportDuringConvergenceIsNotOverwrittenByStaleResized(): Unit = runBlocking {
        val scope = testScope()
        val host = FakeRunnerHost()
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest) =
                WebSocketDialResult.Connected(host.acceptConnection(scope))
        }
        val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
        val keys = pairKeysFor(host)
        val client = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
        val store = HostStore(host.fingerprint, scope, viewportDebounceMs = 80L)
        try {
            store.bindClient(client)
            client.connect(routes, keys).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }

            val terminal = store.openTerminal("s1")
            terminal.viewport(Grid(cols = 44, rows = 28, cellWidth = 9, cellHeight = 18))
            terminal.attach()
            waitUntil { store.terminals.value["s1"]?.attached == true }

            val server = host.activeServerSessions.single()
            // Old desktop size arrives -> triggers convergence toward phone grid.
            server.sendMessage(
                HostMessage.ResizedPush(
                    Resized("s1", seq = 2L, cols = 120, rows = 40, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                ),
            )
            waitUntil { store.terminals.value["s1"]?.controller == Controller.You }

            // Before convergence fires, IME opens -> newer measured grid (44x18) arrives, followed by a stale 44x28 Resized.
            terminal.viewport(Grid(cols = 44, rows = 18, cellWidth = 9, cellHeight = 18))
            server.sendMessage(
                HostMessage.ResizedPush(
                    Resized("s1", seq = 3L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                ),
            )

            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Viewport } }
            delay(150)
            val sentViewports = host.receivedClientMessages.filterIsInstance<ClientMessage.Viewport>()
            assertEquals(1, sentViewports.size)
            assertEquals(44, sentViewports.single().request.cols)
            assertEquals(18, sentViewports.single().request.rows)

            // Reconnect must also keep authoritative desiredAttachments = 44x18 (never clobbered back to 44x28).
            client.disconnect()
            waitUntil { store.terminals.value["s1"]?.attached == false }
            host.receivedClientMessages.clear()
            client.connect(routes, keys).getOrThrow()
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Attach } }
            val reattach = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().single()
            assertEquals(44, reattach.request.cols)
            assertEquals(18, reattach.request.rows)
        } finally {
            store.releaseTerminal("s1")
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun reconnectControlContinuityRestoresResumedControllerAndClearsOnDetachOrRelease(): Unit = runBlocking {
        val scope = testScope()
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
                    else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                }
            },
        )
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest) =
                WebSocketDialResult.Connected(host.acceptConnection(scope))
        }
        val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
        val keys = pairKeysFor(host)
        val client = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
        val store = HostStore(host.fingerprint, scope, viewportDebounceMs = 40L)
        try {
            store.bindClient(client)
            client.connect(routes, keys).getOrThrow()
            val server1 = host.activeServerSessions.single()

            // 1. sYou holds control; sPendingTake has an unacknowledged Take attach; sDesktop lost control to Desktop.
            store.attachTerminal("sYou", 44, 28, 9, 18, control = ControlMode.Take).getOrThrow()
            store.attachTerminal("sPendingTake", 44, 28, 9, 18, control = ControlMode.Take).getOrThrow()
            store.attachTerminal("sDesktop", 44, 28, 9, 18, control = ControlMode.Take).getOrThrow()

            server1.sendMessage(HostMessage.SnapshotPush(Snapshot("sYou", seq = 7L, cols = 44, rows = 28, data = TerminalBytes("ok".toByteArray()), more = false)))
            server1.sendMessage(HostMessage.ResizedPush(Resized("sYou", seq = 7L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You)))
            server1.sendMessage(HostMessage.SnapshotPush(Snapshot("sDesktop", seq = 9L, cols = 44, rows = 28, data = TerminalBytes("ok".toByteArray()), more = false)))
            server1.sendMessage(HostMessage.ResizedPush(Resized("sDesktop", seq = 9L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You)))
            server1.sendMessage(HostMessage.ResizedPush(Resized("sDesktop", seq = 10L, cols = 120, rows = 40, cellWidth = 9, cellHeight = 18, controller = Controller.Desktop)))
            waitUntil {
                store.terminals.value["sYou"]?.controller == Controller.You &&
                    store.terminals.value["sDesktop"]?.controller == Controller.Desktop
            }

            // Disconnect and reconnect with host returning AttachResult(resumed = true) and NO fresh Resized!
            client.disconnect()
            waitUntil { store.terminals.value["sYou"]?.attached == false }
            assertEquals(Controller.None, store.terminals.value["sYou"]?.controller)
            assertEquals(Controller.None, store.terminals.value["sDesktop"]?.controller)

            host.receivedClientMessages.clear()
            replyResumed = true
            client.connect(routes, keys).getOrThrow()
            waitUntil { host.receivedClientMessages.count { it is ClientMessage.Attach } == 3 }
            waitUntil {
                store.terminals.value["sYou"]?.attached == true &&
                    store.terminals.value["sPendingTake"]?.attached == true &&
                    store.terminals.value["sDesktop"]?.attached == true
            }

            val reattaches = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().associateBy { it.request.session }
            assertEquals(ControlMode.Take, reattaches.getValue("sYou").request.control)
            assertEquals(7L, reattaches.getValue("sYou").request.resume)
            assertEquals(ControlMode.Take, reattaches.getValue("sPendingTake").request.control)
            assertEquals(ControlMode.IfFree, reattaches.getValue("sDesktop").request.control)
            assertEquals(10L, reattaches.getValue("sDesktop").request.resume)

            // Resumed attaches without a fresh Resized restore priorController instead of leaving Controller.None.
            assertEquals(Controller.You, store.terminals.value["sYou"]?.controller)
            assertEquals(Controller.Desktop, store.terminals.value["sDesktop"]?.controller)

            // 2. detachTerminal and releaseTerminal clear per-session control tracking.
            store.detachTerminal("sYou").getOrThrow()
            store.detachTerminal("sPendingTake").getOrThrow()
            store.detachTerminal("sDesktop").getOrThrow()
            store.attachTerminal("sYou", 44, 28, 9, 18, control = ControlMode.IfFree).getOrThrow()

            val ctrl = store.openTerminal("sRelease")
            ctrl.viewport(Grid(44, 28, 9, 18))
            ctrl.attach()
            waitUntil { store.terminals.value["sRelease"]?.attached == true }
            host.activeServerSessions.last().sendMessage(
                HostMessage.ResizedPush(Resized("sRelease", seq = 1L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You)),
            )
            waitUntil { store.terminals.value["sRelease"]?.controller == Controller.You }
            store.releaseTerminal("sRelease")
            store.attachTerminal("sRelease", 44, 28, 9, 18, control = ControlMode.IfFree).getOrThrow()

            client.disconnect()
            waitUntil { store.terminals.value["sYou"]?.attached == false }
            host.receivedClientMessages.clear()
            client.connect(routes, keys).getOrThrow()
            waitUntil { host.receivedClientMessages.count { it is ClientMessage.Attach } == 2 }
            val afterClear = host.receivedClientMessages.filterIsInstance<ClientMessage.Attach>().associateBy { it.request.session }
            assertEquals(ControlMode.IfFree, afterClear.getValue("sYou").request.control)
            assertEquals(ControlMode.IfFree, afterClear.getValue("sRelease").request.control)
        } finally {
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun missionSlotSwitchAndSplitPaneSwitchImmediatelyDetachPreviousTerminalAndPreserveDraft(): Unit = runBlocking {
        val scope = testScope()
        val host = FakeRunnerHost()
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest) =
                WebSocketDialResult.Connected(host.acceptConnection(scope))
        }
        val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
        val keys = pairKeysFor(host)
        val client = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
        val store = HostStore(host.fingerprint, scope, viewportDebounceMs = 40L)
        try {
            store.bindClient(client)
            client.connect(routes, keys).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            val server = host.activeServerSessions.single()

            // 1. Open Mission Agent A, attach with Take control, and write an unsent draft.
            val agentA = store.openTerminal("agent-a")
            agentA.viewport(Grid(44, 28, 9, 18))
            agentA.attach()
            waitUntil { store.terminals.value["agent-a"]?.attached == true }
            server.sendMessage(
                HostMessage.ResizedPush(
                    Resized("agent-a", seq = 1L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                ),
            )
            waitUntil { store.terminals.value["agent-a"]?.controller == Controller.You }
            store.updateDraft("agent-a", "unsent mission agent draft")

            // 2. Switch Agent A -> Agent B: Agent A detaches immediately while draft survives, then Agent B attaches.
            val selectedAfterB = switchMissionAgentSession("agent-a", "agent-b", store)
            assertEquals("agent-b", selectedAfterB)
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Detach && it.request.session == "agent-a" } }
            assertEquals(false, store.terminals.value["agent-a"]?.attached)
            assertEquals(Controller.None, store.terminals.value["agent-a"]?.controller)
            assertEquals("unsent mission agent draft", store.terminals.value["agent-a"]?.draftText)
            assertFalse("agent-a" in store.attachedTerminalIds())

            val agentB = store.openTerminal("agent-b")
            agentB.viewport(Grid(44, 28, 9, 18))
            agentB.attach()
            waitUntil { store.terminals.value["agent-b"]?.attached == true }
            assertEquals(listOf("agent-b"), store.attachedTerminalIds())

            // 3. Switch Agent B -> Feed: Agent B detaches immediately too.
            val selectedAfterFeed = switchMissionAgentSession("agent-b", null, store)
            assertNull(selectedAfterFeed)
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Detach && it.request.session == "agent-b" } }
            assertTrue(store.attachedTerminalIds().isEmpty())

            // 4. Split-tab pane switch parity (TerminalScreen.switchTo via AppRouter.replaceTop):
            val router = AppRouter(hasPairedComputers = true, hasSkippedOnboarding = true)
            val pane1Dest = Destination.Terminal(host.fingerprint, "pane-1", tabId = "tab-1")
            router.navigate(pane1Dest)
            val pane1 = store.openTerminal("pane-1")
            pane1.viewport(Grid(44, 28, 9, 18))
            pane1.attach()
            waitUntil { store.terminals.value["pane-1"]?.attached == true }
            store.updateDraft("pane-1", "pane-1 draft")

            // Activity recreation keeps same destination -> must NOT release pane-1.
            assertTrue(pane1Dest.isSameSession(router.state.value.current))

            // Replacing top with pane-2 ends pane-1's session -> releases pane-1 immediately while keeping draft.
            router.replaceTop(pane1Dest.copy(sessionId = "pane-2"))
            assertFalse(pane1Dest.isSameSession(router.state.value.current))
            store.releaseTerminal("pane-1")
            waitUntil { host.receivedClientMessages.any { it is ClientMessage.Detach && it.request.session == "pane-1" } }
            assertEquals("pane-1 draft", store.terminals.value["pane-1"]?.draftText)
        } finally {
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun rapidMissionSlotReopenWithDelayedOldDetachAndImmediateResizedKeepsSessionAttachedAndControlled(): Unit = runBlocking {
        val scope = testScope()
        val host = FakeRunnerHost()
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest) =
                WebSocketDialResult.Connected(host.acceptConnection(scope))
        }
        val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
        val keys = pairKeysFor(host)
        val client = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
        val store = HostStore(host.fingerprint, scope, viewportDebounceMs = 40L)
        try {
            store.bindClient(client)
            client.connect(routes, keys).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            val server = host.activeServerSessions.single()

            // Initial attach of Agent A.
            var terminal = store.openTerminal("agent-a")
            terminal.viewport(Grid(44, 28, 9, 18))
            terminal.attach()
            waitUntil { store.terminals.value["agent-a"]?.attached == true }
            server.sendMessage(
                HostMessage.ResizedPush(
                    Resized("agent-a", seq = 1L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                ),
            )
            waitUntil { terminal.interactive }
            store.updateDraft("agent-a", "keep across rapid toggle")

            // Hammer rapid A -> Feed -> A cycles where the old Detach reply is delayed until AFTER
            // the new Attach arrives, stale pre-detach frames arrive before old Detach ack, and fresh
            // Resized arrives immediately around the new Attach Result (alternating before/after).
            repeat(12) { round ->
                val detachSeen = CompletableDeferred<Long>()
                val allowDetachReply = CompletableDeferred<Unit>()
                val detachReplySent = CompletableDeferred<Unit>()
                val baseSeq = (round + 1) * 100L
                val sendResizedBeforeAttachResult = round % 2 == 0

                host.onClientMessage = { msg, reply ->
                    when (msg) {
                        is ClientMessage.Detach -> {
                            detachSeen.complete(msg.request.id)
                            scope.launch {
                                allowDetachReply.await()
                                // Stale pushes arriving before old Detach ack MUST be dropped!
                                server.sendMessage(
                                    HostMessage.OutputPush(
                                        Output("agent-a", seq = baseSeq - 1L, data = TerminalBytes("stale".toByteArray())),
                                    ),
                                )
                                server.sendMessage(
                                    HostMessage.ResizedPush(
                                        Resized("agent-a", seq = baseSeq - 1L, cols = 120, rows = 40, cellWidth = 9, cellHeight = 18, controller = Controller.Desktop),
                                    ),
                                )
                                server.sendMessage(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                                detachReplySent.complete(Unit)
                            }
                        }
                        is ClientMessage.Attach -> {
                            scope.launch {
                                // Ensure old Detach has been sent and release it right as new Attach runs.
                                detachSeen.await()
                                allowDetachReply.complete(Unit)
                                detachReplySent.await()
                                server.sendMessage(
                                    HostMessage.SnapshotPush(
                                        Snapshot(
                                            "agent-a",
                                            seq = baseSeq,
                                            cols = 44,
                                            rows = 28,
                                            data = TerminalBytes("round-$round".toByteArray()),
                                            more = false,
                                        ),
                                    ),
                                )
                                if (sendResizedBeforeAttachResult) {
                                    server.sendMessage(
                                        HostMessage.ResizedPush(
                                            Resized("agent-a", seq = baseSeq + 1L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                                        ),
                                    )
                                    server.sendMessage(
                                        HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}"""))),
                                    )
                                } else {
                                    server.sendMessage(
                                        HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}"""))),
                                    )
                                    server.sendMessage(
                                        HostMessage.ResizedPush(
                                            Resized("agent-a", seq = baseSeq + 1L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                                        ),
                                    )
                                }
                            }
                        }
                        else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                    }
                }

                // Rapid A -> Feed (starts delayed old Detach) then immediately Feed -> A (new Attach).
                assertNull(switchMissionAgentSession("agent-a", null, store))
                detachSeen.await()
                val reopened = store.openTerminal("agent-a")
                reopened.viewport(Grid(44, 28, 9, 18))
                reopened.attach()
                terminal = reopened

                waitUntil {
                    val st = store.terminals.value["agent-a"]
                    st != null && st.attached && st.controller == Controller.You && st.lastSeq == baseSeq + 1L && terminal.interactive
                }
                // Give any delayed old Detach continuation a chance to run and verify it NEVER clobbers state.
                delay(15)
                val settled = store.terminals.value["agent-a"]!!
                assertTrue("Round $round must stay attached", settled.attached)
                assertEquals("Round $round must preserve Controller.You", Controller.You, settled.controller)
                assertTrue("Round $round must stay interactive", terminal.interactive)
                assertEquals("keep across rapid toggle", settled.draftText)
            }
        } finally {
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun foregroundLifecycleTrackerIgnoresConfigChangesAndOnlyFiresOnTrueBackground(): Unit {
        var foregroundCount = 0
        var backgroundCount = 0
        val tracker = ForegroundLifecycleTracker(
            onEnterForeground = { foregroundCount++ },
            onEnterBackground = { backgroundCount++ },
        )

        // Cold launch enters foreground once.
        tracker.onActivityStarted()
        assertEquals(1, foregroundCount)
        assertEquals(0, backgroundCount)

        // Configuration change (rotation / dark-mode / font-scale): old Activity stops with isChangingConfigurations=true,
        // new Activity starts -> neither background nor duplicate foreground fires!
        tracker.onActivityStopped(isChangingConfigurations = true)
        assertEquals(1, foregroundCount)
        assertEquals(0, backgroundCount)
        tracker.onActivityStarted()
        assertEquals(1, foregroundCount)
        assertEquals(0, backgroundCount)

        // Secondary Activity starts/stops on top while MainActivity stays or transitions -> no premature background.
        tracker.onActivityStarted()
        tracker.onActivityStopped(isChangingConfigurations = false)
        assertEquals(1, foregroundCount)
        assertEquals(0, backgroundCount)

        // True background (last started Activity stops without config change) -> fires background once.
        tracker.onActivityStopped(isChangingConfigurations = false)
        assertEquals(1, foregroundCount)
        assertEquals(1, backgroundCount)

        // Return from true background -> enters foreground again.
        tracker.onActivityStarted()
        assertEquals(2, foregroundCount)
        assertEquals(1, backgroundCount)
    }

    @Test
    fun hostStorePreservesFeedGoalAcrossLoadOlderFeedAndSendsDismissReopenQuestionRpcs(): Unit = runBlocking {
        val scope = testScope()
        val host = FakeRunnerHost()
        host.onClientMessage = { msg, reply ->
            when (msg) {
                is ClientMessage.Feed -> {
                    val page = if (msg.request.before == null) {
                        FeedPage(
                            entries = listOf(
                                FeedEntry("e2", "2026-10-20T09:02:00Z", "coder", emptyList(), FeedContent.Message("latest")),
                            ),
                            before = "e2",
                            goal = "  Ship parity cleanly  ",
                        )
                    } else {
                        FeedPage(
                            entries = listOf(
                                FeedEntry("e1", "2026-10-20T09:01:00Z", "system", emptyList(), FeedContent.Signal("mission_start", kotlinx.serialization.json.buildJsonObject {})),
                            ),
                            before = null,
                            goal = null,
                        )
                    }
                    reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(page))))
                }
                else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
            }
        }
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest) =
                WebSocketDialResult.Connected(host.acceptConnection(scope))
        }
        val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
        val keys = pairKeysFor(host)
        val client = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
        val store = HostStore(host.fingerprint, scope)
        try {
            store.bindClient(client)
            client.connect(routes, keys).getOrThrow()

            // Initial page populates trimmed goal and hasServerGoal=true.
            store.loadFeedPage("m1").getOrThrow()
            assertEquals("Ship parity cleanly", store.feeds.value["m1"]?.goal)
            assertEquals(true, store.feeds.value["m1"]?.hasServerGoal)

            // loadOlderFeed (before != null, page.goal == null) MUST NOT clobber goal or hasServerGoal!
            store.loadOlderFeed("m1").getOrThrow()
            assertEquals("Ship parity cleanly", store.feeds.value["m1"]?.goal)
            assertEquals(true, store.feeds.value["m1"]?.hasServerGoal)
            assertEquals(listOf("e1", "e2"), store.feeds.value["m1"]?.entries?.map { it.id })

            // dismissQuestion & reopenQuestion wire requests
            store.dismissQuestion("m1", "q-1").getOrThrow()
            store.reopenQuestion("m1", "q-1").getOrThrow()
            assertTrue(
                host.receivedClientMessages.any {
                    it is ClientMessage.Action && it.request is ActionRequest.DismissQuestion &&
                        it.request.mission == "m1" && it.request.question == "q-1"
                },
            )
            assertTrue(
                host.receivedClientMessages.any {
                    it is ClientMessage.Action && it.request is ActionRequest.ReopenQuestion &&
                        it.request.mission == "m1" && it.request.question == "q-1"
                },
            )
        } finally {
            client.disconnect()
            client.close()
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
