package com.wycstudios.runner.android.terminal

import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.Fingerprint
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.companion.ActionRequest
import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.ClosedReason
import com.wycstudios.runner.android.models.companion.CompanionJson
import com.wycstudios.runner.android.models.companion.ControlMode
import com.wycstudios.runner.android.models.companion.ErrorCode
import com.wycstudios.runner.android.models.companion.ErrorMessage
import com.wycstudios.runner.android.models.companion.HostMessage
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.Pane
import com.wycstudios.runner.android.models.companion.ResultMessage
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SessionStatus
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.StatusPush
import com.wycstudios.runner.android.models.companion.Tab
import com.wycstudios.runner.android.services.channel.X25519KeyPair
import com.wycstudios.runner.android.services.connection.HostClient
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.connection.RouteTarget
import com.wycstudios.runner.android.services.connection.WebSocketDialRequest
import com.wycstudios.runner.android.services.connection.WebSocketDialResult
import com.wycstudios.runner.android.services.connection.WebSocketDialer
import com.wycstudios.runner.android.services.keystore.PairedHostKeys
import com.wycstudios.runner.android.stores.HostStore
import com.wycstudios.runner.android.testsupport.FakeRunnerHost
import com.wycstudios.runner.android.ui.terminal.TerminalBannerAction
import com.wycstudios.runner.android.ui.terminal.TerminalOverlay
import com.wycstudios.runner.android.ui.terminal.TerminalPresentation
import com.wycstudios.runner.android.ui.terminal.TerminalRunAction
import com.wycstudios.runner.android.ui.terminal.bannerAction
import com.wycstudios.runner.android.ui.terminal.overlay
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
}
