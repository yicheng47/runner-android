# Runner Android

The native open-source Android companion to [Runner](https://github.com/yicheng47/runner): see what the agents on your Runner computers are doing, follow missions, answer or message crews, and control live terminals from standard Android phones and foldables such as the Samsung Galaxy Z Fold 8.

## Current state

The app currently shows a window-size placeholder and has one placeholder JVM test. The connected app described in the [roadmap](docs/roadmap.md) is planned, starting with single-pane Compact phones and foldable cover screens before adding unfolded foldable split layouts. Android uses Kotlin and Jetpack Compose throughout the application (no cross-platform app frameworks), Kotlin for the companion protocol and encrypted channel, and Ghostty VT with a native Android rendering surface. See [architecture](docs/arch/arch.md) for the agreed design.

## Setup

Use JDK 21 and Android SDK platform 37 with Build Tools 36.0.0 and Platform Tools. The Makefile detects a macOS JDK and defaults to `~/Library/Android/sdk`. Set `JAVA_HOME` and `ANDROID_HOME` for other installations. The Gradle wrapper is checked in. The skeleton needs no NDK, emulator or connected device.

```sh
make verify
```

This builds the debug APK, runs JVM tests and runs Android Lint in one Gradle invocation. Run the steps individually with `make build`, `make test` and `make lint`. The APK is at `app/build/outputs/apk/debug/app-debug.apk`. Test and lint reports are under `app/build/reports/`.

- `make emu` installs and launches on a running emulator. Select one with `DEVICE=emulator-5554`.
- `make device` builds, installs and launches on a connected physical Android device over USB or Wireless ADB (`DEVICE=<serial>`, `LOGCAT=1`).
- `make fixtures` copies the pinned companion fixtures from a local `runner` checkout (`--runner-repo <path>`). It is independent of `make verify`.

## Project map

- `app/`: Android application module (`com.wycstudios.runner.android`, Kotlin + Jetpack Compose + Material 3 Adaptive).
- `gradle/libs.versions.toml`: version catalog for AGP, Kotlin, Compose BOM, Material 3 Adaptive, and WindowManager.
- `scripts/copy-companion-fixtures.py`: refreshes pinned companion v1 golden fixtures and channel/CPace vectors from a local `runner` checkout.
- `docs/`: product direction, architecture, roadmap, specs, implementation plans, tech notes, and validation records; start at [docs/README.md](docs/README.md).
- `AGENTS.md`: contributor and agent conventions (`CLAUDE.md` symlinks here).

## License

MIT. Copyright (c) 2026 Yicheng Wang (Jason Wang). See [`LICENSE`](LICENSE).
