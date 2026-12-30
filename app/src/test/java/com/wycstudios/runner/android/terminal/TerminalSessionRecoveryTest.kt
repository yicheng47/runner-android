package com.wycstudios.runner.android.terminal

import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.Fingerprint
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.companion.ActionRequest
import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.ClosedReason
import com.wycstudios.runner.android.models.companion.CompanionJson
import com.wycstudios.runner.android.models.companion.ControlMode
import com.wycstudios.runner.android.models.companion.Controller
import com.wycstudios.runner.android.models.companion.ErrorCode
import com.wycstudios.runner.android.models.companion.ErrorMessage
import com.wycstudios.runner.android.models.companion.HostMessage
import com.wycstudios.runner.android.models.companion.Output
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.Pane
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
import com.wycstudios.runner.android.ui.sessions.ActionConfirmation
import com.wycstudios.runner.android.ui.sessions.SessionListItem
import com.wycstudios.runner.android.ui.sessions.SessionRowAction
import com.wycstudios.runner.android.ui.sessions.SessionRowActions
import com.wycstudios.runner.android.ui.sessions.ValidatedWireAction
import com.wycstudios.runner.android.ui.terminal.TerminalArchiveDecision
import com.wycstudios.runner.android.ui.terminal.TerminalBannerAction
import com.wycstudios.runner.android.ui.terminal.TerminalMenuAction
import com.wycstudios.runner.android.ui.terminal.TerminalOverlay
import com.wycstudios.runner.android.ui.terminal.TerminalPresentation
import com.wycstudios.runner.android.ui.terminal.TerminalRunAction
import com.wycstudios.runner.android.ui.terminal.bannerAction
import com.wycstudios.runner.android.ui.terminal.canDispatchTerminalRunAction
import com.wycstudios.runner.android.ui.terminal.overlay
import com.wycstudios.runner.android.ui.terminal.resolveTerminalArchiveDecision
import com.wycstudios.runner.android.ui.terminal.resolveTerminalMenuActions
import com.wycstudios.runner.android.ui.terminal.runAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class TerminalSessionRecoveryTest {

    private fun testScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun pairKeysFor(host: FakeRunnerHost): PairedHostKeys {
        val clientPair = X25519KeyPair.generate()
        host.allowedClientKeys.add(Fingerprint.encodeKey(clientPair.publicKeyCopy()))
        return PairedHostKeys.fromRaw(
            fingerprint = host.fingerprint,
            clientPrivateKey = clientPair.privateKeyCopy(),
            hostPublicKey = host.hostKeyPair.publicKeyCopy(),
            pairedAt = "2026-12-29T00:00:00Z",
        )
    }

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("Timed out waiting for condition")
            }
            delay(10)
        }
    }

    private fun overviewWith(vararg entries: Pair<String, Session>): Overview = Overview(
        projects = emptyList(),
        tabs = entries.map { (id, session) ->
            Tab("tab-$id", null, session.title, pinned = false, panes = Pane.Leaf(id), shells = emptyList())
        },
        missions = emptyList(),
        sessions = entries.toMap(),
    )

    private fun connectHarness(
        scope: CoroutineScope,
        host: FakeRunnerHost,
    ): Pair<HostClient, HostStore> {
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest) =
                WebSocketDialResult.Connected(host.acceptConnection(scope))
        }
        val client = HostClient(host.fingerprint, dialer, scope, closeSettleTimeoutMs = 50L)
        val store = HostStore(host.fingerprint, scope, viewportDebounceMs = 40L)
        store.bindClient(client)
        return client to store
    }

    @Test
    fun freshOverviewCrashedChatAndAgentBlockAttachAndExplicitResumeOrdersResumeBeforeAttachWithSameId(): Unit = runBlocking {
        val scope = testScope()
        val liveSessions = mutableSetOf<String>()
        val eventOrder = CopyOnWriteArrayList<String>()
        val resumeGate = CompletableDeferred<Unit>()
        val resumeStarted = CompletableDeferred<Unit>()
        val serverOverview = AtomicReference(
            overviewWith(
                "s-chat" to Session(
                    kind = SessionKind.Chat,
                    title = "Crashed chat",
                    status = SessionStatus(status = Status.Error, unread = false),
                    resumable = true,
                ),
                "s-agent" to Session(
                    kind = SessionKind.Agent,
                    title = "coder",
                    roleHandle = "coder",
                    status = SessionStatus(status = Status.Error, unread = false),
                    resumable = true,
                ),
            ),
        )
        lateinit var host: FakeRunnerHost
        host = FakeRunnerHost(
            onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Overview -> reply(
                        HostMessage.Result(
                            ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(serverOverview.get())),
                        ),
                    )
                    is ClientMessage.Action -> when (val action = msg.request) {
                        is ActionRequest.Resume -> {
                            eventOrder.add("resume:${action.session}:${action.cols}x${action.rows}")
                            if (action.session == "s-chat") {
                                resumeStarted.complete(Unit)
                                scope.launch {
                                    resumeGate.await()
                                    liveSessions.add(action.session)
                                    val cur = serverOverview.get()
                                    val existing = cur.sessions.getValue(action.session)
                                    serverOverview.set(
                                        cur.copy(
                                            sessions = cur.sessions + (
                                                action.session to existing.copy(
                                                    status = existing.status.copy(status = Status.Idle),
                                                )
                                            ),
                                        ),
                                    )
                                    host.activeServerSessions.singleOrNull()?.sendMessage(
                                        HostMessage.Result(
                                            ResultMessage(
                                                action.id,
                                                CompanionJson.parseToJsonElement("""{"session":"${action.session}"}"""),
                                            ),
                                        ),
                                    )
                                }
                            } else {
                                liveSessions.add(action.session)
                                val cur = serverOverview.get()
                                val existing = cur.sessions.getValue(action.session)
                                serverOverview.set(
                                    cur.copy(
                                        sessions = cur.sessions + (
                                            action.session to existing.copy(
                                                status = existing.status.copy(status = Status.Idle),
                                            )
                                        ),
                                    ),
                                )
                                reply(
                                    HostMessage.Result(
                                        ResultMessage(
                                            action.id,
                                            CompanionJson.parseToJsonElement("""{"session":"${action.session}"}"""),
                                        ),
                                    ),
                                )
                            }
                        }
                        else -> reply(HostMessage.Result(ResultMessage(action.id, JsonNull)))
                    }
                    is ClientMessage.Attach -> {
                        eventOrder.add("attach:${msg.request.session}:${msg.request.control.wireValue}")
                        if (msg.request.session in liveSessions) {
                            reply(
                                HostMessage.Result(
                                    ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}""")),
                                ),
                            )
                        } else {
                            reply(
                                HostMessage.Error(
                                    ErrorMessage(
                                        id = msg.request.id,
                                        code = ErrorCode.NotRunning,
                                        message = "The session has no live terminal.",
                                    ),
                                ),
                            )
                        }
                    }
                    else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                }
            },
        )
        val (client, store) = connectHarness(scope, host)
        try {
            val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
            client.connect(routes, pairKeysFor(host)).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            host.activeServerSessions.single().sendMessage(HostMessage.OverviewPush(serverOverview.get()))
            waitUntil { store.overview.value?.sessions?.containsKey("s-chat") == true }

            // Fresh overview without any prior ClosedPush: neither chat nor mission agent attaches.
            val chatController = store.openTerminal("s-chat")
            chatController.viewport(Grid(cols = 44, rows = 28, cellWidth = 9, cellHeight = 18))
            chatController.attach()

            val agentController = store.openTerminal("s-agent")
            agentController.viewport(Grid(cols = 44, rows = 28, cellWidth = 9, cellHeight = 18))
            agentController.attach()

            delay(60)
            assertTrue("Must not send Attach for crashed sessions on fresh overview", eventOrder.isEmpty())
            assertNull(chatController.error.value)
            assertNull(agentController.error.value)
            assertTrue(store.attachTerminal("s-chat", 44, 28, control = ControlMode.Take).isFailure)
            assertTrue("Direct HostStore.attachTerminal must also block dead sessions", eventOrder.isEmpty())

            val chatPres = TerminalPresentation.project(true, "s-chat", store.overview.value?.sessions?.get("s-chat"), null)
            assertEquals(Status.Error, chatPres.status)
            assertEquals(TerminalOverlay.Stopped, chatPres.overlay(store.terminals.value["s-chat"]?.closedReason))
            assertEquals(TerminalRunAction.Resume, chatPres.runAction(TerminalOverlay.Stopped, sessionPresent = true))

            // Concurrent Resume calls coalesce to ONE wire Resume followed by ONE Attach for the same session ID.
            val r1 = async { chatController.resume() }
            resumeStarted.await()
            val r2 = async { chatController.resume() }
            resumeGate.complete(Unit)
            assertTrue(r1.await().isSuccess)
            assertTrue(r2.await().isSuccess)
            waitUntil { store.terminals.value["s-chat"]?.attached == true }
            delay(40)

            assertEquals(listOf("resume:s-chat:44x28", "attach:s-chat:take"), eventOrder.toList())
            assertEquals(
                0,
                host.receivedClientMessages.count {
                    it is ClientMessage.Action && (it.request is ActionRequest.StartChat || it.request is ActionRequest.Restart)
                },
            )
            assertEquals(
                1,
                host.receivedClientMessages.count { it is ClientMessage.Action && it.request is ActionRequest.Resume },
            )
            assertEquals(
                1,
                host.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-chat" },
            )

            // Mission agent resumes its own session in the same strict Resume -> Attach order.
            assertTrue(agentController.resume().isSuccess)
            waitUntil { store.terminals.value["s-agent"]?.attached == true }
            assertEquals(
                listOf("resume:s-chat:44x28", "attach:s-chat:take", "resume:s-agent:44x28", "attach:s-agent:take"),
                eventOrder.toList(),
            )
        } finally {
            store.releaseTerminal("s-chat")
            store.releaseTerminal("s-agent")
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun attachNotRunningRaceRefreshesAndRecoversWithoutLoopEvenWhenRefreshFails(): Unit = runBlocking {
        val scope = testScope()
        val failOverview = AtomicBoolean(false)
        val liveSessions = mutableSetOf<String>()
        val serverOverview = AtomicReference(
            overviewWith(
                "s-race" to Session(
                    kind = SessionKind.Chat,
                    title = "Racing chat",
                    status = SessionStatus(status = Status.Working, unread = false),
                    resumable = true,
                ),
                "s-fail-refresh" to Session(
                    kind = SessionKind.Chat,
                    title = "Refresh-fail chat",
                    status = SessionStatus(status = Status.Working, unread = false),
                    resumable = true,
                ),
                "s-fail-refresh-nonres" to Session(
                    kind = SessionKind.Chat,
                    title = "Refresh-fail non-resumable",
                    status = SessionStatus(status = Status.Working, unread = false),
                    resumable = false,
                ),
                "s-stale-live" to Session(
                    kind = SessionKind.Chat,
                    title = "Stale-live chat",
                    status = SessionStatus(status = Status.Idle, unread = false),
                    resumable = true,
                ),
            ),
        )
        lateinit var host: FakeRunnerHost
        host = FakeRunnerHost(
            onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Overview -> {
                        if (failOverview.get()) {
                            reply(HostMessage.Error(ErrorMessage(id = msg.request.id, code = ErrorCode.Failed, message = "Overview failed")))
                        } else {
                            reply(
                                HostMessage.Result(
                                    ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(serverOverview.get())),
                                ),
                            )
                        }
                    }
                    is ClientMessage.Attach -> {
                        if (msg.request.session in liveSessions) {
                            reply(
                                HostMessage.Result(
                                    ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}""")),
                                ),
                            )
                        } else {
                            reply(
                                HostMessage.Error(
                                    ErrorMessage(
                                        id = msg.request.id,
                                        code = ErrorCode.NotRunning,
                                        message = "The session has no live terminal.",
                                    ),
                                ),
                            )
                        }
                    }
                    is ClientMessage.Action -> when (val action = msg.request) {
                        is ActionRequest.Resume -> {
                            liveSessions.add(action.session)
                            reply(
                                HostMessage.Result(
                                    ResultMessage(
                                        action.id,
                                        CompanionJson.parseToJsonElement("""{"session":"${action.session}"}"""),
                                    ),
                                ),
                            )
                        }
                        else -> reply(HostMessage.Result(ResultMessage(action.id, JsonNull)))
                    }
                    else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                }
            },
        )
        val (client, store) = connectHarness(scope, host)
        try {
            val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
            client.connect(routes, pairKeysFor(host)).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            host.activeServerSessions.single().sendMessage(HostMessage.OverviewPush(serverOverview.get()))
            waitUntil { store.overview.value?.sessions?.containsKey("s-race") == true }

            // 1. Attach races an exit -> host returns notRunning -> overview refreshes to Status.Error.
            serverOverview.set(
                serverOverview.get().copy(
                    sessions = serverOverview.get().sessions + (
                        "s-race" to serverOverview.get().sessions.getValue("s-race").copy(
                            status = SessionStatus(status = Status.Error, unread = false),
                        )
                    ),
                ),
            )
            val raceCtrl = store.openTerminal("s-race")
            raceCtrl.viewport(Grid(44, 28, 9, 18))
            raceCtrl.attach()

            waitUntil { store.overview.value?.sessions?.get("s-race")?.status?.status == Status.Error }
            delay(50)
            assertEquals(1, host.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-race" })
            assertEquals(1, host.receivedClientMessages.count { it is ClientMessage.Overview })
            assertEquals(ClosedReason.Exited, store.terminals.value["s-race"]?.closedReason)
            assertFalse("s-race" in store.attachedTerminalIds())
            assertNull("Recovered notRunning must not leave a Retry error banner", raceCtrl.error.value)

            // Repeated attach attempt before explicit Resume is blocked.
            raceCtrl.attach()
            delay(40)
            assertEquals(1, host.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-race" })

            // Explicit Resume recovers and attaches.
            assertTrue(raceCtrl.resume().isSuccess)
            waitUntil { store.terminals.value["s-race"]?.attached == true }
            assertEquals(2, host.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-race" })

            // 2. Attach returns notRunning AND refreshOverview FAILS -> still transitions cleanly to recovery, no loop.
            failOverview.set(true)
            val failRefreshCtrl = store.openTerminal("s-fail-refresh")
            failRefreshCtrl.viewport(Grid(44, 28, 9, 18))
            failRefreshCtrl.attach()

            waitUntil {
                store.terminals.value["s-fail-refresh"]?.closedReason == ClosedReason.Exited &&
                    failRefreshCtrl.error.value == "Overview failed"
            }
            val stalePres = TerminalPresentation.project(
                true,
                "s-fail-refresh",
                store.overview.value?.sessions?.get("s-fail-refresh"),
                null,
            )
            val staleOverlay = stalePres.overlay(store.terminals.value["s-fail-refresh"]?.closedReason)
            assertEquals(TerminalOverlay.Stopped, staleOverlay)
            assertEquals(TerminalRunAction.Resume, stalePres.runAction(staleOverlay, sessionPresent = true))
            assertEquals(
                TerminalBannerAction.Dismiss,
                stalePres.bannerAction(staleOverlay, sessionPresent = true, attached = false),
            )
            // Calling attach again is blocked; explicit Resume still succeeds despite stale overview!
            failRefreshCtrl.attach()
            delay(40)
            assertEquals(
                1,
                host.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-fail-refresh" },
            )
            assertTrue(failRefreshCtrl.resume().isSuccess)
            waitUntil { store.terminals.value["s-fail-refresh"]?.attached == true }
            assertNull(failRefreshCtrl.error.value)

            // 3. Same notRunning + failed refresh on a non-resumable chat -> Ended overlay, Resume refused.
            val nonResCtrl = store.openTerminal("s-fail-refresh-nonres")
            nonResCtrl.viewport(Grid(44, 28, 9, 18))
            nonResCtrl.attach()
            waitUntil { store.terminals.value["s-fail-refresh-nonres"]?.closedReason == ClosedReason.Exited }
            val nonResPres = TerminalPresentation.project(
                true,
                "s-fail-refresh-nonres",
                store.overview.value?.sessions?.get("s-fail-refresh-nonres"),
                null,
            )
            assertEquals(TerminalOverlay.Ended, nonResPres.overlay(store.terminals.value["s-fail-refresh-nonres"]?.closedReason))
            assertTrue(nonResCtrl.resume().isFailure)
            assertEquals(
                0,
                host.receivedClientMessages.count {
                    it is ClientMessage.Action && it.request is ActionRequest.Resume && it.request.session == "s-fail-refresh-nonres"
                },
            )

            // 4. Attach returns notRunning while refresh STILL reports stale Idle -> stays closed, no loop.
            failOverview.set(false)
            val staleLiveCtrl = store.openTerminal("s-stale-live")
            staleLiveCtrl.viewport(Grid(44, 28, 9, 18))
            staleLiveCtrl.attach()
            waitUntil { store.terminals.value["s-stale-live"]?.closedReason == ClosedReason.Exited }
            delay(60)
            assertEquals(
                1,
                host.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-stale-live" },
            )
            assertEquals(ClosedReason.Exited, store.terminals.value["s-stale-live"]?.closedReason)
        } finally {
            store.releaseTerminal("s-race")
            store.releaseTerminal("s-fail-refresh")
            store.releaseTerminal("s-fail-refresh-nonres")
            store.releaseTerminal("s-stale-live")
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun distinguishesNotFoundFromNotRunningAndTransientErrorsAndRecoversOnFreshLiveStatusPush(): Unit = runBlocking {
        val scope = testScope()
        val transientFailsRemaining = AtomicBoolean(true)
        val failOverview = AtomicBoolean(true)
        val initialOverview = overviewWith(
            "s-gone" to Session(
                kind = SessionKind.Chat,
                title = "Deleted chat",
                status = SessionStatus(status = Status.Idle, unread = false),
                resumable = true,
            ),
            "s-transient" to Session(
                kind = SessionKind.Chat,
                title = "Live chat",
                status = SessionStatus(status = Status.Idle, unread = false),
                resumable = true,
            ),
            "s-desktop-resumed" to Session(
                kind = SessionKind.Chat,
                title = "Resumed on desktop",
                status = SessionStatus(status = Status.Error, unread = false),
                resumable = true,
            ),
            "s-shell-crashed" to Session(
                kind = SessionKind.Shell,
                title = "zsh",
                status = SessionStatus(status = Status.Error, unread = false),
            ),
        )
        lateinit var host: FakeRunnerHost
        host = FakeRunnerHost(
            onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Overview -> {
                        if (failOverview.get()) {
                            reply(HostMessage.Error(ErrorMessage(id = msg.request.id, code = ErrorCode.Failed, message = "Offline overview")))
                        } else {
                            reply(
                                HostMessage.Result(
                                    ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(initialOverview)),
                                ),
                            )
                        }
                    }
                    is ClientMessage.Attach -> when (msg.request.session) {
                        "s-gone" -> reply(
                            HostMessage.Error(ErrorMessage(id = msg.request.id, code = ErrorCode.NotFound, message = "No session has that id.")),
                        )
                        "s-transient" -> if (transientFailsRemaining.getAndSet(false)) {
                            reply(
                                HostMessage.Error(ErrorMessage(id = msg.request.id, code = ErrorCode.Failed, message = "Temporary host failure")),
                            )
                        } else {
                            reply(
                                HostMessage.Result(
                                    ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}""")),
                                ),
                            )
                        }
                        else -> reply(
                            HostMessage.Result(
                                ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}""")),
                            ),
                        )
                    }
                    else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                }
            },
        )
        val (client, store) = connectHarness(scope, host)
        try {
            val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
            client.connect(routes, pairKeysFor(host)).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            val server = host.activeServerSessions.single()
            server.sendMessage(HostMessage.OverviewPush(initialOverview))
            waitUntil { store.overview.value?.sessions?.containsKey("s-gone") == true }

            // 1. NotFound (even with failed refresh) marks Archived -> Ended overlay, Resume refused.
            val goneCtrl = store.openTerminal("s-gone")
            goneCtrl.viewport(Grid(44, 28, 9, 18))
            goneCtrl.attach()
            waitUntil { store.terminals.value["s-gone"]?.closedReason == ClosedReason.Archived }
            val gonePres = TerminalPresentation.project(true, "s-gone", store.overview.value?.sessions?.get("s-gone"), null)
            assertEquals(TerminalOverlay.Ended, gonePres.overlay(store.terminals.value["s-gone"]?.closedReason))
            assertEquals(TerminalRunAction.None, gonePres.runAction(TerminalOverlay.Ended, sessionPresent = true))
            assertTrue(goneCtrl.resume().isFailure)
            assertEquals(0, host.receivedClientMessages.count { it is ClientMessage.Action && it.request is ActionRequest.Resume })

            // 2. Transient ErrorCode.Failed does NOT mark closed -> RetryAttach works and attaches on retry!
            val liveCtrl = store.openTerminal("s-transient")
            liveCtrl.viewport(Grid(44, 28, 9, 18))
            liveCtrl.attach()
            waitUntil { liveCtrl.error.value == "Temporary host failure" }
            assertNull(store.terminals.value["s-transient"]?.closedReason)
            val livePres = TerminalPresentation.project(true, "s-transient", store.overview.value?.sessions?.get("s-transient"), null)
            assertNull(livePres.overlay(null))
            assertEquals(TerminalBannerAction.RetryAttach, livePres.bannerAction(null, sessionPresent = true, attached = false))
            liveCtrl.attach()
            waitUntil { store.terminals.value["s-transient"]?.attached == true }
            assertNull(liveCtrl.error.value)

            // 3. Crashed shell refuses both attach and resume.
            val shellCtrl = store.openTerminal("s-shell-crashed")
            shellCtrl.viewport(Grid(44, 28, 9, 18))
            shellCtrl.attach()
            assertTrue(shellCtrl.resume().isFailure)
            assertTrue(store.resumeSession("s-shell-crashed").isFailure)
            delay(40)
            assertEquals(0, host.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-shell-crashed" })
            assertEquals(0, host.receivedClientMessages.count { it is ClientMessage.Action && it.request is ActionRequest.Resume })

            // 4. Fresh StatusPush transitioning Error -> Idle allows attaching without sending Resume.
            val extCtrl = store.openTerminal("s-desktop-resumed")
            extCtrl.viewport(Grid(44, 28, 9, 18))
            extCtrl.attach()
            delay(40)
            assertEquals(0, host.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-desktop-resumed" })

            server.sendMessage(
                HostMessage.Status(StatusPush("s-desktop-resumed", SessionStatus(status = Status.Idle, unread = false))),
            )
            waitUntil { store.overview.value?.sessions?.get("s-desktop-resumed")?.status?.status == Status.Idle }
            extCtrl.attach()
            waitUntil { store.terminals.value["s-desktop-resumed"]?.attached == true }
            assertEquals(
                0,
                host.receivedClientMessages.count {
                    it is ClientMessage.Action && it.request is ActionRequest.Resume && it.request.session == "s-desktop-resumed"
                },
            )
        } finally {
            store.releaseTerminal("s-gone")
            store.releaseTerminal("s-transient")
            store.releaseTerminal("s-shell-crashed")
            store.releaseTerminal("s-desktop-resumed")
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun guardsAgainstStaleResultsAfterSwitchingSessionsOrHostsStaleOverviewAndMismatchedResumeId(): Unit = runBlocking {
        val scope = testScope()
        val resumeOldStarted = CompletableDeferred<Unit>()
        val resumeOldRelease = CompletableDeferred<Unit>()
        val staleOverviewStarted = CompletableDeferred<Unit>()
        val staleOverviewRelease = CompletableDeferred<Unit>()
        val resumeHostAStarted = CompletableDeferred<Unit>()
        val resumeHostARelease = CompletableDeferred<Unit>()
        val overviewCallCount = java.util.concurrent.atomic.AtomicInteger(0)

        val crashedOverview = overviewWith(
            "s-old" to Session(
                kind = SessionKind.Chat,
                title = "Old",
                status = SessionStatus(status = Status.Error, unread = false),
                resumable = true,
            ),
            "s-seq" to Session(
                kind = SessionKind.Chat,
                title = "Sequence",
                status = SessionStatus(status = Status.Error, unread = false),
                resumable = true,
            ),
            "s-mismatch" to Session(
                kind = SessionKind.Chat,
                title = "Mismatch",
                status = SessionStatus(status = Status.Error, unread = false),
                resumable = true,
            ),
        )
        val liveSeqOverview = crashedOverview.copy(
            sessions = crashedOverview.sessions + (
                "s-seq" to crashedOverview.sessions.getValue("s-seq").copy(
                    status = SessionStatus(status = Status.Idle, unread = false),
                )
            ),
        )

        lateinit var hostA: FakeRunnerHost
        hostA = FakeRunnerHost(
            onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Overview -> {
                        val call = overviewCallCount.incrementAndGet()
                        if (call == 1) {
                            staleOverviewStarted.complete(Unit)
                            scope.launch {
                                staleOverviewRelease.await()
                                hostA.activeServerSessions.singleOrNull()?.sendMessage(
                                    HostMessage.Result(
                                        ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(crashedOverview)),
                                    ),
                                )
                            }
                        } else {
                            reply(
                                HostMessage.Result(
                                    ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(liveSeqOverview)),
                                ),
                            )
                        }
                    }
                    is ClientMessage.Action -> when (val action = msg.request) {
                        is ActionRequest.Resume -> when (action.session) {
                            "s-old" -> {
                                resumeOldStarted.complete(Unit)
                                scope.launch {
                                    resumeOldRelease.await()
                                    hostA.activeServerSessions.singleOrNull()?.sendMessage(
                                        HostMessage.Result(
                                            ResultMessage(action.id, CompanionJson.parseToJsonElement("""{"session":"s-old"}""")),
                                        ),
                                    )
                                }
                            }
                            "s-mismatch" -> reply(
                                HostMessage.Result(
                                    ResultMessage(action.id, CompanionJson.parseToJsonElement("""{"session":"s-other-new"}""")),
                                ),
                            )
                            "s-host-a" -> {
                                resumeHostAStarted.complete(Unit)
                                scope.launch {
                                    resumeHostARelease.await()
                                    hostA.activeServerSessions.singleOrNull()?.sendMessage(
                                        HostMessage.Result(
                                            ResultMessage(action.id, CompanionJson.parseToJsonElement("""{"session":"s-host-a"}""")),
                                        ),
                                    )
                                }
                            }
                            else -> reply(
                                HostMessage.Result(
                                    ResultMessage(action.id, CompanionJson.parseToJsonElement("""{"session":"${action.session}"}""")),
                                ),
                            )
                        }
                        else -> reply(HostMessage.Result(ResultMessage(action.id, JsonNull)))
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
        val (clientA, storeA) = connectHarness(scope, hostA)
        try {
            val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
            clientA.connect(routes, pairKeysFor(hostA)).getOrThrow()
            waitUntil { storeA.connectionState.value is HostConnectionState.Connected }
            hostA.activeServerSessions.single().sendMessage(HostMessage.OverviewPush(crashedOverview))
            waitUntil { storeA.overview.value?.sessions?.containsKey("s-old") == true }

            // 1. Switching away from s-old while resume is in flight prevents late Attach for s-old.
            val oldCtrl = storeA.openTerminal("s-old")
            oldCtrl.viewport(Grid(44, 28, 9, 18))
            val oldResumeJob = async { oldCtrl.resume() }
            resumeOldStarted.await()
            storeA.releaseTerminal("s-old")
            resumeOldRelease.complete(Unit)
            oldResumeJob.await()
            delay(50)
            assertEquals(0, hostA.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-old" })

            // 2. Host returning an unexpected session ID on Resume fails without attaching.
            val mismatchCtrl = storeA.openTerminal("s-mismatch")
            mismatchCtrl.viewport(Grid(44, 28, 9, 18))
            assertTrue(mismatchCtrl.resume().isFailure)
            assertNotNull(mismatchCtrl.error.value)
            delay(40)
            assertEquals(0, hostA.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-mismatch" })

            // 3. Stale refreshOverview started before resume does not overwrite newer live state or detach!
            val seqCtrl = storeA.openTerminal("s-seq")
            seqCtrl.viewport(Grid(44, 28, 9, 18))
            val staleRefreshJob = async { storeA.refreshOverview() }
            staleOverviewStarted.await()
            assertTrue(seqCtrl.resume().isSuccess)
            waitUntil { storeA.terminals.value["s-seq"]?.attached == true }
            assertTrue(storeA.refreshOverview().isSuccess)
            assertEquals(Status.Idle, storeA.overview.value?.sessions?.get("s-seq")?.status?.status)
            // Now release the older pre-resume overview containing Status.Error.
            staleOverviewRelease.complete(Unit)
            staleRefreshJob.await()
            assertEquals(Status.Idle, storeA.overview.value?.sessions?.get("s-seq")?.status?.status)
            assertTrue(storeA.terminals.value["s-seq"]?.attached == true)

            // 4. Retiring Host A while resume is in flight does not leak Attach or state after host switch.
            val hostACtrl = storeA.openTerminal("s-host-a")
            hostACtrl.viewport(Grid(44, 28, 9, 18))
            val retireResumeJob = async { hostACtrl.resume() }
            resumeHostAStarted.await()
            storeA.retire()
            resumeHostARelease.complete(Unit)
            runCatching { retireResumeJob.await() }
            delay(50)
            assertNull(storeA.overview.value)
            assertEquals(0, hostA.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-host-a" })
        } finally {
            storeA.retire()
            clientA.disconnect()
            clientA.close()
            scope.cancel()
        }
    }

    @Test
    fun reconnectRestoreNotRunningClearsDesiredAttachmentRefreshesAndDoesNotRetryLoop(): Unit = runBlocking {
        val scope = testScope()
        val crashedOffline = AtomicBoolean(false)
        val liveOverview = overviewWith(
            "s-live" to Session(
                kind = SessionKind.Chat,
                title = "Live then crashed",
                status = SessionStatus(status = Status.Idle, unread = false),
                resumable = true,
            ),
        )
        val crashedOverview = overviewWith(
            "s-live" to Session(
                kind = SessionKind.Chat,
                title = "Live then crashed",
                status = SessionStatus(status = Status.Error, unread = false),
                resumable = true,
            ),
        )
        lateinit var host: FakeRunnerHost
        host = FakeRunnerHost(
            onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Overview -> {
                        val ov = if (crashedOffline.get()) crashedOverview else liveOverview
                        reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(ov))))
                    }
                    is ClientMessage.Attach -> if (crashedOffline.get()) {
                        reply(
                            HostMessage.Error(
                                ErrorMessage(id = msg.request.id, code = ErrorCode.NotRunning, message = "The session has no live terminal."),
                            ),
                        )
                    } else {
                        reply(
                            HostMessage.Result(
                                ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}""")),
                            ),
                        )
                    }
                    else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                }
            },
        )
        val (client, store) = connectHarness(scope, host)
        val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
        val keys = pairKeysFor(host)
        try {
            client.connect(routes, keys).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            host.activeServerSessions.single().sendMessage(HostMessage.OverviewPush(liveOverview))
            waitUntil { store.overview.value?.sessions?.get("s-live")?.status?.status == Status.Idle }

            val ctrl = store.openTerminal("s-live")
            ctrl.viewport(Grid(44, 28, 9, 18))
            ctrl.attach()
            waitUntil { store.terminals.value["s-live"]?.attached == true }

            // Disconnect; session crashes while phone is offline; reconnect restores subscription and hits notRunning.
            client.disconnect()
            waitUntil { store.terminals.value["s-live"]?.attached == false }
            crashedOffline.set(true)
            host.receivedClientMessages.clear()

            client.connect(routes, keys).getOrThrow()
            waitUntil {
                store.overview.value?.sessions?.get("s-live")?.status?.status == Status.Error &&
                    store.terminals.value["s-live"]?.closedReason == ClosedReason.Exited
            }
            assertNull(ctrl.error.value)
            assertFalse("s-live" in store.attachedTerminalIds())

            // Reconnecting again must send ZERO Attach because desiredAttachments was cleared on notRunning.
            client.disconnect()
            host.receivedClientMessages.clear()
            client.connect(routes, keys).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            delay(80)
            assertEquals(0, host.receivedClientMessages.count { it is ClientMessage.Attach })
        } finally {
            store.releaseTerminal("s-live")
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun unavailabilityPersistsAcrossReopenInformsSessionsAndClearsOnExternalLiveStatusOrResume(): Unit = runBlocking {
        val scope = testScope()
        val failOverview = AtomicBoolean(true)
        val liveSessions = mutableSetOf<String>()
        val baseOverview = overviewWith(
            "s-nr-res" to Session(
                kind = SessionKind.Chat,
                title = "Stale working resumable",
                status = SessionStatus(status = Status.Working, unread = false),
                resumable = true,
            ),
            "s-nr-closed-ext" to Session(
                kind = SessionKind.Chat,
                title = "Closed during external recovery",
                status = SessionStatus(status = Status.Working, unread = false),
                resumable = true,
            ),
            "s-nr-nonres" to Session(
                kind = SessionKind.Chat,
                title = "Stale working non-resumable",
                status = SessionStatus(status = Status.Working, unread = false),
                resumable = false,
            ),
            "s-nf" to Session(
                kind = SessionKind.Chat,
                title = "Stale working missing",
                status = SessionStatus(status = Status.Working, unread = false),
                resumable = true,
            ),
            "s-unchanged-idle" to Session(
                kind = SessionKind.Chat,
                title = "Unchanged idle",
                status = SessionStatus(status = Status.Idle, unread = false),
                resumable = true,
            ),
        )
        lateinit var host: FakeRunnerHost
        host = FakeRunnerHost(
            onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Overview -> if (failOverview.get()) {
                        reply(HostMessage.Error(ErrorMessage(id = msg.request.id, code = ErrorCode.Failed, message = "Overview offline")))
                    } else {
                        reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(baseOverview))))
                    }
                    is ClientMessage.Attach -> when {
                        msg.request.session == "s-nf" -> reply(
                            HostMessage.Error(ErrorMessage(id = msg.request.id, code = ErrorCode.NotFound, message = "No session has that id.")),
                        )
                        msg.request.session in liveSessions -> reply(
                            HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}"""))),
                        )
                        else -> reply(
                            HostMessage.Error(ErrorMessage(id = msg.request.id, code = ErrorCode.NotRunning, message = "The session has no live terminal.")),
                        )
                    }
                    is ClientMessage.Action -> when (val action = msg.request) {
                        is ActionRequest.Resume -> {
                            liveSessions.add(action.session)
                            reply(
                                HostMessage.Result(
                                    ResultMessage(action.id, CompanionJson.parseToJsonElement("""{"session":"${action.session}"}""")),
                                ),
                            )
                        }
                        else -> reply(HostMessage.Result(ResultMessage(action.id, JsonNull)))
                    }
                    else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                }
            },
        )
        val (client, store) = connectHarness(scope, host)
        try {
            val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
            client.connect(routes, pairKeysFor(host)).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            val server = host.activeServerSessions.single()
            server.sendMessage(HostMessage.OverviewPush(baseOverview))
            waitUntil { store.overview.value?.sessions?.containsKey("s-nr-res") == true }

            // 1. Working -> notRunning -> overview failure -> release/reopen sends ZERO second Attach and Sessions offers Resume (not Stop).
            val nrCtrl1 = store.openTerminal("s-nr-res")
            nrCtrl1.viewport(Grid(44, 28, 9, 18))
            nrCtrl1.attach()
            waitUntil {
                store.terminals.value["s-nr-res"]?.closedReason == ClosedReason.Exited &&
                    store.unavailableSessions.value["s-nr-res"] == TerminalUnavailableKind.NotRunning &&
                    nrCtrl1.error.value == "Overview offline"
            }
            val allFeatures = setOf("rename", "pin", "move", "stop", "resume", "archive", "close")
            val nrRow = SessionRowActions.resolveLiveItem(
                "tab:tab-s-nr-res",
                store.overview.value,
                store.unavailableSessions.value,
            ) as SessionListItem.TabRow
            assertTrue(nrRow.isStoppedForAction)
            assertTrue(nrRow.canStopOrResume)
            assertEquals(Status.Error, nrRow.status)
            assertEquals(
                listOf(
                    SessionRowAction.Rename,
                    SessionRowAction.Pin,
                    SessionRowAction.MoveToProject,
                    SessionRowAction.Resume,
                    SessionRowAction.ArchiveChat,
                ),
                SessionRowActions.resolveActions(
                    item = nrRow,
                    overview = store.overview.value,
                    features = allFeatures,
                    online = true,
                    unavailableSessions = store.unavailableSessions.value,
                ),
            )
            assertEquals(
                ValidatedWireAction.ResumeSession("s-nr-res"),
                SessionRowActions.validateDirectAction(
                    pinned = SessionRowActions.pinTarget(store.fingerprint, nrRow),
                    action = SessionRowAction.Resume,
                    activeHostFingerprint = store.fingerprint,
                    overview = store.overview.value,
                    features = allFeatures,
                    online = true,
                    unavailableSessions = store.unavailableSessions.value,
                ),
            )

            store.releaseTerminal("s-nr-res")
            val nrCtrl2 = store.openTerminal("s-nr-res")
            assertEquals(ClosedReason.Exited, store.terminals.value["s-nr-res"]?.closedReason)
            assertFalse(store.canAttachTerminal("s-nr-res"))
            nrCtrl2.viewport(Grid(44, 28, 9, 18))
            nrCtrl2.attach()
            delay(50)
            assertEquals(
                1,
                host.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-nr-res" },
            )

            // 2. While open, a later changed live status (Working -> Idle) clears Exited & unavailability and permits attach!
            liveSessions.add("s-nr-res")
            server.sendMessage(HostMessage.Status(StatusPush("s-nr-res", SessionStatus(status = Status.Idle, unread = false))))
            waitUntil {
                store.unavailableSessions.value["s-nr-res"] == null &&
                    store.terminals.value["s-nr-res"]?.closedReason == null &&
                    store.canAttachTerminal("s-nr-res")
            }
            val recoveredRow = SessionRowActions.resolveLiveItem(
                "tab:tab-s-nr-res",
                store.overview.value,
                store.unavailableSessions.value,
            ) as SessionListItem.TabRow
            assertFalse(recoveredRow.isStoppedForAction)
            nrCtrl2.attach()
            waitUntil { store.terminals.value["s-nr-res"]?.attached == true }

            // 3. External recovery while terminal is closed also clears persisted unavailability and allows attach on reopen.
            val extClosedCtrl = store.openTerminal("s-nr-closed-ext")
            extClosedCtrl.viewport(Grid(44, 28, 9, 18))
            extClosedCtrl.attach()
            waitUntil { store.unavailableSessions.value["s-nr-closed-ext"] == TerminalUnavailableKind.NotRunning }
            store.releaseTerminal("s-nr-closed-ext")
            liveSessions.add("s-nr-closed-ext")
            server.sendMessage(HostMessage.Status(StatusPush("s-nr-closed-ext", SessionStatus(status = Status.Idle, unread = false))))
            waitUntil { store.unavailableSessions.value["s-nr-closed-ext"] == null }
            val extReopenedCtrl = store.openTerminal("s-nr-closed-ext")
            assertNull(store.terminals.value["s-nr-closed-ext"]?.closedReason)
            extReopenedCtrl.viewport(Grid(44, 28, 9, 18))
            extReopenedCtrl.attach()
            waitUntil { store.terminals.value["s-nr-closed-ext"]?.attached == true }

            // 4. NotFound vs non-resumable NotRunning: both persist across reopen and hide Stop/Resume; NotFound refuses resumeSession.
            val nfCtrl = store.openTerminal("s-nf")
            nfCtrl.viewport(Grid(44, 28, 9, 18))
            nfCtrl.attach()
            waitUntil { store.unavailableSessions.value["s-nf"] == TerminalUnavailableKind.NotFound }
            val nfRow = SessionRowActions.resolveLiveItem(
                "tab:tab-s-nf",
                store.overview.value,
                store.unavailableSessions.value,
            ) as SessionListItem.TabRow
            assertFalse(nfRow.canStopOrResume)
            assertEquals(
                listOf(SessionRowAction.Rename, SessionRowAction.Pin, SessionRowAction.MoveToProject),
                SessionRowActions.resolveActions(
                    item = nfRow,
                    overview = store.overview.value,
                    features = allFeatures,
                    online = true,
                    unavailableSessions = store.unavailableSessions.value,
                ),
            )
            assertTrue(store.resumeSession("s-nf").isFailure)
            store.releaseTerminal("s-nf")
            val nfCtrl2 = store.openTerminal("s-nf")
            assertEquals(ClosedReason.Archived, store.terminals.value["s-nf"]?.closedReason)
            nfCtrl2.viewport(Grid(44, 28, 9, 18))
            nfCtrl2.attach()
            delay(50)
            assertEquals(1, host.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-nf" })

            val nonResCtrl = store.openTerminal("s-nr-nonres")
            nonResCtrl.viewport(Grid(44, 28, 9, 18))
            nonResCtrl.attach()
            waitUntil { store.unavailableSessions.value["s-nr-nonres"] == TerminalUnavailableKind.NotRunning }
            val nonResRow = SessionRowActions.resolveLiveItem(
                "tab:tab-s-nr-nonres",
                store.overview.value,
                store.unavailableSessions.value,
            ) as SessionListItem.TabRow
            assertFalse(nonResRow.canStopOrResume)
            assertEquals(
                listOf(
                    SessionRowAction.Rename,
                    SessionRowAction.Pin,
                    SessionRowAction.MoveToProject,
                    SessionRowAction.ArchiveChat,
                ),
                SessionRowActions.resolveActions(
                    item = nonResRow,
                    overview = store.overview.value,
                    features = allFeatures,
                    online = true,
                    unavailableSessions = store.unavailableSessions.value,
                ),
            )

            // 5. Unchanged stale Idle refresh (and mere unread flip) stays loop-free across reopen until explicit Resume!
            failOverview.set(false)
            val idleCtrl1 = store.openTerminal("s-unchanged-idle")
            idleCtrl1.viewport(Grid(44, 28, 9, 18))
            idleCtrl1.attach()
            waitUntil {
                store.unavailableSessions.value["s-unchanged-idle"] == TerminalUnavailableKind.NotRunning &&
                    store.terminals.value["s-unchanged-idle"]?.closedReason == ClosedReason.Exited
            }
            server.sendMessage(HostMessage.Status(StatusPush("s-unchanged-idle", SessionStatus(status = Status.Idle, unread = true))))
            waitUntil { store.overview.value?.sessions?.get("s-unchanged-idle")?.status?.unread == true }
            assertEquals(TerminalUnavailableKind.NotRunning, store.unavailableSessions.value["s-unchanged-idle"])
            assertFalse(store.canAttachTerminal("s-unchanged-idle"))

            store.releaseTerminal("s-unchanged-idle")
            val idleCtrl2 = store.openTerminal("s-unchanged-idle")
            idleCtrl2.viewport(Grid(44, 28, 9, 18))
            idleCtrl2.attach()
            delay(50)
            assertEquals(
                1,
                host.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-unchanged-idle" },
            )
            assertTrue(idleCtrl2.resume().isSuccess)
            waitUntil { store.terminals.value["s-unchanged-idle"]?.attached == true }
            assertNull(store.unavailableSessions.value["s-unchanged-idle"])
        } finally {
            store.retire()
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun gatedOverviewRefreshDoesNotOverwriteNewerStatusPushInEitherDirection(): Unit = runBlocking {
        val scope = testScope()
        val workingRefreshStarted = CompletableDeferred<Unit>()
        val workingRefreshRelease = CompletableDeferred<Unit>()
        val errorRefreshStarted = CompletableDeferred<Unit>()
        val errorRefreshRelease = CompletableDeferred<Unit>()
        val overviewCall = java.util.concurrent.atomic.AtomicInteger(0)

        val workingOverview = overviewWith(
            "s1" to Session(
                kind = SessionKind.Chat,
                title = "Racing status",
                status = SessionStatus(status = Status.Working, unread = false),
                resumable = true,
            ),
        )
        val errorOverview = overviewWith(
            "s1" to Session(
                kind = SessionKind.Chat,
                title = "Racing status",
                status = SessionStatus(status = Status.Error, unread = false),
                resumable = true,
            ),
        )

        lateinit var host: FakeRunnerHost
        host = FakeRunnerHost(
            onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Overview -> when (overviewCall.incrementAndGet()) {
                        1 -> {
                            workingRefreshStarted.complete(Unit)
                            scope.launch {
                                workingRefreshRelease.await()
                                host.activeServerSessions.singleOrNull()?.sendMessage(
                                    HostMessage.Result(
                                        ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(workingOverview)),
                                    ),
                                )
                            }
                        }
                        else -> {
                            errorRefreshStarted.complete(Unit)
                            scope.launch {
                                errorRefreshRelease.await()
                                host.activeServerSessions.singleOrNull()?.sendMessage(
                                    HostMessage.Result(
                                        ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(errorOverview)),
                                    ),
                                )
                            }
                        }
                    }
                    is ClientMessage.Attach -> reply(
                        HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}"""))),
                    )
                    else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                }
            },
        )
        val (client, store) = connectHarness(scope, host)
        try {
            val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
            client.connect(routes, pairKeysFor(host)).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            val server = host.activeServerSessions.single()
            server.sendMessage(HostMessage.OverviewPush(workingOverview))
            waitUntil { store.overview.value?.sessions?.get("s1")?.status?.status == Status.Working }

            val ctrl = store.openTerminal("s1")
            ctrl.viewport(Grid(44, 28, 9, 18))
            ctrl.attach()
            waitUntil { store.terminals.value["s1"]?.attached == true }

            // Direction 1: hold a Working overview reply, apply Status(Error), then complete older Working reply.
            val staleWorkingJob = async { store.refreshOverview() }
            workingRefreshStarted.await()
            server.sendMessage(HostMessage.Status(StatusPush("s1", SessionStatus(status = Status.Error, unread = false))))
            waitUntil {
                store.overview.value?.sessions?.get("s1")?.status?.status == Status.Error &&
                    !store.canAttachTerminal("s1") &&
                    store.terminals.value["s1"]?.attached == false
            }
            workingRefreshRelease.complete(Unit)
            assertTrue(staleWorkingJob.await().isSuccess)
            assertEquals(Status.Error, store.overview.value?.sessions?.get("s1")?.status?.status)
            assertFalse(store.canAttachTerminal("s1"))
            assertFalse(store.terminals.value["s1"]?.attached == true)

            // Direction 2: hold an Error overview reply, apply Status(Idle), then complete older Error reply.
            val staleErrorJob = async { store.refreshOverview() }
            errorRefreshStarted.await()
            server.sendMessage(HostMessage.Status(StatusPush("s1", SessionStatus(status = Status.Idle, unread = false))))
            waitUntil {
                store.overview.value?.sessions?.get("s1")?.status?.status == Status.Idle &&
                    store.canAttachTerminal("s1")
            }
            errorRefreshRelease.complete(Unit)
            assertTrue(staleErrorJob.await().isSuccess)
            assertEquals(Status.Idle, store.overview.value?.sessions?.get("s1")?.status?.status)
            assertTrue(store.canAttachTerminal("s1"))

            ctrl.attach()
            waitUntil { store.terminals.value["s1"]?.attached == true }
        } finally {
            store.retire()
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun trailingOutputSnapshotAndResizedAfterStatusErrorDoNotRestoreAttachmentAndSettleReceipts(): Unit = runBlocking {
        val scope = testScope()
        val initialOverview = overviewWith(
            "s1" to Session(
                kind = SessionKind.Chat,
                title = "Draining chat",
                status = SessionStatus(status = Status.Working, unread = false),
                resumable = true,
            ),
            "s-sentinel" to Session(
                kind = SessionKind.Chat,
                title = "Sentinel",
                status = SessionStatus(status = Status.Idle, unread = false),
                resumable = true,
            ),
        )
        lateinit var host: FakeRunnerHost
        host = FakeRunnerHost(
            onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Attach -> reply(
                        HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}"""))),
                    )
                    is ClientMessage.Action -> when (val action = msg.request) {
                        is ActionRequest.Resume -> reply(
                            HostMessage.Result(
                                ResultMessage(action.id, CompanionJson.parseToJsonElement("""{"session":"${action.session}"}""")),
                            ),
                        )
                        else -> reply(HostMessage.Result(ResultMessage(action.id, JsonNull)))
                    }
                    else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                }
            },
        )
        val (client, store) = connectHarness(scope, host)
        try {
            val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
            client.connect(routes, pairKeysFor(host)).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            val server = host.activeServerSessions.single()
            server.sendMessage(HostMessage.OverviewPush(initialOverview))
            waitUntil { store.overview.value?.sessions?.get("s1")?.status?.status == Status.Working }

            val ctrl = store.openTerminal("s1")
            ctrl.viewport(Grid(44, 28, 9, 18))
            ctrl.attach()
            waitUntil { store.terminals.value["s1"]?.attached == true }

            server.sendMessage(
                HostMessage.SnapshotPush(
                    Snapshot("s1", seq = 1L, cols = 44, rows = 28, data = TerminalBytes("hello".encodeToByteArray()), more = false),
                ),
            )
            server.sendMessage(
                HostMessage.ResizedPush(
                    Resized("s1", seq = 1L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                ),
            )
            server.sendMessage(HostMessage.OutputPush(Output("s1", seq = 2L, data = TerminalBytes(" live".encodeToByteArray()))))
            waitUntil {
                store.terminals.value["s1"]?.lastSeq == 2L &&
                    store.terminals.value["s1"]?.controller == Controller.You
            }

            // Status(Error) arrives WITHOUT ClosedPush, followed by drained Output, Snapshot, and Resized frames!
            server.sendMessage(HostMessage.Status(StatusPush("s1", SessionStatus(status = Status.Error, unread = false))))
            server.sendMessage(HostMessage.OutputPush(Output("s1", seq = 3L, data = TerminalBytes(" trailing".encodeToByteArray()))))
            server.sendMessage(
                HostMessage.SnapshotPush(
                    Snapshot("s1", seq = 4L, cols = 44, rows = 28, data = TerminalBytes("stale-snap".encodeToByteArray()), more = false),
                ),
            )
            server.sendMessage(
                HostMessage.ResizedPush(
                    Resized("s1", seq = 4L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                ),
            )
            // Sentinel push proves HostClient did NOT block on unacked deferred receipts for the ignored frames!
            server.sendMessage(HostMessage.Status(StatusPush("s-sentinel", SessionStatus(status = Status.Working, unread = false))))
            waitUntil { store.overview.value?.sessions?.get("s-sentinel")?.status?.status == Status.Working }

            val afterDrain = store.terminals.value["s1"]!!
            assertFalse("Trailing frames after Status(Error) must not restore attached=true", afterDrain.attached)
            assertEquals(Controller.None, afterDrain.controller)
            assertEquals(0, afterDrain.unackedReceipts)
            assertTrue(afterDrain.pendingReceipts.isEmpty())
            val pres = TerminalPresentation.project(true, "s1", store.overview.value?.sessions?.get("s1"), null)
            assertEquals(Status.Error, pres.status)
            val overlay = pres.overlay(afterDrain.closedReason, attached = afterDrain.attached)
            assertEquals(TerminalOverlay.Stopped, overlay)
            assertEquals(TerminalRunAction.Resume, pres.runAction(overlay, sessionPresent = true, attached = afterDrain.attached))

            // Explicit Resume -> fresh Attach permits fresh post-resume Snapshot, Resized, and Output (even from seq=1 before overview updates!).
            assertTrue(ctrl.resume().isSuccess)
            waitUntil { store.terminals.value["s1"]?.attached == true }
            server.sendMessage(
                HostMessage.SnapshotPush(
                    Snapshot("s1", seq = 1L, cols = 44, rows = 28, data = TerminalBytes("fresh".encodeToByteArray()), more = false),
                ),
            )
            server.sendMessage(
                HostMessage.ResizedPush(
                    Resized("s1", seq = 1L, cols = 44, rows = 28, cellWidth = 9, cellHeight = 18, controller = Controller.You),
                ),
            )
            server.sendMessage(HostMessage.OutputPush(Output("s1", seq = 2L, data = TerminalBytes(" ok".encodeToByteArray()))))
            waitUntil {
                val st = store.terminals.value["s1"]
                st != null && st.attached && st.controller == Controller.You && st.lastSeq == 2L
            }
            val postResume = store.terminals.value["s1"]!!
            assertNull(pres.overlay(postResume.closedReason, attached = postResume.attached))
            assertEquals(0, postResume.unackedReceipts)
        } finally {
            store.retire()
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun reconnectRestoreTransientFailureSurfacesErrorAllowsOneManualRetryAndGuardsReplacementController(): Unit = runBlocking {
        val scope = testScope()
        val attachCount = java.util.concurrent.atomic.AtomicInteger(0)
        val staleRestoreStarted = CompletableDeferred<Unit>()
        val staleRestoreRelease = CompletableDeferred<Unit>()
        val liveOverview = overviewWith(
            "s1" to Session(
                kind = SessionKind.Chat,
                title = "Transient reconnect chat",
                status = SessionStatus(status = Status.Idle, unread = false),
                resumable = true,
            ),
        )
        lateinit var host: FakeRunnerHost
        host = FakeRunnerHost(
            onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Attach -> when (attachCount.incrementAndGet()) {
                        1 -> reply(
                            HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}"""))),
                        )
                        2 -> reply(
                            HostMessage.Error(ErrorMessage(id = msg.request.id, code = ErrorCode.Failed, message = "Temporary reconnect failure")),
                        )
                        3 -> reply(
                            HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}"""))),
                        )
                        else -> {
                            staleRestoreStarted.complete(Unit)
                            scope.launch {
                                staleRestoreRelease.await()
                                host.activeServerSessions.lastOrNull()?.sendMessage(
                                    HostMessage.Error(
                                        ErrorMessage(id = msg.request.id, code = ErrorCode.Failed, message = "Stale restore failure"),
                                    ),
                                )
                            }
                        }
                    }
                    else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                }
            },
        )
        val (client, store) = connectHarness(scope, host)
        val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
        val keys = pairKeysFor(host)
        try {
            client.connect(routes, keys).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            host.activeServerSessions.single().sendMessage(HostMessage.OverviewPush(liveOverview))
            waitUntil { store.overview.value?.sessions?.containsKey("s1") == true }

            val ctrl1 = store.openTerminal("s1")
            ctrl1.viewport(Grid(44, 28, 9, 18))
            ctrl1.attach()
            waitUntil { store.terminals.value["s1"]?.attached == true }

            // Reconnect #1: automatic restore hits transient ErrorCode.Failed -> surfaces error & unlocks one manual attach() retry!
            client.disconnect()
            waitUntil { store.terminals.value["s1"]?.attached == false }
            client.connect(routes, keys).getOrThrow()
            waitUntil { ctrl1.error.value == "Temporary reconnect failure" }
            assertFalse(store.terminals.value["s1"]?.attached == true)
            assertNull(store.terminals.value["s1"]?.closedReason)
            assertNull(store.unavailableSessions.value["s1"])

            ctrl1.attach()
            waitUntil { store.terminals.value["s1"]?.attached == true && ctrl1.error.value == null }
            assertEquals(3, attachCount.get())

            // Reconnect #2: hold transient restore failure while releasing ctrl1 and mounting replacement ctrl2 -> ctrl2 must not receive stale error!
            client.disconnect()
            waitUntil { store.terminals.value["s1"]?.attached == false }
            client.connect(routes, keys).getOrThrow()
            staleRestoreStarted.await()
            store.releaseTerminal("s1")
            val ctrl2 = store.openTerminal("s1")
            staleRestoreRelease.complete(Unit)
            delay(60)
            assertNull("Stale restore error must not clobber replacement controller", ctrl2.error.value)
        } finally {
            store.retire()
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun successfulResumeWithFailedOverviewStaysLiveAcrossArchiveGuardSecondResumeSessionsAndReopen(): Unit = runBlocking {
        val scope = testScope()
        val liveSessions = mutableSetOf<String>()
        val crashedOverview = overviewWith(
            "s-chat" to Session(
                kind = SessionKind.Chat,
                title = "Resumed chat",
                runtime = "codex",
                status = SessionStatus(status = Status.Error, unread = false),
                resumable = true,
            ),
        )
        lateinit var host: FakeRunnerHost
        host = FakeRunnerHost(
            onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Overview -> reply(
                        HostMessage.Error(ErrorMessage(id = msg.request.id, code = ErrorCode.Failed, message = "Overview unavailable")),
                    )
                    is ClientMessage.Action -> when (val action = msg.request) {
                        is ActionRequest.Resume -> {
                            liveSessions.add(action.session)
                            reply(
                                HostMessage.Result(
                                    ResultMessage(action.id, CompanionJson.parseToJsonElement("""{"session":"${action.session}"}""")),
                                ),
                            )
                        }
                        else -> reply(HostMessage.Result(ResultMessage(action.id, JsonNull)))
                    }
                    is ClientMessage.Attach -> if (msg.request.session in liveSessions) {
                        reply(
                            HostMessage.Result(
                                ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}""")),
                            ),
                        )
                    } else {
                        reply(
                            HostMessage.Error(
                                ErrorMessage(id = msg.request.id, code = ErrorCode.NotRunning, message = "The session has no live terminal."),
                            ),
                        )
                    }
                    else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                }
            },
        )
        val (client, store) = connectHarness(scope, host)
        val allFeatures = setOf("rename", "pin", "move", "stop", "resume", "archive", "close")
        try {
            val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
            client.connect(routes, pairKeysFor(host)).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            val server = host.activeServerSessions.single()
            server.sendMessage(HostMessage.OverviewPush(crashedOverview))
            waitUntil { store.overview.value?.sessions?.get("s-chat")?.status?.status == Status.Error }

            val ctrl1 = store.openTerminal("s-chat")
            ctrl1.viewport(Grid(44, 28, 9, 18))
            assertTrue(ctrl1.resume().isSuccess)
            waitUntil { store.terminals.value["s-chat"]?.attached == true }
            // Subsequent overview refresh fails without any StatusPush.
            assertTrue(store.refreshOverview().isFailure)
            assertTrue(store.unavailableSessions.value.isEmpty())

            // Terminal actions treat the resumed chat as live: Stop (not Resume), running Archive warning, zero duplicate Resume.
            val termState = store.terminals.value["s-chat"]!!
            assertEquals(
                listOf(TerminalMenuAction.Rename, TerminalMenuAction.Stop, TerminalMenuAction.ArchiveChat),
                resolveTerminalMenuActions(
                    sessionId = "s-chat",
                    overview = store.overview.value,
                    features = allFeatures,
                    online = true,
                    readOnly = false,
                    overlay = null,
                    closedReason = termState.closedReason,
                    attached = termState.attached,
                    unavailableSessions = store.unavailableSessions.value,
                ),
            )
            assertFalse(
                canDispatchTerminalRunAction(
                    TerminalMenuAction.Resume,
                    "s-chat",
                    store.overview.value,
                    allFeatures,
                    online = true,
                    closedReason = termState.closedReason,
                    attached = termState.attached,
                    unavailableSessions = store.unavailableSessions.value,
                ),
            )
            val archiveDecision = resolveTerminalArchiveDecision(
                sessionId = "s-chat",
                hostFingerprint = store.fingerprint,
                hostName = "Mac Studio",
                tab = store.overview.value?.tabs?.firstOrNull { it.id == "tab-s-chat" },
                overview = store.overview.value,
                features = allFeatures,
                online = true,
                fallbackTitle = "Resumed chat",
                closedReason = termState.closedReason,
                attached = termState.attached,
                unavailableSessions = store.unavailableSessions.value,
            )
            assertTrue(
                "Resumed live chat must require running-chat Archive confirmation even when refresh fails",
                archiveDecision is TerminalArchiveDecision.Confirm && !archiveDecision.confirmation.isStopped,
            )
            assertTrue(ctrl1.resume().isSuccess)
            assertTrue(store.resumeSession("s-chat").isSuccess)
            assertEquals(
                1,
                host.receivedClientMessages.count { it is ClientMessage.Action && it.request is ActionRequest.Resume },
            )

            // Navigating back to Sessions keeps the resumed chat live: Stop (not Resume) and running Archive warning.
            store.releaseTerminal("s-chat")
            val row = SessionRowActions.resolveLiveItem(
                "tab:tab-s-chat",
                store.overview.value,
                store.unavailableSessions.value,
            ) as SessionListItem.TabRow
            assertFalse(row.isStoppedForAction)
            assertEquals(
                listOf(
                    SessionRowAction.Rename,
                    SessionRowAction.Pin,
                    SessionRowAction.MoveToProject,
                    SessionRowAction.Stop,
                    SessionRowAction.ArchiveChat,
                ),
                SessionRowActions.resolveActions(
                    item = row,
                    overview = store.overview.value,
                    features = allFeatures,
                    online = true,
                    unavailableSessions = store.unavailableSessions.value,
                ),
            )
            val sessionsArchiveConfirm = SessionRowActions.buildConfirmation(
                item = row,
                action = SessionRowAction.ArchiveChat,
                hostFingerprint = store.fingerprint,
                hostName = "Mac Studio",
                overview = store.overview.value,
                features = allFeatures,
                online = true,
                unavailableSessions = store.unavailableSessions.value,
            ) as? ActionConfirmation.ArchiveChat
            assertNotNull(sessionsArchiveConfirm)
            assertFalse(sessionsArchiveConfirm!!.isStopped)
            assertNull(
                SessionRowActions.validateDirectAction(
                    pinned = SessionRowActions.pinTarget(store.fingerprint, row),
                    action = SessionRowAction.Resume,
                    activeHostFingerprint = store.fingerprint,
                    overview = store.overview.value,
                    features = allFeatures,
                    online = true,
                    unavailableSessions = store.unavailableSessions.value,
                ),
            )

            // Reopening the terminal on the same connection attaches cleanly without sending a second Resume.
            assertTrue(store.canAttachTerminal("s-chat"))
            val ctrl2 = store.openTerminal("s-chat")
            ctrl2.viewport(Grid(44, 28, 9, 18))
            ctrl2.attach()
            waitUntil { store.terminals.value["s-chat"]?.attached == true }
            assertEquals(2, host.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session == "s-chat" })
            assertTrue(ctrl2.resume().isSuccess)
            assertEquals(
                1,
                host.receivedClientMessages.count { it is ClientMessage.Action && it.request is ActionRequest.Resume },
            )

            // Newer host evidence (StatusPush(Error)) cleanly reverts live authority back to Error / Resume.
            liveSessions.remove("s-chat")
            server.sendMessage(HostMessage.Status(StatusPush("s-chat", SessionStatus(status = Status.Error, unread = false))))
            waitUntil {
                store.overview.value?.sessions?.get("s-chat")?.status?.status == Status.Error &&
                    store.terminals.value["s-chat"]?.attached == false &&
                    !store.canAttachTerminal("s-chat")
            }
            val exitedRow = SessionRowActions.resolveLiveItem(
                "tab:tab-s-chat",
                store.overview.value,
                store.unavailableSessions.value,
            ) as SessionListItem.TabRow
            assertTrue(exitedRow.isStoppedForAction)
        } finally {
            store.retire()
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun unrecognizedSessionKindErrorRendersEndedCardAndBlocksResumeRequests(): Unit = runBlocking {
        val scope = testScope()
        val liveSessions = mutableSetOf<String>()
        val initialOverview = overviewWith(
            "s-notebook-null" to Session(
                kind = SessionKind.Unrecognized("notebook"),
                title = "Notebook null",
                status = SessionStatus(status = Status.Error, unread = false),
                resumable = null,
            ),
            "s-notebook-true" to Session(
                kind = SessionKind.Unrecognized("notebook"),
                title = "Notebook true",
                status = SessionStatus(status = Status.Error, unread = false),
                resumable = true,
            ),
            "s-legacy-chat" to Session(
                kind = SessionKind.Chat,
                title = "Legacy chat",
                status = SessionStatus(status = Status.Error, unread = false),
                resumable = null,
            ),
        )
        lateinit var host: FakeRunnerHost
        host = FakeRunnerHost(
            onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Action -> when (val action = msg.request) {
                        is ActionRequest.Resume -> {
                            liveSessions.add(action.session)
                            reply(
                                HostMessage.Result(
                                    ResultMessage(action.id, CompanionJson.parseToJsonElement("""{"session":"${action.session}"}""")),
                                ),
                            )
                        }
                        else -> reply(HostMessage.Result(ResultMessage(action.id, JsonNull)))
                    }
                    is ClientMessage.Attach -> if (msg.request.session in liveSessions) {
                        reply(
                            HostMessage.Result(
                                ResultMessage(msg.request.id, CompanionJson.parseToJsonElement("""{"resumed":false}""")),
                            ),
                        )
                    } else {
                        reply(
                            HostMessage.Error(
                                ErrorMessage(id = msg.request.id, code = ErrorCode.NotRunning, message = "The session has no live terminal."),
                            ),
                        )
                    }
                    else -> msg.requestId()?.let { id -> reply(HostMessage.Result(ResultMessage(id, JsonNull))) }
                }
            },
        )
        val (client, store) = connectHarness(scope, host)
        try {
            val routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("192.168.1.42", 41920)))
            client.connect(routes, pairKeysFor(host)).getOrThrow()
            waitUntil { store.connectionState.value is HostConnectionState.Connected }
            host.activeServerSessions.single().sendMessage(HostMessage.OverviewPush(initialOverview))
            waitUntil { store.overview.value?.sessions?.containsKey("s-notebook-null") == true }

            for (sid in listOf("s-notebook-null", "s-notebook-true")) {
                val ctrl = store.openTerminal(sid)
                ctrl.viewport(Grid(44, 28, 9, 18))
                val pres = TerminalPresentation.project(true, sid, store.overview.value?.sessions?.get(sid), null)
                assertFalse(pres.canResume)
                assertEquals(TerminalOverlay.Ended, pres.overlay(store.terminals.value[sid]?.closedReason))
                assertTrue(ctrl.resume().isFailure)
                assertTrue(store.resumeSession(sid).isFailure)
                ctrl.attach()
            }
            delay(50)
            assertEquals(
                0,
                host.receivedClientMessages.count {
                    it is ClientMessage.Action && it.request is ActionRequest.Resume && it.request.session.startsWith("s-notebook")
                },
            )
            assertEquals(
                0,
                host.receivedClientMessages.count { it is ClientMessage.Attach && it.request.session.startsWith("s-notebook") },
            )

            // Legacy Chat with absent resumable flag still recovers cleanly.
            val legacyCtrl = store.openTerminal("s-legacy-chat")
            legacyCtrl.viewport(Grid(44, 28, 9, 18))
            val legacyPres = TerminalPresentation.project(true, "s-legacy-chat", store.overview.value?.sessions?.get("s-legacy-chat"), null)
            assertTrue(legacyPres.canResume)
            assertEquals(TerminalOverlay.Stopped, legacyPres.overlay(store.terminals.value["s-legacy-chat"]?.closedReason))
            assertTrue(legacyCtrl.resume().isSuccess)
            waitUntil { store.terminals.value["s-legacy-chat"]?.attached == true }
            assertEquals(
                1,
                host.receivedClientMessages.count {
                    it is ClientMessage.Action && it.request is ActionRequest.Resume && it.request.session == "s-legacy-chat"
                },
            )
        } finally {
            store.retire()
            client.disconnect()
            client.close()
            scope.cancel()
        }
    }
}
