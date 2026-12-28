# Mission Feed attachment counts

On 2026-12-28, tested the uncommitted Feed changes on `fix/hide-feed-attachment-counts` at `4386a8d` with a Compact API 37 phone emulator in portrait and an isolated macOS Runner 0.22.3 dev host over LAN. The installed debug APK matched the build (SHA-256 `d723f34c902fe25ce3bcd995202c37949eefd449c49c019c394bc67f200ae4a9`). The source and test diff before this record had SHA-256 `00bd42084dd7556022341d6a62c85f6bae2fd3686a9aeb34c9026e78084bf3d5`.

| Check | Result | Observed |
| --- | --- | --- |
| First `make verify` | Failed | Zig aborted in `buildTerminal`. |
| Retry with a fresh Zig cache | Passed | Debug build, 255 JVM tests, lint with 27 warnings and no errors. The projection test covered empty and whitespace-only captions. |
| Open Feed after `make emu` | Passed | Four posts produced three message cards. The file-only post was hidden. The caption kept its bold text between two plain messages, with no count chip. |
| New posts while viewing Feed | Passed | An image-only post added no row. An image with a caption added one text card at the end. Back returned to Projects. |

Screenshots are in `/tmp/runner-feed-qa.POZXcuox/feed.png` and `/tmp/runner-feed-qa.POZXcuox/live-feed.png`. Archived the empty-roster test mission, forgot the host, revoked the only test device, stopped the emulator and isolated daemon, and released the QA lock.
