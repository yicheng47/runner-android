package com.wycstudios.runner.android.ui.i18n

import com.wycstudios.runner.android.models.Account
import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.DirectEndpointValidationError
import com.wycstudios.runner.android.models.DirectEndpointValidationException
import com.wycstudios.runner.android.models.OriginValidationError
import com.wycstudios.runner.android.models.OriginValidationException
import com.wycstudios.runner.android.models.OriginValidator
import com.wycstudios.runner.android.models.PairingLink
import com.wycstudios.runner.android.models.PairingUriError
import com.wycstudios.runner.android.models.PairingUriException
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.Secret
import com.wycstudios.runner.android.models.companion.Ask
import com.wycstudios.runner.android.models.companion.FeedContent
import com.wycstudios.runner.android.models.companion.FeedEntry
import com.wycstudios.runner.android.models.companion.Member
import com.wycstudios.runner.android.models.companion.Mission
import com.wycstudios.runner.android.models.companion.MissionState
import com.wycstudios.runner.android.models.companion.NeedsYouReason
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SessionStatus
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.Welcome
import com.wycstudios.runner.android.services.account.AccountService
import com.wycstudios.runner.android.services.account.HttpJsonResponse
import com.wycstudios.runner.android.services.account.JsonHttpClient
import com.wycstudios.runner.android.services.channel.ChannelException
import com.wycstudios.runner.android.services.channel.ChannelReject
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.keepalive.ForegroundView
import com.wycstudios.runner.android.services.keepalive.KeepAlivePolicy
import com.wycstudios.runner.android.services.keepalive.KeepAliveSnapshot
import com.wycstudios.runner.android.services.keepalive.KeepAliveStrings
import com.wycstudios.runner.android.services.keepalive.LocalNotificationEngine
import com.wycstudios.runner.android.services.keepalive.NotificationStrings
import com.wycstudios.runner.android.services.keystore.AccountCredential
import com.wycstudios.runner.android.stores.AccountSignedOutReason
import com.wycstudios.runner.android.stores.AccountState
import com.wycstudios.runner.android.stores.AccountStore
import com.wycstudios.runner.android.stores.AppLanguage
import com.wycstudios.runner.android.stores.AppPreferences
import com.wycstudios.runner.android.stores.LOCAL_NETWORK_PERMISSION_ERROR
import com.wycstudios.runner.android.stores.MissionFeedState
import com.wycstudios.runner.android.testsupport.InMemorySecretStore
import com.wycstudios.runner.android.ui.missions.MissionFeedRow
import com.wycstudios.runner.android.ui.missions.MissionProjector
import com.wycstudios.runner.android.ui.missions.MissionStrings
import com.wycstudios.runner.android.ui.missions.ResolvedQuestionOutcome
import com.wycstudios.runner.android.ui.navigation.AppRouter
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.util.Locale

class AppLocaleTest {

    @Test
    fun systemLocaleResolutionMatchesSimplifiedChineseAndFallsBackToEnglishForTraditionalAndOthers() {
        val simplifiedCases = listOf(
            "zh",
            "zh-CN",
            "zh-SG",
            "zh-Hans",
            "zh-Hans-CN",
            "zh-Hans-SG",
            "zh-Hans-US",
            "zh-Hans-HK",
        )
        for (tag in simplifiedCases) {
            assertEquals(
                "Expected SimplifiedChinese for $tag",
                SupportedLanguage.SimplifiedChinese,
                AppLocale.resolveLocale(Locale.forLanguageTag(tag)),
            )
        }

        val englishFallbackCases = listOf(
            "en",
            "en-US",
            "en-GB",
            "zh-Hant",
            "zh-Hant-TW",
            "zh-Hant-HK",
            "zh-Hant-MO",
            "zh-TW",
            "zh-HK",
            "zh-MO",
            "zh-Latn",
            "fr-FR",
            "ja-JP",
            "ko-KR",
            "de-DE",
        )
        for (tag in englishFallbackCases) {
            assertEquals(
                "Expected English fallback for $tag",
                SupportedLanguage.English,
                AppLocale.resolveLocale(Locale.forLanguageTag(tag)),
            )
        }

        assertEquals(SupportedLanguage.English, AppLocale.resolveLocale(null))
        assertEquals(SupportedLanguage.English, AppLocale.resolveSystemLanguage(emptyList()))
        // Secondary Simplified Chinese locale does not override a primary Traditional Chinese or English locale.
        assertEquals(
            SupportedLanguage.English,
            AppLocale.resolveSystemLanguage(
                listOf(Locale.forLanguageTag("zh-Hant-TW"), Locale.forLanguageTag("zh-Hans-CN")),
            ),
        )
    }

    @Test
    fun explicitLanguagePreferenceOverridesSystemLocale() {
        val zhSystem = listOf(Locale.forLanguageTag("zh-CN"))
        val enSystem = listOf(Locale.forLanguageTag("en-US"))
        val hantSystem = listOf(Locale.forLanguageTag("zh-Hant-TW"))

        assertEquals(SupportedLanguage.English, AppLocale.resolveLanguage(AppLanguage.English, zhSystem))
        assertEquals(SupportedLanguage.SimplifiedChinese, AppLocale.resolveLanguage(AppLanguage.SimplifiedChinese, enSystem))
        assertEquals(SupportedLanguage.SimplifiedChinese, AppLocale.resolveLanguage(AppLanguage.System, zhSystem))
        assertEquals(SupportedLanguage.English, AppLocale.resolveLanguage(AppLanguage.System, enSystem))
        assertEquals(SupportedLanguage.English, AppLocale.resolveLanguage(AppLanguage.System, hantSystem))
    }

    @Test
    fun formatFeedTimeHandlesUtcDayRolloverFractionalSecondsOffsets12h24hAndMalformedInput() {
        // UTC day rollover into +02:00 (23:30Z -> next day 01:30)
        val rollover = "2026-10-20T23:30:00Z"
        val plusTwo = ZoneId.of("+02:00")
        assertEquals("1:30", AppLocale.formatFeedTime(rollover, SupportedLanguage.English, plusTwo, is24Hour = true))
        assertEquals("1:30 AM", AppLocale.formatFeedTime(rollover, SupportedLanguage.English, plusTwo, is24Hour = false))
        assertEquals("1:30", AppLocale.formatFeedTime(rollover, SupportedLanguage.SimplifiedChinese, plusTwo, is24Hour = true))
        assertEquals("上午1:30", AppLocale.formatFeedTime(rollover, SupportedLanguage.SimplifiedChinese, plusTwo, is24Hour = false))

        // Afternoon 12h formatting in EN & ZH
        val afternoon = "2026-10-20T15:05:00Z"
        val utc = ZoneId.of("UTC")
        assertEquals("15:05", AppLocale.formatFeedTime(afternoon, SupportedLanguage.English, utc, is24Hour = true))
        assertEquals("3:05 PM", AppLocale.formatFeedTime(afternoon, SupportedLanguage.English, utc, is24Hour = false))
        assertEquals("下午3:05", AppLocale.formatFeedTime(afternoon, SupportedLanguage.SimplifiedChinese, utc, is24Hour = false))

        // Fractional seconds and explicit offsets
        assertEquals(
            "9:44",
            AppLocale.formatFeedTime("2026-10-20T09:44:12.123456Z", SupportedLanguage.English, utc, is24Hour = true),
        )
        assertEquals(
            "6:15",
            AppLocale.formatFeedTime("2026-10-20T14:15:00+08:00", SupportedLanguage.English, utc, is24Hour = true),
        )
        assertEquals(
            "13:30",
            AppLocale.formatFeedTime("2026-10-20T08:00:00.5-05:30", SupportedLanguage.SimplifiedChinese, utc, is24Hour = true),
        )

        // Malformed timestamps return "" rather than throwing
        for (bad in listOf("", "   ", "not-a-date", "2026-13-45T99:00:00Z", "2026-10-20 09:00:00")) {
            assertEquals("", AppLocale.formatFeedTime(bad, SupportedLanguage.English, utc, is24Hour = true))
            assertEquals("", AppLocale.formatFeedTime(bad, SupportedLanguage.SimplifiedChinese, utc, is24Hour = false))
        }
    }

    @Test
    fun formatRelativeAgeAndOfflineAgeRespectThresholdsAndLocales() {
        val now = 1_760_000_000_000L

        assertEquals("just now", AppLocale.formatRelativeAge(now - 30_000L, now, SupportedLanguage.English))
        assertEquals("now", AppLocale.formatRelativeAge(now - 30_000L, now, SupportedLanguage.English, compact = true))
        assertEquals("刚刚", AppLocale.formatRelativeAge(now - 30_000L, now, SupportedLanguage.SimplifiedChinese))
        assertEquals("刚刚", AppLocale.formatRelativeAge(now - 30_000L, now, SupportedLanguage.SimplifiedChinese, compact = true))
        // Future clock skew clamps safely to 0 s
        assertEquals("just now", AppLocale.formatRelativeAge(now + 10_000L, now, SupportedLanguage.English))

        assertEquals("5 min ago", AppLocale.formatRelativeAge(now - 5 * 60_000L, now, SupportedLanguage.English))
        assertEquals("5m", AppLocale.formatRelativeAge(now - 5 * 60_000L, now, SupportedLanguage.English, compact = true))
        assertEquals("5 分钟前", AppLocale.formatRelativeAge(now - 5 * 60_000L, now, SupportedLanguage.SimplifiedChinese))
        assertEquals("5分钟", AppLocale.formatRelativeAge(now - 5 * 60_000L, now, SupportedLanguage.SimplifiedChinese, compact = true))

        assertEquals("3 h ago", AppLocale.formatRelativeAge(now - 3 * 3_600_000L, now, SupportedLanguage.English))
        assertEquals("3h", AppLocale.formatRelativeAge(now - 3 * 3_600_000L, now, SupportedLanguage.English, compact = true))
        assertEquals("3 小时前", AppLocale.formatRelativeAge(now - 3 * 3_600_000L, now, SupportedLanguage.SimplifiedChinese))
        assertEquals("3小时", AppLocale.formatRelativeAge(now - 3 * 3_600_000L, now, SupportedLanguage.SimplifiedChinese, compact = true))

        assertEquals("2 d ago", AppLocale.formatRelativeAge(now - 2 * 86_400_000L, now, SupportedLanguage.English))
        assertEquals("2d", AppLocale.formatRelativeAge(now - 2 * 86_400_000L, now, SupportedLanguage.English, compact = true))
        assertEquals("2 天前", AppLocale.formatRelativeAge(now - 2 * 86_400_000L, now, SupportedLanguage.SimplifiedChinese))
        assertEquals("2天", AppLocale.formatRelativeAge(now - 2 * 86_400_000L, now, SupportedLanguage.SimplifiedChinese, compact = true))

        val isoFiveMinAgo = "2026-10-20T09:55:00Z"
        val refNow = AppLocale.parseIsoInstant("2026-10-20T10:00:00Z")!!.toEpochMilli()
        assertEquals(
            "5 分钟前",
            AppLocale.formatRelativeOfflineAge(isoFiveMinAgo, refNow, SupportedLanguage.SimplifiedChinese),
        )
        assertNull(AppLocale.formatRelativeOfflineAge(null, refNow, SupportedLanguage.English))
        assertNull(AppLocale.formatRelativeOfflineAge("invalid", refNow, SupportedLanguage.SimplifiedChinese))
    }

    @Test
    fun formatPairedDateLocalizesEnglishAndSimplifiedChinese() {
        val utc = ZoneId.of("UTC")
        assertEquals("Oct 20, 2026", AppLocale.formatPairedDate("2026-10-20T12:00:00Z", SupportedLanguage.English, utc))
        assertEquals("2026年10月20日", AppLocale.formatPairedDate("2026-10-20T12:00:00Z", SupportedLanguage.SimplifiedChinese, utc))
        assertNull(AppLocale.formatPairedDate("bad-date", SupportedLanguage.SimplifiedChinese, utc))
    }

    @Test
    fun protocolAndHostErrorLogicRemainLanguageIndependentUnderSimplifiedChinese() {
        val zhStrings = MissionStrings(
            endedMissionTitle = "已结束的任务",
            loadingMissionTitle = "正在加载任务…",
            unavailableMissionTitle = "任务不可用",
            you = "你",
            crew = "小队",
            messageCrewPlaceholder = "向小队发消息",
            messageTargetsPlaceholder = { "向 $it 发消息" },
            statusNeedsYou = "需要你处理",
            statusWorking = "工作中",
            statusStarting = "正在启动",
            statusIdle = "空闲",
            statusStopped = "已停止",
            statusError = "错误",
            agentsCount = { "${it} 个智能体" },
            asksWaitingCount = { "${it} 个提问待回答" },
            needsYouCount = { "${it} 项需处理" },
            signalStarted = "任务已开始",
            signalStopped = "任务已停止",
            signalResumed = "任务已恢复",
            signalRoleJoined = { "$it 加入了小队" },
            signalRoleRemoved = { "$it 离开了小队" },
            signalSlotRestarted = { "$it 已重启" },
            signalEntryTooLarge = "此动态条目过大，无法发送，请在主机上查看。",
            signalQuestionUpdate = { "问题状态更新（$it）" },
            signalRejectedAnswer = { sender, answer -> "$sender 回答：$answer" },
        )

        // Internal sender detection remains strictly wire-based; "你" is display-only.
        assertTrue(MissionProjector.isHumanHandle("human"))
        assertTrue(MissionProjector.isHumanHandle("you"))
        assertFalse(MissionProjector.isHumanHandle("你"))
        assertEquals("你", MissionProjector.formatSenderLabel("human", zhStrings))
        assertEquals("@lead", MissionProjector.formatSenderLabel("lead", zhStrings))

        // Answer validation requires exact wire `from == "human"`, never localized "你", while preserving raw choices/notes.
        val mission = Mission(
            id = "m1",
            title = "Ship feature",
            crew = "duo",
            state = MissionState.Running,
            pinned = false,
            members = listOf(Member(handle = "lead", session = "s1", lead = true)),
            asks = listOf(Ask(question = "q1", from = "lead", prompt = "Proceed with deploy?", choices = listOf("Yes ", "No"))),
            shells = emptyList(),
        )
        val feedState = MissionFeedState(
            missionId = "m1",
            entries = listOf(
                FeedEntry("e1", "2026-10-20T09:00:00Z", "system", emptyList(), FeedContent.Signal("mission_start", JsonNull)),
                FeedEntry(
                    "e2",
                    "2026-10-20T09:05:00Z",
                    "lead",
                    emptyList(),
                    FeedContent.Ask("q1", "Proceed with deploy?", listOf("Yes ", "No")),
                ),
                // Localized display name "你" must NOT be treated as a valid wire "human" answer!
                FeedEntry("e3", "2026-10-20T09:06:00Z", "你", emptyList(), FeedContent.Answer("q1", "No")),
                FeedEntry("e4", "2026-10-20T15:07:00Z", "human", emptyList(), FeedContent.Answer("q1", "Yes ", note = "after CI")),
            ),
        )

        val projection = MissionProjector.projectFeed(
            mission = mission,
            feedState = feedState,
            zoneId = ZoneId.of("UTC"),
            language = SupportedLanguage.SimplifiedChinese,
            is24Hour = false,
            strings = zhStrings,
        )

        val startRow = projection.rows[0] as MissionFeedRow.SignalRow
        assertEquals("任务已开始", startRow.summary)
        assertEquals("上午9:00", startRow.timestampLabel)

        val resolvedAsk = projection.rows[1] as MissionFeedRow.ResolvedAskRow
        assertEquals("lead", resolvedAsk.from)
        assertEquals("Proceed with deploy?", resolvedAsk.prompt)
        val answered = resolvedAsk.outcome as ResolvedQuestionOutcome.Answered
        assertEquals("Yes ", answered.choice)
        assertEquals("after CI", answered.note)
        assertEquals("Yes  — after CI", answered.formattedText)

        // Rejected answer from "你" rendered as a localized SignalRow instead of resolving the ask.
        val rejectedRow = projection.rows[2] as MissionFeedRow.SignalRow
        assertEquals("@你 回答：No", rejectedRow.summary)
        assertTrue(projection.pendingAsks.isEmpty())

        // Internal LAN permission sentinel stays language-independent.
        assertEquals(
            "Local network permission is required to reach this computer over LAN.",
            LOCAL_NETWORK_PERMISSION_ERROR,
        )

        // Keep-alive and notification engines honor localized string bundles while preserving logic.
        val zhKeepAlive = KeepAliveStrings(
            connectedTitle = { "已连接到 $it" },
            bodyRouteRtt = { route, rtt -> "$route · $rtt ms · 端到端加密 · 轻点打开" },
            routeLan = "局域网",
        )
        val decision = KeepAlivePolicy.evaluate(
            KeepAliveSnapshot(
                keepAliveEnabled = true,
                idleAutoSleepMinutes = 30,
                openHostFingerprint = "fp123456789",
                openHostName = "Mac Studio",
                openHostTurnedOff = false,
                connectionState = HostConnectionState.Connected(
                    route = RouteKind.Lan,
                    rttMs = 12,
                    welcome = Welcome(version = 1, name = "Mac Studio", runnerVersion = "0.22.3", platform = "macos"),
                ),
                appInForeground = true,
                userDisconnected = false,
                sleptByIdle = false,
                serviceCurrentlyRunning = false,
                lastActivityAtMs = 1_000L,
                nowMs = 1_000L,
            ),
            strings = zhKeepAlive,
        )
        assertTrue(decision.shouldRunService)
        assertEquals("已连接到 Mac Studio", decision.notificationTitle)
        assertEquals("局域网 · 12 ms · 端到端加密 · 轻点打开", decision.notificationBody)

        val engine = LocalNotificationEngine()
        val baseOverview = Overview(
            projects = emptyList(),
            tabs = emptyList(),
            missions = emptyList(),
            sessions = mapOf(
                "s1" to Session(
                    kind = SessionKind.Chat,
                    title = "Backend",
                    runtime = "codex",
                    status = SessionStatus(status = Status.Working, unread = false),
                ),
            ),
        )
        val prefs = AppPreferences(notifyNeedsYou = true)
        engine.onOverview("fp1", "Mac Studio", baseOverview, prefs, ForegroundView(appInForeground = false))

        val needsApprovalOverview = baseOverview.copy(
            sessions = mapOf(
                "s1" to Session(
                    kind = SessionKind.Chat,
                    title = "Backend",
                    runtime = "codex",
                    status = SessionStatus(status = Status.NeedsYou, unread = false, reason = NeedsYouReason.Approval),
                ),
            ),
        )
        val zhNotif = NotificationStrings(
            categoryNeedsApproval = "需要批准",
            openTerminalAction = "打开终端",
            bodyWaitingApproval = { "$it 正在等待批准。" },
        )
        val events = engine.onOverview(
            hostFingerprint = "fp1",
            hostName = "Mac Studio",
            overview = needsApprovalOverview,
            prefs = prefs,
            foreground = ForegroundView(appInForeground = false),
            strings = zhNotif,
        )
        assertEquals(1, events.size)
        assertEquals("需要批准", events[0].categoryLabel)
        assertEquals("Codex 正在等待批准。", events[0].body)
        assertEquals("打开终端", events[0].primaryActionLabel)
    }

    @Test
    fun localValidationAndEnrollmentOutcomesLocalizeWhileRawRemoteErrorsStayVerbatim() {
        val en = LocalValidationStrings()
        val zh = LocalValidationStrings(
            pairingInvalidFormat = "请输入有效的 runner://pair 链接。",
            pairingUnsupportedVersion = "此配对链接使用了不受支持的版本。",
            originInvalid = "请输入有效的服务地址。",
            originDisallowedComponents = "服务地址不能包含路径、用户信息、查询参数或片段。",
            originRequiresHttps = "服务地址必须使用 HTTPS（仅本地 localhost 允许 HTTP）。",
            originRelayMismatch = "配对链接的中继服务地址与当前登录账号不一致。",
            originSavedAccountInvalid = "已保存的账号服务地址无效。",
            endpointInvalidHost = "请输入有效的 IP 地址或主机名。",
            endpointRelayNotManual = "仅直连线路支持手动设置地址。",
            endpointInvalidPort = "端口必须在 1 到 65535 之间。",
            hubCodeExpired = "登录验证码已过期。",
            hubRequestDenied = "登录请求已被拒绝。",
            hubSessionRevoked = "会话已撤销，请重新登录以使用中继。",
        )

        // 1. Malformed pairing link (direct parse + AppRouter deep link state)
        val malformed = PairingLink.parse("https://not-runner.example/pair").exceptionOrNull() as PairingUriException
        assertEquals(PairingUriError.InvalidFormat, malformed.error)
        assertEquals(
            "Enter a valid runner://pair link.",
            LocalValidationMessages.resolvePairingError(malformed.error, malformed.message, "fallback", en),
        )
        assertEquals(
            "请输入有效的 runner://pair 链接。",
            LocalValidationMessages.resolvePairingError(malformed.error, malformed.message, "fallback", zh),
        )

        val router = AppRouter(hasPairedComputers = false, hasSkippedOnboarding = false)
        router.handlePairingDeepLink("runner://pair?v=99")
        assertEquals(PairingUriError.UnsupportedVersion, router.state.value.deepLinkErrorKind)
        assertEquals(
            "此配对链接使用了不受支持的版本。",
            LocalValidationMessages.resolvePairingError(
                router.state.value.deepLinkErrorKind,
                router.state.value.deepLinkError,
                "fallback",
                zh,
            ),
        )
        router.clearDeepLinkError()
        assertNull(router.state.value.deepLinkErrorKind)

        // 2. Invalid service origin
        val httpOrigin = OriginValidator.canonicalOrigin("http://hub.example.com").exceptionOrNull() as OriginValidationException
        assertEquals(OriginValidationError.RequiresHttps, httpOrigin.error)
        assertEquals(
            "Service origin must use HTTPS; explicit HTTP localhost is allowed.",
            LocalValidationMessages.formatAccountSignedOutError(AccountSignedOutReason.InvalidOrigin(httpOrigin.error), httpOrigin.message, en),
        )
        assertEquals(
            "服务地址必须使用 HTTPS（仅本地 localhost 允许 HTTP）。",
            LocalValidationMessages.formatAccountSignedOutError(AccountSignedOutReason.InvalidOrigin(httpOrigin.error), httpOrigin.message, zh),
        )

        // 2b. Pairing relay origin mismatch + saved account invalid origin
        assertEquals(
            "Pairing link relay origin does not match the signed-in account.",
            LocalValidationMessages.resolvePairingAttemptError(
                originError = OriginValidationError.RelayOriginMismatch,
                rawMessage = OriginValidationError.RelayOriginMismatch.message,
                fallback = "fallback",
                strings = en,
            ),
        )
        assertEquals(
            "配对链接的中继服务地址与当前登录账号不一致。",
            LocalValidationMessages.resolvePairingAttemptError(
                originError = OriginValidationError.RelayOriginMismatch,
                rawMessage = OriginValidationError.RelayOriginMismatch.message,
                fallback = "fallback",
                strings = zh,
            ),
        )
        val secretStore = InMemorySecretStore()
        secretStore.putAccountCredential(
            AccountCredential(
                origin = "http://invalid-saved.example",
                clientId = "c1",
                credential = Secret("tok-123"),
                account = Account(username = "tester"),
            ),
        )
        val noOpHttp = object : JsonHttpClient {
            override suspend fun postJson(url: String, bodyJson: String, bearerToken: Secret?): Result<HttpJsonResponse> =
                error("Unexpected network call: $url")
        }
        val savedInvalidStore = AccountStore(secretStore = secretStore, service = AccountService(noOpHttp))
        val signedOutState = savedInvalidStore.state.value as AccountState.SignedOut
        assertEquals(
            AccountSignedOutReason.InvalidOrigin(OriginValidationError.SavedAccountInvalidOrigin),
            signedOutState.lastErrorReason,
        )
        assertEquals(
            "已保存的账号服务地址无效。",
            LocalValidationMessages.formatAccountSignedOutError(
                reason = signedOutState.lastErrorReason,
                rawMessage = signedOutState.lastError,
                strings = zh,
            ),
        )
        // Raw remote pairing error stays verbatim when originError == null.
        val rawPairReject = "Host rejected pairing: link expired"
        assertEquals(
            rawPairReject,
            LocalValidationMessages.resolvePairingAttemptError(
                originError = null,
                rawMessage = rawPairReject,
                fallback = "fallback",
                strings = zh,
            ),
        )

        // 3. Invalid manual direct endpoint
        val badHost = DirectEndpoint.normalize(RouteKind.Lan, "bad host!", 4888).exceptionOrNull() as DirectEndpointValidationException
        assertEquals(DirectEndpointValidationError.InvalidHost, badHost.error)
        assertEquals(
            "Enter a valid IP address or hostname.",
            LocalValidationMessages.formatDirectEndpointError(badHost.error, badHost.message.orEmpty(), en),
        )
        assertEquals(
            "请输入有效的 IP 地址或主机名。",
            LocalValidationMessages.formatDirectEndpointError(badHost.error, badHost.message.orEmpty(), zh),
        )

        val badPort = DirectEndpoint.normalize(RouteKind.Tailscale, "100.64.0.1", 70000).exceptionOrNull() as DirectEndpointValidationException
        assertEquals(DirectEndpointValidationError.InvalidPort, badPort.error)
        assertEquals(
            "端口必须在 1 到 65535 之间。",
            LocalValidationMessages.formatDirectEndpointError(badPort.error, badPort.message.orEmpty(), zh),
        )

        // 4. Local enrollment outcomes
        assertEquals(
            "Sign-in code expired.",
            LocalValidationMessages.formatAccountSignedOutError(AccountSignedOutReason.CodeExpired, "Sign-in code expired.", en),
        )
        assertEquals(
            "登录验证码已过期。",
            LocalValidationMessages.formatAccountSignedOutError(AccountSignedOutReason.CodeExpired, "Sign-in code expired.", zh),
        )
        assertEquals(
            "登录请求已被拒绝。",
            LocalValidationMessages.formatAccountSignedOutError(AccountSignedOutReason.RequestDenied, "Sign-in request was denied.", zh),
        )
        assertEquals(
            "会话已撤销，请重新登录以使用中继。",
            LocalValidationMessages.formatAccountSignedOutError(AccountSignedOutReason.SessionRevoked, "Session revoked.", zh),
        )

        // 5. Raw host / server error messages remain verbatim under Simplified Chinese
        val rawHostDiag = "Noise handshake rejected: host key mismatch (expected ab12)"
        assertEquals(
            rawHostDiag,
            LocalValidationMessages.formatDirectEndpointError(validationError = null, rawMessage = rawHostDiag, strings = zh),
        )
        val rawHubRpcError = "upstream 503: enrollment temporarily unavailable"
        assertEquals(
            rawHubRpcError,
            LocalValidationMessages.formatAccountSignedOutError(reason = null, rawMessage = rawHubRpcError, strings = zh),
        )
    }

    @Test
    fun pinLockClassificationUsesStructuredChannelRejectInsteadOfSubstringMatching() {
        // Structured PinLocked rejection classifies as locked even when message lacks "lock".
        val lockedWithoutKeyword = ChannelException(ChannelReject.PinLocked, message = "请等待 60 秒后重试")
        assertTrue(LocalValidationMessages.isPairingPinLocked(lockedWithoutKeyword))

        // Wrapped cause still detects structured PinLocked.
        val wrappedLocked = RuntimeException("pairing failed", ChannelException(ChannelReject.PinLocked, message = "too many tries"))
        assertTrue(LocalValidationMessages.isPairingPinLocked(wrappedLocked))

        // Unrelated failure containing "blocked" (contains "lock") MUST NOT classify as PinLocked.
        assertFalse(LocalValidationMessages.isPairingPinLocked(IllegalStateException("Connection blocked by firewall")))
        assertFalse(LocalValidationMessages.isPairingPinLocked(ChannelException(ChannelReject.WrongPin, message = "Request blocked")))
        assertFalse(LocalValidationMessages.isPairingPinLocked(null))
    }

    @Test
    fun unknownUnderscoredSignalNamesRemainVerbatimInEnglishAndSimplifiedChinese() {
        val entry = FeedEntry(
            id = "e-future",
            ts = "2026-10-20T09:10:00Z",
            from = "coder",
            to = emptyList(),
            content = FeedContent.Signal("future_event", JsonNull),
        )
        val enStrings = MissionStrings()
        val zhStrings = MissionStrings(you = "你", crew = "小队")

        assertEquals("@coder future_event", MissionProjector.formatSignalSummary(entry, entry.content as FeedContent.Signal, enStrings))
        assertEquals("@coder future_event", MissionProjector.formatSignalSummary(entry, entry.content as FeedContent.Signal, zhStrings))
    }
}
