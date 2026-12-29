# #36 Crashed session recovery on Runner Phone

## 2026-12-30 · Compact emulator

All selected live checks passed on the reviewed candidate over direct LAN.

| Item | Identity |
| --- | --- |
| Branch | `fix/36-session-resume` |
| Base | `da2a2dc0fcebd2357def2b15865bfc711ccfe913` |
| Reviewed revision | `df2cd91a46b7f6a8c818a0d85a3a0fae51a0838e` |
| Candidate product diff | Clean checkout at handoff. SHA-256 of the base-to-candidate Git diff `c437624287ad36624892ebac7e1196bab0f782e735471072a33b66a45b990b7f`. |
| Base APK | Signed Nightly from [GitHub Actions run 52547083968](https://github.com/yicheng47/runner-android/actions/runs/52547083968) at the exact base revision. The APK read back from the guest matched SHA-256 `5749716530bd8c77d83f80efc43342ede2402927be60714f60c09ffd6af81de5`. |
| Reviewed APK | Installed with `make emu DEVICE=emulator-5582`. The APK read back from the guest matched the reviewed Debug SHA-256 `b9fee67865338e2bd1342185f89b0db14018353db1db883e4821f7074f8322a6`. |
| Android | `runner_phone` Pixel 9 in Compact portrait, Android 17 API 37, ARM64 with 16,384-byte pages, 1080 × 2424 at 420 dpi. Separate clean guest data for the base and candidate. |
| Host | Disposable macOS dev Runner 0.23.0, build `776a2a0a5`, under the operator-held shared desktop lock. Host CLI independently verified direct LAN. |
| Runtime | Real Codex CLI 0.180.0 supplied the terminal and saved conversation. The isolated deterministic local Responses fixture supplied model replies and echoed test markers from user messages in its request. Test prompts went only to that local fixture. |

### Baseline

| Check | Result | Observed behavior and evidence |
| --- | --- | --- |
| Fresh Android overview after a resumable chat exit reproduces #36 | Passed | A real Codex turn echoed a unique test marker before its isolated process was killed. The host then reported a crashed, resumable chat. Android paired after the exit, so it had received no terminal closed event. Projects showed the error icon and the row's sheet offered Stop. Opening showed “The session has no live terminal” with Retry, and pressing Retry left the same error. See `base-stop-action.png`, `base-terminal-no-live.png`, and `base-retry-repeats.png`. |

### Reviewed candidate

| Check | Result | Observed behavior and evidence |
| --- | --- | --- |
| Fresh overview and same-conversation Resume | Passed | Paired a clean Android guest after a new chat had crashed with a saved conversation. Projects displayed its error glyph and offered Resume. The terminal retained its error glyph, showed the recovery card, and never displayed the baseline attachment error or Retry during observation. Tapping Resume restored history. Android sent “what was the marker” without repeating it, and the local provider returned the original marker. Host CLI showed one chat with the same Runner session ID, tab ID, and Codex conversation key after resuming. See `candidate-fresh-projects.png`, `candidate-fresh-resume-action.png`, `candidate-fresh-terminal-resume.png`, and `candidate-fresh-marker-reply.png`. |
| Active, Projects, unread and pinned | Passed | The unread crashed chat appeared in Active and Projects with an error glyph. A later read chat that had just crashed was still surfaced as an open error. Pinning moved it into Pinned with the error glyph and Resume action, and tapping that action resumed it. Foregrounding desktop with a crashed chat selected acknowledged its error. That chat left Android Active and remained in Projects with its error glyph. A live chat and live mission appeared in Active. See `candidate-active-unread-error.png`, `candidate-crashed-pinned.png`, `candidate-pinned-resume-action.png`, `candidate-active-open-error.png`, `candidate-active-acknowledged-error-excluded.png`, and `candidate-projects-acknowledged-error-retained.png`. |
| Live Sessions action sheet across exit | Passed | Held the Stop sheet open while killing the verified disposable Codex process. Android dismissed the sheet on its own and represented the chat as an error. Reopening it offered Resume. See `candidate-live-sheet-stop.png`, `candidate-stale-sheet-dismissed.png`, and `candidate-sheet-reopened-resume.png`. |
| Normal attach and exit while attached | Passed | Reopening the resumable chat while it was running attached to live Codex and displayed the history. Killing its isolated process with the terminal open immediately showed Error and the Resume card. Resuming restored the history again. See `candidate-normal-live-attach.png`, `candidate-connected-exit.png`, and `candidate-connected-resumed.png`. |
| Normally stopped chat | Passed | Android Stop removed the unpinned chat from Active. Projects retained it, and the action sheet and terminal recovery card both offered Resume. Tapping Resume restored the existing history. See `candidate-stopped-active.png`, `candidate-stopped-projects.png`, `candidate-stopped-resume-action.png`, `candidate-stopped-terminal.png`, and `candidate-stopped-resumed.png`. |
| Crashed mission member with another member live | Passed | The mission feed and switcher showed Error for the failed member while the peer was idle and live. Opening the failed member for the first time showed the terminal recovery card. Per-member Resume restored its process with the same Runner session and Codex key. The mission still had two members and the peer retained its original session and Codex key. See `candidate-mission-agent-switcher.png`, `candidate-mission-agent-resume.png`, and `candidate-mission-both-live.png`. |
| Mission-level Stop and Resume | Passed | Stop was available from Sessions and the terminal menu while the selected member had crashed and its peer was live. The mission feed's Stop action stopped the mission, then its menu offered Resume mission. Android Resume mission restored both members to running as verified by the host CLI. See `candidate-mission-sessions-stop.png`, `candidate-mission-stop-while-peer-live.png`, `candidate-mission-stopped.png`, and `candidate-mission-resume-action.png`. |
| Ended shell | Passed | Android attached to a disposable shell before its scheduled normal exit. It changed to “Session ended” with Back. The overflow offered neither Stop nor Resume, and the shell no longer appeared in Projects. See `candidate-shell-running.png`, `candidate-shell-ended.png`, `candidate-shell-ended-menu.png`, and `candidate-shell-ended-projects.png`. |
| Non-resumable crashed conversation | Passed | A disposable Codex chat was killed before any turn. The host confirmed Error, no saved conversation key and `resumable=false`. Projects kept its error glyph and offered neither Stop nor Resume. Opening showed “Session ended” with Back and retained the error glyph. See `candidate-nonresumable-projects.png`, `candidate-nonresumable-no-action.png`, and `candidate-nonresumable-ended.png`. |

The live emulator checks used real process exits and verified the resulting Android controls and conversation continuity. Exact RPC ordering, duplicate request coalescing, forced `notRunning` and `notFound` attach races, refresh failure, stale host results and split-pane reorder were JVM-only cases in the coder's passing 289-test suite. Physical devices, the foldable AVD and Relay were outside the selected live scope.

### Setup attempts

The first disposable emulator launch rejected an unsupported SD-card flag. The next two attempts left ADB offline. Kernel output identified an early mount panic with the modified SD-card setting. Restoring the stock `runner_phone` configuration in a private AVD definition and using a separate clean AVD directory for each APK booted successfully. The initial candidate pairing attempt denied the local network permission during the prompt transition. Reopening the prompt and granting the permission completed direct pairing. An initial attempt to acknowledge the error from the desktop background had no effect. Activating the verified desktop dev window allowed the view acknowledgement to reach Android. Evidence filenames refer to private, redacted run files.

### Cleanup

Stopped the test mission and archived it and all three QA chats. The dev CLI listed all three archived chats before the disposable roles, crew and project were removed. The chats then disappeared from the CLI archive list. Four synthetic Codex conversation files were present before operator teardown, and the redacted QA evidence was retained separately. Revoked both test grants, cleared the separate candidate guest's Android app data, stopped both QA emulator launches, unregistered the temporary macOS bundle, and removed the guest directories and pairing transcripts. Verified zero live QA sessions, grants or QA emulator processes.

The operator confirmed the isolated host had zero sessions, active missions, projects and grants. The disposable desktop app, daemon, LAN listener and local Responses fixture were stopped. The desktop wrapper was unregistered and the QA lock was released.
