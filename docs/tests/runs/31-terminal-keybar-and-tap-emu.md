# #31 Terminal key bar and canvas tap emulator QA

## 2026-12-25 · Reviewed candidate 25b1386

**Failed.** At 360 dp and 412 dp, the expanded More keys background overlaps the Keyboard background in the floating bar. The icons remain separate and the controls respond independently. The 916 dp landscape layout has clear space between the highlights.

| Candidate | Identity |
| --- | --- |
| Repository and branch | `yicheng47/runner-android` · `fix/31-terminal-keybar-and-tap` |
| Base and reviewed revision | `b19d34f06a6957993c298d2bb370ee324c5f0b27` · `25b1386d8fb1db35134ee43db0fa14079af7c330` |
| Uncommitted candidate patch | Empty · SHA-256 `e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855` |
| Installed APK | `app/build/outputs/apk/debug/app-debug.apk` · SHA-256 `19a485663a6206e17012366fe80301d512056e8fc655b45d1924ec939a2765fb` · Runner Android 0.1.0, version code 1 |
| Desktop host and agent | macOS 26.6.2 (25G83), arm64 · dev Runner and Runner CLI 0.22.3 · Codex CLI 0.180.0 |
| Android fixture | Disposable `runner_phone`, Pixel 8 profile · Android 17 API 37, Google APIs 16 KB ARM64 image revision 7, build `CE2A.260420.051.A3` · Emulator 37.3.10.0, ADB 37.0.3, Android SDK Command-line Tools 22.0 · Gboard 17.2.2.895242737 |
| Viewports and route | 360 × 800 dp and 412 × 916 dp portrait, 916 × 412 dp landscape · Runner Light and Runner Dark · direct LAN to the operator-provided dev host under the shared QA lock |

The operator supplied the dev Runner and acquired the lock. QA built and launched the reviewed candidate with `make emu DEVICE=emulator-5580`. The SHA-256 of the package read back from its installed base APK matched the handoff and was rechecked after the emulator restarted. Android reported Runner's `MainActivity` in the foreground. The emulator ran from the disposable macOS app bundle. A native tap opened the pairing screen before QA used computer control for terminal interactions. The isolated sessions were a direct Codex chat and a shell running local fixtures that echoed input and mouse events. Android window and IME state and dev CLI screen captures corroborated visible results.

## Results

Evidence files are in the local run directory `/tmp/runner-android-qa-31/`.

| Check | Result | Observed and evidence |
| --- | --- | --- |
| Default key strip alignment | Passed | On the live shell and agent, icons and labels were vertically centered and the More keys icon occupied an evenly spaced slot in the main and expanded rows. Checked at 360 dp, 412 dp, and 916 dp in both palettes, floating and docked. Representative files are `shell-dark-360-floating-main.png`, `agent-light-412-docked-main.png`, `shell-light-916-docked-main.png`, and `agent-dark-916-floating-expanded-strip.png`. |
| Expanded highlight clearance at compact widths | Failed | The two floating background shapes intersect at 360 dp and 412 dp. Reproduced on the shell and agent in Runner Light and Runner Dark while the keyboard was down, with the pointer away from the strip. See `shell-light-360-overlap-device.png`, `shell-dark-360-floating-expanded-overlap.png`, `agent-dark-360-floating-expanded-overlap.png`, and `agent-light-412-floating-expanded-overlap.png`. |
| Wide expanded and armed highlights | Passed | The expanded highlight stayed compact and separate from Keyboard at 916 dp with Gboard hidden or docked. Armed Ctrl and Alt each had a compact highlight at 360 dp. See `agent-dark-916-floating-expanded-strip.png`, `shell-light-916-docked-expanded.png`, and `shell-dark-360-armed-ctrl-alt.png`. |
| Independent More keys and Keyboard controls | Passed | More keys changed the layer without raising or hiding Gboard. Explicit Keyboard showed and hid Gboard from the floating and docked strips. See `agent-light-360-default-docked-expanded.png`, `agent-360-explicit-hide.png`, and `agent-360-explicit-show.png`. |
| Configured overflow and fitting row | Passed | Added five Agent keys at 360 dp. The floating and docked strips scrolled to the complete last key and ellipsis while Keyboard stayed fixed. The ellipsis opened and collapsed the expanded row. After reset, a horizontal drag did not move the fitting default Shell row. See `agent-360-overflow-floating-end-after-taps.png`, `agent-360-overflow-docked-end.png`, `agent-360-overflow-docked-after-collapse.png`, `key-rows-restored.png`, and `shell-dark-360-fitting-row-after-swipe.png`. |
| Arrow repeat, Shift+Tab, and Ctrl+R | Passed | On the live shell fixture, holding each arrow produced 5–6 events and the counts were stable after release. Shift+Tab and Ctrl+R each produced one matching event. See `shell-key-events.jpg` and `key-event-counts.txt`. |
| Plain canvas taps and hardware focus | Passed | Repeated taps in the agent and shell kept the software keyboard down with Keyboard on open off, including after explicitly closing Gboard. With the emulator hardware keyboard enabled, the shell ran the expected fixture command typed from the native emulator window after canvas taps. See `terminal-keyboard-on-open-default-off.png`, `agent-360-overflow-floating-end-after-taps.png`, `shell-dark-916-tap-ime-stays-hidden.png`, and `agent-light-916-taps-ime-hidden.png`. |
| Mouse-captured canvas taps and wheel | Passed | The shell TUI counted both left clicks while Gboard stayed down. It also counted wheel events. Repeated with the touch-only AVD after explicitly closing Gboard in portrait and landscape. See `shell-mouse-click-ime-hidden.jpg`, `shell-mouse-wheel.jpg`, `shell-dark-412-touch-only-mouse-clicks-ime-hidden.jpg`, and `shell-light-916-mouse-taps-ime-hidden.jpg`. |
| Selection, clipboard, HTTPS and scrollback | Passed | Long press selected a word. A tap on the URL dismissed selection first, and an unselected tap opened `example.com` in Chrome. Copy and Paste put `QA31_COPY` at the live prompt. Drag and wheel scrolled through numbered output with Gboard down. See `shell-selection-actionmode.jpg`, `shell-selection-dismiss-before-link.jpg`, `shell-copy-confirmation.png`, `shell-copy-paste.jpg`, `https-browser-visible.jpg`, and `shell-scrollback-fling.jpg`. |
| Explicit keyboard, Draft and Keyboard on open | Passed | On the touch-only AVD, the Keyboard button showed and hid Gboard. With Keyboard on open enabled, entering a live chat from Sessions showed Gboard without a canvas tap. Draft opened a focused editor, and Send ran a harmless `echo` in the same shell and returned to Live. See `agent-360-keyboard-on-open.png`, `agent-360-draft-raises-gboard.png`, and `shell-dark-draft-sent-to-live.png`. |
| Live English and Pinyin | Passed | An English `qzx` marker stayed unchanged after a space. Backspace changed the Pinyin candidate list without adding Roman characters to the prompt. Partial selection left the next syllable pending, and completing it plus punctuation delivered `你好。`. Selecting the visible full-phrase candidate delivered `我们` in one action. See `agent-360-live-english-marker.jpg`, `agent-pinyin-backspace-before-commit.jpg`, `agent-pinyin-partial-candidate.png`, `agent-pinyin-committed-punctuation.jpg`, and `agent-pinyin-full-candidate-verified.jpg`. |
| Conditional `needs_you` and disabled row | Skipped | The isolated sessions did not expose a `needs_you` answer row or a disabled key strip during this run. |

## Reproduction

1. Use the default Agent or Shell key row in 360 dp or 412 dp portrait, with the software keyboard hidden.
2. Tap More keys to open the expanded layer. Move the pointer away and wait for the touch ripple to clear.
3. Compare the expanded ellipsis background with the trailing Keyboard background. Expected two distinct shapes with space between them. Observed overlapping tinted fills with a darker intersection. Both controls remained separately tappable.
4. Repeat at 916 dp landscape. The same two fills are visibly separate.

The first pairing setup attempted clipboard paste and Android reported an empty clipboard. QA then opened the normal Android pairing deep link as a setup step and confirmed the matching fingerprint through the Android UI. The first Keyboard attempt with the hardware keyboard enabled showed Gboard's hardware toolbar. The toolbar's Show on-screen keyboard action exposed the docked strip, and the touch-only AVD confirmed the explicit button by itself. The initial combined Copy/Paste batch preceded the selection toolbar settling, and the retry verified the copied marker after observing the toolbar at each step. One unverified Pinyin candidate tap produced a different phrase than intended. The retry captured the displayed full candidate before selecting it and verified the exact result.

## Cleanup

Restored default key rows, Keyboard on open off, Auto appearance, and English as the active keyboard. Archived the QA chat, stopped the QA shell and fixtures, and revoked only the disposable phone pairing. Restored the dev LAN configuration. Stopped the QA emulator, unregistered its macOS app bundle, removed the disposable AVD, and confirmed the emulator and test-session processes had exited. Notified the operator to tear down the shared dev Runner and release the QA lock. The run directory retains the screenshots and test fixtures outside the repository.

## 2026-12-25 · Reviewed candidate a786929

**Passed the scoped retest.** The More keys and Keyboard highlights have a clear gap at both compact widths, and the Draft and Keyboard circles fit within the floating capsule and docked strip. The earlier failed attempt above applies to `25b1386`.

| Candidate | Identity |
| --- | --- |
| Branch, base and reviewed revision | `fix/31-terminal-keybar-and-tap` · `b19d34f06a6957993c298d2bb370ee324c5f0b27` · `a7869294f0ef4b33ba98588c2b50b576fc282ac9` |
| Uncommitted product patch | Empty · SHA-256 `e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855` |
| Installed Debug APK | `app/build/outputs/apk/debug/app-debug.apk` · SHA-256 `a806fe2b384fcb0bef764e89f3d61c66180142cd8adb79a8bd6e95ec20b050da` |
| Environment | Fresh disposable `runner_phone` with the same Android 17 API 37 image, tool versions, macOS host, and dev Runner 0.22.3 as the first attempt. Direct LAN under the operator-confirmed QA lock. Touch-only Gboard. |

QA installed with `make emu DEVICE=emulator-5580` and matched the SHA-256 of the installed base APK to the reviewed handoff. Android reported `MainActivity` in the foreground. QA confirmed the host fingerprint, then used a harmless tap to open the nearby-device permission prompt before running the Android checks through native computer use. The default Agent and Shell strips were exercised in Runner Light and Runner Dark at 360 × 800 dp and 412 × 916 dp portrait and 916 × 412 dp landscape. Each combination included floating and docked bars in the main and expanded layers.

| Check | Result | Observed and evidence |
| --- | --- | --- |
| Compact highlight separation and end-button geometry | Passed | The first attempt's overlap could not be reproduced on the revised build. Both highlights stayed distinct after the ripple cleared at 360 dp and 412 dp in Light and Dark. Draft and Keyboard backgrounds were complete in the floating 50 dp capsule and docked 44 dp strip. See `shell-light-360-floating-expanded-clear.png`, `shell-dark-360-floating-expanded-clear.png`, `agent-light-412-floating-expanded-clear.png`, `agent-dark-412-floating-expanded-clear.png`, `shell-dark-360-docked-expanded.png`, and `agent-light-412-docked-expanded.png`. |
| Alignment, wide layout and armed modifiers | Passed | Labels and icons followed the same vertical midline and were evenly spaced in both layers. More keys stayed compact at 916 dp and Ctrl and Alt had compact, individually legible highlights at 360 dp. See `shell-light-916-floating-expanded.png`, `agent-dark-916-docked-expanded.png`, and `shell-dark-360-armed-modifiers.png`. |
| Hit targets, Draft, Keyboard and canvas | Passed | The Shell pipe key kept the main row open. A Right tap on the side nearest More keys delivered one event while the expanded row remained open. More keys, Draft and Keyboard each performed their own action. Draft focused with Gboard visible and returned to the live terminal on Send or Cancel. The Keyboard button raised and hid Gboard, and subsequent canvas taps kept it down. Live Gboard delivered `x` and a space to the shell fixture. See `shell-light-360-adjacent-main-key.png`, `shell-light-360-adjacent-right-stays-expanded.png`, `agent-dark-360-floating-draft-focus.png`, `shell-light-360-after-canvas-taps.png`, and `key-event-counts.txt`. |
| Arrow repeat and shortcuts | Passed | The live shell logged 5 Left, 6 Up, 6 Down, and 6 Right events from the four holds. The separate near-edge Right tap brought its total to 7. Shift+Tab and Ctrl+R each logged once. See `shell-light-360-key-delivery.png` and `key-event-counts.txt`. |
| Configured overflow and restored fitting row | Passed | Added five Agent keys at 360 dp. The final key and More keys were reachable in both IME states, and toggling More keys in either direction returned to the scroll position. Keyboard stayed separately tappable. Horizontal drag left the fitting default row fixed. See `agent-dark-360-overflow-floating-end.png`, `agent-dark-360-overflow-floating-collapsed.png`, `agent-dark-360-overflow-docked-end.png`, `agent-dark-360-overflow-docked-collapsed.png`, `shell-dark-360-fitting-after-drag.png`, and `key-rows-restored.png`. |
| Conditional `needs_you` and disabled row | Skipped | Neither conditional state appeared in the isolated test sessions. |
| Unchanged canvas and IME paths | Passed on `25b1386` | Selection and clipboard, HTTPS launch, mouse-captured clicks and wheel, scrollback, Keyboard on open, and Pinyin carry forward from the first attempt. This revision changed the key bar and its layout tests. The retest independently checked canvas taps after hiding the IME, explicit Keyboard, Draft focus and return, and Live input. |

Evidence for this revision is in `/tmp/runner-android-qa-31/retest-a786929/`. The earlier screenshots remain in the parent run directory. QA restored Auto appearance and default key rows, verified Keyboard on open stayed off, archived the test chat, stopped the shell and its fixture, and revoked the disposable pairing. QA restored the original dev LAN configuration, stopped the emulator, unregistered its bundle, and removed the temporary AVD. The emulator, fixture processes, and temporary LAN listener had exited before notifying the operator to tear down the shared dev Runner and release the QA lock.
