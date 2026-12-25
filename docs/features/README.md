# Feature specs

Keep active specs here and priorities in the [roadmap](../roadmap.md). Review completed specs at the [release sweep](../README.md#release-sweep).

A feature is filed as a GitHub issue with the `feature` skill, and its spec is written on the feature's branch when development starts, named after the issue: `{issue}-{slug}.md`. When a feature needs `runnerd` or companion-protocol changes, the public [runner](https://github.com/yicheng47/runner) repo specifies that side under its own issue; link to it from here, never from there to here.

## Active

- [`27-ios-parity-catchup.md`](./27-ios-parity-catchup.md) — iOS parity catch-up covering mission feed goal, answer notes, and question lifecycle ([issue #27](https://github.com/yicheng47/runner-android/issues/27)), terminal control release on background and mission switch, English/Simplified Chinese localization with in-app Language picker, and terminal outer vertical viewport insets.
- [`28-install-heartbeat.md`](./28-install-heartbeat.md) — Anonymous daily active-install heartbeat (`POST https://runnersh.dev/api/heartbeat`) and minimal single-card `Settings → Privacy` screen ([issue #28](https://github.com/yicheng47/runner-android/issues/28)).
- [`31-terminal-keybar-and-tap.md`](./31-terminal-keybar-and-tap.md) — Terminal key bar `...` horizontal alignment and removing soft-keyboard raise on canvas tap ([issue #31](https://github.com/yicheng47/runner-android/issues/31)).
- [`32-smooth-host-switching.md`](./32-smooth-host-switching.md) — Smooth computer switching parity with immediate handoff, clean loading transitions, non-blocking teardown/persistence, stable switcher ordering, immediate RTT ping, and per-host list reset ([issue #32](https://github.com/yicheng47/runner-android/issues/32)).

Shipped feature decisions live in [`docs/arch/arch.md`](../arch/arch.md), and historical QA evidence stays in [`docs/tests/runs/`](../tests/runs/).
