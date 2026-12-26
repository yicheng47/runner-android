# Runner Android — Architecture

> Runner Android v0.1.2 ships the Compact app. See [product direction](../product/vision.md) and [roadmap](../roadmap.md) for scope and delivery order.

## 1. Native Android

Kotlin and Jetpack Compose own the application. Use Android APIs for navigation, lifecycle, storage, input, and rendering — no cross-platform application framework. Keep the desktop companion protocol and upstream golden fixtures as the interoperability contract, and evaluate native libraries separately for bounded jobs such as terminal parsing.

A process-scoped `RunnerApp` container owns `AccountStore`, `Hosts`, `LocalComputerStore`, `PreferencesStore`, `UpdateStore`, `TelemetryStore`, and the optional `ConnectionForegroundService`. Compose screens observe immutable `StateFlow` projections from one `HostStore` per paired computer, keeping a persistent `HostClient` only for the active open computer (`openSessionsHost`). Production builds contain no demo mode or fixture server; `app/src/test/` injects mocks through constructor/factory interfaces.

### Ownership & fold continuity

| Responsibility | Android ownership |
|---|---|
| App root & navigation | Create stores at application scope. Compose reads a single navigation state and renders it in Compact single-pane navigation (and later Expanded detail panes). |
| Computer directory & routes | Key each paired computer by its 20-hex public-key fingerprint in `LocalComputerStore` (`paired-computers.json`). Keep optional Relay host ID and LAN/Tailscale addresses as routes to that computer. |
| Per-host state | `HostStore` owns a computer's overview, catalog, mission feeds, and retained `TerminalSession`s, exposing immutable `StateFlow` projections independent of visible screens. |
| Connection & channel | One ordered coroutine owner (`HostClient`) per active host serializes requests, events, transport selection, and `SecureChannel`. Keep the channel state machine independent of sockets and Compose for pure-JVM fixture tests. |
| Credentials & Hub sign-in | Store pairing keys and optional account credentials in Keystore-backed storage excluded from backup. Keep Hub sign-in separate from the local directory so direct LAN/Tailscale pairing works without an account. |
| Terminal & renderer | `TerminalSession` retains attachment, replay buffer, flow-control receipts, and unsent Compose drafts across layout changes; the native rendering surface and Android IME attach/reattach without replacing the connection. |

A fold transition is the first test of these boundaries: open a terminal on the cover, type an unsent draft, and unfold while output arrives. The layout must preserve the selection, draft, and output without reopening the connection, resizing the host only once the settled cell grid stabilizes. Process death requires separate recovery.

## 2. Planned layers

| Layer | Owns | Target milestone |
|---|---|---|
| `ui/` (Compose + Material 3 Adaptive) | Single-pane Compact navigation, Onboarding/Pairing, Sessions (`Projects`/`Active`/`Crews`/`Roles`/Search), Mission Feed (Markdown, Goals, inline question lifecycle, and sticky pending bar), Terminal & Split Tabs, Computers Map & Route Switches, Settings (including Language and Privacy), and EN/`zh-Hans` localization; later Expanded foldable layouts | M2–M5, v0.1.2 |
| `stores/` (`AccountStore`, `Hosts`, `HostStore`, `PreferencesStore`, `UpdateStore`, `TelemetryStore`) | Single-active-host connection reconciliation, immediate host-switch handoff and `HostStore.retire()`, bounded standby direct probes, per-host overview/status/catalog/feed/terminal projections, single-pass sidebar & search projections, channel-aware GitHub Releases update state, and opt-out daily install heartbeat | M1–M2, v0.1.1–v0.1.2 |
| `services/update/` | Build-baked release channel identity (`production`/`nightly`), GitHub Releases feed parsing, `SHA256SUMS.txt` verification, dedicated OkHttp downloader, and `FileProvider` APK install handoff | v0.1.1 |
| `services/telemetry/` | Opt-out anonymous daily install heartbeat (`POST https://runnersh.dev/api/heartbeat`), base semver resolution, ABI mapping, dedicated no-redirect 5 s OkHttp client, UTC-day throttling, and debug/unstamped build blocking | v0.1.2 |
| `services/account/` | Optional Hub Connect-JSON device-code enrollment in Chrome Custom Tabs, polling, host directory, rollback-safe sign-out (`pendingSignOuts`) | M1–M2 |
| `services/keystore/` | Android Keystore-backed non-backupable device credential and per-fingerprint X25519 keys, pinned host keys, atomic `paired-computers.json` metadata with `.bad` quarantine | M1 |
| `services/channel/` + `models/companion/` | Companion v1 wire types (including `dismissQuestion`/`reopenQuestion`, `FeedPage.goal`, `FeedContent.Answer.note`, `FeedContent.Ask` outcomes/replacements, and `FeedContent.QuestionUpdate`), CPace (`CPACE-RISTR255-SHA512`), `Noise_XXpsk3` (`pair` + `pairLink`), `Noise_IK`, 8-kind framing, 512 KiB/768 KiB credit-controlled records | M1, v0.1.2 |
| `services/connection/` | `DirectRoute` (LAN & Tailscale WebSockets), `RelayRoute` (Runner Relay WebSocket), `HostClient` (sequential pairing vs. concurrent reconnect race, higher-route probing, ping RTT, clean close settle) | M1, M4 |
| `terminal/` | Ghostty VT adapter, snapshot replay and parser context, backpressure parse receipts, native Android rendering surface, IME input proxy + Draft panel, scrolling, selection, and links | M3 |
| `services/keepalive/` | Opt-in `ConnectionForegroundService`, `ConnectivityManager` network handoff, and local Android notification channels for `needs_you` and finished missions | M4 |

## 3. Computer identity, account-free operation, and routes

A paired computer keeps one identity across routes: LAN, Tailscale, and Relay are ways to reach the same computer without dropping its `HostStore`, sessions, or drafts. Default route priority is **LAN → Tailscale → Relay**.

No hosted-service network call runs unless the user explicitly signs in (or starts with a saved credential). Direct LAN pairing is also the cleanest first live integration test because it runs without Hub enrollment.

- **Optional Hub sign-in** uses `HostEnrollmentService/StartEnrollment` with `kind = ENROLLMENT_KIND_CLIENT` and `client.platform = "android"`. Runner adds `app=runner-android` to the verification URL opened in a Custom Tab. The fixed `runner://hub/sign-in` callback wakes polling for the pending enrollment. Only Hub's poll result establishes sign-in. Returning manually also resumes polling. Sign-out queues the credential in `pendingSignOuts` before local deletion so revocation retries preserve direct pairings.
- **Route latency** measures a ping round trip with a monotonic clock from the time the client sends the ping. Connection setup and authentication time are excluded.
- **Computer identity:** 20-hex-character public-key fingerprint — first 10 bytes of `SHA-256(raw_public_key)` formatted as five space-separated 4-char lowercase hex groups (`00 01 … 1f` → `630d cd29 66c4 3366 9112`).
- **Three encrypted routes:**
  - **LAN (`DirectRoute`):** `ws://<host>:<port>/runner/v1/channel` (default port `41920`).
  - **Tailscale (`DirectRoute`):** same direct WebSocket over MagicDNS name or Tailscale IP.
  - **Runner Relay (`RelayRoute`):** `wss://<origin>/relay/client?host=<id>` with subprotocol `runner-client.v1` and Bearer device credential, honoring HTTP `Retry-After` and close codes `4401` (signed out), `4404` (not found), `4409` (offline), `4426` (unsupported version), and `4429` (channel limit).
- **Single active host, smooth switching & route controls:** Only `openSessionsHost` keeps a persistent `HostClient`. Interactive host switching updates the active selection immediately, persists `selectedFingerprint` asynchronously off the dial critical path, retires cached `overview`/`catalog`/`feeds` on the outgoing `HostStore` (flushing `Detach` when terminals were attached, without stalling on a `250 ms` close-settle wait when idle), starts `refreshOverview()` and initial `ping()` concurrently on connect, loads `catalog` lazily for Crews/Roles and Create sheets, keeps `HostSwitcherSheet` in a stable name-sorted order with animated dismissal, and resets per-host Sessions scroll and search/filter state. When direct routes precede Relay, `HostClient.connect` gives direct routes a ~500 ms head-start with fast direct budgets (~2 s LAN, ~3 s Tailscale, 10 s Relay), falling back to Relay immediately if higher-priority direct dials fail early. Standby hosts use bounded ephemeral direct reachability checks (4 concurrent slots max, 0 Relay channels), retaining verified direct reachability when leaving a direct host and cancelling any in-flight probe for a newly selected host. Each computer supports independent LAN/Tailscale/Relay switches (including **Turned off**), drag-by-handle priority reordering, reviewed `runner://pair` route updates, and verified **Test & Save** manual endpoint edits (authenticated Noise IK + `hello`/`welcome` probe before persisting).

## 4. Pairing and the secure channel

Encryption matches `runner-core` byte for byte:

- **QR / link pairing (`PairMode.link`, frame `0x08`):** Parses `runner://pair?v=1&fp=<20-hex>&k=<base64url>` with optional `n`, `lan`, `ts`, `p`, `r`, `o` via CameraX + ZXing (FOSS, no Google Play Services dependency), paste field, or deep link. Dials routes sequentially, uses CPace/Noise prologue `runner-pair-link-v1`, and checks the decrypted host static key against `fp` before sending `pairFinish`.
- **Relay PIN pairing (`PairMode.pin`, frame `0x03`):** Six-digit host PIN over Relay using prologue `runner-pair-v1`. Both QR/link pairing and Relay PIN re-pairing load the saved per-fingerprint client X25519 keypair before closing the active client (failing fast on `SecretStoreException`), so re-pairing an already-paired or revoked (`unknownDevice`) computer updates desktop's existing trusted device entry in place while preserving saved routes.
- **Handshake & framing:** Both pairing modes derive a 32-byte PSK via `CPACE-RISTR255-SHA512` (draft 21) for `Noise_XXpsk3_25519_ChaChaPoly_SHA256`; reconnects use `Noise_IK_25519_ChaChaPoly_SHA256` (`runner-connect-v1`). Plaintext `reject` frames never wipe saved keys. Frames carry a kind byte (`1..8`) up to 65,536 bytes total, wrapping `part`, `end`, and `credit` records (≤ 65,518 bytes/record, ≤ 1 MiB assembled message, 512 KiB initial byte credit, 768 KiB in-flight frame cost cap, 64 KiB batched credit return tied to live VT parse completion).

## 5. Companion protocol v1

Inside channel records, messages are UTF-8 JSON with padded base64 terminal bytes. Android sends `hello` with `versions: [1]`, `client: "android"`, and `build: "<versionName>"` (desktop phone classification is pending P2).

The [fixture importer](../../scripts/copy-companion-fixtures.py) pins [desktop revision `67d820c1`](https://github.com/yicheng47/runner/commit/67d820c1bef6c3601d9a6d55a2fe20f5a303ba9a). Refresh the fixture pin and supported message list together. Keep coverage for `PairLink`, closing notices, terminal resume and unknown fields and enums.

## 6. Android lifecycle, input, and continuity

- **Activity recreation:** `MainActivity` declares `android:configChanges="orientation|screenSize|smallestScreenSize|screenLayout|keyboard|keyboardHidden|navigation|locale|layoutDirection"`, and all connection/terminal state lives above the Activity so configuration changes, locale changes, or recreation never drop sockets, scrollback, or compose drafts.
- **Debounced terminal resize:** `TerminalSession` debounces `viewport` resize requests (~200 ms) so hinge animations and soft-keyboard transitions send one settled grid instead of intermediate sizes.
- **Terminal control release:** Switching mission member slots or split panes immediately calls `releaseTerminal` for hidden sessions while preserving unsent drafts. True backgrounding (`onActivityStopped` with no configuration change) releases terminal control promptly: with Keep-alive OFF, `Hosts.beginBackgroundSuspend()` performs a generation-guarded clean socket close (up to 2 s budget) without `Detach` so desktop can reclaim PTY control while preserving its 60 s `terminalResume` buffer, and foreground return reattaches with `ControlMode.IfFree` without flashing `Controller.You`; with Keep-alive ON, the host WebSocket stays open for local notifications while `suspendTerminalsForBackground()` detaches attached terminals and foreground return reattaches with `ControlMode.IfFree`. Mid-foreground route drops and network handoffs continue preserving `ControlMode.Take` when the phone held control.
- **Terminal input:** Opens keyboard down in **Live** mode via a hidden IME-safe input proxy that supports direct CJK Pinyin composition alongside raw English typing (without autocorrect); **Draft** mode opens a multiline panel above the soft keyboard for multi-line prompts and dictation (`Pastes as one block, then Return`). Tapping the terminal canvas never raises the soft keyboard (which opens only via the Keyboard button, Draft button, or **Settings → Terminal → Keyboard on open**), while preserving selection dismissal, URL opening, and mouse-captured clicks. Renderer query replies are dropped so the host remains the sole responder to terminal queries.
- **More keys** sits inside the evenly distributed key strip between Draft and Keyboard and replaces the customized terminal key row in place. Agents start with `/` and `@`, shells with Ctrl+R and `~`. Both continue with Shift+Tab, Left, Up, Down and Right. Holding an arrow repeats it. Tap More again to restore the customized row. A pending answer keeps its dedicated controls.
- **Mission feed questions:** Missions render `FeedPage.goal` beneath `mission_start` (falling back to legacy `mission_goal` signals only for `<= v0.22.2` hosts), fold chronological `Answer` (`from == "human"`, displaying `choice — note` while matching raw `choice`), `QuestionUpdate` (`dismissed`, `reopened`, `withdrawn`), and replacing `Ask` entries in place into inline pending cards or compact resolved history rows, serialize mutations per question, and surface buried or off-page pending asks in a top sticky pending bar above the feed with `RunnerColors.warnText` contrast (`>= 4.6:1` in Runner Dark and Runner Light).
- **Localization:** Ships strictly English (`en`) and Simplified Chinese (`zh-Hans` / `zh-rCN`) via `androidResources.localeFilters` and `res/xml/locales_config.xml`, falling back to English for unsupported locales including `zh-Hant`. **Settings → Language** (`System`, `English`, `简体中文`, stored locally in `preferences.json`) propagates a localized `Context` and `Configuration` across Compose, date/age formatting, and Android notifications immediately in-process without restarting the Activity or dropping live sessions.
- **Background keep-alive:** Opt-in `ConnectionForegroundService` keeps the open host channel warm across app switches, reacts to `ConnectivityManager` network handoffs, and posts local Android notifications when an agent needs input or a mission completes.
- **Privacy & install heartbeat:** `TelemetryStore` runs in `RunnerContainer` with a dedicated 5 s no-redirect OkHttp client. Stamped release and nightly builds send at most one opt-out daily active-install heartbeat per UTC day (`POST https://runnersh.dev/api/heartbeat` carrying a random UUID v4 `install_id`, base semver `BuildConfig.TELEMETRY_VERSION`, `BUILD_STAMP`, `RELEASE_CHANNEL`, `"android"`, ABI arch, and enabled/7d-used route kinds only). Debug and unstamped builds never send; toggling off in **Settings → Privacy** clears `install_id` immediately, and **Reset** rotates it to a distinct UUID v4.

## 7. Native libraries

### Protocol and channel

Implement the companion wire types and channel state machine in Kotlin using established cryptographic libraries (`OkHttp` for WebSockets plus vetted X25519/ChaCha20-Poly1305/ristretto255 bindings). Keep protocol behavior aligned with `runner-core` through the upstream golden messages and deterministic vectors. This keeps the application and protocol tests fast and pure-JVM in Gradle without binding the app to the desktop Rust workspace.

### Terminal rendering

Use Ghostty VT (`libghostty-vt`, MIT, `arm64-v8a` + `x86_64`, 16 KB ELF page-aligned) for VT parsing and terminal state, paired with a native Android rendering surface. The parser interprets output bytes and updates the grid; the renderer draws cells, glyphs, backgrounds, attributes, and the cursor; `TerminalSession` owns attachment, replay, backpressure receipts, and unsent drafts independently of the surface.

[The Android renderer](../tech/libghostty-vt.md) reads Ghostty render state through JNI and records dirty rows into hardware-accelerated Canvas display lists. HostStore delivers frames in transport order and acknowledges each after the parser returns. The View measures the desired grid inside `8 dp` horizontal and `4 dp` vertical outer insets (`TerminalViewportLayout`, guarding finite positive cell metrics, centering fitted grids horizontally while anchoring wider passive desktop grids at the leading inset, and translating touch coordinates relative to the rendered origin), while only host snapshots and resize notifications change VT dimensions.

### APK distribution

Release APKs package only `arm64-v8a` and `x86_64`, run unit tests, and verify 16 KB ELF and ZIP alignment with `scripts/verify-16k-apk.sh`. Public builds use the durable release signing key; verify the published APK certificate and `SHA256SUMS.txt` digest before recommending installation.

Runner Android ships two build-baked release channels controlled by `BuildConfig.RELEASE_CHANNEL` (`production` default, or `nightly`) with no runtime channel switcher. Both channels share `applicationId = com.wycstudios.runner.android` and the release signing key so installing across channels preserves Android Keystore keys, `paired-computers.json`, `preferences.json`, notifications, and deep links. Both release workflows derive `versionCode` monotonically from UTC epoch minutes (`epoch_seconds / 60`) so Stable and Nightly builds compare cleanly across channels: upgrading from Stable to Nightly or from Nightly to a newer Stable works in place, while rolling back to an older Stable requires uninstalling first.

`.github/workflows/release.yml` builds signed `runner-android-vX.Y.Z.apk` and `SHA256SUMS.txt` assets on `vX.Y.Z` tags for `releases/latest`; Stable installs check `releases/latest` every 24 hours and ignore drafts and prereleases. `.github/workflows/nightly.yml` (dispatched manually on `refs/heads/main`, or automatically by `.github/workflows/nightly-on-merge.yml` after a 10-minute merge quiet window that ignores doc-only changes and direct pushes) fails fast if signing secrets are missing, builds signed `runner-android-nightly.<short_sha>.<YYYYMMDD.HHMM>.apk` assets, updates the rolling `nightly` prerelease (`--prerelease --draft=false --latest=false`), uploads the APK before `SHA256SUMS.txt`, and verifies prerelease status, anonymous downloads, checksum parity, and `releases/latest` isolation before pruning older nightly APKs to the newest 2 builds. Stamped Nightly installs check `releases/tags/nightly` every 6 hours, require uploaded signed nightly assets with `SHA256SUMS.txt`, and scope cached metadata, skipped versions, and downloaded APK cleanup by channel; unstamped local Nightly builds stay safely up to date without false update offers.

`UpdateStore` lives in the application-scoped `RunnerContainer` so downloads survive navigation, configuration changes, and fold transitions without interrupting active `HostClient` connections or `ConnectionForegroundService`. APKs stream to `.part` files inside `cache/updates/`, are verified in constant time against `SHA256SUMS.txt` before becoming installable, and hand off to Android's package installer via a cache-scoped `FileProvider` and `REQUEST_INSTALL_PACKAGES` (`Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES` returns cleanly to Ready to install on `ON_RESUME`). The updater is gated behind `BuildConfig.ENABLE_GITHUB_UPDATER` (default `true`) so future store flavors can disable self-updating cleanly.

## 8. Repository boundaries

| Repo | Visibility | Holds |
|---|---|---|
| `yicheng47/runner` | Public, MIT | `runnerd`, `runner-core` pairing/encryption/companion protocol v1 & golden fixtures |
| `yicheng47/runner-android` | Public, AGPLv3 | This native Kotlin/Compose Android app, docs, tests, and GitHub Releases APK builds |
| Hosted relay service | Private | Optional account directory, client enrollment (`platform = "android"`), relay, and Hub |
