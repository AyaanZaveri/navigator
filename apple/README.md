# Navigator for Apple (prototype)

A SwiftUI prototype of Navigator for iPhone, iPad and Apple TV. It signs in to a Jellyfin server, shows Home, and plays video. The migration plan is in [PLAN.md](PLAN.md).

## Layout

| Path | What it holds |
| --- | --- |
| `Navigator/` | One multiplatform SwiftUI app target for iPhone, iPad and Apple TV |
| `Navigator.xcodeproj` | Hand-written project with synchronized folders. Scheme `Navigator`, bundle id `app.navigator.apple.prototype` |
| `Packages/NavigatorKit/` | Swift package: Jellyfin sign-in (jellyfin-sdk-swift 3.4.0), Keychain session, Home data, playback URLs |
| `NavigatorUITests/` | XCUITest target with `WindowResizeUITests` |
| `maestro/` | Maestro flows: `sign-in-demo`, `rotate-home`, `rotate-hero-page`, `title-rotate` |

## Requirements

- Xcode 27.2 and Swift 6.4.
- For tvOS simulators, install the runtime with `xcodebuild -downloadPlatform tvOS`. Without it, the tvOS build still succeeds against `generic/platform=tvOS Simulator`.
- For Maestro, a JDK (Java 17 or newer).

## Unit tests

```sh
cd apple/Packages/NavigatorKit
swift test                          # offline unit tests
NAVIGATOR_LIVE_DEMO=1 swift test    # also runs live tests against the demo server
```

## Build and run on an iPad simulator

List devices and pick a UDID:

```sh
xcrun simctl list devices available
```

Build, install and launch:

```sh
xcodebuild -project apple/Navigator.xcodeproj -scheme Navigator \
  -destination 'id=<udid>' -derivedDataPath <dir> build
xcrun simctl install <udid> <dir>/Build/Products/Debug-iphonesimulator/Navigator.app
xcrun simctl launch <udid> app.navigator.apple.prototype
```

The `Debug-iphonesimulator` path is the default Xcode layout. The project does not override it.

## Build for Apple TV

```sh
xcodebuild -project apple/Navigator.xcodeproj -scheme Navigator \
  -destination 'generic/platform=tvOS Simulator' -derivedDataPath <dir> build
```

## Demo data

Use Jellyfin's public demo server only.

- Address: `demo.jellyfin.org/stable`
- User: `demo`
- Password: empty

The server resets daily at 06:00 ET.

## Maestro flows

Run sign-in first. The other flows expect a signed-in session.

```sh
maestro --device <udid> test --test-output-dir <dir> apple/maestro/sign-in-demo.yaml
maestro --device <udid> test --test-output-dir <dir> apple/maestro/rotate-home.yaml
```

`takeScreenshot` writes only inside `--test-output-dir`. To record video while a flow runs:

```sh
xcrun simctl io <udid> recordVideo <file>.mp4
```

## Window resize UI test

Maestro swipes cannot grab the window resize grabber, so this check is an XCUITest.

1. On an iPad simulator, open Settings > Multitasking & Gestures and choose Windowed Apps (or Stage Manager).
2. Sign in to the app first.
3. Run:

```sh
xcodebuild -project apple/Navigator.xcodeproj -scheme Navigator \
  -destination 'id=<udid>' test -only-testing:NavigatorUITests/WindowResizeUITests
```

The class has two tests: `testHomeFollowsWindowResize` and `testHeroPageSurvivesWindowResize`.

## Opening a title in debug builds

Debug builds open a title page from a launch argument, so checks can reach a title that Home does not show:

```sh
xcrun simctl launch <udid> app.navigator.apple.prototype -NavigatorOpenTitle series:<item id>
```

`movie:<item id>` and `episode:<series item id>:<season>:<episode>` work too.

## Accessibility identifiers

Tests and flows find views by these identifiers.

- Sign-in: `sign-in-address`, `sign-in-username`, `sign-in-password`, `sign-in-submit`, `sign-in-error`
- Home: `home`, `home-hero`, `hero-dots`, `hero-view-<id>`, `hero-play-<id>`, `rail-<id>`, `poster-<id>`, `continue-<id>`, `sign-out`
- Title: `title-<id>`, `title-scroll`, `title-content`, `title-name`, `title-compact-name`, `title-back`, `title-facts`, `title-actions`, `title-play`, `title-shuffle`, `title-like`, `title-overview`, `title-credits`, `title-cast`, `title-recommendations`, `title-networks`
- Episodes: `season-heading`, `season-picker` (tap its items by season name), `episode-carousel`, `episode-card-<season>-<episode>`
- Streams: `stream-selector`, `stream-selector-close`, `stream-selector-title`, `stream-results`, `stream-overview`, `stream-refresh`, `stream-quality-filter`, `stream-filter-<option>`, `stream-show-results`, `stream-clear-filters`, `stream-card-<media source id>`; on iPad also `stream-ipad-backdrop`, `stream-tablet-identity`, `stream-tablet-results`
- Player: `player`, `player-video`, `player-close`

## Known gaps

- Playback progress is not reported to the server.
- tvOS focus and Siri Remote behavior are unverified. They need the tvOS simulator runtime.
