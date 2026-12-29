# Recover crashed Android chats and mission agents

## Starting point

[Runner Android #36](https://github.com/yicheng47/runner-android/issues/36) includes the reproduction and host contract. Branch `fix/36-session-resume` starts at `origin/main` commit `da2a2dc0fcebd2357def2b15865bfc711ccfe913`. Work only in the mission's absolute working directory, the linked Android worktree `.worktrees/fix-36-session-resume` (`git rev-parse --show-toplevel`). Follow AGENTS.md and docs/tests/README.md.

## Outcome

After reconnecting or opening Android following an agent exit, a saved conversation with status `error` and `resumable=true` can show Stop or repeat a failed attachment via Retry. Reproduce on the base. A fresh overview alone must be enough for correct recovery, even without a local terminal closed event.

- Keep the error visible. Treat an exited chat or mission agent as having no live terminal. Offer the existing Resume action when the conversation is resumable, both in the terminal and applicable Sessions actions. Check Active vs Projects, unread and pinned cases. Preserve access to the saved conversation and avoid treating it as a running process.
- Resume the same session explicitly. No silent new conversations, duplicate requests or attachment loops. Attach only after successful resume or fresh host state showing a live process. If attach races an exit and returns `notRunning`, refresh and recover, including if refresh fails. Distinguish `notFound` and transient connection errors. Avoid stale results after switching sessions or hosts.
- Protect normal live attach, stopped chat recovery, non-resumable conversations, ended shells, mission-level status and other panes. Reuse existing UI and localization. No redesign, host or protocol changes, archive/close work, composer, telemetry or scrolling changes.

## Read first

In `app/src/main/java/com/wycstudios/runner/android/` inspect `ui/terminal/TerminalPresentation.kt`, `ui/terminal/TerminalScreen.kt`, `ui/sessions/SessionsProjection.kt`, `ui/sessions/SessionsScreen.kt`, `ui/missions/MissionScreen.kt`, `terminal/TerminalController.kt` and `stores/HostStore.kt` plus related tests. Check the desktop status and terminal admission contract linked in #36. Compare iOS HostStore and terminal recovery if helpful. The existing Android stopped screen is Pencil node `C77RC` and the mission agent screen is `jgSF1` on the project canvas. Read through Pencil only. If a new design is necessary, ask first.

## Checks and evidence

1. Coder adds deterministic JVM regressions for a fresh overview without an intervening close event, exit during attach and recovery, including the order and identity of resume and attach requests. Cover the guards and regressions above with the real state machines where possible. Run `make verify` and `bash scripts/verify-16k-apk.sh app/build/outputs/apk/debug/app-debug.apk` with the installed SDK and NDK.
2. After clean review, use Compact `runner_phone` (Pixel 9, API 37, 16 KB) and `make emu DEVICE=<emulator-serial>`. Follow docs/tests/README.md, including its disposable emulator app setup if using macOS computer use. QA asks the operator via a Runner mission question for the shared dev Runner before live host checks. Wait for the operator to acquire the lock and provide the disposable host. Use only disposable QA sessions and grants on that host. Never touch installed Runner, existing sessions or personal accounts.
3. Verify with a real dev host on a direct route. Open a resumable chat after an exit on a fresh connection. Confirm Resume continues the original conversation with a recognizable test marker, unchanged identity and no duplicate. Exercise a mission agent, an exit after opening, normal running attach, stopped recovery and ended shell. Compare fresh vs already connected states. Confirm error visibility and available actions. Distinguish live checks from injected races. Report any missing fixture or blocker honestly.
4. QA records attempts, candidate and results in `docs/tests/runs/36-session-resume-runner-phone.md`. Keep redacted raw evidence under a private temporary directory, preserve failures and mark skips. Clean up QA-created sessions, trust and emulator resources. Signal teardown via a mission question so the operator can retire the host and release the lock. Keep private data and local paths out of public material.

## Handoffs and authorization

The maintainer approved Runner `neon trio` for this Android catch-up. Coder owns the implementation, tests, checks and branch including this brief. Pass the exact candidate (base, revision, diff hash, file manifest including new files, APK hash and any gaps) via Runner to reviewer. Reviewer checks status and action eligibility, ordering, session identity and regressions and names live checks. QA tests that same candidate after clean review. Return findings to coder and repeat affected review and checks. Follow the repository workflow through an open non-draft PR fixing #36 and green CI. Stop before merge or release.
