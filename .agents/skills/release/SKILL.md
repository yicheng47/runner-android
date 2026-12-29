---
name: release
description: Cut or check a Runner Android production release, sweep shipped docs, write bilingual GitHub release notes, and draft Chinese WeChat/linux.do and English Discord and X posts in the social repo. Publishing to any platform remains the maintainer's action.
---

# Release

A Runner Android production release is an annotated `vX.Y.Z` tag pushed on `main`. [`.github/workflows/release.yml`](../../../.github/workflows/release.yml) derives `RUNNER_VERSION_NAME` from the tag, computes a monotonic UTC-minute `RUNNER_VERSION_CODE`, runs unit tests, builds and signs `runner-android-vX.Y.Z.apk` (`arm64-v8a` + `x86_64`), checks 16 KB ELF/ZIP page alignment, generates `SHA256SUMS.txt`, and publishes the GitHub Release directly as `releases/latest` (which installed Stable builds check from **Settings → About**). Nightly builds are a separate rolling channel handled by [`.github/workflows/nightly.yml`](../../../.github/workflows/nightly.yml) and [`.github/workflows/nightly-on-merge.yml`](../../../.github/workflows/nightly-on-merge.yml).

An explicit request to `run` authorizes the docs sweep commit and push on `main`, creating and pushing the annotated `v<version>` tag, updating the GitHub Release notes, and drafting/committing the release announcement pack in `~/repos/yicheng47/social`. An explicit `sweep` request authorizes the docs commit and push on `main`. An explicit `notes` request authorizes editing the GitHub Release notes. An explicit `post` request authorizes writing and committing the channel drafts in `~/repos/yicheng47/social`. Nothing in this skill deletes a release, moves an existing tag, runs `make device`, or posts to any forum or social platform. Record only observed results.

## Usage

`/release [run <version> | notes <version> | post <version> | check <version> | sweep <version>]` — no action means `run`.

## `run <version>`

1. **Preflight — stop on any failure and report it.**
   - `<version>` matches `^[0-9]+\.[0-9]+\.[0-9]+$` and is greater than the latest `v*` tag from `gh release list`.
   - `git fetch origin`; require branch `main`, a clean tree, and `git rev-parse main origin/main` equal. Confirm everything intended for the release is already merged.
   - CI is green on the newest code-changing commit on `origin/main` (`gh run list --branch main --workflow ci.yml --limit 5 --json conclusion,headSha`).
   - No `release.yml` run is in flight (`gh run list --workflow release.yml --limit 3 --json status`).
   - Review merged PRs and retained QA run records under `docs/tests/runs/` since the previous `v*` tag so validation scope and physical-device gaps can be stated honestly.
2. **Sweep.** Follow `sweep <version>` below on `main` and push the doc-only commit (`docs: record Runner Android <version> and retain release checks`) before tagging so the tagged commit carries the current roadmap and architecture docs.
3. **Tag.** Create and push the annotated tag: `git tag -a v<version> -m "Runner Android v<version>" && git push origin v<version>`. The tag push starts `release.yml`.
4. **Watch.** Find the run with `gh run list --workflow release.yml --limit 3 --json databaseId,headBranch,status,url` and follow it with `gh run watch <id> --exit-status`. On failure, inspect `gh run view <id> --log-failed`, report the failing step, and stop without moving or deleting the tag.
5. **Verify assets.** Confirm `gh release view v<version> --json tagName,isDraft,isPrerelease,url,assets` shows a published non-draft, non-prerelease release marked `Latest` in `gh release list`, and confirm the uploaded `SHA256SUMS.txt` digest matches `runner-android-v<version>.apk`'s asset SHA-256.
6. **Notes.** Follow `notes <version>` below to replace the workflow's auto-generated PR list with polished bilingual release notes (`gh release edit v<version> --notes-file <file>`).
7. **Posts.** Follow `post <version>` below to draft the WeChat/linux.do, Discord, and X release pack in `~/repos/yicheng47/social/runner/releases/android-<version>/` and commit/push only the new release draft changes there.
8. **Report.** Provide the GitHub Release URL, verified APK size and SHA-256 digest, docs sweep commit SHA, and links plus copyable blocks for the saved social drafts.

## `notes <version>`

Release notes are **bilingual**: the full English text first, then the matching 中文 section inside a collapsed `<details>` block so GitHub shows English by default while Chinese readers can expand it. Keep a blank line immediately after `<summary>` and immediately before `</details>` so GitHub renders the Markdown inside.

Source user-facing changes from `git log v<previous>..v<version> --no-merges --format='- %s (%h)'`, merged PRs, and the QA records under `docs/tests/runs/`. Write for users, not the repository: what changed for them, grouped cleanly with PR links. Omit internal refactors, tests, and docs-only maintenance unless they affect users. State the actual validation baseline (emulator vs. physical device, Compact vs. unfolded foldable) honestly.

Structure, both languages:

```markdown
Runner Android <version> <one-sentence summary of the main user-facing changes>.

## Install & upgrade

Download [runner-android-v<version>.apk](https://github.com/yicheng47/runner-android/releases/download/v<version>/runner-android-v<version>.apk) for Android 12 or later on a 64-bit ARM (`arm64-v8a`) or `x86_64` device. The [SHA-256 checksum](https://github.com/yicheng47/runner-android/releases/download/v<version>/SHA256SUMS.txt) is provided alongside the signed APK.

Users on `v0.1.1` or later can check, verify, and install `v<version>` directly from **Settings → About**. Users on `v0.1.0` need to install manually once to enable in-app updates. Installing over an earlier signed Stable or Nightly build upgrades in place and preserves paired computers, keys, and settings. Android cannot install this APK over a debug build signed with a different key.

## New                      (omit if empty)
- **Short bold lead** ([#123](https://github.com/yicheng47/runner-android/pull/123)): one or two concrete sentences.

## Improvements & fixes     (omit if empty)
- **Short bold lead** ([#124](https://github.com/yicheng47/runner-android/pull/124)): ...

*Validation note: state exact automated checks, emulator QA scope, and any physical-device or unfolded-layout checks not run.*

**Full changelog:** https://github.com/yicheng47/runner-android/compare/v<previous>...v<version>

<details>
<summary>中文</summary>

Runner Android <version> <一句话概括核心变化>。

## 下载与升级
...
## 新功能
...
## 改进与修复
...

*验证说明：如实说明单元测试/Lint/16 KB 校验、模拟器实测范围以及未执行的真机或折叠屏展开态验证。*

**完整变更记录：** https://github.com/yicheng47/runner-android/compare/v<previous>...v<version>

</details>
```

Keep product terms consistent with the in-app English and Simplified Chinese strings, keep file names, PR links, and compare URLs identical between both halves, and mention the recommended desktop Runner version whenever protocol features depend on a newer `runnerd`.

## `post <version>`

Draft three channel posts grounded strictly in the published bilingual GitHub Release notes (`gh release view v<version> --json isDraft,body`): one Chinese plain-text post for Runner's WeChat user group and linux.do thread, one English post for Runner Discord, and one English post for X. Read `~/repos/yicheng47/social/AGENTS.md`, `runner/releases/README.md`, `linux-do/learnings/post-structure.md`, `x/AGENTS.md`, `x/playbook.md`, and `x/voice.md` first. Check for existing drafts for `android-<version>` and preserve any maintainer edits.

### WeChat / linux.do (`wechat-linuxdo.md`)

Follow the shared rules in `~/repos/yicheng47/social/runner/releases/README.md#wechat-user-group-release-note-rules`. Use plain text inside a `text` fence with no `#` headings, no `**bold**`, and no Markdown links:

- **State what updated, not how it behaves.** Keep each bullet to one short phrase (roughly 10–30 Chinese characters, scannable at a glance on a phone). Do not write `标题：一大段行为说明……`, UI walkthroughs, animations, edge cases, fallback behavior, or internal mechanics; leave those in the GitHub Release notes linked at the bottom.
- **Merge minor items and omit QA matrices.** Group related fixes into one concise line, and leave emulator/physical-device validation scope in the GitHub Release notes and Discord rather than the WeChat message. Only add a brief note in the opening if a feature depends on a newer desktop Runner version.

Before / after:

- Too long: `1. 切换电脑更顺滑：点击即切换目标并以平滑动画收起列表、主机顺序稳定不跳动，消除旧主机「已离线」闪烁与「正在重新连接…」横幅抖动，连上即测 RTT、延迟加载小队/角色目录、局域网/Tailscale 直连优先起拨，并按主机重置滚动位置和筛选`
- Target: `1. 优化多电脑切换流畅度与直连起拨速度`

Example:

```text
【Runner Android 0.1.2 发布】
v0.1.1 及以上可在「设置 → 关于」直接更新，已配对的电脑和设置都会保留。搭配桌面端 Runner 0.22.3 可完整体验新版任务交互。

✨ 新功能
1. 新增完整简体中文界面与应用内语言切换
2. 任务动态支持展示目标、回答备注，以及提问忽略/重新打开与顶部待处理栏
3. 新增「设置 → 隐私」与可关闭的匿名活跃计数

🛠 改进与修复
1. 优化多电脑切换流畅度与直连起拨速度
2. 优化终端控制权释放时机，新增终端视口上下留白
3. 修复终端按键栏对齐与点击画布误弹键盘的问题
4. 修复 6 位 PIN 重新配对产生重复设备的问题

完整更新说明与签名 APK 下载：
https://github.com/yicheng47/runner-android/releases/tag/v0.1.2

有问题欢迎在群里反馈 🙏
```

Include front matter (`date`, `status: draft`, `venues: [Runner 微信用户群, Runner linux.do thread]`, `language: zh-CN`, `authorship: agent draft`, `source`, and `send_note` reminding that WeChat accepts the plain text directly while linux.do thread replies must keep raw text to 1 short casual line + link and render any AI-organized changelog as a screenshot image per `linux-do/learnings/post-structure.md`). Omit empty sections.

### Discord (`discord.md`)

Write a concise English announcement with YAML front matter (`date`, `status: draft`, `venue: Runner Discord`, `language: en`, `authorship: agent draft`, `source`). Light Discord Markdown (bold heading and short bullet lists) is fine. Verify the body is strictly within **2,000 characters** so it fits in one message. Include the update path, notable features and fixes, honest validation scope, the bare release URL on its own line, and a brief invitation for device/ROM feedback.

### X (`x.md`)

Write one English plain-text post strictly within **280 weighted characters** (counting each URL as 23 and CJK characters as 2). Avoid raw Markdown backticks and `@role` handles; lead with the version and the most useful user-facing changes; place the bare published release URL on its own line. Record the verified weighted character count, draft metadata, `## Source`, and `## Jason’s response` matching `social/runner/releases/README.md`. When the release ships visible UI changes, optionally attach a real screenshot or a 4-up `3672 × 2006` showcase PNG (`android-showcase-<version>.png`, exported from a scratch copy of `runner_android.pen` with any outer shadow margin cropped cleanly so the private design repository stays untouched) alongside `x.md`, and mirror it into `assets/android-showcase-<version>.png` + `README.md` when requested.

### Save and hand off

- Save all three drafts under `~/repos/yicheng47/social/runner/releases/android-<version>/` (`wechat-linuxdo.md`, `discord.md`, `x.md`) and add a top row for `android-<version>` under `## Android releases` in `~/repos/yicheng47/social/runner/releases/README.md`.
- Export plain-text bodies without front matter to `/tmp/runner-android-v<version>-release-note.zh-CN.txt`, `/tmp/runner-android-v<version>-release-note.en.md`, and `/tmp/runner-android-v<version>-release-note.x.en.txt` for easy copying.
- Inspect `git -C ~/repos/yicheng47/social status -sb` before staging. Preserve any pre-existing unrelated edits in `social`; commit and push only the new `android-<version>` pack and its single index row in `runner/releases/README.md` directly on `main` under the social repo's standing git authorization.
- Present all three drafts (or the requested venue) with `text` fences and clickable links to the saved files. Never post to any external platform automatically.

## `sweep <version>`

Follow [docs/README.md#release-sweep](../../../docs/README.md#release-sweep) in one doc-only commit on `main` (never while `release.yml` or `nightly.yml` is in flight):

1. Update [`docs/roadmap.md`](../../../docs/roadmap.md) snapshot date and `## Release status` with `v<version>`, its user-facing highlights, upgrade notes, and links to retained QA records under `docs/tests/runs/`.
2. Promote durable architecture, protocol, lifecycle, routing, localization, privacy, and renderer decisions into [`docs/arch/arch.md`](../../../docs/arch/arch.md) and [`docs/tech/`](../../../docs/tech/README.md).
3. Promote lasting live regression checks into [`docs/tests/README.md`](../../../docs/tests/README.md) without claiming they were re-run.
4. Prune completed feature specs in `docs/features/` and update [`docs/features/README.md`](../../../docs/features/README.md); prune completed briefs in `docs/impls/briefs/` while retaining the reference examples listed in [`docs/impls/briefs/README.md`](../../../docs/impls/briefs/README.md) and preserving every run record in `docs/tests/runs/`.
5. Verify zero broken relative Markdown links across `README.md`, `AGENTS.md`, and `docs/**/*.md`, and run `git diff --check`. Commit as `docs: record Runner Android <version> and retain release checks` and push `main`.

## `check <version>`

Read-only. Check `gh release view v<version> --json isDraft,isPrerelease,assets,body,url`, `gh release list --limit 5`, and `SHA256SUMS.txt` parity against `runner-android-v<version>.apk`: confirm the release is published as `Latest`, contains the signed APK and matching checksum, has bilingual English + collapsed 中文 release notes, and has its social announcement pack under `~/repos/yicheng47/social/runner/releases/android-<version>/`.
