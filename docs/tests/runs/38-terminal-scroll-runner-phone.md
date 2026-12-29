# #38 Fullscreen terminal scrolling on Runner Phone

## 2026-12-29 · Reviewed candidate cbd0704

**Passed the required live QA matrix on the Compact emulator.** The supplemental Android event-injection check reproduced the same ordering inversion on the exact base revision. The Android KeyBar input-ordering check passed with a held reply.

| Item | Identity |
| --- | --- |
| Branch | `fix/38-terminal-scroll` |
| Base | `ced91ea042fbc3089d9ed6b0e89e5a7d29b63c29` |
| Candidate | `cbd0704e82ebdfca781b60b1cbc149712feb0be0` |
| Candidate product diff | Clean checkout. SHA-256 of the base-to-candidate Git diff `6d0239540e300fab1ccb6396401b00fd96e540c5346c8c944b81d95b086f2a28`. |
| Installed base APK | Signed Runner Nightly from GitHub Actions run [52212604924](https://github.com/yicheng47/runner-android/actions/runs/52212604924), built from the exact base revision. SHA-256 `3f7d2e4b704cb14013526965ef8f9113fdc0a29ad9617a26cb209fc87e47b0ae`. |
| Installed candidate APK | `make emu DEVICE=emulator-5580`. Installed APK SHA-256 `39da6d721466dc487a75b7f662077a941e6602c8390fedd168f28d1cbb62e3ad` matched the reviewed artifact. |
| Android | Disposable `runner_phone`, Pixel 9 portrait, Android 17 API 37 ARM64, 16,384-byte pages, 1080 × 2424 px at 420 dpi. Android Emulator 37.3.10.0 and ADB 37.0.3. Separate guest data for the base and candidate. |
| Host and routes | Isolated dev Runner 0.23.0 at `776a2a0a5`, macOS 26.6.2 ARM64, under the operator-held desktop lock. LAN 2–4 ms and hosted Runner Relay 33–34 ms as displayed after settling. Both routes verified on the host. Relay was placed first in route priority for the comparison. |
| Test data | Fresh dev shells, real Codex running offline with 1 or 40 synthetic turns, and numbered terminal fixtures. No model prompts were submitted. |

The emulator ran through a disposable macOS app bundle. Native taps opened Pair a computer, and the direct pairing link was verified against the dev host fingerprint. Controlled Android touchscreen traces produced equal-length 1,390 px movements. The deliberate drag took 950 ms followed by a 120 ms hold. The flick used 120 ms of movement. Both begin inside the transcript. The crossing trace ends inside the Codex composer. Travel was calculated from numbered transcript markers and grid positions, with OCR alignment on the baseline frames. The viewport held 45 terminal rows. Hosted Relay results are live measurements. The 5/50/100 ms simulated-reply checks belong to the coder's JVM suite.

### Fullscreen Codex travel

| Route and build | Deliberate drag | Fast flick | Fast flick crossing composer | Evidence |
| --- | ---: | ---: | ---: | --- |
| LAN base | 34 rows | 33 rows | 26 rows | `base-direct-{slow,fast,cross}` before/after screenshots and recordings |
| LAN candidate | 34 rows | 123 rows | 123 rows | `candidate-direct-{slow,fast,cross}` before/after screenshots and recordings |
| Hosted Relay base | 35 rows | 33 rows on both attempts | 22 rows | `base-relay-{slow,fast,repeat-fast,cross}` |
| Hosted Relay candidate | 33 rows | 124 rows | 123 rows | `candidate-relay-{slow,fast,cross}`, `candidate-relay-rtt.png` |

On the timestamp-preserving Relay repeat, the base's first-to-last visible transcript update span was 186 ms. The candidate's spans were 484 ms on LAN and 500 ms on Relay. The held release and touch catch shortened the LAN spans to 117 ms and 249 ms respectively. The numbered mouse fixture independently received its 123 fast-flick reports over 485 ms on LAN. Its last two populated 60 ms bins held nine and two reports. The values above are display-update and host-receipt timings. Client dispatch timing is covered by the coder's JVM trace checks.

### Results

| Check | Result | Observed behavior and evidence |
| --- | --- | --- |
| Fullscreen Codex long transcript on LAN and Relay | Passed | The candidate's deliberate drag moved about three quarters of the terminal grid. The same-length flick travelled about 2.7 grids, including momentum. Crossing the composer preserved that travel on both routes. See the comparison above. |
| Fullscreen Codex short transcript on LAN and Relay | Passed | The one-turn transcript fit on screen and stayed in place after the crossing flick. The composer stayed empty. See `candidate-{direct,relay}-short-{before,after}.png`. |
| One displayed row in each direction | Passed | Separate 43 px held drags on LAN moved the mouse fixture one row per gesture and produced one wheel report in each direction. See `candidate-direct-{one-row,row-back}-{before,after}.png` and `terminal-input.txt`. |
| Held release and touch catch on LAN | Passed | A 120 ms hold after fast travel stopped at 35 Codex rows. Touching 160 ms after a flick release limited Codex travel to 72 rows. A tap at the mouse fixture's link row caught the fling. The host counted no mouse-button report, and the terminal stayed open with the IME and selection closed. The standalone control tap was recorded by the fixture. See `candidate-direct-{held,catch}`, `candidate-direct-probe-catch`, and `terminal-input.txt`. |
| Initial position, reversal and multi-touch on LAN | Passed | Across the composer boundary the recorder saw 123 wheel-up reports at the same initial coordinate. A reversal delivered wheel-down after the wheel-up prefix. A second finger stopped motion after the 33-row drag and produced zero reports from the following two-finger move. See `candidate-direct-probe-{fast,reverse,multi}` and `terminal-input.txt`. |
| Local shell 12-row precision and touch catch | Passed | A 495 px drag moved the first visible row from 01957 to 01945 while the host's first row stayed 01957. A native flick moved farther through history and a new touch interrupted it. See `candidate-direct-shell-{12,catch}`. |
| Pager and alternate-screen cursor routing | Passed | With mode 1007 explicitly reset, the real `less` viewport stayed at row 01000 on Relay. With 1007 set, the same fast and held gestures each moved 12 rows without added fling travel. A byte-reporting alternate-screen fixture logged the expected 12 normal or application cursor sequences, as configured. See `candidate-relay-pager-off-explicit`, `candidate-relay-pager-on-{fast,held}`, `candidate-relay-{normal,app}-arrows`, and `terminal-input.txt`. |
| Mouse editor and a second TUI with app-level acceleration | Passed | Neovim in mouse mode scrolled its numbered buffer from row 00990 to 01014. A separate local TUI that applies its own cadence-based acceleration moved 11 rows for a held drag and 90 for an equal-length flick on Relay. The fixture's received wheel counts are recorded separately from travel. See `candidate-relay-editor`, `candidate-relay-accelerating-{slow,fast}` and `accelerating-input.txt`. |
| Read-only primary history and control regain | Passed | With Desktop in control, Android exposed local history and the host logged zero inputs. After reclaiming from Android, the probe got three wheel reports and the next live output appeared at the live bottom. See `candidate-relay-readonly-*`, `candidate-relay-primary-follow-after-reclaim.png`, and `primary-input.txt`. |
| Mode change, IME resize and rotation | Passed | Each ran during a Relay flick. After the primary probe switched from mouse reporting to cursor mode it received no cursor input from the flick. Host reports ceased before the settled IME or rotation grid changed, with none after geometry restoration. See `candidate-relay-cancel-{mode,ime,rotation}` and `primary-input.txt`. |
| Desktop takes control, pane switch, detach and reconnect | Passed | On a real desktop takeover the phone showed Desktop has control and scrolling sent no further reports from the flick. A two-pane switch and an emulator radio disconnect stopped the flick. The phone showed Offline after its default network dropped. Reopening the original pane and reconnecting produced no stale reports. See `candidate-relay-cancel-{control-loss,pane,disconnect}` and `primary-input.txt`. |
| Draft paste across the input chunk limit | Passed | On Relay, Android's Draft editor pasted a 40,012-byte synthetic clipboard text. The host received the entire contiguous block, then Return, then the subsequent mouse click. See `candidate-relay-draft-40k.png`, `candidate-relay-draft-return-live.png`, and `terminal-input.txt`. |
| Shell reading during live output and return to bottom | Passed | On the plain shell, the first and last visible numbered rows stayed at 01946 and 01989 as 24 new rows arrived. Returning to the bottom showed row 02024. The settled read-only probe also held its top marker during host output and showed the next marker after returning to the bottom. See `candidate-shell-paused-{before,after}-output.png`, `candidate-shell-returned-to-live.png`, and `candidate-relay-readonly-{held-after,held-after-output,follow-live}.png`. |
| Long-press selection | Passed | A settled long press highlighted a terminal word. Dragging with the selection active sent zero wheel reports. See `candidate-terminal-long-press-selection.png` and `primary-input.txt`. |
| Separate host and return | Passed | Started a flick on host A, detached to Projects, switched to the independently paired host B over LAN, and opened B's probe. B stayed on row 5000 and its input log remained empty. Returning to A produced no stale wheel input. See `candidate-cross-host-retry-*`, `candidate-cross-host-b-pane.png`, and `primary-input.txt`. |
| Background, Gboard and draft continuity | Passed | Keep-alive off and on both stopped active flicks without replay on foreground return. The foreground service was active for the on case. The unsent draft survived Home and return under both settings, an actual sibling-pane switch, and Desktop takeover. A Gboard tap inserted `q` and Backspace removed it in the Draft field. Tapping Send with Desktop in control sent nothing. Manual Take control preserved the draft. See `candidate-{relay-cancel-background-off,lan-cancel-background-on}-*`, `candidate-draft-*`, `candidate-gboard-input.png`, and `primary-input.txt`. |
| Input queue and retained draft while replies are held | Passed | A temporary LAN forwarder held host-to-phone traffic. This was a simulated reply stall on the live dev host. A 54,004-byte draft reached the fixture as one 32,768-byte block. Backgrounding with Keep-alive off and on left that byte count unchanged when the reply was released and the terminal resumed. No queued key, wheel, trailing draft data or Return reached the host. Desktop takeover during the same stall also stopped delivery after the first block. Android surfaced the host rejection and the full draft remained available after Take control. See `candidate-stalled-draft-{off,on,control}-retained.png`, `candidate-stalled-draft-control-rejection.png`, and `primary-input.txt`. |
| Wheel, application key and click with a reply held | Passed | The fixture received the wheel and in-app Tab before the reply gate opened, followed by the canvas press and release after it opened. See `candidate-order-keybar-click.png` and the `staged-touch-order` trace in `primary-input.txt`. |
| Supplemental Android shell key injection immediately followed by a touch | Failed on both revisions | On the candidate the host received the click ahead of the injected `b` with Gboard shown and hidden, through the open forwarder and on unforwarded LAN. The exact base signed build reproduced that order on its first immediate LAN attempt. Its second immediate attempt and a third attempt with 200 ms between injections delivered the key first. This comparison establishes that the inversion predates the candidate. The in-app Tab trace above separately exercised the terminal input queue in submission order. See `candidate-order-wheel-key-click*.png`, `baseline-order-{immediate,repeat,spaced}.png`, `primary-input.txt`, and `baseline-primary-input.txt`. |

Evidence filenames refer to the private, redacted run files. No account, pairing or machine identifiers are included here.

### Setup recovery

The initial host-switch setup selected the already-active host row. The retry chose the standby host and verified both host endpoints independently.

The first pager setup relied on the terminal's default mode and moved 12 rows. The explicit mode-1007 reset retry distinguished the off case and confirmed zero rows.

The first candidate installation attempt encountered the baseline's installed version in the disposable guest. The bundle launcher was resolving both launches to the same temporary AVD data. The QA launcher was corrected to use an explicit separate data directory, the baseline was signed out and forgotten, and the candidate install was verified by reading back its APK. The original machine AVD data was outside both attempts.

### Cleanup

Signed out both disposable phone enrollments and the enrolled dev host. Runner Hub returned to its initial computer and phone counts. Forgot the phone's test pairings and revoked the three runs' disposable grants. Both dev hosts reported zero test sessions and zero grants. Stopped the temporary reply forwarder and the QA emulator, unregistered its macOS bundle, and removed the temporary guest data. The operator owns both desktop app lifecycles and the shared lock.
