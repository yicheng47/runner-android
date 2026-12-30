# Android photo transfer and iOS design alignment

[Issue #17](https://github.com/yicheng47/runner-android/issues/17) · [Behavior and Pencil frames](../features/17-photo-attachments.md) · [Crew brief](briefs/17-photo-attachments.md)

## Contract first

Check the public [terminal](https://github.com/yicheng47/runner/pull/1804) and [Feed](https://github.com/yicheng47/runner/pull/1897) contracts against the local desktop checkout. Import the image subset of the companion v1 fixtures from `4e4839f3fd18790d356a1f607e1c5276ea4c06a3` via `scripts/copy-companion-fixtures.py` and `make fixtures`. Use the iOS build 16 importer as the list. Preserve unrelated pins, vectors and compatibility tests. Verify reproducible import and review the diff.

Extend companion types and dispatch in `services/connection/HostClient.kt`. Validate live features and the original channel generation at dispatch for every request. Bind transfers to the originating computer and destination. Use the existing encrypted connection.

| Operation | Features | Request |
| --- | --- | --- |
| Terminal | `upload`, `terminalPasteUploads` | Set `uploadStart.terminalSession` and finish with one `terminalPasteUploads` for that session and ordered IDs. |
| Feed | `post`, `upload`, `postAttachments` | Omit the terminal binding. Send ordered IDs on one `post` with mission, text and recipients. Omit uploads on plain posts. |
| View | `postAttachments` | Fetch by mission, event, host attachment index, variant and offset. Read support is independent of posting. |

Start each item with name, size and media type. Use acknowledged sequential chunks up to the smaller of the host chunk size and 64 KiB raw, rejecting zero progress. Allow time for image requests without changing unrelated timeouts. Keep staged IDs through final delivery. Before final dispatch, abort by cancelling known IDs on the original channel where possible. Recheck the target, recipient and permission before completion. Distinguish explicit rejection from uncertain delivery after dispatch.

## Android integration

1. Reuse existing state owners in the stores and terminal session. Keep ordered items, preparation, transfer progress and retry state scoped to the original review or mission draft across Activity recreation. Release grants and temporary files when finished. Keep media out of saved state and logs. Handle late picker results, channel changes and cancellation without redirecting work.
2. Use the same image preparation and explicit paste behavior in `ui/terminal/TerminalScreen.kt`, `InputChrome.kt`, the terminal input connection and `ui/missions/MissionScreen.kt`. Route ordinary text to its current editor. Use Android platform APIs and existing dependencies where practical. Avoid duplicate processing through clipboard and IME callbacks.
3. Follow the screen references for Live, Draft, Feed and recipients. Localize visible strings and accessibility actions. Use a framed prompt only at shell identity sites in `ui/components/RunnerIcons.kt` and consumers. Preserve other uses of the bare terminal glyph. Review the resulting mark at list and pane sizes.
4. In `MissionProjection.kt` and Feed rendering, retain attachment metadata for new and paginated rows. Reserve stable thumbnail space. Validate offsets, total length, chunk limits, progress, EOF and decoded dimensions. Bound concurrent reads and cache by computer, mission, event, attachment index and variant. Cancel obsolete requests and clear host previews on forget or sign-out. Prioritize the selected original.
5. Update affected architecture and test notes, including stale instructions for the pencil button, Draft hint and recipient pill. Keep spec, plan, brief and redacted test record with the change.

## Verification

| Behavior | Automated coverage | Live coverage |
| --- | --- | --- |
| Companion compatibility | Golden requests, replies, partial capabilities, legacy counts, invalid chunks, dispatch after route replacement | Real dev host over direct LAN. Check older-host behavior with injected feature sets if an older host is unavailable. |
| Acquisition and preparation | Orientation, order, mixed paste, exact byte and pixel boundaries and one over, rejection and explicit resize | System picker, camera, cancel or denial, clipboard, keyboard paste, add, remove and preview. |
| Input and session identity | Control loss, answering, late result after switching panes, cancellation, retry, ambiguous final response, no implicit Return | Live chat, shell, mission member and selected split pane. Inspect the prompt and subsequent text. Check Draft cursor, Send once, Live, Cancel, custom keys, IME and read-only. |
| Feed | Leading address, unavailable recipients, plain, photo-only and captioned posts, text-only answers, event deduplication and pagination | Post to the crew and selected members. Check the received order, thumbnail loading, viewer zoom, swipe, retry and scroll restoration. |
| Compact UI and continuity | Retained selection, destination and transfer identity across recreation | Compare phone and cover with Pencil in dark and light. Check shell versus split icons, font scale, Chinese input, rotation and folding during selection and transfer. Verify no duplicate delivery or new session. |

Run `make verify` and `bash scripts/verify-16k-apk.sh app/build/outputs/apk/debug/app-debug.apk`. Follow the [live QA procedure](../tests/README.md) and record precise coverage, results and gaps in `docs/tests/runs/17-photo-attachments-runner-phone.md`. Separate live evidence from injected checks.
