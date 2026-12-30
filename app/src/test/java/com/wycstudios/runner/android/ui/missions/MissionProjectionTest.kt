package com.wycstudios.runner.android.ui.missions

import com.wycstudios.runner.android.models.companion.Ask
import com.wycstudios.runner.android.models.companion.AttachmentKind
import com.wycstudios.runner.android.models.companion.FeedAppended
import com.wycstudios.runner.android.models.companion.FeedAttachment
import com.wycstudios.runner.android.models.companion.FeedContent
import com.wycstudios.runner.android.models.companion.FeedEntry
import com.wycstudios.runner.android.models.companion.HostMessage
import com.wycstudios.runner.android.models.companion.Member
import com.wycstudios.runner.android.models.companion.Mission
import com.wycstudios.runner.android.models.companion.MissionPhase
import com.wycstudios.runner.android.models.companion.MissionState
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.POST_ATTACHMENTS_FEATURE
import com.wycstudios.runner.android.models.companion.POST_FEATURE
import com.wycstudios.runner.android.models.companion.QuestionOutcome
import com.wycstudios.runner.android.models.companion.QuestionUpdateStatus
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SessionStatus
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.UPLOAD_FEATURE
import com.wycstudios.runner.android.services.photos.PhotoDraftItem
import com.wycstudios.runner.android.services.photos.PhotoDraftState
import com.wycstudios.runner.android.services.photos.PhotoPayload
import com.wycstudios.runner.android.services.photos.PhotoSourceFormat
import com.wycstudios.runner.android.services.photos.PreparedPhoto
import com.wycstudios.runner.android.stores.HostStore
import com.wycstudios.runner.android.stores.MissionFeedState
import com.wycstudios.runner.android.stores.MissionRecipientSelection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class MissionProjectionTest {

    private fun sampleMission(
        state: MissionState = MissionState.Running,
        phase: MissionPhase? = MissionPhase.Working,
        asks: List<Ask> = emptyList(),
    ): Mission = Mission(
        id = "m-1",
        title = "Search performance",
        crew = "neon trio",
        state = state,
        pinned = false,
        members = listOf(
            Member(handle = "lead", session = "s-lead", lead = true),
            Member(handle = "coder", session = "s-coder", lead = false),
            Member(handle = "reviewer", session = "s-reviewer", lead = false),
        ),
        asks = asks,
        shells = emptyList(),
        phase = phase,
    )

    private fun sampleOverview(
        mission: Mission,
        leadStatus: Status = Status.Working,
        coderStatus: Status = Status.Idle,
        reviewerStatus: Status = Status.Idle,
    ): Overview = Overview(
        projects = emptyList(),
        tabs = emptyList(),
        missions = listOf(mission),
        sessions = mapOf(
            "s-lead" to Session(
                kind = SessionKind.Agent,
                title = "Lead",
                runtime = "claude",
                status = SessionStatus(status = leadStatus, unread = false),
            ),
            "s-coder" to Session(
                kind = SessionKind.Agent,
                title = "Coder",
                runtime = "codex",
                status = SessionStatus(status = coderStatus, unread = false),
            ),
            "s-reviewer" to Session(
                kind = SessionKind.Agent,
                title = "Reviewer",
                runtime = "claude",
                status = SessionStatus(status = reviewerStatus, unread = true),
            ),
        ),
    )

    @Test
    fun projectsInlinePendingAsksFoldedAnswersGoalNotesAndUnknownsWithoutDuplicateAnswerRows() {
        val pendingAsk = Ask(
            question = "q-2",
            from = "lead",
            prompt = "Enable `fastSearch` by default?",
            choices = listOf("Enable it", "Keep it opt-in"),
        )
        val mission = sampleMission(phase = MissionPhase.NeedsYou, asks = listOf(pendingAsk))
        val feedState = MissionFeedState(
            missionId = "m-1",
            beforeCursor = "cursor-page-1",
            goal = "Cut cold search latency in half.",
            hasServerGoal = true,
            following = true,
            hasLoadedPage = true,
            entries = listOf(
                FeedEntry(
                    id = "e-1",
                    ts = "2026-10-20T09:02:00Z",
                    from = "human",
                    to = emptyList(),
                    content = FeedContent.Message("Profile cold search.", attachmentCount = 2),
                ),
                FeedEntry(
                    id = "e-2",
                    ts = "2026-10-20T09:10:00Z",
                    from = "system",
                    to = emptyList(),
                    content = FeedContent.Signal("mission_start", buildJsonObject {}),
                ),
                FeedEntry(
                    id = "e-3",
                    ts = "2026-10-20T09:12:00Z",
                    from = "coder",
                    to = emptyList(),
                    content = FeedContent.Ask("q-1", "Run full suite?", listOf("Yes", "No")),
                ),
                FeedEntry(
                    id = "e-4",
                    ts = "2026-10-20T09:13:00Z",
                    from = "human",
                    to = emptyList(),
                    content = FeedContent.Answer("q-1", "Yes", note = "ship after CI"),
                ),
                FeedEntry(
                    id = "e-5",
                    ts = "2026-10-20T09:41:00Z",
                    from = "reviewer",
                    to = listOf("lead"),
                    content = FeedContent.Message("Cold searches took **61% less time**."),
                ),
                FeedEntry(
                    id = "e-6",
                    ts = "2026-10-20T09:44:00Z",
                    from = "lead",
                    to = emptyList(),
                    content = FeedContent.Ask("q-2", "Enable `fastSearch` by default?", listOf("Enable it", "Keep it opt-in")),
                ),
                FeedEntry(
                    id = "e-7",
                    ts = "2026-10-20T09:45:00Z",
                    from = "coder",
                    to = emptyList(),
                    content = FeedContent.Unknown(buildJsonObject { put("kind", "futureWidget") }),
                ),
            ),
        )

        val projected = MissionProjector.projectFeed(
            mission = mission,
            feedState = feedState,
            zoneId = ZoneOffset.UTC,
        )

        assertTrue(projected.hasOlderHistory)
        // Only q-2 is pending (inline + tracked in pendingAsks); q-1 folded into one ResolvedAskRow with NO standalone AnswerRow!
        assertEquals(1, projected.pendingAsks.size)
        assertEquals("q-2", projected.pendingAsks[0].questionId)
        assertEquals("9:44", projected.pendingAsks[0].timestampLabel)
        assertFalse(projected.pendingAsks[0].isOffPage)
        assertEquals("ask:e-6", projected.pendingAsks[0].rowKey)
        assertEquals(listOf("Enable it", "Keep it opt-in"), projected.pendingAsks[0].choices)

        // Rows: e-1 msg, e-2 mission_start, server goal, e-3 resolved ask (e-4 suppressed!), e-5 msg, e-6 pending ask, e-7 unknown.
        assertEquals(7, projected.rows.size)
        val humanMsg = projected.rows[0] as MissionFeedRow.MessageRow
        assertTrue(humanMsg.isHuman)
        assertEquals("Profile cold search.", humanMsg.text)
        assertEquals("9:02", humanMsg.timestampLabel)

        val sig = projected.rows[1] as MissionFeedRow.SignalRow
        assertEquals("Mission started", sig.summary)

        val goalRow = projected.rows[2] as MissionFeedRow.MessageRow
        assertTrue(goalRow.isGoal)
        assertTrue(goalRow.isHuman)
        assertEquals("Cut cold search latency in half.", goalRow.text)
        assertEquals("9:10", goalRow.timestampLabel)

        val resolvedAsk = projected.rows[3] as MissionFeedRow.ResolvedAskRow
        assertEquals("q-1", resolvedAsk.questionId)
        val answered = resolvedAsk.outcome as ResolvedQuestionOutcome.Answered
        assertEquals("Yes", answered.choice)
        assertEquals("ship after CI", answered.note)
        assertEquals("Yes — ship after CI", answered.formattedText)

        assertTrue("Loaded Ask answer must not emit a duplicate AnswerRow", projected.rows.none { it is MissionFeedRow.AnswerRow })

        val agentMsg = projected.rows[4] as MissionFeedRow.MessageRow
        assertFalse(agentMsg.isHuman)
        assertEquals(listOf("lead"), agentMsg.recipients)

        val inlinePending = projected.rows[5] as MissionFeedRow.PendingAskRow
        assertEquals("q-2", inlinePending.questionId)
        assertEquals("lead", inlinePending.from)

        val unknown = projected.rows[6] as MissionFeedRow.UnknownRow
        assertEquals("futureWidget", unknown.rawKind)

        // Optimistically answering q-2 folds it into ResolvedAskRow and removes it from pendingAsks immediately.
        val afterOptimistic = MissionProjector.projectFeed(
            mission = mission,
            feedState = feedState,
            optimisticallyResolvedOutcomes = mapOf("q-2" to ResolvedQuestionOutcome.Answered("Enable it")),
            zoneId = ZoneOffset.UTC,
        )
        assertTrue(afterOptimistic.pendingAsks.isEmpty())
        val optimisticResolved = afterOptimistic.rows[5] as MissionFeedRow.ResolvedAskRow
        assertEquals(ResolvedQuestionOutcome.Answered("Enable it"), optimisticResolved.outcome)
    }

    @Test
    fun keepsAttachmentOnlyPostsAndComputesImageAndOtherCountsWithoutDoubleCounting() {
        val img = FeedAttachment(index = 0, kind = AttachmentKind.Image, name = "shot.png", bytes = 4096, width = 800, height = 600)
        val missingImg = FeedAttachment(index = 1, kind = AttachmentKind.Image, name = "gone.png", missing = true)
        val file = FeedAttachment(index = 2, kind = AttachmentKind.File, name = "trace.log", bytes = 1024)
        val unknown = FeedAttachment(index = 3, kind = AttachmentKind.Unrecognized("audio"), name = "note.ogg")
        val feed = MissionFeedState(
            missionId = "m-1",
            entries = listOf(
                FeedEntry("e1", "2026-10-20T09:00:00Z", "coder", emptyList(), FeedContent.Message("Before")),
                FeedEntry(
                    "e2",
                    "2026-10-20T09:01:00Z",
                    "human",
                    emptyList(),
                    FeedContent.Message("", attachmentCount = 1, attachments = listOf(img)),
                ),
                FeedEntry(
                    "e3",
                    "2026-10-20T09:02:00Z",
                    "coder",
                    emptyList(),
                    FeedContent.Message("  ", attachmentCount = 2),
                ),
                FeedEntry(
                    "e4",
                    "2026-10-20T09:03:00Z",
                    "human",
                    emptyList(),
                    FeedContent.Message(
                        "**After**",
                        attachmentCount = 4,
                        attachments = listOf(img, missingImg, file, unknown),
                    ),
                ),
            ),
        )

        val rows = MissionProjector.projectFeed(null, feed, zoneId = ZoneOffset.UTC).rows
        assertEquals(listOf("msg:e1", "msg:e2", "msg:e3", "msg:e4"), rows.map { it.key })

        val photoOnly = rows[1] as MissionFeedRow.MessageRow
        assertEquals("", photoOnly.text)
        assertEquals(1, photoOnly.imageAttachments.size)
        assertEquals(0, photoOnly.otherAttachmentCount(canReadPhotos = true))
        assertEquals(1, photoOnly.otherAttachmentCount(canReadPhotos = false))

        val countOnly = rows[2] as MissionFeedRow.MessageRow
        assertTrue(countOnly.imageAttachments.isEmpty())
        assertEquals(2, countOnly.otherAttachmentCount(canReadPhotos = true))
        assertEquals(2, countOnly.otherAttachmentCount(canReadPhotos = false))

        val mixed = rows[3] as MissionFeedRow.MessageRow
        assertEquals("**After**", mixed.text)
        assertEquals(2, mixed.imageAttachments.size)
        assertEquals(2, mixed.otherAttachmentCount(canReadPhotos = true))
        assertEquals(4, mixed.otherAttachmentCount(canReadPhotos = false))
    }

    @Test
    fun goalPlacementLegacyFallbackAndRetiredSignalsMatchSpec() {
        // 1. Server goal without mission_start places at index 0 when hasOlderHistory == false, withheld while hasOlderHistory == true.
        val noStartOldestPage = MissionFeedState(
            missionId = "m-1",
            beforeCursor = null,
            goal = "Ship cleanly",
            hasServerGoal = true,
            entries = listOf(FeedEntry("e1", "2026-10-20T09:00:00Z", "coder", emptyList(), FeedContent.Message("Hi"))),
        )
        val projectedStart = MissionProjector.projectFeed(null, noStartOldestPage, zoneId = ZoneOffset.UTC)
        assertEquals(2, projectedStart.rows.size)
        val firstGoal = projectedStart.rows[0] as MissionFeedRow.MessageRow
        assertTrue(firstGoal.isGoal)
        assertEquals("Ship cleanly", firstGoal.text)

        val noStartHasOlder = noStartOldestPage.copy(beforeCursor = "older-cursor")
        val projectedMiddle = MissionProjector.projectFeed(null, noStartHasOlder, zoneId = ZoneOffset.UTC)
        assertEquals(1, projectedMiddle.rows.size)
        assertFalse((projectedMiddle.rows[0] as MissionFeedRow.MessageRow).isGoal)

        // 2. Legacy <= v0.22.2 mission_goal signal renders as Goal ONLY when !hasServerGoal.
        val legacyGoalEntry = FeedEntry(
            "e-legacy-goal",
            "2026-10-20T09:00:00Z",
            "human",
            emptyList(),
            FeedContent.Signal("mission_goal", buildJsonObject { put("text", "Legacy goal") }),
        )
        val legacyProjected = MissionProjector.projectFeed(
            null,
            MissionFeedState("m-1", entries = listOf(legacyGoalEntry), goal = null, hasServerGoal = false),
            zoneId = ZoneOffset.UTC,
        )
        val legacyRow = legacyProjected.rows.single() as MissionFeedRow.MessageRow
        assertTrue(legacyRow.isGoal)
        assertEquals("Legacy goal", legacyRow.text)

        val serverEmptyGoalProjected = MissionProjector.projectFeed(
            null,
            MissionFeedState("m-1", entries = listOf(legacyGoalEntry), goal = null, hasServerGoal = true),
            zoneId = ZoneOffset.UTC,
        )
        assertTrue("Legacy mission_goal must fall back to plain SignalRow when hasServerGoal=true", serverEmptyGoalProjected.rows.single() is MissionFeedRow.SignalRow)

        // 3. Retired human_said / ask_lead and rejected signals stay plain SignalRows.
        val retiredAndRejected = listOf("human_said", "ask_lead", "ask", "respond", "dismiss_question", "reopen_question", "withdraw_question")
            .mapIndexed { idx, name ->
                FeedEntry(
                    "s-$idx",
                    "2026-10-20T09:0$idx:00Z",
                    "coder",
                    emptyList(),
                    FeedContent.Signal(name, buildJsonObject { put("text", "ignored special-case") }),
                )
            }
        val signalProj = MissionProjector.projectFeed(null, MissionFeedState("m-1", entries = retiredAndRejected), zoneId = ZoneOffset.UTC)
        assertEquals(retiredAndRejected.size, signalProj.rows.size)
        assertTrue(signalProj.rows.all { it is MissionFeedRow.SignalRow })
    }

    @Test
    fun chronologicalLifecycleFoldingHandlesNonHumanAnswersDismissReopenWithdrawReplaceAndPartialPages() {
        val q1Ask = FeedEntry("e1", "2026-10-20T09:01:00Z", "router", emptyList(), FeedContent.Ask("q1", "Ship?", listOf("Yes", "No")))
        val spoofedAnswer = FeedEntry("e2", "2026-10-20T09:02:00Z", "coder", emptyList(), FeedContent.Answer("q1", "Yes"))
        val upperHumanSpoof = FeedEntry("e2b", "2026-10-20T09:02:30Z", "Human", emptyList(), FeedContent.Answer("q1", "Yes"))
        val dismissQ1 = FeedEntry("e3", "2026-10-20T09:03:00Z", "human", emptyList(), FeedContent.QuestionUpdate("q1", QuestionUpdateStatus.Dismissed))
        val reopenQ1 = FeedEntry("e4", "2026-10-20T09:04:00Z", "human", emptyList(), FeedContent.QuestionUpdate("q1", QuestionUpdateStatus.Reopened))
        val replaceQ1 = FeedEntry(
            "e5",
            "2026-10-20T09:05:00Z",
            "lead",
            emptyList(),
            FeedContent.Ask("q2", "Ship after QA?", listOf("Yes", "Hold"), replaces = "q1", reason = "clarified"),
        )
        val q3Ask = FeedEntry(
            "e6",
            "2026-10-20T09:06:00Z",
            "qa",
            emptyList(),
            FeedContent.Ask("q3", "Run smoke?", null, outcome = QuestionOutcome.Dismissed),
        )
        val q3Reopen = FeedEntry("e7", "2026-10-20T09:07:00Z", "human", emptyList(), FeedContent.QuestionUpdate("q3", QuestionUpdateStatus.Reopened))
        val q4Ask = FeedEntry("e8", "2026-10-20T09:08:00Z", "qa", emptyList(), FeedContent.Ask("q4", "Need logs?", null))
        val q4Withdraw = FeedEntry("e9", "2026-10-20T09:09:00Z", "qa", emptyList(), FeedContent.QuestionUpdate("q4", QuestionUpdateStatus.Withdrawn, reason = "found them"))

        val mission = sampleMission(
            asks = listOf(
                Ask("q-offpage", "reviewer", "Approve older migration?", listOf("Approve")),
                Ask("q1", "coder", "Ship?", listOf("Yes", "No")), // stale overview entry + router fallback!
                Ask("q4", "qa", "Need logs?", null), // stale overview entry already withdrawn!
            ),
        )

        // 1. Before dismiss: non-human Answers render as muted SignalRows and do NOT resolve q1; router falls back to coder.
        val spoofCheck = MissionProjector.projectFeed(
            mission = mission,
            feedState = MissionFeedState("m-1", entries = listOf(q1Ask, spoofedAnswer, upperHumanSpoof)),
            zoneId = ZoneOffset.UTC,
        )
        assertEquals(3, spoofCheck.rows.size)
        val q1Pending = spoofCheck.rows[0] as MissionFeedRow.PendingAskRow
        assertEquals("coder", q1Pending.from)
        assertTrue(spoofCheck.rows[1] is MissionFeedRow.SignalRow)
        assertTrue(spoofCheck.rows[2] is MissionFeedRow.SignalRow)
        assertEquals(listOf("q-offpage", "q4", "q1"), spoofCheck.pendingAsks.map { it.questionId })
        assertTrue(spoofCheck.pendingAsks[0].isOffPage)
        assertTrue(spoofCheck.pendingAsks[1].isOffPage)
        assertFalse(spoofCheck.pendingAsks[2].isOffPage)

        // 2. Full chronological stream:
        //    - q1: Dismissed -> Reopened (silent!) -> Replaced by q2 (row key points to q2)
        //    - q2: Pending
        //    - q3: wire outcome Dismissed -> Reopened in place -> Pending!
        //    - q4: Withdrawn ("found them") -> NEVER promoted into pendingAsks even though stale mission.asks has it!
        val full = MissionProjector.projectFeed(
            mission = mission,
            feedState = MissionFeedState(
                "m-1",
                entries = listOf(q1Ask, spoofedAnswer, dismissQ1, reopenQ1, replaceQ1, q3Ask, q3Reopen, q4Ask, q4Withdraw),
            ),
            zoneId = ZoneOffset.UTC,
        )
        val q1Row = full.rows.filterIsInstance<MissionFeedRow.ResolvedAskRow>().single { it.questionId == "q1" }
        assertEquals(ResolvedQuestionOutcome.Replaced("q2", "clarified"), q1Row.outcome)
        assertEquals("ask:e5", full.questionRowKeys["q2"])

        val q2Row = full.rows.filterIsInstance<MissionFeedRow.PendingAskRow>().single { it.questionId == "q2" }
        assertEquals("lead", q2Row.from)

        val q3Row = full.rows.filterIsInstance<MissionFeedRow.PendingAskRow>().single { it.questionId == "q3" }
        assertEquals("qa", q3Row.from)

        val q4Row = full.rows.filterIsInstance<MissionFeedRow.ResolvedAskRow>().single { it.questionId == "q4" }
        assertEquals(ResolvedQuestionOutcome.Withdrawn("found them"), q4Row.outcome)

        // Reopened must never emit a separate visible row.
        assertEquals(listOf("q-offpage", "q2", "q3"), full.pendingAsks.map { it.questionId })

        // Replacement lookup STILL works after q2 resolves!
        val afterQ2Answered = MissionProjector.projectFeed(
            mission = mission,
            feedState = MissionFeedState(
                "m-1",
                entries = listOf(
                    q1Ask,
                    replaceQ1,
                    FeedEntry("e10", "2026-10-20T09:10:00Z", "human", emptyList(), FeedContent.Answer("q2", "Yes", "looks good")),
                ),
            ),
            zoneId = ZoneOffset.UTC,
        )
        assertEquals("ask:e5", afterQ2Answered.questionRowKeys["q2"])
        val resolvedQ2 = afterQ2Answered.rows.filterIsInstance<MissionFeedRow.ResolvedAskRow>().single { it.questionId == "q2" }
        assertEquals("Yes — looks good", (resolvedQ2.outcome as ResolvedQuestionOutcome.Answered).formattedText)

        // 3. Partial pages: standalone Answer and standalone QuestionUpdate(Dismissed/Withdrawn) render cleanly without duplication after loadOlderFeed.
        val partialAns = FeedEntry("pa1", "2026-10-20T09:11:00Z", "human", emptyList(), FeedContent.Answer("q-old-ans", "Approve", "with tests"))
        val partialDismiss = FeedEntry(
            "pd1",
            "2026-10-20T09:12:00Z",
            "human",
            emptyList(),
            FeedContent.QuestionUpdate("q-old-dis", QuestionUpdateStatus.Dismissed, asker = "reviewer", prompt = "Drop cache?"),
        )
        val partialWithdraw = FeedEntry(
            "pw1",
            "2026-10-20T09:13:00Z",
            "qa",
            emptyList(),
            FeedContent.QuestionUpdate("q-old-wd", QuestionUpdateStatus.Withdrawn, reason = "fixed", asker = "qa", prompt = "Retry?"),
        )
        val partialProj = MissionProjector.projectFeed(
            mission = sampleMission(asks = listOf(Ask("q-old-dis", "reviewer", "Drop cache?", null))),
            feedState = MissionFeedState("m-1", beforeCursor = "pa1", entries = listOf(partialAns, partialDismiss, partialWithdraw)),
            zoneId = ZoneOffset.UTC,
        )
        assertTrue("Closed off-page ask must not be promoted into pendingAsks", partialProj.pendingAsks.isEmpty())
        val standaloneAnsRow = partialProj.rows[0] as MissionFeedRow.AnswerRow
        assertEquals("Approve", standaloneAnsRow.choice)
        assertEquals("with tests", standaloneAnsRow.note)
        assertEquals("Approve — with tests", standaloneAnsRow.text)
        val standaloneDisRow = partialProj.rows[1] as MissionFeedRow.ResolvedAskRow
        assertEquals("reviewer", standaloneDisRow.from)
        assertEquals("Drop cache?", standaloneDisRow.prompt)
        assertEquals(ResolvedQuestionOutcome.Dismissed, standaloneDisRow.outcome)
        val standaloneWdRow = partialProj.rows[2] as MissionFeedRow.ResolvedAskRow
        assertEquals("qa", standaloneWdRow.from)
        assertEquals("Retry?", standaloneWdRow.prompt)
        assertEquals(ResolvedQuestionOutcome.Withdrawn("fixed"), standaloneWdRow.outcome)

        // Once loadOlderFeed prepends the original Ask entries, duplicates vanish and each question renders ONCE!
        val olderAsks = listOf(
            FeedEntry("oa1", "2026-10-20T08:50:00Z", "coder", emptyList(), FeedContent.Ask("q-old-ans", "Merge?", listOf("Approve"))),
            FeedEntry("oa2", "2026-10-20T08:51:00Z", "reviewer", emptyList(), FeedContent.Ask("q-old-dis", "Drop cache?", null)),
            FeedEntry("oa3", "2026-10-20T08:52:00Z", "qa", emptyList(), FeedContent.Ask("q-old-wd", "Retry?", null)),
        )
        val mergedProj = MissionProjector.projectFeed(
            mission = sampleMission(),
            feedState = MissionFeedState("m-1", beforeCursor = null, entries = olderAsks + listOf(partialAns, partialDismiss, partialWithdraw)),
            zoneId = ZoneOffset.UTC,
        )
        assertEquals(3, mergedProj.rows.size)
        assertTrue(mergedProj.rows.all { it is MissionFeedRow.ResolvedAskRow })
        assertTrue(mergedProj.rows.none { it is MissionFeedRow.AnswerRow })
    }

    @Test
    fun missionSwitcherComputesPendingCountAndOtherViewNeedsYouAcrossFeedAndAgents() {
        val pendingAsks = listOf(
            PendingAskSummary("q-1", "lead", "Ship?", listOf("Yes"), "9:44", isOffPage = false, rowKey = "ask:e1"),
            PendingAskSummary("q-2", "qa", "Tag?", listOf("Yes"), "9:45", isOffPage = false, rowKey = "ask:e2"),
        )
        val mission = sampleMission(
            asks = listOf(
                Ask("q-1", "lead", "Ship?", listOf("Yes")),
                Ask("q-2", "qa", "Tag?", listOf("Yes")),
            ),
        )
        val overview = sampleOverview(
            mission = mission,
            leadStatus = Status.Working,
            coderStatus = Status.NeedsYou,
            reviewerStatus = Status.Idle,
        )
        val pres = MissionPresentation.project(overviewLoaded = true, missionId = "m-1", mission = mission)

        // On Feed with 2 pending asks while @coder needs approval -> pendingAskCount == 2 and otherViewNeedsYou == true.
        val onFeed = MissionProjector.projectSwitcher(mission, overview, pres, MissionViewMode.Feed, pendingAsks)
        assertTrue(onFeed.feedSelected)
        assertNull(onFeed.activeMember)
        assertTrue(onFeed.otherViewNeedsYou)
        assertEquals(2, onFeed.pendingAskCount)
        assertEquals(Status.NeedsYou, onFeed.headerStatus)

        // On @coder while Feed still has 2 pending asks -> pendingAskCount == 2 and otherViewNeedsYou == true!
        val onCoder = MissionProjector.projectSwitcher(mission, overview, pres, MissionViewMode.Agent("s-coder"), pendingAsks)
        assertFalse(onCoder.feedSelected)
        assertEquals("coder", onCoder.activeMember?.handle)
        assertTrue(onCoder.otherViewNeedsYou)
        assertEquals(2, onCoder.pendingAskCount)
        assertEquals(Status.NeedsYou, onCoder.headerStatus)

        // On @coder when NO ask is pending and no other agent needs input -> otherViewNeedsYou == false.
        val onCoderNoAsk = MissionProjector.projectSwitcher(
            mission.copy(asks = emptyList()),
            overview,
            pres,
            MissionViewMode.Agent("s-coder"),
            emptyList(),
        )
        assertFalse(onCoderNoAsk.otherViewNeedsYou)
        assertEquals(0, onCoderNoAsk.pendingAskCount)

        // On @reviewer when @coder needs input -> otherViewNeedsYou == true!
        val onReviewer = MissionProjector.projectSwitcher(
            mission.copy(asks = emptyList()),
            overview,
            pres,
            MissionViewMode.Agent("s-reviewer"),
            emptyList(),
        )
        assertTrue(onReviewer.otherViewNeedsYou)
    }

    @Test
    fun recipientAddressingTogglesCrewAndSpecificAgentHandles() {
        assertEquals("Crew", MissionProjector.formatRecipientPill(emptyList()))
        assertEquals("Message the crew or @someone", MissionProjector.formatComposerPlaceholder(emptyList()))

        val one = MissionProjector.toggleRecipient(emptyList(), "@coder")
        assertEquals(listOf("coder"), one)
        assertEquals("@coder", MissionProjector.formatRecipientPill(one))
        assertEquals("Message @coder", MissionProjector.formatComposerPlaceholder(one))

        val two = MissionProjector.toggleRecipient(one, "reviewer")
        assertEquals(listOf("coder", "reviewer"), two)
        assertEquals("@coder +1", MissionProjector.formatRecipientPill(two))
        assertEquals("Message @coder, @reviewer", MissionProjector.formatComposerPlaceholder(two))

        val backToOne = MissionProjector.toggleRecipient(two, "coder")
        assertEquals(listOf("reviewer"), backToOne)
        assertEquals(emptyList<String>(), MissionProjector.toggleRecipient(backToOne, "reviewer"))

        // Leading @ extraction, stripping, blocking, multi-selection with session replacement, and send gating.
        assertEquals("", MissionProjector.extractLeadingAtHandle("@", hasExplicitRecipients = false))
        assertEquals("cod", MissionProjector.extractLeadingAtHandle("  @cod", hasExplicitRecipients = false))
        assertEquals("coder", MissionProjector.extractLeadingAtHandle("@coder, please review", hasExplicitRecipients = false))
        assertEquals("coder", MissionProjector.extractLeadingAtHandle("@coder: fix", hasExplicitRecipients = false))
        assertNull(MissionProjector.extractLeadingAtHandle("@coder hello", hasExplicitRecipients = true))
        assertEquals("please review", MissionProjector.stripLeadingAtToken("  @coder, please review"))
        assertEquals("fix", MissionProjector.stripLeadingAtToken("@coder: fix"))
        assertEquals("hello", MissionProjector.stripLeadingAtToken("@coder hello"))
        assertTrue(MissionProjector.hasBlockedLeadingAt("@unknown check", hasExplicitRecipients = false))
        assertFalse(MissionProjector.hasBlockedLeadingAt("@unknown check", hasExplicitRecipients = true))

        val sel1 = MissionProjector.toggleRecipientSelection(emptyList(), "coder", "s-1")
        val sel2 = MissionProjector.toggleRecipientSelection(sel1, "reviewer", "s-2")
        assertEquals(
            listOf(MissionRecipientSelection("coder", "s-1"), MissionRecipientSelection("reviewer", "s-2")),
            sel2,
        )
        // Rejoining member with a new sessionId replaces the stale binding instead of removing the handle.
        val replaced = MissionProjector.toggleRecipientSelection(sel2, "coder", "s-99")
        assertEquals(
            listOf(MissionRecipientSelection("coder", "s-99"), MissionRecipientSelection("reviewer", "s-2")),
            replaced,
        )

        val fullFeatures = setOf(POST_FEATURE, UPLOAD_FEATURE, POST_ATTACHMENTS_FEATURE)
        val readyPhoto = PhotoDraftState(
            items = listOf(
                PhotoDraftItem(
                    photo = PreparedPhoto(
                        payload = PhotoPayload.InMemory(byteArrayOf(1, 2, 3)),
                        mediaType = "image/png",
                        name = "a.png",
                        width = 100,
                        height = 100,
                        thumbnailPng = byteArrayOf(1),
                        sourceFormat = PhotoSourceFormat.Png,
                    ),
                    preparing = false,
                ),
            ),
        )
        // Blocked by leading @ even with ready photos.
        assertFalse(
            MissionProjector.canSendMissionPost(
                online = true,
                isRunning = true,
                liveFeatures = fullFeatures,
                sending = false,
                text = "@typo check this",
                selectedRecipients = emptyList(),
                unavailableRecipients = emptySet(),
                photoState = readyPhoto,
            ),
        )
        // Photo-only post allowed without caption when online + running + capable.
        assertTrue(
            MissionProjector.canSendMissionPost(
                online = true,
                isRunning = true,
                liveFeatures = fullFeatures,
                sending = false,
                text = "",
                selectedRecipients = sel2,
                unavailableRecipients = emptySet(),
                photoState = readyPhoto,
            ),
        )
        // Blocked when any selected recipient is unavailable.
        assertFalse(
            MissionProjector.canSendMissionPost(
                online = true,
                isRunning = true,
                liveFeatures = fullFeatures,
                sending = false,
                text = "hi",
                selectedRecipients = sel2,
                unavailableRecipients = setOf("coder"),
                photoState = readyPhoto,
            ),
        )
        // Blocked on legacy host lacking upload/postAttachments while plain text stays allowed.
        assertFalse(
            MissionProjector.canSendMissionPost(
                online = true,
                isRunning = true,
                liveFeatures = setOf(POST_FEATURE),
                sending = false,
                text = "hi",
                selectedRecipients = emptyList(),
                unavailableRecipients = emptySet(),
                photoState = readyPhoto,
            ),
        )
        assertTrue(
            MissionProjector.canSendMissionPost(
                online = true,
                isRunning = true,
                liveFeatures = setOf(POST_FEATURE),
                sending = false,
                text = "hi",
                selectedRecipients = emptyList(),
                unavailableRecipients = emptySet(),
                photoState = PhotoDraftState(),
            ),
        )
    }

    @Test
    fun hostStoreRetainsMissionAndQuestionReplyDraftsAcrossDisconnect() {
        val scope = TestScope(StandardTestDispatcher())
        val store = HostStore(fingerprint = "fp-1", scope = scope)

        store.updateMissionDraft("m-1", "Check benchmarks", listOf("@coder", "reviewer"))
        store.updateQuestionReplyDraft("m-1", "q-1", "Wait for nightly CI")
        store.updateQuestionReplyDraft("m-1", "q-2", "Keep opt-in")

        val saved = store.missionDrafts.value["m-1"]
        assertEquals("Check benchmarks", saved?.text)
        assertEquals(listOf("coder", "reviewer"), saved?.recipients)
        assertEquals("Wait for nightly CI", store.questionReplyDrafts.value["m-1" to "q-1"])
        assertEquals("Keep opt-in", store.questionReplyDrafts.value["m-1" to "q-2"])

        // Transport disconnect preserves unsent mission and per-question reply drafts.
        store.unbindClient(preserveState = true)
        assertEquals("Check benchmarks", store.missionDrafts.value["m-1"]?.text)
        assertEquals("Wait for nightly CI", store.questionReplyDrafts.value["m-1" to "q-1"])
        assertEquals("Keep opt-in", store.questionReplyDrafts.value["m-1" to "q-2"])

        // Clearing one question draft leaves other question drafts untouched.
        store.clearQuestionReplyDraft("m-1", "q-1")
        assertNull(store.questionReplyDrafts.value["m-1" to "q-1"])
        assertEquals("Keep opt-in", store.questionReplyDrafts.value["m-1" to "q-2"])

        // Clearing composer text keeps selected recipients for follow-ups.
        store.clearMissionDraftText("m-1")
        assertEquals("", store.missionDrafts.value["m-1"]?.text)
        assertEquals(listOf("coder", "reviewer"), store.missionDrafts.value["m-1"]?.recipients)

        // Full unbind without preserving clears all drafts.
        store.unbindClient(preserveState = false)
        assertTrue(store.missionDrafts.value.isEmpty())
        assertTrue(store.questionReplyDrafts.value.isEmpty())
    }

    @Test
    fun stoppedMissionWithStoredRunningStateShowsResumeAndHidesPendingActionBadges() {
        val stoppedPhaseMission = sampleMission(
            state = MissionState.Running,
            phase = MissionPhase.Ended,
        )
        val allStoppedOverview = sampleOverview(
            mission = stoppedPhaseMission,
            leadStatus = Status.Stopped,
            coderStatus = Status.Stopped,
            reviewerStatus = Status.Stopped,
        )

        val stoppedPres = MissionPresentation.project(
            overviewLoaded = true,
            missionId = "m-1",
            mission = stoppedPhaseMission,
            sessions = allStoppedOverview.sessions,
        )
        assertFalse(stoppedPres.isRunning)
        assertTrue(stoppedPres.canToggleRunning)
        assertEquals("stopped", stoppedPres.stateLabel)
        val stoppedSwitcher = MissionProjector.projectSwitcher(
            stoppedPhaseMission,
            allStoppedOverview,
            stoppedPres,
            MissionViewMode.Feed,
            listOf(PendingAskSummary("q-old", "lead", "Old?", null, null, false, "ask:e1")),
        )
        assertEquals(Status.Stopped, stoppedSwitcher.headerStatus)
        assertEquals(0, stoppedSwitcher.pendingAskCount)

        val nullPhaseMission = sampleMission(state = MissionState.Running, phase = null)
        assertFalse(MissionPresentation.isMissionRunning(nullPhaseMission, allStoppedOverview.sessions))

        val resumedMission = sampleMission(state = MissionState.Running, phase = MissionPhase.Working)
        val partialLiveOverview = sampleOverview(
            mission = resumedMission,
            leadStatus = Status.Idle,
            coderStatus = Status.Stopped,
            reviewerStatus = Status.Stopped,
        )
        val resumedPres = MissionPresentation.project(
            overviewLoaded = true,
            missionId = "m-1",
            mission = resumedMission,
            sessions = partialLiveOverview.sessions,
        )
        assertTrue(resumedPres.isRunning)
        assertEquals("running", resumedPres.stateLabel)
        assertNotNull(resumedPres.crewName)
    }

    @Test
    fun questionActionRunnerSerializesPerQuestionAllowsConcurrentIdsPreservesRawChoiceAndReleasesOnFailure() = runBlocking {
        val q1Gate = CompletableDeferred<Result<Unit>>()
        val q2Gate = CompletableDeferred<Result<Unit>>()
        val sentAnswers = mutableListOf<Pair<String, String>>()
        val dismissedIds = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val clearedDrafts = mutableListOf<String>()

        val feed = MissionFeedState(
            missionId = "m-1",
            entries = listOf(
                FeedEntry("e1", "2026-10-20T09:00:00Z", "coder", emptyList(), FeedContent.Ask("q1", "Ship?", listOf("Go", " Go 继续 "))),
                FeedEntry("e2", "2026-10-20T09:01:00Z", "qa", emptyList(), FeedContent.Ask("q2", "Merge?", listOf("yes", "no"))),
            ),
        )
        val mission = sampleMission(
            asks = listOf(
                Ask("q1", "coder", "Ship?", listOf("Go", " Go 继续 ")),
                Ask("q2", "qa", "Merge?", listOf("yes", "no")),
            ),
        )

        var q1Attempt = 0
        val runner = MissionQuestionActionRunner(
            currentServerSignatures = { MissionProjector.serverQuestionSignatures(mission, feed) },
            answerRpc = { qid, choice ->
                sentAnswers += qid to choice
                if (qid == "q1") {
                    q1Attempt++
                    if (q1Attempt == 1) q1Gate.await() else Result.success(Unit)
                } else {
                    Result.success(Unit)
                }
            },
            dismissRpc = { qid ->
                dismissedIds += qid
                q2Gate.await()
            },
            reopenRpc = { Result.success(Unit) },
            clearReplyDraft = { clearedDrafts += it },
            onError = { errors += it },
        )

        // Blank-only answer is rejected without entering in-flight or firing RPC.
        assertFalse(runner.answer("q1", "   "))
        assertTrue(sentAnswers.isEmpty())

        // Start answering q1 with a mixed-language choice that has intentional leading/trailing spaces.
        val q1Job = async { runner.answer("q1", " Go 继续 ") }
        while ("q1" !in runner.state.value.inFlight) kotlinx.coroutines.yield()

        // Duplicate mutation on q1 is blocked while q1 is in-flight.
        assertFalse(runner.dismiss("q1"))
        assertFalse(runner.answer("q1", "Go"))

        // Different question q2 can run concurrently while q1 is in-flight!
        val q2Job = async { runner.dismiss("q2") }
        while ("q2" !in runner.state.value.inFlight) kotlinx.coroutines.yield()
        assertEquals(
            mapOf("q1" to QuestionMutation.Answering, "q2" to QuestionMutation.Dismissing),
            runner.state.value.inFlight,
        )

        // Complete q2 successfully -> q2 clears in-flight & becomes optimistically dismissed while q1 stays in-flight.
        q2Gate.complete(Result.success(Unit))
        assertTrue(q2Job.await())
        assertFalse("q2" in runner.state.value.inFlight)
        assertTrue("q1" in runner.state.value.inFlight)
        assertEquals(listOf("q2"), dismissedIds)

        // Fail q1 attempt 1 -> releases q1 from in-flight so retry succeeds cleanly.
        q1Gate.complete(Result.failure(IllegalStateException("conflict")))
        assertTrue(q1Job.await())
        assertFalse("q1" in runner.state.value.inFlight)
        assertEquals(listOf("conflict"), errors)

        // Retry q1 with exact mixed-language choice containing edge spaces -> sent and stored verbatim!
        assertTrue(runner.answer("q1", " Go 继续 "))
        assertEquals(listOf("q1" to " Go 继续 ", "q1" to " Go 继续 "), sentAnswers)
        assertEquals(listOf("q1"), clearedDrafts)

        val projected = MissionProjector.projectFeed(
            mission = mission,
            feedState = feed,
            questionMutationState = runner.state.value,
            zoneId = ZoneOffset.UTC,
        )
        val q1Row = projected.rows.filterIsInstance<MissionFeedRow.ResolvedAskRow>().first { it.questionId == "q1" }
        val q1Outcome = q1Row.outcome as ResolvedQuestionOutcome.Answered
        assertEquals(" Go 继续 ", q1Outcome.choice)
        assertEquals(" Go 继续 ", q1Outcome.formattedText)
    }

    @Test
    fun hostStoreFeedAppendedPushBeforeRpcResultDoesNotMaskSubsequentRemoteReversal() = runBlocking {
        val scope = TestScope(StandardTestDispatcher())
        val store = HostStore(fingerprint = "fp-1", scope = scope)

        // Seed overview + initial pending Ask via real HostStore.applyHostMessage.
        val q1Ask = Ask("q1", "coder", "Deploy?", listOf("yes", "no"))
        val initialMission = sampleMission(asks = listOf(q1Ask))
        store.applyHostMessage(HostMessage.OverviewPush(sampleOverview(initialMission)))
        store.applyHostMessage(
            HostMessage.Feed(
                FeedAppended(
                    mission = "m-1",
                    entries = listOf(
                        FeedEntry("e1", "2026-10-20T09:00:00Z", "coder", emptyList(), FeedContent.Ask("q1", "Deploy?", listOf("yes", "no"))),
                    ),
                ),
            ),
        )

        val dismissGate = CompletableDeferred<Result<Unit>>()
        val reopenGate = CompletableDeferred<Result<Unit>>()
        val runner = MissionQuestionActionRunner(
            currentServerSignatures = {
                val liveMission = store.overview.value?.missions?.firstOrNull { it.id == "m-1" }
                MissionProjector.serverQuestionSignatures(liveMission, store.feeds.value["m-1"])
            },
            answerRpc = { _, _ -> Result.success(Unit) },
            dismissRpc = { dismissGate.await() },
            reopenRpc = { reopenGate.await() },
        )

        // 1. Start local Dismiss(q1). BEFORE RPC returns, server pushes FeedAppended(Dismissed) + updated Overview!
        val dismissJob = async { runner.dismiss("q1") }
        while ("q1" !in runner.state.value.inFlight) kotlinx.coroutines.yield()

        store.applyHostMessage(
            HostMessage.Feed(
                FeedAppended(
                    mission = "m-1",
                    entries = listOf(
                        FeedEntry("e2", "2026-10-20T09:01:00Z", "human", emptyList(), FeedContent.QuestionUpdate("q1", QuestionUpdateStatus.Dismissed)),
                    ),
                ),
            ),
        )
        store.applyHostMessage(HostMessage.OverviewPush(sampleOverview(sampleMission(asks = emptyList()))))

        // Now local Dismiss RPC returns Success AFTER the server push was already observed.
        dismissGate.complete(Result.success(Unit))
        assertTrue(dismissJob.await())
        assertTrue("Push-before-result must not leave a stale optimistic override", runner.state.value.optimisticOverrides.isEmpty())

        // Later desktop sends Reopen(q1) -> MUST immediately become pending (never masked by Dismissed)!
        store.applyHostMessage(
            HostMessage.Feed(
                FeedAppended(
                    mission = "m-1",
                    entries = listOf(
                        FeedEntry("e3", "2026-10-20T09:02:00Z", "human", emptyList(), FeedContent.QuestionUpdate("q1", QuestionUpdateStatus.Reopened)),
                    ),
                ),
            ),
        )
        store.applyHostMessage(HostMessage.OverviewPush(sampleOverview(sampleMission(asks = listOf(q1Ask)))))
        runner.reconcile()

        val afterRemoteReopen = MissionProjector.projectFeed(
            mission = store.overview.value!!.missions.single(),
            feedState = store.feeds.value["m-1"],
            questionMutationState = runner.state.value,
            zoneId = ZoneOffset.UTC,
        )
        assertTrue(afterRemoteReopen.rows.single() is MissionFeedRow.PendingAskRow)
        assertEquals(listOf("q1"), afterRemoteReopen.pendingAsks.map { it.questionId })

        // 2. Inverse: Dismiss on server, then local Reopen(q1) where FeedAppended(Reopened) arrives BEFORE RPC returns,
        // followed by desktop Answer(q1, "yes", note = "merged"). MUST show Answered (never kept actionable)!
        store.applyHostMessage(
            HostMessage.Feed(
                FeedAppended(
                    mission = "m-1",
                    entries = listOf(
                        FeedEntry("e4", "2026-10-20T09:03:00Z", "human", emptyList(), FeedContent.QuestionUpdate("q1", QuestionUpdateStatus.Dismissed)),
                    ),
                ),
            ),
        )
        store.applyHostMessage(HostMessage.OverviewPush(sampleOverview(sampleMission(asks = emptyList()))))

        val reopenJob = async { runner.reopen("q1") }
        while ("q1" !in runner.state.value.inFlight) kotlinx.coroutines.yield()

        store.applyHostMessage(
            HostMessage.Feed(
                FeedAppended(
                    mission = "m-1",
                    entries = listOf(
                        FeedEntry("e5", "2026-10-20T09:04:00Z", "human", emptyList(), FeedContent.QuestionUpdate("q1", QuestionUpdateStatus.Reopened)),
                    ),
                ),
            ),
        )
        store.applyHostMessage(HostMessage.OverviewPush(sampleOverview(sampleMission(asks = listOf(q1Ask)))))

        reopenGate.complete(Result.success(Unit))
        assertTrue(reopenJob.await())
        assertTrue("Reopen push-before-result must not leave a stale optimistic override", runner.state.value.optimisticOverrides.isEmpty())

        // Desktop immediately answers q1 with note -> MUST fold into Answered and clear pendingAsks!
        store.applyHostMessage(
            HostMessage.Feed(
                FeedAppended(
                    mission = "m-1",
                    entries = listOf(
                        FeedEntry("e6", "2026-10-20T09:05:00Z", "human", emptyList(), FeedContent.Answer("q1", "yes", note = "merged")),
                    ),
                ),
            ),
        )
        store.applyHostMessage(HostMessage.OverviewPush(sampleOverview(sampleMission(asks = emptyList()))))
        runner.reconcile()

        val afterRemoteAnswer = MissionProjector.projectFeed(
            mission = store.overview.value!!.missions.single(),
            feedState = store.feeds.value["m-1"],
            questionMutationState = runner.state.value,
            zoneId = ZoneOffset.UTC,
        )
        assertTrue(afterRemoteAnswer.pendingAsks.isEmpty())
        val resolved = afterRemoteAnswer.rows.single() as MissionFeedRow.ResolvedAskRow
        assertEquals(ResolvedQuestionOutcome.Answered("yes", "merged"), resolved.outcome)
    }

    @Test
    fun missionRunningAndSwitcherPreserveErrorWhileTreatingCrashedAgentsAsNotRunning() {
        val missionAllCrashed = sampleMission(
            state = MissionState.Running,
            phase = MissionPhase.Failed,
            asks = listOf(Ask("q-stale", "lead", "Old question?")),
        )
        val allCrashedOverview = sampleOverview(
            mission = missionAllCrashed,
            leadStatus = Status.Error,
            coderStatus = Status.Error,
            reviewerStatus = Status.Stopped,
        )
        assertFalse(MissionPresentation.isMissionRunning(missionAllCrashed, allCrashedOverview.sessions))
        val crashedPres = MissionPresentation.project(
            overviewLoaded = true,
            missionId = "m-1",
            mission = missionAllCrashed,
            sessions = allCrashedOverview.sessions,
        )
        assertFalse(crashedPres.isRunning)
        assertTrue(crashedPres.canToggleRunning)

        val feedSwitcher = MissionProjector.projectSwitcher(
            mission = missionAllCrashed,
            overview = allCrashedOverview,
            presentation = crashedPres,
            selectedView = MissionViewMode.Feed,
            pendingAsks = listOf(PendingAskSummary("q-stale", "lead", "Old?", null, null, false, "ask:e1")),
        )
        assertEquals(Status.Error, feedSwitcher.headerStatus)
        assertEquals(0, feedSwitcher.pendingAskCount)

        val coderSwitcher = MissionProjector.projectSwitcher(
            mission = missionAllCrashed,
            overview = allCrashedOverview,
            presentation = crashedPres,
            selectedView = MissionViewMode.Agent("s-coder"),
            pendingAsks = emptyList(),
        )
        assertEquals(Status.Error, coderSwitcher.headerStatus)

        // When one member crashed while another is still working, mission stays running and error stays visible.
        val partialCrashedOverview = sampleOverview(
            mission = missionAllCrashed,
            leadStatus = Status.Working,
            coderStatus = Status.Error,
            reviewerStatus = Status.Idle,
        )
        assertTrue(MissionPresentation.isMissionRunning(missionAllCrashed, partialCrashedOverview.sessions))
        val partialPres = MissionPresentation.project(
            overviewLoaded = true,
            missionId = "m-1",
            mission = missionAllCrashed,
            sessions = partialCrashedOverview.sessions,
        )
        assertTrue(partialPres.isRunning)
        val partialFeed = MissionProjector.projectSwitcher(
            mission = missionAllCrashed.copy(asks = emptyList()),
            overview = partialCrashedOverview,
            presentation = partialPres,
            selectedView = MissionViewMode.Feed,
            pendingAsks = emptyList(),
        )
        assertEquals(Status.Error, partialFeed.headerStatus)
    }
}
