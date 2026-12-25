# #32: Smooth Computer Switching Parity

Implement [issue #32](https://github.com/yicheng47/runner-android/issues/32) per `docs/features/32-smooth-host-switching.md`.

## 1. Starting point

- **Issue / PR / Branch:** `#32` / draft PR [#34](https://github.com/yicheng47/runner-android/pull/34) / `fix/32-smooth-host-switching` rebased locally onto `origin/main` @ `2898a57` (resolving `docs/features/README.md` against merged PR #33).
- **Worktree:** `.worktrees/fix-32-smooth-host-switching` (keep root `main` untouched).
- **Authorized crew:** `neon trio` (`coder`, `reviewer`, `qa`).
- **Docs & hygiene:** Keep `docs/features/32-smooth-host-switching.md`, this brief, and `docs/tests/runs/32-smooth-host-switching-emu.md` together on this branch. Keep code, docs, tests, PR body, and QA records free of private repo names/links, absolute home-directory paths, hosted service internals, personal handles, live codes, and credentials.

## 2. Outcome

Deliver all five sections of `docs/features/32-smooth-host-switching.md` without regressing PR #30 terminal control release (`Keep-alive OFF` clean close / `Keep-alive ON` detach), `#11` LAN RTT accuracy, `#13` offline backoff stability, or EN/zh-Hans i18n parity:

1. **Immediate handoff & non-blocking switch (`Hosts.kt`, `LocalComputerStore.kt`, `HostClient.kt`):**
   - Flip active host selection immediately on tap (`Connecting` on next frame, never flashing `"<Old host> is offline"` or an `Offline` pill during teardown); guard rapid A → B → C switches with generations.
   - Persist `selectedFingerprint` asynchronously off the dial critical path (update `_directory.value` immediately and serialize disk flushes of the latest snapshot under lock so a delayed write never clobbers newer `upsertPaired` / `setRoutePolicy` / `remove` mutations).
   - On interactive switch (`settleClose = false`), flush `Detach` within `detachFlushTimeoutMs` (`250 ms`) only when terminals are attached/pending-detach and skip the `250 ms` WebSocket close-settle wait; keep `settleClose = true` for background suspend, explicit disconnect, and forget-computer.
2. **Clean loading transition (`HostStore.kt`, `Hosts.kt`, `SessionsScreen.kt`):**
   - Retire outgoing cached `overview`/`catalog`/`feeds` on host switch. Replace the one-shot `initialOpenAttempted` latch so explicit opens/switches/retries show the pulsing skeleton cleanly (including repeat switches and retries after prior failure/cancellation), while keeping background `autoReconnectLocked` on an already-failed offline host non-skeleton (`failedFirstDialEndsLoadingDuringBackoffAndAutomaticRetry`).
   - Reserve `"Reconnecting…"` for already-loaded views (`overview != null` on Projects/Active; `catalog != null` on Crews/Roles).
3. **Smooth, stable `HostSwitcherSheet` (`HostSwitcherSheet.kt`, `SessionsScreen.kt`, `Hosts.kt`):**
   - Keep Material 3 `ModalBottomSheet` visuals; animate dismissal via `sheetState.hide()` before unmounting while firing `requestOpenHost(fp)` immediately on tap (guard double taps).
   - Keep paired rows in a single deterministic stable order (active highlighted in place—never hoisted to index 0 or split by `online` state) so rows never jump during standby probes or mid-dismiss; retain verified direct reachability when leaving a direct host; cancel/ignore redundant standby probes for the newly selected host.
4. **Fast RTT, lazy catalog & direct head-start (`RunnerApp.kt`, `HostClient.kt`, `SessionsScreen.kt`, `CreateSheets.kt`, `HostStore.kt`):**
   - Run `refreshOverview()` and initial `ping()` concurrently on connect without blocking behind `refreshCatalog()` or `delay(500L)` (preserve wire-send monotonic RTT and LAN `> 100 ms` 1 s re-ping).
   - Guard `HostStore.refreshCatalog()` with `boundClient === client` and fetch `catalog` lazily on Crews/Roles (including host switch while already on Crews/Roles), view-menu open, and all Create sheets (`NewChat`, `NewMission`, `NewTerminal`, `NewProject`).
   - Give direct routes a `~500 ms` head-start over Relay only when direct routes precede Relay in ordered priority (start Relay immediately if direct routes fail earlier or if the user pinned Relay ahead of direct routes), with fast direct connect budgets (`~2 s` LAN, `~3 s` Tailscale, `10 s` Relay).
5. **Per-host Sessions UI state reset (`SessionsScreen.kt`, `AppRouter.kt`):**
   - Reset `LazyColumn` scroll state per `activeComputer?.fingerprint` and clear `searchActive` / `searchQuery` / `teamFilterQuery` on host switch.

## 3. Read first

1. `AGENTS.md`, `docs/features/32-smooth-host-switching.md`, `docs/tests/README.md`.
2. `app/src/main/java/com/wycstudios/runner/android/stores/Hosts.kt` and `HostStore.kt`.
3. `app/src/main/java/com/wycstudios/runner/android/services/keystore/LocalComputerStore.kt`.
4. `app/src/main/java/com/wycstudios/runner/android/services/connection/HostClient.kt` and `Routes.kt`.
5. `app/src/main/java/com/wycstudios/runner/android/RunnerApp.kt`.
6. `app/src/main/java/com/wycstudios/runner/android/ui/sessions/HostSwitcherSheet.kt`, `SessionsScreen.kt`, `CreateSheets.kt`, and `app/src/main/java/com/wycstudios/runner/android/ui/navigation/AppRouter.kt`.
7. `app/src/test/java/com/wycstudios/runner/android/stores/ConnectionAndStoresTest.kt`, `ReviewRegressionTest.kt`, and `KeepAliveAndNotificationsTest.kt`.

## 4. Checks

1. **Automated (`coder`):** Cover every row of the Verification Matrix in `docs/features/32-smooth-host-switching.md` with focused JVM tests, run `make verify` and `git diff --check` with zero errors.
2. **Review (`reviewer`):** Audit concurrency/generation safety, PR #30 control-release invariants, `#11`/`#13` regressions, Compose sheet lifecycle & per-host state reset, localization parity, and public-repo hygiene; name exact live checks for `qa`.
3. **Live emulator QA (`qa` — after clean review, on `runner_phone` API 37):**
   - Launch `runner_phone` via the [disposable macOS app bundle setup](../../tests/README.md#built-in-computer-use-on-macos) and install the reviewed Debug APK with `make emu DEVICE=<emulator-serial>` (verify APK SHA-256).
   - Ask the operator via `runner ask` to provide the shared dev Runner under `script/qa-lock` (and a second paired test host for multi-host switching) per [Shared dev Runner](../../tests/README.md#shared-dev-runner); wait for confirmation before touching dev Runner.
   - Verify 2+ paired hosts in Runner Dark and Runner Light: smooth sheet hide animation, stable non-jumping row order (probes + mid-dismiss), immediate pill + skeleton with zero `"<Old host> is offline"` flash or `"Reconnecting…"` banner jump on repeat switches, fast RTT readout, scroll/search/filter reset, lazy Crews/Roles & Create sheet catalog load, and intact terminal open / background control release.
   - Clean up QA sessions/pairings, stop the QA emulator, unregister its `.app` bundle, and record results in `docs/tests/runs/32-smooth-host-switching-emu.md` (screenshots under `/tmp/runner-android-qa-32/`).

## 5. Handoffs & Authorization

- **Crew:** `neon trio` (`coder` → `reviewer` → `qa` via Runner messages with exact commit/patch and APK SHA-256).
- **Authorization:** Default `AGENTS.md#crew-missions` rules apply—work in `.worktrees/fix-32-smooth-host-switching` on `fix/32-smooth-host-switching`, commit (folding brief-only edits cleanly), then **ask via `runner ask` before running `git push --force-with-lease`** to `origin/fix/32-smooth-host-switching` (needed due to the local rebase onto `origin/main` @ `2898a57`, unless already confirmed by the operator), update PR [#34](https://github.com/yicheng47/runner-android/pull/34) with `Fixes #32` and validation evidence, mark PR #34 ready (`gh pr ready 34`), drive CI green, and stop for maintainer review and merge. Do not merge, tag, cut a release, or run `make device`.
