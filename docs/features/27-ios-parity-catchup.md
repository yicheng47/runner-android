# Feature Spec: iOS Parity Catch-Up — Mission Question Lifecycle, Terminal Control Release, EN/ZH Localization, and Viewport Insets (#27)

- **Tracking issue:** [yicheng47/runner-android#27](https://github.com/yicheng47/runner-android/issues/27)
- **Reference shipped work:** Runner desktop [runner#1789](https://github.com/yicheng47/runner/issues/1789) (PR [#1791](https://github.com/yicheng47/runner/pull/1791)), [runner#1273](https://github.com/yicheng47/runner/issues/1273) (PR [#1790](https://github.com/yicheng47/runner/pull/1790)), [runner#1803](https://github.com/yicheng47/runner/pull/1803); Runner for iPhone PRs [#11](https://github.com/yicheng47/runner-ios/pull/11), [#14](https://github.com/yicheng47/runner-ios/pull/14), [#15](https://github.com/yicheng47/runner-ios/pull/15), [#18](https://github.com/yicheng47/runner-ios/pull/18), [#19](https://github.com/yicheng47/runner-ios/pull/19), and [#20](https://github.com/yicheng47/runner-ios/pull/20).
- **Status:** Ready for phased implementation on this branch (`feat/27-ios-parity-catchup`).

## Goal

Bring Runner Android to full behavioral parity with the features and fixes shipped on Runner for iPhone through `ios/0.1.0-14` (`e06bb98`) and Runner desktop `v0.22.3`, while preserving Android-native strengths (opt-in `ConnectionForegroundService` keep-alive, local Android notifications, Material 3 Compact surfaces, and configuration/fold continuity).

This catch-up bundles four cohesive tracks in one branch:

1. **Track 1 — Mission feed goal, answer notes, and question lifecycle (#27):** Fix active `v0.22.3` host regressions (missing goals, dropped answer notes, `questionUpdate` rendering as unknown rows, dismissed/withdrawn/replaced asks stuck docked above the composer) and adopt inline pending asks, compact resolved history rows, and a top sticky pending bar.
2. **Track 2 — Release terminal control on background and mission slot switch:** Stop holding remote PTY control when switching away from a mission member terminal or backgrounding Runner, handling both **Keep-alive OFF** (clean socket close preserving 60 s `terminalResume`) and **Keep-alive ON** (detach active terminals while keeping the host channel alive for local notifications).
3. **Track 3 — English (`en`) and Simplified Chinese (`zh-Hans`) localization with an in-app Language picker:** Localize all app-owned Compose UI, stores, timestamps, relative offline ages, and Android notifications into English and Simplified Chinese with live in-process switching via `Settings → Language` (`System`, `English`, `简体中文`) and strict English fallback for unsupported locales (including `zh-Hant`).
4. **Track 4 — Terminal outer viewport vertical insets and defensive metric guards:** Add `4 dp` top/bottom vertical padding alongside the existing `8 dp` horizontal margin in `TerminalView`, center leftover horizontal slack for fitted grids while anchoring wider passive desktop grids at the leading inset, keep touch hit-testing cell-exact, and guard non-positive/non-finite cell metrics.

## Already Covered (Not In Scope)

- **In-place PIN and link re-pairing key reuse (`runner-ios#12`):** Already landed in Runner Android PR #26 (`loadPairingIdentity` in `Hosts.kt` covers both `pairWithLink` and `pairWithRelayPin`).
- **`libghostty-spm` upgrade (`runner-ios#17`):** iOS-specific dependency; Android builds official `libghostty-vt 1.0.2` directly with its own JNI bridge (`scripts/build-ghostty.sh`, `ghostty.c`).
- **Mission Feed `attachmentCount` chip (`runner-ios#5`):** Already implemented in `Messages.kt`, `MissionProjection.kt`, and `MissionScreen.kt`.
- **Unshipped backlog items (`runner-ios#1`, `#2`, `#6`, `#7`, `#16`, `#21`) and M5 unfolded two-pane layouts:** Out of scope for this PR.
- **No desktop or `runnerd` changes:** Every Companion protocol v1 wire field and action in this spec is already finalized and merged on public `yicheng47/runner` `main`.

## Recommended Execution Order

Implement on this branch in four phases so earlier structural work lands cleanly before full string extraction:

1. **Phase 1 — Track 2 + Track 4 (Lifecycle, terminal control release, and viewport insets):** Zero UI copy churn; establishes clean detach/background invariants, viewport geometry, and pure-JVM tests first.
2. **Phase 2 — Track 1 (#27 Mission feed protocol, projection, contrast token, and inline/sticky UI):** Lands all new Companion models, chronological folding, `RunnerColors.warnText`, and finalized Mission Feed UI before localization.
3. **Phase 3 — Track 3 (EN/ZH localization + `Settings → Language` picker):** Extracts and localizes every finalized Android surface (including all Track 1 and Track 2 copy, notifications, and formatted dates/ages) in one coherent pass with JVM resource-parity tests.
4. **Phase 4 — Full verification, code review, and live emulator QA:** Run `make verify` and `scripts/verify-16k-apk.sh`, complete code review and live emulator QA against a `>= 0.22.3` dev `runnerd`, record results in `docs/tests/runs/27-ios-parity-catchup-emu.md`, mark the PR ready for review, and drive CI green.

> **Design note:** Compact UI patterns in Track 1 (`#27` inline asks, Option A header `× Dismiss`, compact history rows, top sticky pending bar) and Track 3 (`Settings → Language` checkmark card) follow Runner desktop `#1273` and the settled iPhone designs (`runner-ios#11`, `runner-ios#20`) adapted to Android's Material 3 tonal surfaces, `1 dp` outlines, and Compact `360–412 dp` widths. If the implementing session wants Android Pencil reference frames in the project's private design repository (`runner/android/specs/`) before UI edits, align them with the contracts below before writing UI code.

---

## Track 1: Mission Feed Goal, Answer Notes, and Question Lifecycle (#27)

### 1.1 Companion Protocol v1 (`models/companion/`, `stores/HostStore.kt`)

All wire shapes match `yicheng47/runner` `crates/runner-core/src/companion/messages.rs`, `actions.rs`, and `model.rs` byte-for-byte. Every existing golden fixture under `app/src/test/resources/fixtures/companion/` MUST remain byte-identical.

- **`FeedPage` (`Messages.kt`):** Add `val goal: String? = null` (omitted when `null` on serialize).
- **`HostStore.MissionFeedState` (`HostStore.kt`):** Store `val goal: String? = null` and `val hasServerGoal: Boolean = false`. On initial load/refresh (`before == null`), set `hasServerGoal = page.goal != null` and `goal = page.goal?.trim()?.takeIf { it.isNotEmpty() }`. During `loadOlderFeed` (`before != null`), NEVER clobber `goal` or `hasServerGoal`.
- **`FeedContent.Answer` (`Messages.kt`):** Add `val note: String? = null` (omitted when `null` on serialize). Update `FeedEntrySerializer.AnswerFields`, `serialize`, and `deserialize`.
- **`QuestionOutcome` (`Messages.kt`):** Add a sealed hierarchy matching Rust's `#[serde(tag = "kind", rename_all = "camelCase")]`:
  - `Answered(val choice: String, val note: String? = null)` → `{"kind":"answered","choice":"...","note":"..."}` (omit `note` when `null`).
  - `Dismissed` → `{"kind":"dismissed"}`.
  - `Withdrawn(val reason: String)` → `{"kind":"withdrawn","reason":"..."}`.
  - `Replaced(val replacement: String, val reason: String)` → `{"kind":"replaced","replacement":"...","reason":"..."}`.
  - `Unknown(val raw: JsonElement)` forward-compatibility fallback so unrecognized future outcomes decode safely without crashing or failing the enclosing `FeedEntry`.
- **`FeedContent.Ask` (`Messages.kt`):** Add optional `val replaces: String? = null`, `val reason: String? = null`, and `val outcome: QuestionOutcome? = null` (all omitted on serialize when `null`).
- **`QuestionUpdateStatus` (`Messages.kt`):** Add a wire enum using `WireEnumSerializer` (matching `Status` / `MissionState`): `Dismissed` (`"dismissed"`), `Reopened` (`"reopened"`), `Withdrawn` (`"withdrawn"`), and `Unrecognized(override val wireValue: String)`.
- **`FeedContent.QuestionUpdate` (`Messages.kt`):** Add `kind: "questionUpdate"` with `val question: String`, `val status: QuestionUpdateStatus`, `val reason: String? = null`, `val asker: String? = null`, and `val prompt: String? = null` (omit `null` optional fields on serialize). Unrecognized `status` values decode as `QuestionUpdate` with `QuestionUpdateStatus.Unrecognized(...)`.
- **`ActionRequest` (`Actions.kt`, `Messages.kt`, `HostStore.kt`):**
  - Add `ActionRequest.DismissQuestion(override val id: Long, val mission: String, val question: String)` (`"type": "dismissQuestion"`) and `ActionRequest.ReopenQuestion(override val id: Long, val mission: String, val question: String)` (`"type": "reopenQuestion"`).
  - Register both in `ActionRequest.NAMES`, `ClientMessage` encode/decode, and `Welcome` feature helpers (`Welcome.supportsDismissQuestion`: `"dismissQuestion" in features`; `Welcome.supportsReopenQuestion`: `"reopenQuestion" in features`).
  - Add `HostStore.dismissQuestion(missionId: String, questionId: String): Result<Unit>` and `HostStore.reopenQuestion(missionId: String, questionId: String): Result<Unit>`.

Wire examples to cover in `CompanionProtocolTest.kt`:

```json
{"type":"dismissQuestion","id":2,"mission":"m","question":"q"}
{"type":"reopenQuestion","id":3,"mission":"m","question":"q"}
{"kind":"ask","question":"b","prompt":"B","choices":["yes"],"replaces":"a","reason":"new","outcome":{"kind":"answered","choice":"yes","note":"later"}}
{"kind":"questionUpdate","question":"a","status":"reopened"}
{"kind":"questionUpdate","question":"a","status":"withdrawn","asker":"qa","prompt":"Go?","reason":"done"}
{"kind":"answer","question":"b","text":"yes","note":"ship after CI"}
```

### 1.2 Feed Projection, Chronological Folding, and Concurrency (`ui/missions/MissionProjection.kt`, `stores/HostStore.kt`)

- **Mission Goal:** When `feedState.goal` is non-blank, emit a dedicated goal row directly after the `mission_start` signal row (using human pixel avatar, `Goal` badge/label, `mission_start` timestamp, and `MarkdownContent` body; if `mission_start` is not on the loaded page, place it at the start of the projected rows when `hasOlderHistory == false`). Only fall back to legacy `mission_goal` signal rendering when `!feedState.hasServerGoal` (`FeedPage.goal == null`, supporting `<= v0.22.2` hosts). Retire legacy `human_said` and `ask_lead` special cases in `MissionProjector` so historical signals fall back cleanly to plain `SignalRow`s.
- **Answer validation and note formatting:** Accept `FeedContent.Answer` as a valid answer ONLY when `entry.from == "human"` (exact match per `runner#1789`); otherwise render it as a muted non-actionable `SignalRow`. Format displayed answer text as `"$choice — $trimmedNote"` when `note?.trim()?.isNotEmpty() == true`, else `choice`, while keeping choice-selection matching strictly against raw `choice`.
- **Rejected signals:** Keep host-rejected `FeedContent.Signal` entries (`ask`, `respond`, `dismiss_question`, `reopen_question`, `withdraw_question`) as plain muted non-actionable `SignalRow`s.
- **Chronological question-lifecycle folding:** Walk loaded `entries` chronologically so each loaded `Ask` begins with its wire `outcome` (if present, else pending) and applies subsequent valid `Answer` (`from == "human"`), `QuestionUpdate` (`Dismissed`, `Reopened`, `Withdrawn`), and replacing `Ask` (`replaces == originalQuestionId`) entries in order:
  - A loaded `Ask` that remains pending (and is not optimistically resolved in flight) projects in place as a `PendingAskRow` in the feed (not hidden or stripped out of the chronological stream).
  - A loaded `Ask` resolved as `Answered` folds the answer (`choice` + optional `note`) in place into a compact `ResolvedAskRow` (`Answered`) and suppresses the duplicate standalone `AnswerRow`.
  - A loaded `Ask` resolved as `Dismissed`, `Withdrawn`, or `Replaced` projects in place as a compact `ResolvedAskRow` with the corresponding outcome metadata (`reason`, `replacement`, `asker`).
  - A `QuestionUpdate(Reopened)` restores the original `Ask` back to pending state in place and never emits a separate visible row.
  - On partial pages where the original `Ask` is not yet loaded: standalone valid `Answer` renders as `AnswerRow` (formatted `choice — note`); `QuestionUpdate(Dismissed)` and `QuestionUpdate(Withdrawn)` render as compact `ResolvedAskRow`s using the update's `asker` and `prompt` without duplicating once `loadOlderFeed` brings in the original `Ask`.
- **Ordered pending queue & off-page asks:** Build `pendingAsks: List<PendingAskSummary>` oldest-first by combining loaded pending `Ask` entries with any off-page pending asks present in `mission.asks` that are not yet in the loaded feed slice (`isOffPage = true`). Never promote any ask with a non-null `outcome` or closed by a chronological `QuestionUpdate` / replacing `Ask` into `pendingAsks`. Keep `<= v0.22.2` compatibility: when `mission.asks` supplies an asker for `from == "router"`, preserve that fallback; never perform unbounded automatic paging on initial mission open.
- **Per-question action serialization:** Replace the single `answeringAsk: Boolean` flag in `MissionScreen.kt` with per-question in-flight state (`inFlightQuestionIds: Map<String, QuestionMutation>` for `Answering`, `Dismissing`, `Reopening`) so interacting with one question disables only that question's buttons (`Dismiss`, choices, free-text submit, `Reopen`) while leaving other pending questions usable. On host conflict/race errors (for example answering a question already dismissed on desktop), show the error banner and refresh overview + latest feed page cleanly.

### 1.3 Mission Feed UI and Light-Theme Contrast (`ui/theme/RunnerPalette.kt`, `ui/missions/MissionScreen.kt`)

- **Contrast token (`RunnerPalette.kt`):** Add `val warnText: Color` to `RunnerColors` computed with `RunnerContrast.ensureContrast(color = warn, reference = warnTint.compositeOver(panel), minRatio = 4.6, darken = spec.isLight)` and use `colors.warnText` for amber text, badges, counters, and sticky-bar controls so Runner Light maintains `>= 4.6:1` contrast at all text sizes.
- **Inline Pending Ask card (`PendingAskRow`):** Render directly in the feed `LazyColumn` with amber tinted card styling (`colors.warnTint`, `colors.warnBorder`, `16 dp` rounded shape), Markdown prompt, choice buttons (and optional custom/free-text reply input), and an Option A header **`× Dismiss`** pill at the top-right. Show `× Dismiss` only when connected, `presentation.isRunning`, and `welcome.supportsDismissQuestion`; one tap dismisses immediately with no confirmation dialog. Use wrapping/two-line header layout (`FlowRow` or stacked metadata row) so long `@handle` names and `20 sp` + font scale at `360 dp` wrap `Needs your input` + timestamp cleanly below `@asker` + `× Dismiss` with zero clipping or overlap.
- **Compact resolved history rows (`ResolvedAskRow`):** Replace resolved amber cards in place using a calm surface (`colors.panel`, `1 dp` `colors.line` border) with asker avatar, handle, outcome chip, timestamp, Markdown prompt, and outcome block:
  - **Answered:** `Answered` chip + green check icon + formatted answer (`choice` or `choice — note`).
  - **Dismissed by you:** `Dismissed by you` chip + `"No reply sent to @<asker>."` + secondary `Reopen` pill (gated on connected, `presentation.isRunning`, and `welcome.supportsReopenQuestion`).
  - **Withdrawn:** `Withdrawn` chip + `"@<asker> · <reason>"`.
  - **Replaced:** `Replaced` chip + `"@<asker> · <reason>"` + secondary `View new question` pill that scrolls `feedListState` directly to the replacement ask row (working both while pending and after the replacement resolves; if the replacement is not yet loaded, shows a clear non-crashing fallback or loads older/refreshes).
- **Top sticky pending bar (replaces `DockedAskCardSection`):** Mount directly below `MissionHeaderBar` and above the feed `LazyColumn` (outside the list so zero feed rows are obscured):
  - Hide when the mission is stopped/ended or when every pending ask is loaded and currently visible in `feedListState.layoutInfo.visibleItemsInfo`.
  - **1 buried loaded ask:** Compact 1-line bar (`[hand] @asker preview… [↑/↓ Jump]`), flipping arrow direction based on whether the target index is above or below the visible viewport.
  - **2+ pending asks (at least one buried or off-page):** 2-line bar — line 1 has `[hand] N pending`, oldest-first `< 1/N >` stepper, and direction-aware `↑/↓ Jump`; line 2 has `@asker` + single-line ellipsized prompt preview.
  - **Off-page pending ask (`isOffPage == true`):** Shows an `Earlier page` tag and `Review ▾` / `Hide ▴` toggle on the sticky bar expanding an inline review card directly beneath the sticky bar containing `↑ Load older`, `× Dismiss` (when supported), full Markdown prompt, and choices/free-text reply controls.
- **Nav bar & Mission Switcher pending indicators:** Show an amber `[hand N]` pill (with `colors.warnText`) when 2+ pending asks exist (single hand icon for 1) in both the Feed header and Agent Terminal header, and display the pending count pill on the `Feed` row of the Mission Switcher menu so switching back from an agent terminal is obvious.
- **Composer behavior:** Keep `MissionComposerBar` clean for crew/targeted messages while pending asks are handled inline (and preserve per-question unsent free-text reply drafts across recomposition, scrolling, and configuration changes).

---

## Track 2: Release Terminal Control on Background and Mission Slot Switch

Paired with Runner desktop [runner#1803](https://github.com/yicheng47/runner/pull/1803) and matching [runner-ios#14](https://github.com/yicheng47/runner-ios/pull/14), adapted cleanly for Android's opt-in `ConnectionForegroundService` keep-alive.

### 2.1 Mission Slot Switching (`ui/missions/MissionScreen.kt`, `stores/HostStore.kt`)

- **Stop retaining hidden agent terminal attachments:** Currently `MissionScreen.kt` accumulates `visitedAgentIds` and only calls `hostStore.releaseTerminal(...)` when leaving the entire Mission, leaving backgrounded member terminals attached with `Controller.You` when switching `Agent A → Agent B` or `Agent A → Feed`.
- **Release on view switch:** Attach/retain a `TerminalController` ONLY for the currently visible `selectedAgentSessionId`. When `selectedAgentSessionId` switches away from `agentA` (to `Feed` or `agentB`) or when the user exits the mission (but NOT on Activity recreation / configuration changes where `destination.isSameMission(router.state.value.current)` and `selectedAgentSessionId` stay unchanged), immediately call `hostStore.releaseTerminal(agentA)` so `ClientMessage.Detach` is sent and the Ghostty VT instance is closed.
- **Preserve unsent terminal draft across slot switches:** Confirm `HostStore.releaseTerminal(sessionId)` sends `Detach`, removes the `TerminalController`, clears `desiredAttachments` / `terminalControlStates`, and marks `attached = false` while keeping `TerminalSessionState.draftText` intact until the user clears/sends it or exits the app.
- **Split-tab pane switch parity:** Verify `TerminalScreen.kt`'s `switchTo(next)` (`router.replaceTop`) continues releasing the previous pane via `DisposableEffect` and covers it in tests.

### 2.2 Background Control Release (`RunnerApp.kt`, `KeepAliveController.kt`, `Hosts.kt`, `HostStore.kt`, `HostClient.kt`, `TerminalController.kt`)

Distinguish lifecycle transitions strictly:

- **Configuration changes (`activity.isChangingConfigurations == true` — rotation, fold/unfold, dark-mode toggle):** NEVER detach terminals, NEVER close the host socket, and NEVER drop control or drafts.
- **Transient pauses (`onActivityPaused` without `onActivityStopped` — system permission prompts, notification shade, multi-window focus flicker):** NEVER release terminal control (matching iOS ignoring `.inactive` alone).
- **True background (`onActivityStopped` with `startedActivities == 0 && !activity.isChangingConfigurations`):** Release terminal control promptly according to `prefs.keepAliveEnabled`:

| Mode | On true background | On foreground return |
|---|---|---|
| **Keep-alive OFF** (`!prefs.keepAliveEnabled`, default) | Call `Hosts.beginBackgroundSuspend()` synchronously (bounded teardown up to `2_000 ms`, generation-guarded against rapid background → foreground returns). Close the active `HostClient` cleanly (`WebSocket code 1000` + `settleClose`) **without** sending `ClientMessage.Detach`, so `runnerd` immediately releases terminal control (allowing desktop to reclaim PTY geometry) while parking eligible streams in its 60 s `terminalResume` buffer. Clear held-control flags (`heldControl = false`, `priorController = Controller.None`, `lastAttachControl = ControlMode.IfFree`) in `HostStore` while retaining `desiredAttachments`, `lastSeq`, `hasCompleteSnapshot`, and `draftText`. | Reconnect the active host (unless user explicitly disconnected or host is turned off). Restore `desiredAttachments` with `control = ControlMode.IfFree` and `resume = lastSeq` (when `welcome.supportsTerminalResume`), so if desktop took control while Android was backgrounded, Android resumes output smoothly in read-only mode (`Desktop has control` + `Take control`) without stealing control or flashing `Controller.You` / interactive typing before host `Resized` confirms ownership. |
| **Keep-alive ON** (`prefs.keepAliveEnabled == true`) | Keep the encrypted host WebSocket open so `ConnectionForegroundService` continues delivering `needs_you` and mission-finished notifications. Immediately call `HostStore.suspendTerminalsForBackground()`, which sends `ClientMessage.Detach` for every currently attached terminal, clears `heldControl` / sets `lastAttachControl = ControlMode.IfFree`, and records those sessions in `backgroundSuspendedAttachments` (retaining desired viewport, `TerminalController`, and `draftText` while marking `attached = false` and `controller = Controller.None`). | Call `HostStore.resumeBackgroundSuspendedTerminals()`, reattaching each still-mounted visible session with `control = ControlMode.IfFree` (never `ControlMode.Take`) so desktop retains control if it reclaimed the PTY while Android was backgrounded, and Android gets control back automatically if the PTY is free. |

- **Preserve mid-foreground route recovery semantics:** Mid-foreground network drops and Wi-Fi ↔ 5G route upgrades (`handleNetworkTransition`, `probeHigherPriorityRoutes`, auto-reconnect while `appInForeground == true`) MUST continue preserving `ControlMode.Take` when the phone held control before the drop, so active foreground typing never unexpectedly drops into read-only mode.
- **No false `Controller.You` / `interactive` flash on background resume:** On `attach(control = ControlMode.IfFree, resume = lastSeq)` after a background suspend, NEVER synthesize `Controller.You` from stale `priorController` or `heldControl` before a `Resized` push arrives; wait for host `Resized` to report the authoritative controller.
- **Reliable explicit `HostClient.disconnect(detaching)` flush:** Add a bounded (~`250 ms`) detach-flush path for explicit stops (for example user Disconnect, route turned off, or host switch while terminals are attached) that flushes queued `ClientMessage.Detach` frames before closing the socket, while keeping background clean-close (`cleanClose = true`, `detaching = emptyList()`) free of `Detach` frames so `terminalResume` works on Keep-alive OFF.
- **Rapid background ↔ foreground race guard:** Guard `beginBackgroundSuspend()` with a monotonic generation counter incremented on every foreground entry (`onForegroundChanged(true)`) so an in-flight background close cannot cancel or disconnect a freshly resumed foreground connection.

---

## Track 3: English (`en`) and Simplified Chinese (`zh-Hans`) Localization + In-App Language Picker

Matches [runner-ios#15](https://github.com/yicheng47/runner-ios/pull/15), [#18](https://github.com/yicheng47/runner-ios/pull/18), and [#20](https://github.com/yicheng47/runner-ios/pull/20) using native Android resources and live in-process Compose/Context locale propagation.

### 3.1 Language Scope, Persistence, and Resolution

- **Supported languages:** Strictly **English (`en`)** (default and fallback) and **Simplified Chinese (`zh-Hans` / Android resource qualifier `zh-rCN`)**. Exclude Traditional Chinese (`zh-Hant`, `zh-TW`, `zh-HK`) and all other languages from both the APK resources and language choices; unsupported system locales MUST fall back to English.
- **Preferences (`PreferencesStore.kt`):** Add backward-compatible `AppLanguage` enum (`System` → `"system"`, `English` → `"en"`, `SimplifiedChinese` → `"zh-Hans"`, default `AppLanguage.System`) persisted locally in `preferences.json` (`appLanguage`). Never sync language preferences to remote hosts.
- **Android manifest & Gradle packaging (`AndroidManifest.xml`, `app/build.gradle.kts`, `res/xml/locales_config.xml`):**
  - Add `app/src/main/res/xml/locales_config.xml` declaring `<locale android:name="en" />` and `<locale android:name="zh-Hans" />`, wired via `android:localeConfig="@xml/locales_config"` on `<application>` so Android 13+ system Settings → Apps → Runner → Language exposes only English and Simplified Chinese.
  - Configure `androidResources { localeFilters += listOf("en", "zh-rCN") }` in `app/build.gradle.kts` so third-party library locales and `zh-rTW` / `zh-rHK` are stripped from the built APK.
  - Add `locale|layoutDirection` to `MainActivity`'s `android:configChanges` so changing system/per-app language never tears down active connections, terminals, or compose drafts.
- **Pure `AppLocale` resolver (`models/AppLocale.kt` or `ui/i18n/AppLocale.kt`):**
  - Resolve `AppLanguage.System` against Android's active `LocaleList` (honoring Android 13+ per-app `LocaleManager` locale when set, or system locale on Android 12+): match Simplified Chinese ONLY when language is `zh` and (`script == "Hans"` OR (`script.isEmpty()` and country in `setOf("CN", "SG")` or bare `"zh"` without `Hant`/`TW`/`HK`/`MO`)); explicitly fall back to `en` for `zh-Hant`, `zh-TW`, `zh-HK`, `zh-MO`, and all non-`zh` locales.
  - Provide `localizedContext(base: Context, language: AppLanguage): Context` using `Configuration(base.resources.configuration)` with `LocaleList(resolvedLocale)` + `base.createConfigurationContext(config)`.
  - Provide `CompositionLocalProvider(LocalContext provides localizedContext, LocalConfiguration provides localizedConfig, LocalAppLocale provides resolvedLocale)` at the Compose root in `MainActivity.kt` so switching language updates every screen, sheet, dialog, top bar, and dropdown **immediately in-process without restarting the Activity or dropping live sessions**.
  - Update Android services/notifications (`KeepAlivePolicy`, `ConnectionForegroundService`, `NotificationChannels`, `LocalNotificationEngine`, `NotificationDispatcher`) to resolve strings through `AppLocale.localizedContext(appContext, preferencesStore.current.appLanguage)` whenever `appLanguage` or notification content updates.

### 3.2 Settings → Language UI (`SettingsIndexScreen.kt`, `LanguageSettingsScreen.kt`, `AppRouter.kt`, `RunnerIcons.kt`)

- **Settings Index (`SettingsIndexScreen.kt`):** Add a **Language** (`语言`) row with a new Lucide `RunnerIcons.Globe` icon inside the primary card immediately below **Terminal** (`Computers → Appearance → Terminal → Language → Background & Alerts`).
  - Subtitle when `AppLanguage.System`: `System · English` / `System · 简体中文` (in Chinese: `跟随系统 · English` / `跟随系统 · 简体中文`).
  - Subtitle when explicit: `English` or `简体中文`.
- **Language screen (`Destination.SettingsLanguage`, `LanguageSettingsScreen.kt`):** Pushed screen with `RunnerTopBar(title = stringResource(R.string.settings_language_title))`, reusing the existing checkmark card pattern (`APP LANGUAGE` / `应用语言` section label):
  - **System** (`跟随系统`) — subtitle `Follows device · <resolved>` (`跟随设备 · <resolved>`), where `<resolved>` is always the resolved system/per-app language (`English` or `简体中文`, falling back to `English` for `zh-Hant` / unsupported locales).
  - **English** — subtitle `English` (`英语`).
  - **简体中文** — subtitle `Simplified Chinese` (`简体中文`).
  - Trailing accent checkmark on the active row (`semantics { selected = isSelected }`), plus a concise muted footer explaining that Runner's interface updates immediately while system permission dialogs follow Android's app/device language settings.

### 3.3 Translation Source, Shared Glossary, and Boundaries

Source Simplified Chinese wording from Runner desktop's `crates/runner-app/i18n/en.toml` and `zh-hans.toml` (and `runner-ios`'s `Localizable.xcstrings`), using "tap" ("轻点" / "点击" per desktop/iOS phrasing) for phone actions and "click" for computer actions. The app MUST build standalone from this repository alone.

| Context | English | 简体中文 |
| --- | --- | --- |
| Runner vocabulary | Crew / Role / Lead / Mission | 小队 / 角色 / 队长 / 任务 |
| Workspace | Session / Chat / Tab / Pane / Terminal | 会话 / 对话 / 标签页 / 窗格 / 终端 |
| View switcher | Views / Projects / Active / Crews / Roles | 视图 / 项目 / 活动 / 小队 / 角色 |
| Sessions | Pinned / Pin / Unpin / Archive | 置顶 / 置顶 / 取消置顶 / 归档 |
| Computers | Computers / Pair / Pairing link / Relay PIN | 电脑 / 配对 / 配对链接 / 中继 PIN |
| Connections | LAN / Direct / Relay / Runner relay | 局域网 / 直连 / 中继 / Runner 中继 |
| Terminal control | Read-only / Take control | 只读 / 获取控制权 |
| Mission | Feed / Goal / Needs your input | 动态 / 目标 / 需要你输入 |
| Question actions | Dismiss / Reopen / View new question | 忽略 / 重新打开 / 查看新问题 |
| Question history | Answered / Dismissed by you / Withdrawn / Replaced | 已回答 / 你已忽略 / 已撤回 / 已替换 |
| Terminal input modes | Live / Draft | 实时 / 草稿 |
| Pending bar | N pending / Earlier page / Review / Hide / Jump | N 个待处理 / 更早的消息 / 查看 / 收起 / 跳转 |

- **Disambiguate homographs with separate string keys:** Question `Dismiss` (`忽略`) vs dialog/banner `Dismiss` (`关闭`); sidebar `Pin` (`置顶`) vs pairing `PIN`; `Direct` network route (`直连`) vs direct chat; `Active` view (`活动`) vs active route; workspace `Tab` (`标签页`) vs keyboard `Tab`.
- **Complete coverage:** Translate all app-owned strings across First Launch, Hub sign-in, QR scanner / pairing / PIN, Computers & Route Detail, Sessions (`Projects`, `Active`, `Crews`, `Roles`, Search, `+ New` sheets, Host Switcher), Mission Feed (including all Track 1 copy), Terminal (`TerminalScreen`, `InputChrome`, `TerminalView` content descriptions & selection actions), Settings (Account, Appearance, Terminal, Language, Background & Alerts, Privacy, About / Updater / Nightly, Help & Feedback), and Android notifications / foreground service status text.
- **Launch screen:** Keep `LaunchCoverView` branded artwork unchanged in both languages (matching iOS).
- **Non-translatable boundaries:**
  - Preserve user and agent content verbatim: computer names, project/session/mission titles, handles (`@lead` keeps `@lead` even beside `队长`), prompts, goals, choices, notes, reasons, Markdown, code, paths, links, terminal bytes, drafts, and copied text.
  - Keep brand/runtime/model/theme/font names (`Runner`, `Runner Hub`, `Tailscale`, `JetBrains Mono`, `Claude Code`, `Codex`, etc.), versions, license texts, persisted wire/enum values (`live`, `draft`, `auto`, `carbon`, etc.), and Companion v1 messages unchanged.
  - Translate app-authored errors and validation messages, while preserving raw companion host / server error messages, protocol diagnostics, and unknown signal names verbatim. Never depend on localized strings for control logic (for example checking host error text before offering force deletion, or internal sender detection `"human"` / `"you"` — localize `"you"` to `"你"` only at display time!).
- **Plurals, argument ordering, and localized time/dates:**
  - Use Android `plurals` (`<plurals>`) and positional format specifiers (`%1$s`, `%2$d`) for complete sentences; never concatenate English sentence fragments.
  - Format Mission Feed timestamps with `AppLocale` using strict ISO 8601 parsing (accepting fractional seconds and explicit offsets, omitting time on malformed timestamps), honoring the device time zone and 12h/24h preference (`DateFormat.is24HourFormat`).
  - Localize relative offline ages (`just now`, `5 min ago`, hours, days, and compact variants) and paired dates via `AppLocale`, keeping stored ISO timestamps and wire dates untouched.

---

## Track 4: Terminal Outer Viewport Vertical Insets and Defensive Metric Guards

Matches [runner-ios#19](https://github.com/yicheng47/runner-ios/pull/19) plus defensive zero-cell metric guards in `TerminalView.kt`.

- **Insets (`TerminalView.kt`):** Keep `horizontalInset = 8 * density` (`8 dp` left and right) and add `verticalInset = 4 * density` (`4 dp` top and bottom) so terminal glyphs never touch the top header divider or bottom input chrome.
- **Grid calculation and metric guards:**
  - Extract a pure, JVM-testable `TerminalViewportLayout` helper for grid sizing, render origin/scale, and touch-to-cell mapping.
  - Guard `cellWidth > 0f && cellWidth.isFinite() && cellHeight > 0f && cellHeight.isFinite()` before dividing in both `viewport()` and `onDraw()`.
  - Compute desired rows from `(height - verticalInset * 2) / cellHeight` and cols from `(width - horizontalInset * 2) / cellWidth` (skipping update when inset width or inset height `<= 0`).
- **Fitted centering vs. wider passive desktop grids:**
  - Compute `scale = min(1f, min(insetWidth / (cols * cellWidth), insetHeight / (rowCount * cellHeight)))`.
  - When the rendered grid fits horizontally (`cols * cellWidth * scale <= insetWidth`), center leftover horizontal slack evenly (`originX = horizontalInset + (insetWidth - renderedWidth) / 2f`); when a passive desktop grid is wider, keep it anchored at `originX = horizontalInset` (never shifting negative).
  - Anchor vertical rendering at `originY = verticalInset`.
- **Exact touch hit-testing:** Subtract `originX` and `originY` in `MotionEvent.col()` and `MotionEvent.row()` so OSC 8 / plain URL taps, mouse clicks, and long-press word selection stay cell-exact across fitted and passive grids.

---

## Verification Matrix

### Automated Checks (`make verify` + `scripts/verify-16k-apk.sh`)

| Area | Required pure-JVM tests |
| --- | --- |
| **Track 1 — Protocol** | Byte-identical compatibility with all existing fixtures in `CompanionProtocolTest.kt`, plus round-trip and decode tests for `FeedPage.goal`, `FeedContent.Answer.note`, `FeedContent.Ask.{replaces,reason,outcome}`, `QuestionOutcome` (all 4 variants + `.Unknown`), `FeedContent.QuestionUpdate` (`dismissed` / `reopened` / `withdrawn` + unrecognized status), and `dismissQuestion` / `reopenQuestion` requests + `Welcome` feature helpers. |
| **Track 1 — Projection & folding** | `MissionProjectionTest.kt` + `HostStore` tests: `FeedPage.goal` placement beneath `mission_start` (plus `<= v0.22.2` legacy `mission_goal` fallback and `loadOlderFeed` non-clobbering), retirement of `human_said`/`ask_lead`, `from == "human"` answer validation, `choice — note` display vs raw `choice` matching, rejected signals staying plain `SignalRow`s, chronological folding across initial load / live `FeedAppended` / `loadOlderFeed` (no duplicate `AnswerRow` once `Ask` loads; partial-page `Dismissed` / `Withdrawn` rows without duplication; silent `Reopened`; `Replaced` jump target lookup), `pendingAsks` never including dismissed/withdrawn/replaced/answered asks, off-page `mission.asks` ordering, per-question mutation isolation, and `RunnerColors.warnText` contrast `>= 4.6:1` on Runner Dark and Runner Light. |
| **Track 2 — Control release** | `ConnectionAndStoresTest.kt` + `KeepAliveAndNotificationsTest.kt` + `ReviewRegressionTest.kt`: mission slot switch (`Agent A → Feed` and `Agent A → Agent B`) releases `Agent A` immediately while retaining draft; Keep-alive OFF background triggers clean close without `Detach`, clears `heldControl` / `priorController`, preserves `lastSeq` + `desiredAttachments`, and foreground return reattaches with `ControlMode.IfFree` without flashing `Controller.You`; Keep-alive ON background keeps host socket open for notifications while detaching attached terminals, and foreground return reattaches with `ControlMode.IfFree`; mid-foreground route drops/upgrades still preserve `ControlMode.Take`; rapid background → foreground race cancels stale suspend cleanly; explicit disconnect flushes queued `Detach` frames within budget; configuration change does not detach or close. |
| **Track 3 — Localization** | `AppLocaleTest.kt` + `LocalizationResourceParityTest.kt` + `ThemeAndPreferencesTest.kt`: `AppLanguage` persistence and backward-compatible `preferences.json` decode; locale resolution (`System` with `en`, `zh-CN`, `zh-Hans`, `zh-SG` → `zh-Hans`; `zh-Hant`, `zh-TW`, `zh-HK`, `fr`, `ja` → `en`); XML parity test parsing `res/values/strings.xml` and `res/values-zh-rCN/strings.xml` asserting 100% key parity, matching format specifiers/positions, matching plural quantities, non-blank translations, and valid `res/xml/locales_config.xml`; localized timestamp parsing (UTC day rollover, fractional seconds, offsets, malformed fallback, 12h/24h) and localized offline age thresholds in both EN and ZH; host-error logic independent of display language. |
| **Track 4 — Viewport layout** | `TerminalViewportLayoutTest.kt`: `8 dp` H / `4 dp` V inset grid sizing, fitted horizontal centering vs wider passive leading anchor, cell hit-test round-trips with `originX` / `originY`, and zero/NaN/negative cell-metric safety. |
| **Build, lint & 16 KB check** | `make verify` (assembleDebug, testDebugUnitTest, lintDebug) passes with zero errors, and `bash scripts/verify-16k-apk.sh app/build/outputs/apk/debug/app-debug.apk` passes. Also verify built APK resource configs contain only `en` and `zh-rCN` locales. |

### Live Emulator QA (`make emu`, recorded in `docs/tests/runs/27-ios-parity-catchup-emu.md`)

Use `runner_phone` (API 37) against a live dev `runnerd` (`>= v0.22.3`) following [docs/tests/README.md](../tests/README.md), checking Runner Dark and Runner Light at both `412 dp` and `360 dp` (plus largest UI text size `20 sp` + elevated system font scale):

1. **Track 1 (Mission feed & questions):**
   - Start a mission with a non-blank goal; confirm the Goal block renders beneath `Mission started` without a `mission_goal` signal.
   - Answer a question via CLI/desktop with `--note`; verify in-place folding into one compact `Answered` row showing `choice — note` with no duplicate answer bubble.
   - Dismiss a pending ask via the inline header `× Dismiss` pill; verify immediate collapse to `Dismissed by you` and cleared header hand badge, then tap `Reopen` and answer it.
   - Trigger host `--withdraw` and `--replaces`; verify `Withdrawn`, `Replaced`, and `View new question` scrolling to the replacement ask.
   - Create 2+ pending asks (choice + free-text), scroll away to bury them, verify the 2-line sticky bar (`< 1/2 >`, `↑/↓ Jump`), single-line sticky bar for 1 buried ask, nav `[hand 2]` badge + Mission Switcher `Feed` row count while viewing an agent terminal, and off-page `Earlier page` inline `Review` / `Hide` / `↑ Load older` / `× Dismiss`.
   - Verify Dark and Runner Light contrast and wrapping at `360 dp` and `412 dp` with `20 sp` UI text.
2. **Track 2 (Control release on background & mission switch):**
   - Switch `Agent A → Agent B → Feed` inside a live mission and confirm desktop sees `Agent A` detached immediately on switch rather than remaining controlled.
   - **Keep-alive OFF:** Open a controlled chat terminal, press Home (background), verify desktop immediately shows Android left and reclaims desktop PTY size, then return to Runner within 60 s and verify output resumes cleanly in read-only mode (`Desktop has control` + `Take control`) without stealing control or shrinking desktop's PTY; test rapid Home/reopen recovery.
   - **Keep-alive ON:** Enable Keep-alive, open a controlled chat terminal, press Home, verify the foreground service notification stays active AND desktop sees Android detach and can reclaim PTY size; trigger a `needs_you` alert while backgrounded and verify the local notification arrives; return to Runner and verify read-only reattach (`ControlMode.IfFree`) with working `Take control`.
   - Verify orientation rotation does NOT drop control or disconnect.
3. **Track 3 (EN / ZH localization & Language picker):**
   - Switch live `System → 简体中文 → English → System` in `Settings → Language` without restarting; confirm instant updates across Settings, Sessions, Mission Feed (including Track 1 question chips/actions), Terminal chrome, Create sheets, Computers, and foreground service / local notifications, with zero dropped connections, clipped controls, raw keys, or unintended English leaks.
   - Verify `简体中文` persists across force-stop and relaunch; verify mixed-language prompts, handles, exact choice payloads, and terminal output remain untouched; verify `zh-Hant` / unsupported system language falls back cleanly to English.
4. **Track 4 (Terminal viewport insets):**
   - Confirm top/bottom `4 dp` and left/right `8 dp` breathing room on a live terminal, accurate URL tap hit-testing, and accurate long-press word selection in both fitted mobile and wider passive desktop grids.
