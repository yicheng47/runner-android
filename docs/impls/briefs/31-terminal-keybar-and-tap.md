# #31: Fix Terminal Key Bar `...` Alignment and Canvas Tap Keyboard Raise

Implement [issue #31](https://github.com/yicheng47/runner-android/issues/31) per `docs/features/31-terminal-keybar-and-tap.md`.

## 1. Starting point

- **Issue / PR / Branch:** `#31` / draft PR [#33](https://github.com/yicheng47/runner-android/pull/33) / `fix/31-terminal-keybar-and-tap` from `origin/main` @ `b19d34f` (branch currently at `1f64642` with the spec and brief).
- **Worktree:** `.worktrees/fix-31-terminal-keybar-and-tap` (keep root `main` untouched; sibling branch `fix/32-smooth-host-switching` exists in `.worktrees/fix-32-smooth-host-switching`—do not touch it).
- **Authorized crew:** `neon trio` (`coder`, `reviewer`, `qa`).
- **Docs on branch:** Keep `docs/features/31-terminal-keybar-and-tap.md`, this brief (`docs/impls/briefs/31-terminal-keybar-and-tap.md`), and the QA run record (`docs/tests/runs/31-terminal-keybar-and-tap-emu.md`) together on this branch.
- **Public repo hygiene:** Keep code, docs, tests, PR body, and QA records free of private repo names/links, absolute home-directory paths, hosted service internals, personal handles, live codes, and credentials.

## 2. Outcome

Implement `docs/features/31-terminal-keybar-and-tap.md`:

1. **Key bar `...` alignment (`ui/terminal/InputChrome.kt`):**
   - Move the `...` ("More keys") toggle into the same evenly spaced key strip as `visibleKeys` between Draft and Keyboard in floating (`50 dp`) and docked (`44 dp`) layouts, in both the main row and the expanded `...` layer.
   - Ensure symmetric spacing across `360 dp`, `412 dp`, landscape, and wide/unfolded viewports with centered vertical alignment, compact active `accentTint` highlight around `...` when expanded (and around armed `ctrl`/`alt`), usable horizontal scrolling if a user configures an overflowing custom key row, and unchanged `needs_you` (`moreKeys == null`) behavior.
2. **Canvas tap never raises the soft keyboard (`ui/terminal/TerminalScreen.kt`, `terminal/view/TerminalView.kt`):**
   - Remove `it.onTap = { view.keyboard(true) }` (and unused `TerminalView.onTap` if unreferenced) so tapping the terminal output canvas never raises the soft keyboard in either plain terminals or mouse-captured TUIs.
   - Preserve selection dismissal, `http`/`https` link taps, mouse-captured left clicks (`controller.interactive && engine.capturesMouse()`), hardware-keyboard focus without implicit IME popup, long-press selection/copy/paste, scroll/fling/wheel, explicit Keyboard and Draft buttons, **Keyboard on open**, and Live CJK IME once raised.
3. **Localization & exclusions:** If any string resource changes, update both `values/strings.xml` and `values-zh-rCN/strings.xml`. No Draft panel, header, end-button icon, desktop, protocol, or M5 foldable changes.

## 3. Read first

1. `AGENTS.md`, `docs/features/31-terminal-keybar-and-tap.md`, `docs/tests/README.md`.
2. `app/src/main/java/com/wycstudios/runner/android/ui/terminal/InputChrome.kt`.
3. `app/src/main/java/com/wycstudios/runner/android/ui/terminal/TerminalScreen.kt`.
4. `app/src/main/java/com/wycstudios/runner/android/terminal/view/TerminalView.kt`.
5. `app/src/main/java/com/wycstudios/runner/android/ui/settings/TerminalSettingsScreen.kt`.
6. `app/src/test/java/com/wycstudios/runner/android/terminal/TerminalEngineTest.kt` and `app/src/test/java/com/wycstudios/runner/android/terminal/view/TerminalInputTest.kt`.

## 4. Checks

1. **Automated (`coder`):** Add/update focused JVM unit tests covering any extracted layout/tap logic alongside existing terminal and localization suites. Run `make verify` and `git diff --check` with zero errors.
2. **Review (`reviewer`):** Inspect the candidate diff (branch, revision, uncommitted patch SHA-256), verify `KeyBar` layout at `360 dp` and wide/landscape widths, confirm no implicit IME-on-tap path remains, check public-repo hygiene, and name exact live checks for `qa`.
3. **Live emulator QA (`qa` — after clean review, on `runner_phone` API 37):**
   - If `runner_phone` is not already in `~/.android/avd`, create a disposable `runner_phone` AVD under `/tmp/runner-android-qa-31-avd` with `avdmanager` using the already-installed `system-images;android-37.0;google_apis_ps16k;arm64-v8a` image (do **not** download SDK packages), then launch it via the [disposable macOS app bundle setup](../../tests/README.md#built-in-computer-use-on-macos) and install the exact reviewed Debug APK with `make emu DEVICE=<emulator-serial>` (verify APK SHA-256).
   - Coordinate the shared dev Runner under `script/qa-lock` per [Shared dev Runner](../../tests/README.md#shared-dev-runner) (ask the mission operator to provide dev Runner and wait for confirmation before touching dev Runner).
   - Verify on a live agent chat and live shell in **portrait and landscape**, Runner Dark and Runner Light:
     - **Key bar `...`:** Evenly spaced between Draft and Keyboard in floating and docked states and in main and expanded `...` layers; compact expanded `...` highlight; `...` and Keyboard act independently; arrows/Shift+Tab/Ctrl+R work; overflowing custom key row stays usable (restore defaults afterward).
     - **Canvas tap:** With **Keyboard on open** off, repeated canvas taps keep the soft keyboard down on plain terminals and mouse-captured TUIs; selection dismiss, web link open, and mouse-captured clicks still work; Keyboard button raises/hides soft keyboard cleanly and Live typing works; Draft button and **Keyboard on open** ON still raise the keyboard (restore preference afterward).
   - Clean up QA sessions/settings, stop the QA emulator, unregister its `.app` bundle, and remove `/tmp/runner-android-qa-31-avd`. Record results in `docs/tests/runs/31-terminal-keybar-and-tap-emu.md` (screenshots under `/tmp/runner-android-qa-31/`).

## 5. Handoffs & Authorization

- **Crew:** `neon trio` (`coder` → `reviewer` → `qa` via Runner messages with exact commit/patch and APK SHA-256).
- **Authorization:** Default `AGENTS.md#crew-missions` rules apply—work in `.worktrees/fix-31-terminal-keybar-and-tap` on `fix/31-terminal-keybar-and-tap`, commit (keep implementation, spec, brief, and QA run record together on the branch, folding brief-only edits cleanly), push to `origin/fix/31-terminal-keybar-and-tap`, update draft PR [#33](https://github.com/yicheng47/runner-android/pull/33) with `Fixes #31` and validation evidence, mark PR #33 ready for review (`gh pr ready 33`), drive CI green, and stop for maintainer review and merge. Do not merge, tag, cut a release, or run `make device`.
