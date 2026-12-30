# Android #17 — Photos in terminals and Mission Feed

## Starting point

Work only in the mission's absolute working directory, the Android linked worktree `.worktrees/feat-17-photo-attachments` on `feat/17-photo-attachments`. Confirm with `git rev-parse --show-toplevel`. Base `origin/main` is `6fe9aac5ace2e6184a9a8c3f1ea85f79fbf4a207`. Keep the operator's uncommitted spec, plan, index entries and brief with this feature. Leave all other checkouts unchanged.

## Outcome

[Android #17](https://github.com/yicheng47/runner-android/issues/17) currently has text-only input and can lose image-only events. The maintainer chose **A**, the iOS-style + menu in Live and Draft, and requested Android design alignment with iOS. The design questions are resolved. Read AGENTS.md, docs/tests/README.md, [the spec](../../features/17-photo-attachments.md) and [the plan and check matrix](../17-photo-attachments.md).

Inspect Pencil through MCP. Use `runner/android/specs/17-photo-attachments.pen` frame `q3H4f` with `wYzAu`, `jfjt5` and `bY5Z5`. Use the updated Android product canvas `runner/android/runner_android.pen` frames `NWVS6`, `egqlJ`, `jbtP8`, `Xw5zS`, `ZuW4c`, `qTOaB`, `VBNHb` and `E8okda`. Match the shipped iOS tag `ios/0.1.0-16` and the approved Android frames over old mockups. Compare iOS Photos.swift, PhotoPreparation.swift, PhotoDraft.swift, TerminalView.swift, MissionComposerBar.swift and docs/features/1-remote-images.md. In Android start with HostClient, HostStore, TerminalScreen, InputChrome, MissionScreen, MissionProjection, RunnerIcons and the fixture importer.

- Add system photo picker, camera, clipboard and IME image input. Review before pasting into the correct controlled session. Paste paths once without Return, preserve the editor and continue typing. Keep configured keys in Draft and Live at the end. Remove the ordinary Draft hint. Use the framed shell symbol in Sessions and pane identity as requested. Preserve Android entry preferences, split-tab and agent marks, keyboard handling, gesture momentum and existing control gates.
- Support photo-only and captioned Feed posts, on-demand viewing, recipients via + and @, the existing ability to select multiple members, and separate text-only answers. Keep unsupported hosts usable. Test the actual protocol, caps, resize choice, progress, cancel, errors, stale destinations, uncertain outcomes and configuration continuity. No general files, desktop changes, changes to iOS, unrelated redesign or Expanded layout.
- Keep changes focused. Ask the operator through Runner for any new product decision or blocker. Do not open other agent sessions.

## Handoffs and checks

1. Coder implements and tests, including pinned image fixtures via `make fixtures`, JVM regressions, `make verify` and `bash scripts/verify-16k-apk.sh app/build/outputs/apk/debug/app-debug.apk`. Send reviewer the base, revision, manifest including new files, patch SHA-256, APK SHA-256, results and gaps via Runner.
2. Reviewer inspects that exact candidate and reports concrete findings and required checks. Review input order, routing, capability gates, lifecycle, limits, privacy, design and localization. Only coder fixes product code. Repeat affected checks and review after changes.
3. After clean review, QA asks the operator through a Runner mission question to reserve the emulator and provide the dev Runner. Wait before launching an AVD or touching the host. The operator owns the desktop lock and dev app. Follow docs/tests/README.md, including the disposable macOS emulator bundle for built-in computer use. Use `runner_phone` (Compact Pixel 9, API 37, 16 KB) then `runner_fold` for actual cover and posture transitions, one at a time. Use `make emu DEVICE=<emulator-serial>` and verify candidate identity. No SDK installs, personal accounts, installed Runner, pre-existing sessions or physical devices.
4. QA runs the matrix against a real isolated dev host over direct LAN with disposable photos, chats, shells and mission data. Compare emulator captures against the approved controls, including 360–412 dp widths, keyboard, dark and light. Confirm the inserted paths at the prompt before any Return and inspect the resulting post on the host. Preserve redacted evidence in a private temp directory. Record identity, attempts, failures, skips and results in docs/tests/runs/17-photo-attachments-runner-phone.md. Return failures to coder. Retire only test data and grants, stop QA emulators and notify the operator by mission question for host teardown and lock release.

## Authorization

The maintainer authorized Runner `neon trio` for the Android catch-up. After clean review and live QA, commit on this branch, push, open a non-draft PR against main with `Fixes #17` and drive CI green. Report outstanding gaps honestly and stop for maintainer review. No force push, merge, release or device deployment. Keep private design assets, paths and test data out of public materials.
