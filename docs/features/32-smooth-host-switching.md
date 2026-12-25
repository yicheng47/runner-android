# Spec: Smooth Computer Switching Parity (#32)

- **Tracking issue:** [yicheng47/runner-android#32](https://github.com/yicheng47/runner-android/issues/32)
- **Branch:** `fix/32-smooth-host-switching`
- **Status:** Draft spec ready for implementation on this branch.

## Goal

Make switching between paired computers on Runner Android feel immediate, calm, and consistent with Runner's iOS companion—eliminating the false `"<Old host> is offline"` flash, `"Reconnecting…"` banner layout jumps, serialized disk `fsync()` and `250 ms` close-settle stalls, abrupt switcher dismissal, jumping host rows, slow post-connect RTT updates, and leaked per-host UI state—while preserving all existing security, background keep-alive, and terminal control-release guarantees landed through PR #33 (`2898a57`).

## 1. Immediate Visual Handoff and Non-Blocking Switch Pipeline (`stores/Hosts.kt`, `services/keystore/LocalComputerStore.kt`, `services/connection/HostClient.kt`)

### Current bottlenecks

- `Hosts.requestOpenHost(fp)` does not flip `_openSessionsHost` until the intent finishes `policyWriteChannel` → `intentChannel` → `reconcileMutex` → `localStore.selectComputer(fp)` (blocking `paired-computers.json` write + `fos.fd.sync()`) → `closeActiveClientLocked(detachTerminals = switchingHost)` (blocking up to `250 ms` `closeSettleTimeoutMs` plus actor `job.join()`).
- Inside `closeActiveClientLocked()`, `_activeConnection` resets to `(null, Disconnected)` while `_openSessionsHost` still points to the outgoing computer, causing `SessionsScreen` to briefly show `"<Old host> is offline"` and an `Offline` pill before the newly selected computer appears.

### Target behavior

1. **Immediate selection update on tap:** When `requestOpenHost(fingerprint)` targets a paired computer (different from the currently open computer), update the active selection immediately so the UI switches to the target computer in `Connecting` state on the next frame (or its immediate terminal state if `isTurnedOff` / no enabled routes), never displaying `"<Old host> is offline"` or the old computer's `Offline` pill during teardown. Handle rapid A → B → C switches cleanly using generation tracking so stale dials or late teardowns from A/B never overwrite C's `_openSessionsHost` or `_activeConnection`.
2. **Asynchronous selection persistence:** Persist `selectedFingerprint` in `LocalComputerStore` off the dial critical path (update in-memory `_directory.value` immediately and flush the latest `_directory.value` atomically to disk asynchronously under serialized ordering/locking, without blocking the new host's WebSocket dial behind `fos.fd.sync()`). A deferred selection flush must never overwrite a newer synchronous `upsertPaired`, `setRoutePolicy`, or `remove` write on disk. Preserve atomic durability and existing error/quarantine guarantees for pairing, key-store, and route-policy mutations.
3. **Non-blocking outgoing host retirement on interactive host switch:**
   - Preserve the single-active-host invariant (at most one active open session host) and PR #30's terminal control-release guarantee: if the outgoing host actually has attached or pending-detach terminal sessions (`attachedTerminalIds().isNotEmpty()` or pending detach RPCs), flush those `Detach` requests within `detachFlushTimeoutMs` (`250 ms`) before closing its socket.
   - When switching hosts interactively (`cleanClose = false`, unlike background suspend with Keep-alive OFF where `cleanClose = true` preserves `LingerStore`), do **not** stall the incoming host's dial on a `250 ms` WebSocket `settleClose` wait—close/cancel the outgoing socket cleanly once any required terminal detaches finish (or immediately when zero terminals are attached, which is the normal Sessions-screen case).
   - Background suspend (`cleanClose = true`), explicit disconnect, and forget-computer paths MUST retain their existing close-settle / detach guarantees.

## 2. Clean Loading Transition Without Banner Jumps (`stores/HostStore.kt`, `stores/Hosts.kt`, `ui/sessions/SessionsScreen.kt`)

### Current problems

- `closeActiveClientLocked()` calls `unbindClient(preserveState = true)`, leaving stale `_overview` in the retired `HostStore`. Switching back to a previously visited computer therefore has `showLoading = false`, renders stale rows, inserts `HostConnectionBanner` (`"<Host> is offline"` / `"Reconnecting to <Host>…"`) at index 0 of the `LazyColumn` (shifting every row down), and removes it when connected (snapping the list back up).
- `HostStore.bindClient` gates `_isLoadingOverview` behind a one-shot `initialOpenAttempted` flag (`!initialOpenAttempted && _overview.value == null`), so after any prior failed or cancelled open attempt, subsequent switches with `overview == null` never display the skeleton loading state.

### Target behavior

1. **Retire cached sessions state on host switch (matching iOS `HostStore.retire()`):** When switching away from an outgoing host to a different host (not during same-host reconnect or background keep-alive suspend), release the retired host's transient cached `overview`, `catalog`, and `feeds` (preserving unsent drafts only if appropriate—note switching hosts happens from Sessions where no terminal screen is open, and terminal drafts can either stay in memory or follow existing `unbindClient` rules; explicitly keep `terminals` clean via detach).
2. **Fix `isLoadingOverview` semantics:** Replace the broken one-shot `initialOpenAttempted` latch so explicit host opens, host switches, manual retries, and `HostStore.retire()` reset loading eligibility cleanly (`HostStore.isLoadingOverview` is `true` while `overview == null` during `Connecting` or `Connected` awaiting the first overview on that attempt, and resets to `false` on terminal error, disconnect, turned-off, or overview arrival). Keep silent background auto-reconnect (`autoReconnectLocked`) on an already-failed offline host (`overview == null`) non-skeleton (`isLoadingOverview == false`) so offline error banners and **Retry / Edit routes** actions never flicker back into a skeleton on every backoff tick (preserving `failedFirstDialEndsLoadingDuringBackoffAndAutomaticRetry`).
3. **Eliminate switch-time banner jumps:** While switching to a computer whose first overview is loading (`showLoading == true`), show the clean pulsing `SessionsLoadingList` skeleton and `Connecting…` pill without injecting `"<Host> is offline"` or `"Reconnecting to <Host>…"` into the list. Reserve the `Reconnecting…` banner for genuine mid-session disconnects on an already-loaded view (`overview != null` on `Projects`/`Active`, or `catalog != null` on `Crews`/`Roles`). Keep explicit failure/action banners (`Revoked`, `RelaySignedOut`, `TurnedOff`, `RouteDisabled`, `Error`, `LocalNetworkPermission`) intact whenever connection fails or requires user action.

## 3. Smooth, Stable Host Switcher (`ui/sessions/HostSwitcherSheet.kt`, `ui/sessions/SessionsScreen.kt`, `stores/Hosts.kt`)

### Current problems

- Tapping a computer sets `hostSwitcherOpen = false` immediately without animating `ModalBottomSheet` dismissal (`sheetState.hide()`), causing the sheet to snap out of composition.
- `HostSwitcherSheet` dynamically regroups computers into `active`, `standby` (`online`), and `offline` (`!online`). Opening the switcher always triggers `hosts.requestProbeStandbyHosts()`, which is not cancelled for the newly selected host when tapped, and leaving Host A leaves it with no standby probe entry—so LAN/Tailscale-only hosts initially render dimmed under `offline` and jump upward into `standby` mid-open once probes return.

### Target behavior

1. **Smooth animated dismissal:** Preserve Android's established Material 3 `ModalBottomSheet` visual design, and dismiss it smoothly by running `sheetState.hide()` before unmounting (`hostSwitcherOpen = false`) on computer selection, while firing `hosts.requestOpenHost(fp)` immediately on tap (do not wait for the sheet hide animation to finish before starting the connection switch!). Guard against double taps while hiding.
2. **Stable host ordering:** Render paired computers in `HostSwitcherSheet` in a single deterministic, stable order (for example, sorted case-insensitively by display name with fingerprint tie-breaker) with the active computer highlighted in place via its raised surface and checkmark—never hoisting the active row to index 0 or partitioning rows into `standby` vs. `offline` sections—so rows never jump either when asynchronous standby probes finish or mid-`sheetState.hide()` animation when tapping another computer.
3. **Warm standby reachability & probe hygiene:**
   - When switching away from a connected direct-route host (LAN or Tailscale), seed/retain its last verified direct route reachability cleanly (instead of immediately dropping it to unknown/`Offline` until the next switcher open), subject to normal invalidation on route-policy change, turned-off, or network transition.
   - Trigger standby probes opportunistically (e.g., on foreground return / network transition and when opening the switcher, deduplicated/throttled rather than hammering fresh dials if a recent sweep on the same network generation already completed) and cancel any in-flight standby probe targeting `fp` as soon as the user selects `fp` so the probe does not race `openHost(fp)`.
   - Ensure late completions from an earlier `probeStandbyHosts()` sweep never overwrite or clobber `_standbyProbes` for the newly active host or stale snapshots across a host switch.

## 4. Fast Post-Connect Overview, RTT, and Route Selection (`RunnerApp.kt`, `services/connection/HostClient.kt`, `ui/sessions/SessionsScreen.kt`)

### Current problems

- `observeActiveHost` (`RunnerApp.kt`) launches `refreshCatalog()` alongside `refreshOverview()` inside a blocking `coroutineScope { ... }` on every host switch and waits for both plus an extra `delay(500L)` before running the initial `ping()` that populates the bottom pill's latency label (`LAN · 12 ms`).
- `HostClient.connect` races all routes simultaneously with a uniform `10 s` timeout and zero direct-route head-start over Relay, so Relay can win over LAN/Tailscale on a momentary hiccup and stay stuck on Relay.

### Target behavior

1. **Immediate overview and immediate initial RTT ping:** On `HostConnectionState.Connected`, kick off `refreshOverview()` and the initial `ping()` concurrently right away—do **not** block the initial `ping()` behind `refreshCatalog()` or an unconditional `500 ms` `delay(500L)` (update `ConnectionAndStoresTest.foregroundAndUpgradesRefreshAfterSyncWithOnePeriodicPingLoop` accordingly). Preserve `#11`'s wire-send monotonic RTT measurement, never leak handshake duration into `Connected.rttMs`, and keep both the periodic 30 s keepalive ping loop and the LAN `> 100 ms` 1 s re-ping check after the initial ping settles.
2. **Lazy catalog loading:** Stop forcing `refreshCatalog()` on every host switch in `observeActiveHost`. Guard `HostStore.refreshCatalog()` against stale client completion (`if (boundClient === client)`), and fetch `catalog` lazily when the user switches to `Crews` or `Roles` (including when already on `Crews`/`Roles` and switching to a newly connected host), opens the view switcher (optional warm-up), or opens any Create sheet (`NewChat`, `NewMission`, `NewTerminal`, `NewProject`), matching existing `CreateSheets.kt` and iOS's `refreshCatalogIfNeeded()` pattern.
3. **Direct-route head-start and realistic direct dial budgets:** In `HostClient.connect`, when enabled direct routes (LAN / Tailscale) are prioritized ahead of Relay in the ordered `routes` list, give those direct routes a short head-start (`~500 ms`) before starting the Relay dial (starting Relay immediately if all higher-priority direct dials fail earlier, and starting Relay immediately with zero delay when the user explicitly ordered Relay ahead of direct routes). Use bounded per-route connect budgets (`~2 s` LAN, `~3 s` Tailscale, `10 s` Relay) so unreachable direct endpoints fail fast without stalling fallback or error states.

## 5. Per-Host Sessions UI State Reset (`ui/sessions/SessionsScreen.kt`, `ui/navigation/AppRouter.kt`)

1. **Reset scroll position per host:** Scope `LazyColumn`'s `LazyListState` to `activeComputer?.fingerprint` (e.g., `remember(activeComputer?.fingerprint) { LazyListState() }` or `key(activeComputer?.fingerprint)`) so switching from Computer A to Computer B starts cleanly at the top of Computer B's list instead of inheriting Computer A's scroll offset.
2. **Clear transient search/filter state on host switch:** When the active host fingerprint changes, close active search (`searchActive = false`, `searchQuery = ""`) and clear `teamFilterQuery` so filters from Computer A do not leak onto Computer B.

## Localization & Exclusions

- **Localization:** Reuse existing string resources in `values/strings.xml` and `values-zh-rCN/strings.xml`. If any new string resource is introduced, add both English and Simplified Chinese entries so `LocalizationResourceParityTest` passes.
- **Exclusions:**
  - Do not replace `HostSwitcherSheet` with a brand-new custom anchored popup component (keep Android's approved Material 3 `ModalBottomSheet` visual language; any visual redesign requires Pencil sign-off first).
  - Do not change companion protocol wire formats or desktop `runnerd`.
  - Do not break PR #30's terminal control-release on background (`Keep-alive OFF` clean close / `Keep-alive ON` detach) or foreground resume reclaim behavior.
  - No M5 Expanded two-pane foldable changes.

## Verification Matrix

| Behavior | Check |
| --- | --- |
| Immediate selection flip & no stale offline flash | Pure-JVM `Hosts` tests verifying `requestOpenHost(B)` updates `openSessionsHost` and connecting state immediately without emitting `(A, Disconnected)` / `"A is offline"`, and rapid A → B → C switches settle cleanly on C. |
| Fast teardown & PR #30 detach parity | Pure-JVM tests verifying interactive switch with zero attached terminals closes outgoing socket without waiting `closeSettleTimeoutMs`, while interactive switch with an attached terminal still flushes `Detach` cleanly and background suspend (`Keep-alive OFF`) preserves clean close (`KeepAliveAndNotificationsTest` + `ConnectionAndStoresTest` stay green). |
| Loading skeleton & repeat switch state | Pure-JVM tests verifying `HostStore.isLoadingOverview` resets properly across repeat switches and after failed/cancelled attempts on explicit opens/switches, stays `false` during background auto-reconnect backoff (`failedFirstDialEndsLoadingDuringBackoffAndAutomaticRetry`), and clears stale overview on host switch. |
| Async selection persistence & standby probes | Pure-JVM tests verifying `LocalComputerStore.selectComputer` updates in-memory selection immediately without blocking dial start and never overwrites newer synchronous writes, standby reachability survives switching away from a direct-route host, and selecting a host cancels/ignores its in-flight standby probe. |
| Immediate RTT ping, lazy catalog & direct head-start | Pure-JVM tests verifying `observeActiveHost` fires `refreshOverview()` and initial `ping()` immediately without waiting for `refreshCatalog()` or a `500 ms` delay (keeping LAN `> 100 ms` re-ping intact), and `HostClient.connect` applies direct head-start when direct routes precede Relay, respects explicit Relay-first priority, and uses fast direct budgets with immediate fallback if direct fails early. |
| Full automated validation | `make verify` (Debug APK, full JVM test suite including `LocalizationResourceParityTest`, Android Lint) and `git diff --check`. |
| Live emulator QA (`runner_phone`, API 37) | Multi-host check (2 paired computers, or 1 live dev Runner + 1 paired standby/second host) in Runner Dark and Runner Light: verify smooth `HostSwitcherSheet` dismiss animation, stable non-jumping row order, immediate pill + skeleton switch with zero `"<Old host> is offline"` flash and zero `"Reconnecting…"` banner jump on repeat switches, fast RTT readout on the bottom pill, scroll-position & search/filter reset across host switches, and lazy Crews/Roles catalog load. Verify no regression to terminal open, background control release, or reconnect. |
