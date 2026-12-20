package com.wycstudios.runner.android.ui.computers

import com.wycstudios.runner.android.models.Computer
import com.wycstudios.runner.android.models.ComputerRoutePolicy
import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.DirectProbeFailureKind
import com.wycstudios.runner.android.models.DirectRouteDiagnostic
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.Secret
import com.wycstudios.runner.android.models.companion.ActionKind
import com.wycstudios.runner.android.models.companion.ActionRequest
import com.wycstudios.runner.android.models.companion.ActionTarget
import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.CompanionJson
import com.wycstudios.runner.android.models.companion.HostMessage
import com.wycstudios.runner.android.models.companion.ResultMessage
import com.wycstudios.runner.android.models.companion.Welcome
import com.wycstudios.runner.android.services.account.AccountService
import com.wycstudios.runner.android.services.account.HttpJsonResponse
import com.wycstudios.runner.android.services.account.JsonHttpClient
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.connection.WebSocketDialRequest
import com.wycstudios.runner.android.services.connection.WebSocketDialResult
import com.wycstudios.runner.android.services.connection.WebSocketDialer
import com.wycstudios.runner.android.services.keystore.LocalComputerStore
import com.wycstudios.runner.android.services.keystore.PairedHostKeys
import com.wycstudios.runner.android.stores.AccountStore
import com.wycstudios.runner.android.stores.Hosts
import com.wycstudios.runner.android.stores.PreferencesStore
import com.wycstudios.runner.android.testsupport.FakeRunnerHost
import com.wycstudios.runner.android.testsupport.InMemorySecretStore
import com.wycstudios.runner.android.services.channel.X25519KeyPair
import com.wycstudios.runner.android.models.Fingerprint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RouteControlStateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun moveRouteReordersCleanlyAndHandlesBounds() {
        val base = listOf(RouteKind.Lan, RouteKind.Tailscale, RouteKind.Relay)
        assertEquals(
            listOf(RouteKind.Tailscale, RouteKind.Relay, RouteKind.Lan),
            RouteControlProjector.moveRoute(base, fromIndex = 0, toIndex = 2),
        )
        assertEquals(
            listOf(RouteKind.Relay, RouteKind.Lan, RouteKind.Tailscale),
            RouteControlProjector.moveRoute(base, fromIndex = 2, toIndex = 0),
        )
        assertEquals(base, RouteControlProjector.moveRoute(base, fromIndex = -1, toIndex = 1))
        assertEquals(base, RouteControlProjector.moveRoute(base, fromIndex = 1, toIndex = 99))
    }

    @Test
    fun projectRoutesReflectsOrderDisabledDiagnosticsAndTurnedOff() {
        val computer = Computer(
            id = "fp",
            fingerprint = "2f4b 9d01 38ac 1232 931f",
            name = "Mac Studio",
            paired = true,
            relayConfigured = true,
            lanEndpoint = DirectEndpoint("192.168.1.42", 41920),
            tailscaleEndpoint = DirectEndpoint("mac-studio.tail1a2b.ts.net", 41920),
            tailscaleDiagnostic = DirectRouteDiagnostic(
                kind = DirectProbeFailureKind.TimedOut,
                endpoint = DirectEndpoint("mac-studio.tail1a2b.ts.net", 41920),
                failedAt = "2026-12-20T00:00:00Z",
            ),
            routeOverride = ComputerRoutePolicy(
                useDefault = false,
                order = listOf(RouteKind.Tailscale, RouteKind.Lan, RouteKind.Relay),
                disabled = listOf(RouteKind.Relay),
                turnedOff = false,
            ),
        )

        val connected = HostConnectionState.Connected(
            route = RouteKind.Lan,
            welcome = Welcome(1, "Mac Studio", "0.22.0", "macos"),
            rttMs = 2,
        )
        val proj = RouteControlProjector.project(
            computer = computer,
            activeConnectionState = connected,
            globalDefaultPriority = RouteKind.defaultPriority(),
            isSignedIn = true,
        )

        assertEquals(listOf(RouteKind.Tailscale, RouteKind.Lan, RouteKind.Relay), proj.orderedRoutes)
        assertTrue(proj.hasCustomPolicy)
        assertFalse(proj.isTurnedOff)

        val tsRow = proj.rows[0]
        assertEquals("Timed out", tsRow.badgeText)
        assertTrue(tsRow.badgeWarning)
        assertTrue(tsRow.enabled)

        val lanRow = proj.rows[1]
        assertEquals("2 ms", lanRow.badgeText)
        assertTrue(lanRow.badgeActive)
        assertTrue(lanRow.enabled)

        val relayRow = proj.rows[2]
        assertEquals("Off", relayRow.badgeText)
        assertFalse(relayRow.enabled)

        // Turned off disables every route row visually and marks isTurnedOff.
        val turnedOffProj = RouteControlProjector.project(
            computer = computer.copy(routeOverride = ComputerRoutePolicy(turnedOff = true)),
            activeConnectionState = null,
            globalDefaultPriority = RouteKind.defaultPriority(),
            isSignedIn = false,
        )
        assertTrue(turnedOffProj.isTurnedOff)
        assertTrue(turnedOffProj.rows.all { !it.enabled && it.badgeText == "Off" })
    }

    @Test
    fun hostsRouteResetAndHostStoreCompanionActionsWorkEndToEnd(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val host = FakeRunnerHost(
                onClientMessage = { msg, reply ->
                    when (msg) {
                        is ClientMessage.Action -> when (val act = msg.request) {
                            is ActionRequest.Folders -> reply(
                                HostMessage.Result(
                                    ResultMessage(
                                        act.id,
                                        CompanionJson.parseToJsonElement(
                                            """{"path":"/Users/dev","parent":"/Users","folders":["runner","quill"]}""",
                                        ),
                                    ),
                                ),
                            )
                            is ActionRequest.StartChat -> reply(
                                HostMessage.Result(
                                    ResultMessage(act.id, CompanionJson.parseToJsonElement("""{"session":"s-chat-1"}""")),
                                ),
                            )
                            is ActionRequest.StartShell -> reply(
                                HostMessage.Result(
                                    ResultMessage(act.id, CompanionJson.parseToJsonElement("""{"session":"s-shell-1"}""")),
                                ),
                            )
                            is ActionRequest.StartMission -> reply(
                                HostMessage.Result(
                                    ResultMessage(act.id, CompanionJson.parseToJsonElement("""{"mission":"m-1"}""")),
                                ),
                            )
                            is ActionRequest.CreateProject -> reply(
                                HostMessage.Result(
                                    ResultMessage(act.id, CompanionJson.parseToJsonElement("""{"project":"p-1"}""")),
                                ),
                            )
                            else -> reply(HostMessage.Result(ResultMessage(act.id, JsonNull)))
                        }
                        else -> msg.requestId()?.let { reply(HostMessage.Result(ResultMessage(it, JsonNull))) }
                    }
                },
            )
            val clientPair = X25519KeyPair.generate()
            host.allowedClientKeys.add(Fingerprint.encodeKey(clientPair.publicKeyCopy()))
            val secrets = InMemorySecretStore()
            secrets.putHostKeys(
                PairedHostKeys.fromRaw(
                    fingerprint = host.fingerprint,
                    clientPrivateKey = clientPair.privateKeyCopy(),
                    hostPublicKey = host.hostKeyPair.publicKeyCopy(),
                    pairedAt = "2026-12-20T00:00:00Z",
                ),
            )
            val dataDir = tempFolder.newFolder("hosts-actions")
            val localStore = LocalComputerStore(dataDir)
            localStore.upsertPaired(
                fingerprint = host.fingerprint,
                name = "Studio",
                pairedAt = "2026-12-20T00:00:00Z",
                lan = DirectEndpoint("192.168.1.42", 41920),
            )
            val prefs = PreferencesStore(dataDir)
            val unusedHttp = object : JsonHttpClient {
                override suspend fun postJson(url: String, bodyJson: String, bearerToken: Secret?): Result<HttpJsonResponse> =
                    error("Unused")
            }
            val accountStore = AccountStore(secrets, AccountService(unusedHttp))
            val dialer = object : WebSocketDialer {
                override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult =
                    WebSocketDialResult.Connected(host.acceptConnection(scope))
            }
            val hosts = Hosts(secrets, localStore, accountStore, prefs, dialer, scope)

            assertTrue(hosts.openHost(host.fingerprint).isSuccess)
            val store = hosts.hostStoreFor(host.fingerprint)

            val folders = store.listFolders().getOrThrow()
            assertEquals("/Users/dev", folders.path)
            assertEquals(listOf("runner", "quill"), folders.folders)

            assertEquals("s-chat-1", store.startChat(runtime = "claude", project = "p-1").getOrThrow().session)
            assertEquals("s-shell-1", store.startShell(project = "p-1").getOrThrow().session)
            assertEquals("m-1", store.startMission(crew = "neon trio", title = "Ship M2").getOrThrow().mission)
            assertEquals("p-1", store.createProject(name = "runner", path = "/Users/dev/runner").getOrThrow().project)
            assertTrue(store.renameTarget(ActionTarget(ActionKind.Tab, "t1"), "Renamed").isSuccess)
            assertTrue(store.pinTarget(ActionTarget(ActionKind.Tab, "t1"), true).isSuccess)
            assertTrue(store.stopSession("s-chat-1").isSuccess)
            assertTrue(store.resumeSession("s-chat-1").isSuccess)
            assertTrue(store.archiveTarget(ActionTarget(ActionKind.Tab, "t1")).isSuccess)

            // Route reorder, turn off, and reset to default reconnect cleanly.
            hosts.reorderRoutes(host.fingerprint, listOf(RouteKind.Tailscale, RouteKind.Lan, RouteKind.Relay))
            assertEquals(
                listOf(RouteKind.Tailscale, RouteKind.Lan, RouteKind.Relay),
                localStore.get(host.fingerprint)?.routeOverride?.order,
            )
            hosts.setTurnedOff(host.fingerprint, true)
            assertTrue(localStore.isTurnedOff(host.fingerprint))
            assertEquals(null, hosts.activeHostClient())

            hosts.resetRoutePolicy(host.fingerprint)
            assertFalse(localStore.isTurnedOff(host.fingerprint))
            assertEquals(null, localStore.get(host.fingerprint)?.routeOverride)
            assertTrue(hosts.activeConnectionState.value.second is HostConnectionState.Connected)
        } finally {
            scope.cancel()
        }
    }
}
