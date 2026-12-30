package com.wycstudios.runner.android.models.companion

import com.wycstudios.runner.android.BuildConfig
import com.wycstudios.runner.android.models.DirectEndpoint
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CompanionProtocolTest {

    private val clientFixtures = listOf(
        "role", "crew", "create_role", "update_role", "delete_role",
        "create_crew", "update_crew", "delete_crew", "add_slot", "update_slot",
        "remove_slot", "reorder_slots", "set_lead", "hello", "layout_split",
        "start_chat_role", "catalog", "runtime_task_start", "runtime_task", "usage",
        "folders", "start_chat", "start_shell", "stop", "mark_viewed",
        "resume", "restart", "fork", "close", "rename",
        "archive", "layout", "pin", "move", "reorder_pinned",
        "create_project", "update_project", "delete_project", "start_mission", "stop_mission",
        "resume_mission", "link_mission", "unlink_mission", "add_mission_role", "remove_mission_role",
        "overview_request", "feed_request", "follow", "unfollow", "answer",
        "post", "post_everyone", "post_uploads", "attach", "attach_if_free", "attach_resume",
        "input", "take_control", "viewport", "detach", "ping",
        "upload_start", "upload_start_unbound", "upload_chunk", "upload_cancel",
        "terminal_paste_uploads", "attachment_fetch",
        "v1_without_later_fields", "unknown_request", "unknown_control",
    )

    private val hostFixtures = listOf(
        "result_role", "result_crew", "welcome", "result_catalog", "result_usage",
        "result_folders", "result_session", "result_mission", "result_mission_role", "result_resume_mission",
        "result_layout", "result_project", "result_delete_project", "result_empty", "result_attach_resumed",
        "result_upload_start", "result_terminal_paste_uploads", "result_attachment_fetch",
        "result_overview", "result_feed", "result_feed_start", "error_not_found", "error_bad_request",
        "error_bad_request_body", "error_unknown_request", "error_not_running", "error_failed", "error_version_gate",
        "unsupported_version", "overview_push", "overview_without_sidebar", "unknown_sidebar_kind", "status",
        "feed_appended", "feed_appended_attachments", "feed_entry_too_large", "snapshot", "snapshot_final", "snapshot_rep",
        "snapshot_rep_unfinished", "output", "resized", "resized_desktop", "resized_browser",
        "resized_none", "closed", "closed_stopped", "closed_archived", "closed_unknown",
        "closing_paused", "pong", "unknown_status", "unknown_reason", "unknown_push",
        "unknown_push_string_id", "unknown_controller", "unknown_closed_reason", "unknown_closing_reason", "unknown_error_code",
        "unknown_overview_enums", "unknown_pane", "unknown_feed_kind",
    )

    private val clientCompatFixtures = listOf(
        "unknown_field" to "hello",
        "unknown_field_start_chat" to "start_chat",
        "start_chat_minimal" to "start_chat",
    )

    private val hostCompatFixtures = listOf(
        "unknown_field_status_id" to "status",
        "unknown_fields_resized_you" to "resized",
        "unknown_fields_resized_desktop" to "resized_desktop",
        "unknown_fields_resized_browser" to "resized_browser",
        "unknown_fields_resized_none" to "resized_none",
    )

    private fun readFixtureText(name: String): String {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("fixtures/companion/$name.json")) {
            "Missing fixture resource: $name.json"
        }
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun readFixtureJson(name: String): JsonElement =
        CompanionJson.parseToJsonElement(readFixtureText(name))

    @Test
    fun allPinnedGoldenFixturesAreTestedAndRoundTrip() {
        for (name in clientFixtures) {
            val expected = readFixtureJson(name)
            val decoded = CompanionJson.decodeFromJsonElement<ClientMessage>(expected)
            val reencoded = CompanionJson.encodeToJsonElement(decoded)
            assertEquals("Client fixture round-trip mismatch: $name", expected, reencoded)
            val bytesDecoded = ClientMessage.decode(readFixtureText(name).toByteArray(Charsets.UTF_8)).getOrThrow()
            assertEquals("ClientMessage.decode mismatch: $name", decoded, bytesDecoded)
        }

        for (name in hostFixtures) {
            val expected = readFixtureJson(name)
            val decoded = CompanionJson.decodeFromJsonElement<HostMessage>(expected)
            val reencoded = CompanionJson.encodeToJsonElement(decoded)
            assertEquals("Host fixture round-trip mismatch: $name", expected, reencoded)
        }

        for ((compatName, knownName) in clientCompatFixtures) {
            val compatDecoded = CompanionJson.decodeFromJsonElement<ClientMessage>(readFixtureJson(compatName))
            val knownDecoded = CompanionJson.decodeFromJsonElement<ClientMessage>(readFixtureJson(knownName))
            assertEquals("Client compat decode mismatch: $compatName", knownDecoded, compatDecoded)
            assertEquals(readFixtureJson(knownName), CompanionJson.encodeToJsonElement(compatDecoded))
        }

        for ((compatName, knownName) in hostCompatFixtures) {
            val compatDecoded = CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson(compatName))
            val knownDecoded = CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson(knownName))
            assertEquals("Host compat decode mismatch: $compatName", knownDecoded, compatDecoded)
            assertEquals(readFixtureJson(knownName), CompanionJson.encodeToJsonElement(compatDecoded))
        }

        // Verify every fixture JSON in resources (excluding channel/cpace vectors) is covered.
        val url = checkNotNull(javaClass.classLoader?.getResource("fixtures/companion/hello.json"))
        val dir = checkNotNull(File(url.toURI()).parentFile)
        val present = dir.listFiles()
            ?.map { it.name }
            ?.filter { it.endsWith(".json") && it !in setOf("channel.json", "cpace-b3.json") }
            ?.toSet()
            .orEmpty()
        val listed = (clientFixtures + hostFixtures + clientCompatFixtures.map { it.first } + hostCompatFixtures.map { it.first })
            .map { "$it.json" }
            .toSet()
        assertEquals("Every pinned companion fixture must be covered.", present, listed)
    }

    @Test
    fun androidHelloCarriesVersionClientAndBuild() {
        val hello = androidHello()
        assertEquals(listOf(1), hello.versions)
        assertEquals("android", hello.client)
        assertEquals(BuildConfig.VERSION_NAME, hello.build)

        val encoded = CompanionJson.encodeToJsonElement<ClientMessage>(ClientMessage.HelloMessage(hello)).jsonObject
        assertEquals(JsonPrimitive("hello"), encoded["type"])
        assertEquals(JsonPrimitive("android"), encoded["client"])
        assertEquals(JsonPrimitive(BuildConfig.VERSION_NAME), encoded["build"])
    }

    @Test
    fun welcomeOptionalEndpointsAndFeaturesRoundTrip() {
        val welcome = Welcome(
            version = 1,
            name = "Studio",
            runnerVersion = "0.22.0",
            platform = "macos",
            features = listOf("answer", TERMINAL_RESUME_FEATURE),
            lan = DirectEndpoint("192.168.1.42", 41920),
            tailscale = DirectEndpoint("mac-studio.tail1234.ts.net", 41920),
        )
        assertTrue(welcome.supportsTerminalResume)
        val encoded = CompanionJson.encodeToJsonElement<HostMessage>(HostMessage.WelcomeMessage(welcome))
        val decoded = CompanionJson.decodeFromJsonElement<HostMessage>(encoded) as HostMessage.WelcomeMessage
        assertEquals(welcome, decoded.value)

        // Omitting lan/tailscale omits them on the wire.
        val minimal = Welcome(1, "Studio", "0.22.0", "macos")
        val minimalObj = CompanionJson.encodeToJsonElement<HostMessage>(HostMessage.WelcomeMessage(minimal)).jsonObject
        assertFalse("lan" in minimalObj)
        assertFalse("tailscale" in minimalObj)
        assertFalse(minimal.supportsTerminalResume)
    }

    @Test
    fun resultPayloadsDecodeToTypedModels() {
        val overviewRes = (CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("result_overview")) as HostMessage.Result).value
        val overview = CompanionJson.decodeFromJsonElement<Overview>(overviewRes.result)
        assertEquals(overviewRes.result, CompanionJson.encodeToJsonElement(overview))
        assertEquals(3, overview.sidebar?.size)

        val catalogRes = (CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("result_catalog")) as HostMessage.Result).value
        val catalog = CompanionJson.decodeFromJsonElement<Catalog>(catalogRes.result)
        assertEquals(catalogRes.result, CompanionJson.encodeToJsonElement(catalog))

        val usageRes = (CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("result_usage")) as HostMessage.Result).value
        val usage = CompanionJson.decodeFromJsonElement<Usage>(usageRes.result)
        assertEquals(usageRes.result, CompanionJson.encodeToJsonElement(usage))

        val roleRes = (CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("result_role")) as HostMessage.Result).value
        val role = CompanionJson.decodeFromJsonElement<RoleRecord>(roleRes.result)
        assertEquals(roleRes.result, CompanionJson.encodeToJsonElement(role))

        val crewRes = (CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("result_crew")) as HostMessage.Result).value
        val crew = CompanionJson.decodeFromJsonElement<CrewRecord>(crewRes.result)
        assertEquals(crewRes.result, CompanionJson.encodeToJsonElement(crew))

        val foldersRes = (CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("result_folders")) as HostMessage.Result).value
        val folders = CompanionJson.decodeFromJsonElement<FolderPage>(foldersRes.result)
        assertEquals(foldersRes.result, CompanionJson.encodeToJsonElement(folders))

        for (feedName in listOf("result_feed", "result_feed_start")) {
            val feedRes = (CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson(feedName)) as HostMessage.Result).value
            val page = CompanionJson.decodeFromJsonElement<FeedPage>(feedRes.result)
            assertEquals(feedRes.result, CompanionJson.encodeToJsonElement(page))
        }

        val attachRes = (CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("result_attach_resumed")) as HostMessage.Result).value
        val attach = CompanionJson.decodeFromJsonElement<AttachResult>(attachRes.result)
        assertTrue(attach.resumed)

        val uploadStartRes = (CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("result_upload_start")) as HostMessage.Result).value
        val uploadStart = CompanionJson.decodeFromJsonElement<UploadStartResult>(uploadStartRes.result)
        assertEquals(uploadStartRes.result, CompanionJson.encodeToJsonElement(uploadStart))
        assertEquals("01JABCDEF00000000000000099", uploadStart.uploadId)
        assertEquals(65_536L, uploadStart.chunkSize)

        val pasteRes = (CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("result_terminal_paste_uploads")) as HostMessage.Result).value
        val paste = CompanionJson.decodeFromJsonElement<TerminalPasteUploadsResult>(pasteRes.result)
        assertEquals(pasteRes.result, CompanionJson.encodeToJsonElement(paste))
        assertEquals(2, paste.count)

        val fetchRes = (CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("result_attachment_fetch")) as HostMessage.Result).value
        val fetch = CompanionJson.decodeFromJsonElement<AttachmentFetchResult>(fetchRes.result)
        assertEquals(fetchRes.result, CompanionJson.encodeToJsonElement(fetch))
        assertEquals(12L, fetch.totalBytes)
        assertTrue(fetch.eof)
        assertEquals("hello world!", fetch.data.bytes.toString(Charsets.UTF_8))

        val feedAtt = (CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("feed_appended_attachments")) as HostMessage.Feed).value
        val msg = feedAtt.entries.single().content as FeedContent.Message
        assertEquals(2, msg.attachmentCount)
        assertEquals(2, msg.attachments?.size)
        assertEquals(AttachmentKind.Image, msg.attachments?.get(0)?.kind)
        assertEquals(AttachmentKind.File, msg.attachments?.get(1)?.kind)
    }

    @Test
    fun photoAttachmentUnknownKindCapabilitiesAndRedaction() {
        val unknownKindWire = """{"id":"e9","ts":"2026-10-20T04:05:00Z","from":"qa","to":[],"kind":"message","text":"","attachmentCount":1,"attachments":[{"index":0,"kind":"audio","name":"clip.wav","bytes":1024}]}"""
        val decoded = CompanionJson.decodeFromJsonElement<FeedEntry>(CompanionJson.parseToJsonElement(unknownKindWire))
        val msg = decoded.content as FeedContent.Message
        assertEquals(AttachmentKind.Unrecognized("audio"), msg.attachments?.single()?.kind)
        assertEquals(CompanionJson.parseToJsonElement(unknownKindWire), CompanionJson.encodeToJsonElement(decoded))

        assertTrue(listOf("upload", "terminalPasteUploads").canPastePhotos())
        assertFalse(listOf("upload").canPastePhotos())
        assertTrue(listOf("post", "upload", "postAttachments").canPostPhotos())
        assertFalse(listOf("post", "upload").canPostPhotos())
        assertTrue(listOf("postAttachments").canReadPhotos())
        assertFalse(listOf("upload").canReadPhotos())

        val uploadStart = UploadStartRequest(id = 1, name = "secret-photo.png", size = 42, mediaType = "image/png", terminalSession = "s1")
        assertFalse(uploadStart.toString().contains("secret-photo"))

        val plainPost: ClientMessage = ClientMessage.Post(PostRequest(id = 1, mission = "m", to = emptyList(), text = "hi"))
        assertFalse("uploads" in CompanionJson.encodeToJsonElement(plainPost).jsonObject)
        assertEquals(setOf("post"), plainPost.requiredDispatchFeatures())
        assertFalse(plainPost.usesPhotoTimeout)

        val photoPost: ClientMessage = ClientMessage.Post(PostRequest(id = 2, mission = "m", to = emptyList(), text = "", uploads = listOf("u1")))
        assertTrue("uploads" in CompanionJson.encodeToJsonElement(photoPost).jsonObject)
        assertEquals(setOf("post", "upload", "postAttachments"), photoPost.requiredDispatchFeatures())
        assertTrue(photoPost.usesPhotoTimeout)
    }

    @Test
    fun forwardCompatibleUnknownEnumsPanesControllersReasonsAndFeeds() {
        val unknownStatus = CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("unknown_status")) as HostMessage.Status
        assertTrue(unknownStatus.value.status.status is Status.Unrecognized)
        assertEquals(Status.Idle, unknownStatus.value.status.status.effective())

        val unknownReason = CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("unknown_reason")) as HostMessage.Status
        assertEquals(NeedsYouReason.Unknown, unknownReason.value.status.reason?.effective())

        val unknownControl = CompanionJson.decodeFromJsonElement<ClientMessage>(readFixtureJson("unknown_control")) as ClientMessage.Attach
        assertEquals(ControlMode.IfFree, unknownControl.request.control.effective())

        val unknownController = CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("unknown_controller")) as HostMessage.ResizedPush
        assertEquals(Controller.None, unknownController.value.controller.effective())

        val unknownClosed = CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("unknown_closed_reason")) as HostMessage.ClosedPush
        assertEquals(ClosedReason.Unknown, unknownClosed.value.reason.effective())

        val unknownClosing = CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("unknown_closing_reason")) as HostMessage.ClosingNotice
        assertEquals(ClosingReason.Unrecognized("hostRestarting"), unknownClosing.value.reason)
        assertEquals(ClosingReason.Unknown, unknownClosing.value.reason.effective())

        val unknownErr = CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("unknown_error_code")) as HostMessage.Error
        assertEquals(ErrorCode.Failed, unknownErr.value.code.effective())

        val unknownOverview = CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("unknown_overview_enums")) as HostMessage.OverviewPush
        assertEquals(MissionState.Stopped, unknownOverview.value.missions[0].state.effective())
        assertEquals(SessionKind.Chat, unknownOverview.value.sessions["01M60000000000000000000000"]?.kind?.effective())
        val split = unknownOverview.value.tabs[0].panes as Pane.Split
        assertEquals(SplitDirection.Row, split.split.effective())

        val unknownPane = CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("unknown_pane")) as HostMessage.OverviewPush
        assertTrue(unknownPane.value.tabs[0].panes is Pane.Unknown)
        assertEquals(Pane.Leaf(null), unknownPane.value.tabs[0].panes.effective())

        val unknownSidebar = CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("unknown_sidebar_kind")) as HostMessage.OverviewPush
        assertEquals(SidebarNodeKind.Unrecognized("futureKind"), unknownSidebar.value.sidebar?.get(3)?.kind)
        assertEquals(SidebarNodeKind.Tab, unknownSidebar.value.sidebar?.get(3)?.kind?.effective())

        val unknownFeed = CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("unknown_feed_kind")) as HostMessage.Feed
        assertTrue(unknownFeed.value.entries[0].content is FeedContent.Unknown)

        val unknownPush = CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("unknown_push_string_id")) as HostMessage.Unknown
        assertEquals("notice", unknownPush.value.pushType)
        assertEquals(JsonPrimitive("01ME9000000000000000000000"), unknownPush.value.extensions["id"])
    }

    @Test
    fun terminalBytesStrictPaddedBase64AndChunking() {
        val bytes = TerminalBytes(byteArrayOf(0, -1, -5, 10))
        val encoded = CompanionJson.encodeToJsonElement(bytes)
        assertEquals(JsonPrimitive("AP/7Cg=="), encoded)
        assertEquals(bytes, CompanionJson.decodeFromJsonElement<TerminalBytes>(encoded))

        for (bad in listOf("AP_7Cg==", "AP/7Cg", "!", "AP/7Cg= ")) {
            val res = runCatching { CompanionJson.decodeFromJsonElement<TerminalBytes>(JsonPrimitive(bad)) }
            assertTrue("Should reject invalid base64: $bad", res.isFailure)
        }

        assertTrue(terminalChunks(ByteArray(0)).isEmpty())
        val over = ByteArray(TERMINAL_CHUNK_SIZE + 1) { 0x5a }
        val chunks = terminalChunks(over)
        assertEquals(listOf(TERMINAL_CHUNK_SIZE, 1), chunks.map { it.size })
    }

    @Test
    fun snapshotContinuationClipboardAndRedaction() {
        val snap = (CompanionJson.decodeFromJsonElement<HostMessage>(readFixtureJson("snapshot_rep_unfinished")) as HostMessage.SnapshotPush).value
        assertEquals("c", snap.precedingChar)
        assertEquals(3, snap.unfinishedLen)

        val badChar = buildJsonObject {
            put("type", "snapshot")
            put("session", "s")
            put("seq", 1)
            put("cols", 80)
            put("rows", 24)
            put("data", "AA==")
            put("more", false)
            put("precedingChar", "two")
        }
        assertTrue(runCatching { CompanionJson.decodeFromJsonElement<HostMessage>(badChar) }.isFailure)

        val clip = ClipboardPush(session = "s1", target = "clipboard", text = "super-secret-clip", offset = 0, more = false)
        val clipEncoded = CompanionJson.encodeToJsonElement<HostMessage>(HostMessage.Clipboard(clip))
        val clipDecoded = CompanionJson.decodeFromJsonElement<HostMessage>(clipEncoded) as HostMessage.Clipboard
        assertEquals(clip, clipDecoded.value)
        assertFalse(clip.toString().contains("super-secret-clip"))
        assertFalse(clipDecoded.toString().contains("super-secret-clip"))

        val post = ClientMessage.Post(PostRequest(id = 7, mission = "m", to = emptyList(), text = "private-canary"))
        assertFalse(post.toString().contains("private-canary"))
    }

    @Test
    fun versionNegotiationAndMalformedMessages() {
        val range = VersionRange(1, 3)
        assertEquals(3, range.negotiate(listOf(2, 3, 4)).getOrThrow())
        assertEquals(1, range.negotiate(listOf(0, 1, 5)).getOrThrow())
        val mismatch = VersionRange(1, 1).negotiate(listOf(2)).exceptionOrNull() as CompanionErrorException
        assertEquals(readFixtureJson("unsupported_version"), CompanionJson.encodeToJsonElement<HostMessage>(HostMessage.Error(mismatch.error)))

        val badAttach = ClientMessage.decode("""{"type":"attach","id":7,"session":"s"}""".toByteArray()).exceptionOrNull() as CompanionErrorException
        assertEquals(7L, badAttach.error.id)
        assertEquals(ErrorCode.BadRequest, badAttach.error.code)

        val retiredSetLead = CompanionJson.decodeFromJsonElement<ClientMessage>(readFixtureJson("set_lead"))
        assertTrue(retiredSetLead is ClientMessage.Unknown)
        assertEquals(42L, retiredSetLead.requestId())
        assertNotNull((retiredSetLead as ClientMessage.Unknown).request.response())

        val badResult = buildJsonObject {
            put("type", "result")
            put("id", "not-a-number")
            put("result", JsonObject(emptyMap()))
        }
        assertTrue(runCatching { CompanionJson.decodeFromJsonElement<HostMessage>(badResult) }.isFailure)
        assertNull(ClientMessage.HelloMessage(androidHello()).requestId())
    }

    @Test
    fun missionQuestionLifecycleFeedGoalAnswerNotesAndActionsRoundTrip() {
        // 1. dismissQuestion & reopenQuestion client action requests
        val dismissJson = """{"type":"dismissQuestion","id":2,"mission":"m","question":"q"}"""
        val dismissDecoded = ClientMessage.decode(dismissJson.toByteArray()).getOrThrow()
        assertEquals(
            ClientMessage.Action(ActionRequest.DismissQuestion(id = 2, mission = "m", question = "q")),
            dismissDecoded,
        )
        assertEquals(
            CompanionJson.parseToJsonElement(dismissJson),
            CompanionJson.encodeToJsonElement(dismissDecoded),
        )

        val reopenJson = """{"type":"reopenQuestion","id":3,"mission":"m","question":"q"}"""
        val reopenDecoded = ClientMessage.decode(reopenJson.toByteArray()).getOrThrow()
        assertEquals(
            ClientMessage.Action(ActionRequest.ReopenQuestion(id = 3, mission = "m", question = "q")),
            reopenDecoded,
        )
        assertEquals(
            CompanionJson.parseToJsonElement(reopenJson),
            CompanionJson.encodeToJsonElement(reopenDecoded),
        )

        // 2. Welcome feature helpers
        val welcomeFull = Welcome(
            version = 1,
            name = "Studio",
            runnerVersion = "0.22.3",
            platform = "macos",
            features = listOf(TERMINAL_RESUME_FEATURE, DISMISS_QUESTION_FEATURE, REOPEN_QUESTION_FEATURE),
        )
        assertTrue(welcomeFull.supportsDismissQuestion)
        assertTrue(welcomeFull.supportsReopenQuestion)
        val welcomeOld = Welcome(1, "Studio", "0.22.2", "macos", features = listOf(TERMINAL_RESUME_FEATURE))
        assertFalse(welcomeOld.supportsDismissQuestion)
        assertFalse(welcomeOld.supportsReopenQuestion)

        // 3. FeedPage.goal present vs omitted when null
        val pageWithGoal = FeedPage(entries = emptyList(), before = null, goal = "Ship v1 cleanly")
        val pageWithGoalJson = CompanionJson.encodeToJsonElement(pageWithGoal).jsonObject
        assertEquals(JsonPrimitive("Ship v1 cleanly"), pageWithGoalJson["goal"])
        assertEquals(pageWithGoal, CompanionJson.decodeFromJsonElement<FeedPage>(pageWithGoalJson))

        val pageNoGoal = FeedPage(entries = emptyList(), before = null, goal = null)
        val pageNoGoalJson = CompanionJson.encodeToJsonElement(pageNoGoal).jsonObject
        assertFalse("goal must be omitted when null", "goal" in pageNoGoalJson)

        // 4. Ask with replaces, reason, and all QuestionOutcome variants + Unknown forward compatibility
        val askWire = """{"id":"e1","ts":"2026-10-20T09:00:00Z","from":"coder","to":[],"kind":"ask","question":"b","prompt":"B","choices":["yes"],"replaces":"a","reason":"new","outcome":{"kind":"answered","choice":"yes","note":"later"}}"""
        val askEntry = CompanionJson.decodeFromJsonElement<FeedEntry>(CompanionJson.parseToJsonElement(askWire))
        val askContent = askEntry.content as FeedContent.Ask
        assertEquals("b", askContent.question)
        assertEquals("a", askContent.replaces)
        assertEquals("new", askContent.reason)
        assertEquals(QuestionOutcome.Answered(choice = "yes", note = "later"), askContent.outcome)
        assertEquals(CompanionJson.parseToJsonElement(askWire), CompanionJson.encodeToJsonElement(askEntry))

        val outcomeCases = listOf(
            QuestionOutcome.Answered(choice = "yes", note = null) to """{"kind":"answered","choice":"yes"}""",
            QuestionOutcome.Dismissed to """{"kind":"dismissed"}""",
            QuestionOutcome.Withdrawn(reason = "no longer needed") to """{"kind":"withdrawn","reason":"no longer needed"}""",
            QuestionOutcome.Replaced(replacement = "q-new", reason = "clarified") to """{"kind":"replaced","replacement":"q-new","reason":"clarified"}""",
        )
        for ((outcome, expectedJson) in outcomeCases) {
            val encoded = CompanionJson.encodeToJsonElement(outcome)
            assertEquals(CompanionJson.parseToJsonElement(expectedJson), encoded)
            assertEquals(outcome, CompanionJson.decodeFromJsonElement<QuestionOutcome>(encoded))
        }

        val unknownOutcomeWire = """{"id":"e2","ts":"2026-10-20T09:01:00Z","from":"coder","to":[],"kind":"ask","question":"c","prompt":"C","choices":null,"outcome":{"kind":"expired","at":123}}"""
        val unknownOutcomeEntry = CompanionJson.decodeFromJsonElement<FeedEntry>(CompanionJson.parseToJsonElement(unknownOutcomeWire))
        val unknownOutcome = (unknownOutcomeEntry.content as FeedContent.Ask).outcome
        assertTrue(unknownOutcome is QuestionOutcome.Unknown)
        assertEquals(CompanionJson.parseToJsonElement(unknownOutcomeWire), CompanionJson.encodeToJsonElement(unknownOutcomeEntry))

        // 5. QuestionUpdate variants (reopened, dismissed, withdrawn with optional fields, unrecognized status)
        val reopenedWire = """{"id":"e3","ts":"2026-10-20T09:02:00Z","from":"human","to":[],"kind":"questionUpdate","question":"a","status":"reopened"}"""
        val reopenedEntry = CompanionJson.decodeFromJsonElement<FeedEntry>(CompanionJson.parseToJsonElement(reopenedWire))
        assertEquals(
            FeedContent.QuestionUpdate(question = "a", status = QuestionUpdateStatus.Reopened),
            reopenedEntry.content,
        )
        assertEquals(CompanionJson.parseToJsonElement(reopenedWire), CompanionJson.encodeToJsonElement(reopenedEntry))

        val dismissedWire = """{"id":"e3b","ts":"2026-10-20T09:02:30Z","from":"human","to":[],"kind":"questionUpdate","question":"a","status":"dismissed","asker":"coder","prompt":"Ship?"}"""
        val dismissedEntry = CompanionJson.decodeFromJsonElement<FeedEntry>(CompanionJson.parseToJsonElement(dismissedWire))
        assertEquals(
            FeedContent.QuestionUpdate(
                question = "a",
                status = QuestionUpdateStatus.Dismissed,
                asker = "coder",
                prompt = "Ship?",
            ),
            dismissedEntry.content,
        )
        assertEquals(CompanionJson.parseToJsonElement(dismissedWire), CompanionJson.encodeToJsonElement(dismissedEntry))

        val dismissedMinimalWire = """{"id":"e3c","ts":"2026-10-20T09:02:45Z","from":"human","to":[],"kind":"questionUpdate","question":"a","status":"dismissed"}"""
        val dismissedMinimal = CompanionJson.decodeFromJsonElement<FeedEntry>(CompanionJson.parseToJsonElement(dismissedMinimalWire))
        assertEquals(FeedContent.QuestionUpdate(question = "a", status = QuestionUpdateStatus.Dismissed), dismissedMinimal.content)
        assertEquals(CompanionJson.parseToJsonElement(dismissedMinimalWire), CompanionJson.encodeToJsonElement(dismissedMinimal))

        val withdrawnWire = """{"id":"e4","ts":"2026-10-20T09:03:00Z","from":"qa","to":[],"kind":"questionUpdate","question":"a","status":"withdrawn","reason":"done","asker":"qa","prompt":"Go?"}"""
        val withdrawnEntry = CompanionJson.decodeFromJsonElement<FeedEntry>(CompanionJson.parseToJsonElement(withdrawnWire))
        assertEquals(
            FeedContent.QuestionUpdate(
                question = "a",
                status = QuestionUpdateStatus.Withdrawn,
                reason = "done",
                asker = "qa",
                prompt = "Go?",
            ),
            withdrawnEntry.content,
        )
        assertEquals(CompanionJson.parseToJsonElement(withdrawnWire), CompanionJson.encodeToJsonElement(withdrawnEntry))

        val unknownUpdateWire = """{"id":"e5","ts":"2026-10-20T09:04:00Z","from":"system","to":[],"kind":"questionUpdate","question":"a","status":"snoozed"}"""
        val unknownUpdateEntry = CompanionJson.decodeFromJsonElement<FeedEntry>(CompanionJson.parseToJsonElement(unknownUpdateWire))
        assertEquals(
            FeedContent.QuestionUpdate(question = "a", status = QuestionUpdateStatus.Unrecognized("snoozed")),
            unknownUpdateEntry.content,
        )
        assertEquals(CompanionJson.parseToJsonElement(unknownUpdateWire), CompanionJson.encodeToJsonElement(unknownUpdateEntry))

        // 6. Answer with and without note
        val answerWithNoteWire = """{"id":"e6","ts":"2026-10-20T09:05:00Z","from":"human","to":[],"kind":"answer","question":"b","text":"yes","note":"ship after CI"}"""
        val answerWithNote = CompanionJson.decodeFromJsonElement<FeedEntry>(CompanionJson.parseToJsonElement(answerWithNoteWire))
        assertEquals(FeedContent.Answer(question = "b", text = "yes", note = "ship after CI"), answerWithNote.content)
        assertEquals(CompanionJson.parseToJsonElement(answerWithNoteWire), CompanionJson.encodeToJsonElement(answerWithNote))

        val answerNoNote = FeedEntry("e7", "2026-10-20T09:06:00Z", "human", emptyList(), FeedContent.Answer("b", "yes", null))
        assertFalse("note" in CompanionJson.encodeToJsonElement(answerNoNote).jsonObject)
    }
}
