# Photos in terminals and Mission Feed

[Android #17](https://github.com/yicheng47/runner-android/issues/17) · Option A · [Implementation](../impls/17-photo-attachments.md)

A person can put a screenshot in a remote prompt, keep typing and decide when to press Return. In Mission Feed, they can send a photo with or without text and open pictures from the crew.

## Design

Use the approved **+** workflow in the private Pencil file `runner/android/specs/17-photo-attachments.pen`. Frame `q3H4f` follows Runner for iPhone build 16. See `wYzAu` for Live, Draft and review, `jfjt5` for continued typing, posting and viewing, and `bY5Z5` for recipients. The earlier comparison `XzpQx` is historical.

Use `runner/android/runner_android.pen` for full screen context. Keep Android navigation, Material sheets and system pickers. Match the iPhone control order, typography hierarchy, spacing and states within the existing Runner themes. Support English and Simplified Chinese, scalable text, TalkBack labels, and reachable controls with the IME open at 360–412 dp including a 412 × 657 dp cover. Keep terminal output visible.

## Terminal

- In Live (`jbtP8`, `ZuW4c`), lead the configured keys with **+**. Offer **Write a draft**, **Photo Library** and **Camera**. Without photo support, open Draft directly. Preserve keyboard-on-open, configured Agent and Shell keys, extra keys, read-only and Take control behavior.
- In Draft (`Xw5zS`), put **+**, Cancel and Send below the editor with no explanatory paste hint. Keep the keys above the IME with **Live** at the end. Live retains unsent text for this session, Cancel discards it. Send pastes only the text once with one Return, closes the editor and dismisses the keyboard on success. Preserve blocked input. Retain existing Android entry preferences and in-progress IME composition.
- Support the controlled running chat, shell or mission member, including the selected split pane. Keep answer keys usable during a prompt. While answering, allow text editing but block Draft Send and every image path. Never take control implicitly. Recheck session, host, control and prompt state on picker return and delivery.
- All image sources open **Review photos**. Show computer and destination, ordered thumbnails, count and sizes. Allow preview, removal, adding more or backing out. Preserve the prior editor, selection and focus. Only **Paste photos** starts transfer. Pause terminal input during transfer, including hardware and pointer events. Never buffer these events for replay.
- Confirm the number of pasted paths. The host inserts the paths once in order. **Photo paste never sends Return.** Restore the Live prompt or Draft cursor for continued typing. Later Send must never insert those paths a second time.
- Use the same framed prompt mark as desktop and iOS for a shell in Projects (`NWVS6`), Active, search, shell creation, terminal identity and the pane switcher (`egqlJ`). Preserve split-tab, agent, role and unknown-runtime marks and unrelated Settings icons.

## Mission Feed

- Use the bottom composer (`qTOaB`, `VBNHb`, `E8okda`) with **+** at the leading edge and Send visible when there is text or a selection. Use “Message the crew or @someone”. Offer **Photo Library**, **Camera** and **Address a member**. Unsupported hosts go straight to recipients. Keep a scrollable row of removable previews above the input. Return inserts a newline.
- Default to the whole crew. A leading @ filters the roster. Resolve or remove a leading address before uploading if no explicit recipients exist. Replace the address token with a removable chip. Keep Android multi-selection, caption and photos. Never silently drop an unavailable or changed recipient. Require removal or replacement.
- Allow one post with ready photos, optional caption and explicit recipients. Freeze the submitted draft during transfer. Clear it only on confirmation. Deduplicate the host event by ID. Keep question answers and notes text-only and separate. Preserve hidden drafts and recovery actions when a question arrives.
- Keep photo-only rows through history, pagination and live updates. Show count-only, missing and non-image items gracefully alongside captions and supported images. Fetch thumbnails on visibility, originals only on request, on direct and relay connections. Allow retry, pinch zoom and swiping within the post. Closing the viewer returns to the same scroll position.

## Photo lifecycle

Use Android Photo Picker, camera capture, explicit clipboard paste and keyboard image insertion. Prefer images when a paste contains both an image and text. Preserve ordinary text paste, selection and drafts on cancellation or denied permissions. Avoid broad media access. Prepare locally, preserve upright PNG/JPEG where possible and normalize supported static HEIF/WebP and rotated images to upright PNG or JPEG. Explain unsupported formats.

Allow up to eight images, 10 MiB each, 32 MiB total after conversion, 16,384 pixels per side and 33,554,432 pixels per image. Bound decoding before allocation. Show which limit was exceeded and offer **Use smaller copy** where feasible. Keep originals intact until the user accepts. Never upload a partial selection.

Show item and byte progress. Cancel before delivery restores review or the Feed draft. On failure retain the selection and explain recovery. After a possible delivery with a missing reply, ask the user to check the prompt or Feed before explicitly retrying. Never replay automatically. Preserve drafts and in-flight transfers across rotation and folding, and never transfer them to a different destination. Discard temporary data when no longer needed. Keep clipboard contents, paths and photos out of logs.

General file upload, desktop or iOS changes, new protocol messages and an Expanded layout are outside this change. The [verification matrix](../impls/17-photo-attachments.md#verification) covers each behavior.
