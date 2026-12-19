# Migration walkthrough

This file follows the `ios-to-android` skill from [android/skills](https://github.com/android/skills/tree/main/migration/ios-to-android). It records what is ported, how it was checked, and what is still open.

## Step 1: NavigatorKit to `:core` (done)

All 62 Swift source files in `apple/Packages/NavigatorKit/Sources/NavigatorKit` have a Kotlin counterpart in `core/src/main/kotlin/app/navigator/core` (about 17,000 lines). All 34 Swift test files have a Kotlin counterpart in `core/src/test/kotlin/app/navigator/core`, with the same test names and fixture data.

### Verification

| Check | Command | Result |
| --- | --- | --- |
| Core unit tests | `./gradlew :core:test` | 468 tests, 0 failures, 9 skipped (live and fixture-gated) |
| Live demo server tests | `NAVIGATOR_LIVE_DEMO=1 ./gradlew :core:test` | All 6 demo tests pass against demo.jellyfin.org |
| Download fixture test | `NAVIGATOR_DOWNLOAD_FIXTURE=... ./gradlew :core:test` | Passes against `apple/scripts/download-fixture.py` |
| App build | `./gradlew :app:assembleDebug` | Builds |

Not run: `LiveOwnerDataTests` (needs the `NAVIGATOR_OWNER_*` variables) and `DownloadServerProbeTests` (needs probe server credentials). Both are skipped the same way in Swift.

### Source fixes found by the tests

- `SVGPath.kt`: the path bounding box included Bézier control points. Core Graphics' `boundingBoxOfPath` does not. It now uses curve extremes.
- `QuickConnect.kt`: every `IOException` mapped to "unreachable". Swift only maps `URLError`, so file errors now return null as in Swift.

### Decisions

- `core` is plain Kotlin/JVM with no Android types, like a Swift package, so its tests run in seconds without a device.
- Networking is OkHttp for everything. The Jellyfin Kotlin SDK 1.9.4 gets the same `OkHttpClient` through `OkHttpFactory(base = ...)`, so `StubHttp` in the tests intercepts SDK requests as the Swift `URLProtocol` fixtures do.
- The Kotlin SDK types Jellyfin ids as `UUID`. Navigator types keep `String` ids. Tests use `jf("name")` for fixture ids, because ids such as `"movie"` are not UUIDs.
- The Kotlin SDK requires model fields that the Swift SDK treats as optional. Test helpers (`JellyfinSdkFixtures.kt`, `JellyfinFixtures.kt`) fill missing required fields with neutral values and never change a value the Swift fixture sets.
- `apple/scripts/download-fixture.py` now sends the fields real servers send, so the strict Kotlin SDK accepts it. The Swift fixture test still passes against it.

### Platform seams the app module must fill

| Seam | Where | What the app supplies |
| --- | --- | --- |
| `SecureStore.default` | `KeychainStore.kt` | An Android Keystore backed store. Until set, sessions live in memory only. |
| `SettingsStore` | `AppSettings.kt` | DataStore or SharedPreferences for `AppSettings`, `PlaybackPreferences`, `TrackPreferenceStore`, `LocalLikes`. |
| `StartupCache.configureShared(dir)`, `SkipTimingCache.configureShared(dir)` | `StartupCache.kt`, `SkipTimingCache.kt` | App cache folders at launch. |
| `DownloadManager.shared` | `downloads/DownloadManager.kt` | A manager under `noBackupFilesDir`, plus a WorkManager or foreground service driver around `DownloadTransport`. |
| `HapticPerformer` | `HapticFeedback.kt` | `View.performHapticFeedback` or `Vibrator` calls. |
| `AskTool` model backend | `AskNavigatorTools.kt` | On-device Gemini Nano (ML Kit GenAI) or a server model. |
| `SkipTimingProviders.appVersion` | `SkipTimingProviders.kt` | `BuildConfig.VERSION_NAME`. |

### Known differences from Swift

- Language names, number formatting and Unicode folding use JVM tables in place of ICU. Every Swift test case passes, but rare inputs outside the tests may differ.
- Network mark ink coverage uses a small Kotlin rasterizer in place of Core Graphics. Values pass every Swift range check.
- Cache and settings files are not readable across platforms. They are local only.

## Step 2: App shell, design system, Home and Title (done, checked on an emulator)

The architecture is described in `docs/app-architecture.md`.

### What exists
- `AppContainer` (manual DI) and the Android platform seams: Keystore secure store, settings store, caches, haptics.
- The theme tokens from DESIGN.md: palette, type roles with Sunghyun Sans, spacing, radius, motion.
- Shared components:
  - Buttons, glass surfaces with Haze, ArtworkImage on Coil 3, BackControl, grouped lists.
  - Media cards, rails, progressive artwork, title wordmarks.
- The Navigation 3 shell: per-tab back stacks, a floating pill tab bar and Shared Axis Z page transitions.
- Screens:
  - Home: the hero carousel, Continue Watching and rails.
  - Title: movie, series, episode and catalog title pages.
  - Sign in: sheet on phones, dialog on tablets.
  - Settings, with Quick Connect authorize, metadata keys and licenses.

### Verification
- `./gradlew :app:assembleDebug :app:testDebugUnitTest :core:test` passes: 121 app tests and 468 core tests (9 skipped), 0 failures.
- Checked on an Android 16 emulator (medium phone) against the demo server and the owner's server:
  - Sign in, Home (signed in and signed out), Title and Settings, in dark and light themes.
  - Predictive back: a page shrinks toward the far edge with Home behind it and pops on release. Back on another tab's root goes to Home, and on Home's root it leaves the app.
- Not checked yet: TalkBack walk-through, RTL, font scaling and tablets.

### Android-only bugs the JVM tests could not catch
- The Android build of the Jellyfin SDK needs an Android context (`JellyfinService.platformOptions`).
- The SDK logs through slf4j, which its Android build does not ship. The app now adds it.
- Catalog bodies were read on the main thread. They now read on `Dispatchers.IO`.
- Android's ICU regex engine rejects `UNICODE_CHARACTER_CLASS` (`icuPattern` falls back).

### Left as TODOs
- The networks rail and the `TitleLaunchRoute` hook in MainActivity.
- The credit logo drawables. The licenses screen shows monograms for now.
- The ShimmerText, PageDots and GlassGroup components.

## Step 3: Search, stream picker, Downloads and the player (done, checked on an emulator)

### What exists
- Search (`ui/search/`): popular titles, results and filters.
- The stream picker (`ui/streams/`): an overlay on the title page, opened by the chevron beside Play or "Choose a version" in the episode menu. A failed lookup plays the default version, as in Swift.
- Downloads (`platform/downloads/`, `ui/downloads/`): a Wi-Fi gated transport and a dataSync foreground service with a notification, the Downloads tab, the downloaded title page, the Download pill and episode menu items, and a storage section in Settings.
- The player (`player/`, `ui/player/`): Media3 1.9.4 with the Jellyfin FFmpeg decoder (`media3-ffmpeg-decoder:1.9.0+1`), direct play first with the server's HLS as a fallback, a media session service and Picture in Picture. The chrome matches the Expo app's Android player (`mobile/components/playback/`) and carries the Swift player's features: double tap seek feedback, the speed menu and 2x hold, the tracks drawer with flags, chapters, skip prompts, Up Next and Still watching.
- Predictive back rounds the shrinking page's corners. The corners follow the gesture progress, not the transition: a new child target during a seek restarts the seek.

### Verification
- `:core:test`, `:app:testDebugUnitTest` and `:app:assembleDebug` pass.
- On the `medium_phone` emulator against the owner's server: the F1 and In a Holidaze version lists, Back closing the picker, a 1080p H.264 stream with DD+ 5.1 audio (decoded by FFmpeg; the emulator has no platform E-AC-3 decoder), subtitles, double tap seeks both ways, the tracks drawer and the speed menu, the Downloads tab, the Download pill and the Settings storage section.

### Not checked yet
- A real download and offline playback (the emulator has 3.8 GB free), Picture in Picture, the media notification, TrueHD and DTS audio, chapters and skip prompts on a title that has them, TalkBack.
- Subtitle and audio delay: Media3 has no offset API, so the timing section is hidden.
- Chapter frames and scrub previews need a keyframe reader; the drawer shows the server image or a clapperboard.

## Reference guides consulted

- `SKILL.md` (full)
- `references/project-setup-and-gradle.md`
- `references/dependencies-and-concurrency.md` (networking, Flow and testing sections)
- `references/state-and-reactive-flows.md` (observable objects and Flow mapping)
- `references/testing-unit-and-compose.md`

Guides for the UI steps (`ui-layout-swiftui-to-compose.md`, `navigation-compose.md`, `ui-animations.md`, `preferences-datastore.md`, `background-tasks-workmanager.md`, `permissions-runtime.md`) are read when those steps start.

## Next steps

1. Check the items under "Not checked yet" on a phone.
2. A keyframe reader for chapter frames and scrub previews.
3. Shared Maestro flows with the Swift app (same test tags and accessibility labels).
