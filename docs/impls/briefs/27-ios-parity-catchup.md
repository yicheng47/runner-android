# Brief: #27 — iOS Parity Catch-Up (Mission Questions, Control Release, EN/ZH i18n, Viewport Insets)

## 1. Starting point

- **Issue & PR:** [#27](https://github.com/yicheng47/runner-android/issues/27), Draft PR [#30](https://github.com/yicheng47/runner-android/pull/30)
- **Branch & Base:** `feat/27-ios-parity-catchup` (spec commit `c857188`, based on `origin/main` `9522f54`)
- **Worktree:** `.worktrees/feat-27-ios-parity-catchup` (root checkout stays on `main`)
- **Shared environment:** Sibling desktop Runner missions may contend on the shared desktop `qa-lock` and dev Runner. Never launch or touch dev Runner directly; ask the mission operator first.
- **Public repo hygiene:** Keep the brief, code, tests, PR body, and QA run record free of private repo names, absolute home-directory paths, hosted service internals, personal handles, live codes, and credentials. Keep Markdown prose one paragraph per line.

## 2. Outcome

Drive PR #30 to full behavioral parity with Runner for iPhone `ios/0.1.0-14` (`e06bb98`) and Runner desktop `v0.22.3` across all four tracks in [`docs/features/27-ios-parity-catchup.md`](../../features/27-ios-parity-catchup.md):

1. **Phase 1 — Track 2 (Control release) + Track 4 (Viewport insets & metric guards):**
   - Immediately detach hidden mission agent terminals on `Agent A → Agent B` or `Agent A → Feed` switches while preserving unsent drafts and configuration-change continuity.
   - On true background (`startedActivities == 0 && !isChangingConfigurations`): Keep-alive OFF closes the host WebSocket cleanly without `Detach` (preserving desktop 60 s `terminalResume`) and clears held-control flags so foreground return reattaches with `ControlMode.IfFree` without flashing `Controller.You`; Keep-alive ON keeps the socket alive for notifications while detaching attached terminals and reattaching with `ControlMode.IfFree` on return. Preserve `ControlMode.Take` on mid-foreground route drops/upgrades, guard background ↔ foreground races with a monotonic generation counter, and flush queued `Detach` frames on explicit disconnect.
   - Add `4 dp` top/bottom vertical insets alongside `8 dp` horizontal margins in `TerminalView`, extracted into pure-JVM `TerminalViewportLayout` with fitted horizontal centering vs leading-anchored wider passive grids, exact touch hit-testing, and positive-finite cell-metric guards.
2. **Phase 2 — Track 1 (#27 Mission feed goal, answer notes, and question lifecycle):**
   - Add Companion v1 wire types (`FeedPage.goal`, `FeedContent.Answer.note`, `FeedContent.Ask.{replaces,reason,outcome}`, `QuestionOutcome` + `Unknown`, `FeedContent.QuestionUpdate` + `QuestionUpdateStatus`, `dismissQuestion`/`reopenQuestion` + `Welcome` helpers), keeping existing golden fixtures byte-identical.
   - Implement chronological lifecycle folding, `FeedPage.goal` beneath `mission_start` (with `<= v0.22.2` fallback and `loadOlderFeed` non-clobbering), `from == "human"` answer validation + `choice — note` display, per-question mutation serialization, `RunnerColors.warnText` (`>= 4.6:1`), inline `PendingAskRow` with Option A header `× Dismiss`, compact `ResolvedAskRow` (`Answered`, `Dismissed by you` + `Reopen`, `Withdrawn`, `Replaced` + `View new question`), top sticky pending bar (1-line / 2-line / off-page `Earlier page` inline `Review`), and header/switcher pending indicators.
3. **Phase 3 — Track 3 (EN / `zh-Hans` localization + `Settings → Language`):**
   - Localize all app-owned UI, stores, timestamps, relative offline ages, and Android notifications into strictly `en` and `zh-Hans` (`values-zh-rCN`), with `locales_config.xml`, `localeFilters`, `locale|layoutDirection` in `MainActivity` `configChanges`, persisted `AppLanguage`, live in-process `AppLocale`/Compose propagation without Activity restart or session drop, and `Settings → Language` (`System`, `English`, `简体中文`) with strict English fallback for `zh-Hant` and unsupported locales.
   - Follow the spec glossary, homograph disambiguation, and non-translatable boundaries; keep host-error and protocol logic independent of display language.
4. **Phase 4 — Verification, live QA, and PR readiness:**
   - Pass `make verify`, `scripts/verify-16k-apk.sh`, APK locale check (`en` + `zh-rCN` only), clean code review, and full live emulator QA recorded in `docs/tests/runs/27-ios-parity-catchup-emu.md`.

### Exclusions

Per `docs/features/27-ios-parity-catchup.md`: no desktop/`runnerd` changes, no M5 unfolded two-pane layouts, no unshipped backlog items, and no physical-device installs.

## 3. Read first

- `docs/features/27-ios-parity-catchup.md` — authoritative spec, wire examples, glossary, and verification matrix.
- `AGENTS.md` and `docs/tests/README.md` — repo rules, macOS emulator bundle setup, and shared dev Runner lock rules.
- **Track 2 & 4:** `RunnerApp.kt`, `KeepAliveController.kt`, `Hosts.kt`, `HostStore.kt`, `HostClient.kt`, `TerminalController.kt`, `TerminalView.kt`, `TerminalScreen.kt`.
- **Track 1:** `models/companion/Messages.kt`, `Actions.kt`, `MissionProjection.kt`, `MissionScreen.kt`, `RunnerPalette.kt`.
- **Track 3:** `MainActivity.kt`, `PreferencesStore.kt`, `SettingsIndexScreen.kt`, `AppRouter.kt`, `RunnerIcons.kt`, `KeepAlivePolicy.kt`, `ConnectionForegroundService.kt`, `LocalNotificationEngine.kt`, `NotificationDispatcher.kt`, `app/build.gradle.kts`, `AndroidManifest.xml`.
- Sibling `runner` (`crates/runner-app/i18n/{en,zh-hans}.toml`, `crates/runner-core/src/companion/`) and `runner-ios` (`Localizable.xcstrings`) checkouts may be consulted for terminology parity only; the app must build standalone.

## 4. Checks

1. **Automated (`coder`):** Implement every JVM test suite in the spec's verification matrix. Run `make verify`, `bash scripts/verify-16k-apk.sh app/build/outputs/apk/debug/app-debug.apk`, and confirm the built APK exposes only `en` and `zh-rCN` locales.
2. **Code review (`reviewer`):** Review frozen local commits phase by phase (Phase 1 → Phase 2 → Phase 3 + delta fixes) before live QA. Verify protocol fidelity, golden fixture immutability, lifecycle/race guards, `360 dp`/`412 dp` + `20 sp` layout and `warnText` contrast, EN/ZH completeness/parity/non-translatable boundaries, and test quality. Name the exact live QA matrix with `NO REMAINING MUST-FIX ISSUES`.
3. **Live QA (`qa` — one integrated pass after all 3 phases clear review):**
   - Boot `runner_phone` (API 37) via the [emulator app bundle setup](../../tests/README.md#built-in-computer-use-on-macos) and install the reviewed Debug APK with `make emu DEVICE=<emulator-serial>` (verifying APK SHA-256).
   - Ask the operator to acquire `script/qa-lock` and provide a `>= v0.22.3` dev Runner per [Shared dev Runner](../../tests/README.md#shared-dev-runner); wait for confirmation before connecting.
   - Run all four tracks in the spec's Live Emulator QA list across Runner Dark and Runner Light at `412 dp` and `360 dp` (plus `20 sp` text / elevated font scale).
   - Record public-safe evidence in `docs/tests/runs/27-ios-parity-catchup-emu.md` and keep screenshots in `/tmp/runner-android-qa-27/`. Clean up QA objects and notify the operator to release `qa-lock`.

## 5. Handoffs & Authorization

- **Crew:** `neon trio` (`coder`, `reviewer`, `qa`). Use local unpushed commits on `feat/27-ios-parity-catchup` as frozen snapshots: `coder` commits Phase 1 and hands its SHA to `reviewer` while starting Phase 2, repeats for Phase 2 and Phase 3 (fixing findings first), then hands the reviewed commit SHA and Debug APK SHA-256 to `qa` for one integrated live pass.
- **Authorization:** Authorized per `AGENTS.md#crew-missions` for implementation, automated checks, code review, live emulator QA, clean commit history on `feat/27-ios-parity-catchup` (folding the initial brief-only commit cleanly before push), pushing to `origin/feat/27-ios-parity-catchup`, updating PR #30's body with completed checklist and QA summary, marking PR #30 ready for review (`gh pr ready 30`), and driving CI green. **Stop after PR #30 is ready with green CI.** Do not merge, tag, release, run `make device`, or delete worktrees/branches.
