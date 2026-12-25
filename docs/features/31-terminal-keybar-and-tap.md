# Spec: Terminal Key Bar `...` Alignment and Canvas Tap Behavior (#31)

- **Tracking issue:** [yicheng47/runner-android#31](https://github.com/yicheng47/runner-android/issues/31)
- **Branch:** `fix/31-terminal-keybar-and-tap`
- **Status:** Draft spec ready for implementation on this branch.

## Goal

Fix two terminal input UX issues observed on live sessions so Runner Android matches Runner's mobile companion behavior across compact phone portrait, landscape, and wide/unfolded viewports:

1. **Key bar `...` ("More keys") horizontal alignment:** Place the `...` toggle cleanly inside the evenly distributed key strip between the leading Draft button and trailing Keyboard button instead of crowding it `6 dp` against the Keyboard button.
2. **Terminal canvas tap behavior:** Stop tapping the terminal output canvas from raising the soft keyboard, restricting soft-keyboard opening to explicit triggers (Keyboard button, Draft button, or **Settings → Terminal → Keyboard on open**).

## 1. Key Bar `...` Alignment (`ui/terminal/InputChrome.kt`)

### Current behavior

In `KeyBar` (`InputChrome.kt`), `visibleKeys` (`esc`, `^C`, `ctrl`, `tab`, `paste`, `return` for Agent; `tab`, `ctrl`, `alt`, `^C`, `^D`, `|` for Shell; or the 7 expanded `moreKeys`) render inside `BoxWithConstraints(Modifier.weight(1f))` with `Row(horizontalArrangement = Arrangement.SpaceEvenly)` (or per-key `Modifier.weight(1f)` when `more == true`). The `...` (`RunnerIcons.MoreHoriz`) toggle is rendered as a sibling `Box` **outside** that container with `Modifier.padding(end = 6.dp).size(38.dp)` directly before the trailing Keyboard `IconButton`.

Because `Arrangement.SpaceEvenly` puts equal whitespace before the first key, between every adjacent key pair, and after the last key (`return`), `...` ends up with a wide asymmetric gap on its left and only `6 dp` on its right—crowded directly against the Keyboard button, especially on wide/unfolded and landscape viewports. The same asymmetry appears when `more == true` because the 7 expanded keys divide `weight(1f)` evenly while `...` stays fixed `6 dp` from the Keyboard button.

### Target behavior

1. **Unified evenly distributed strip:** When `moreKeys != null`, include the `...` ("More keys") toggle in the same evenly spaced key strip between the leading Draft (pencil) button and trailing Keyboard button in **both** floating (keyboard down, `50 dp` capsule) and docked (keyboard up, `44 dp` bar) modes, and in **both** the main key row (`more == false`) and the expanded extra-keys layer (`more == true`).
2. **Symmetric spacing across widths:** Spacing from Draft → first key, between adjacent keys (including last key → `...`), and from `...` → Keyboard must look balanced and symmetric across `360 dp` compact phones, `412 dp` phones, landscape, and wide/unfolded viewports (`>= 600 dp` width), with no text wrapping, icon clipping, or crowding.
3. **Vertical centering:** Keep all text labels (`esc`, `^C`, `ctrl`, `alt`, etc.), key icons, `...`, Draft, and Keyboard icons vertically centered along the bar's midline.
4. **Compact active indicator:** When `more == true`, constrain the `colors.accentTint` highlight around `...` to a compact circle or pill (`~36–38 dp`) centered inside its evenly spaced slot so it does not stretch into a wide bar on wide/unfolded screens. Keep armed `ctrl`/`alt` pills similarly compact.
5. **Overflowing customized key rows:** Users can add extra tokens in **Settings → Terminal → Key row**. When a customized main row fits within the available width (including default 6-key Agent/Shell rows plus `...`), distribute all keys and `...` evenly without scrolling; when a long custom row exceeds available width and scrolls horizontally, keep `...` reachable cleanly without clipping or colliding with the Keyboard button.
6. **`needs_you` unchanged:** When `moreKeys == null` (`up`, `down`, `return`, `esc`), omit `...` and keep the 4 answer keys evenly spaced between Draft and Keyboard.
7. **Independent hit targets & semantics:** Preserve independent click/toggle handling, semantics (`Role.Button`, `R.string.terminal_key_more`, `R.string.terminal_keyboard_show` / `R.string.terminal_keyboard_hide`), repeating arrow gestures, and disabled dimming (`enabled == false`).

## 2. Terminal Canvas Tap Behavior (`ui/terminal/TerminalScreen.kt`, `terminal/view/TerminalView.kt`)

### Current behavior

`TerminalPaneBody` (`TerminalScreen.kt`) wires `it.onTap = { view.keyboard(true) }` on `TerminalView`. In `TerminalView.onSingleTapUp`, any tap that does not dismiss an active selection `ActionMode` or open an `http`/`https` link calls `performClick()` → `onTap()` when `live == true`. As a result, tapping the terminal canvas raises the soft keyboard on plain non-mouse terminals and even immediately after forwarding a mouse-captured click (`engine.capturesMouse()`).

### Target behavior

1. **Canvas tap never raises the soft keyboard:** Remove the `onTap = { view.keyboard(true) }` wiring so tapping the terminal canvas never calls `view.keyboard(true)` or `InputMethodManager.showSoftInput`—neither in plain shells/agent chats nor in mouse-captured full-screen TUIs. Remove the unused `onTap` callback from `TerminalView` if no other caller exists.
2. **Preserve all non-keyboard canvas tap actions:**
   - Tapping while a text-selection `ActionMode` is active still dismisses the selection (`actions?.finish()`).
   - Tapping an eligible `http`/`https` OSC 8 or detected URL still opens it via `Intent.ACTION_VIEW` without raising the keyboard.
   - Tapping while `controller.interactive && engine.capturesMouse()` still sends the mouse left-click bytes (`controller.send(engine.click(col, row))`) without raising the soft keyboard.
3. **Explicit soft-keyboard triggers only:** The soft keyboard opens only via:
   - The Keyboard toggle button in `KeyBar` (raises when down, hides when up).
   - The Draft (pencil) button in `KeyBar` (opens `DraftPanel` and focuses its editor).
   - **Settings → Terminal → Keyboard on open** when enabled (session opens with the soft keyboard raised; stays down when disabled, which is the default).
4. **Preserve hardware keyboard, scroll, selection, and Live IME:**
   - Keep `TerminalView` focusable (`isFocusableInTouchMode = true` and `view.requestFocus()` on live attach in `TerminalPaneBody`) so attached hardware keyboards continue typing directly without implicitly popping up the soft keyboard.
   - Verify on Android that touching or focusing `TerminalView` without calling `showSoftInput` does not implicitly raise Gboard/Samsung Keyboard.
   - Preserve long-press text selection + Copy/Paste, vertical scroll/fling/wheel and mouse-wheel routing, and Live CJK IME composition once the user raises the soft keyboard via the Keyboard button.
5. **Accessibility & Lint hygiene:** Keep `TerminalView.performClick()` calling `super.performClick()` cleanly so Android Lint (`ClickableViewAccessibility`) and accessibility actions stay clean without raising the soft keyboard.

## Localization & Exclusions

- **Localization:** No new user-facing copy is required. If any string resource is added or modified, update both `app/src/main/res/values/strings.xml` and `app/src/main/res/values-zh-rCN/strings.xml` so `LocalizationResourceParityTest` stays green.
- **Exclusions:** No redesign of `DraftPanel`, the `50 dp` terminal top bar, Draft/Keyboard end-button iconography, or `TerminalSettingsScreen`'s key-row editor; no desktop (`runner`), protocol, or M5 Expanded two-pane foldable changes.

## Verification Matrix

| Behavior | Check |
| --- | --- |
| Key bar layout & overflow math | Pure-JVM tests covering any extracted key-bar slot/overflow layout helpers plus existing `TerminalEngineTest` and `TerminalInputTest` (`make verify`). |
| Canvas tap & mouse-click boundary | Pure-JVM tests covering tap/mouse dispatch logic where testable without Android framework, plus static verification that no `onTap` → `keyboard(true)` path remains (`make verify`). |
| Live emulator QA (`runner_phone`, API 37) | Against a live dev Runner agent chat and shell in **portrait** (`360 dp` / `412 dp`) and **landscape** (wide bar), in Runner Dark and Runner Light: verify `...` is symmetrically spaced with the key row in floating and docked states and in both main and expanded layers; verify compact expanded `...` highlight, independent `...` and Keyboard taps, repeating arrows, Shift+Tab, Ctrl+R, and an overflowing custom key row; verify repeated canvas taps keep the soft keyboard down on both plain terminals and mouse-captured TUIs while selection dismiss, link opening, and mouse-captured clicks still work; verify Keyboard button, Draft button, Live typing/CJK IME once raised, and **Keyboard on open** ON all work cleanly. |
