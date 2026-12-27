# Navigator for Android

A Kotlin and Jetpack Compose port of the Swift app in [`../apple`](../apple). Some values in comments come from the Expo app, which is archived at the `archive/expo-app` tag.

## Layout

| Path | What it holds |
| --- | --- |
| `core/` | Plain Kotlin port of `apple/Packages/NavigatorKit`: Jellyfin, metadata, stores, skip segments, downloads logic. It has no Android types, so its tests run on the JVM. |
| `app/` | The Android app: Compose UI, Media3 player, platform services. Depends on `:core`. |
| `gradle/libs.versions.toml` | All dependency versions. |

Package names: `app.navigator.core` for the core module, `app.navigator` for the app. The debug build installs as `app.navigator.android.debug`, so it can sit beside a release build.

## Requirements

- JDK 17 or newer.
- The Android SDK with `platforms/android-37.2`. Install it with Google's [`android` CLI](https://developer.android.com/tools/agents/android-cli): `android sdk install platform-tools platforms/android-37.2 build-tools/37.0.0`.
- A `local.properties` file with `sdk.dir=/path/to/Android/sdk`, or `ANDROID_HOME` set.

## Commands

```sh
./gradlew :core:test                            # offline unit tests for the core module
NAVIGATOR_LIVE_DEMO=1 ./gradlew :core:test      # also runs live tests against the demo server
./gradlew :app:assembleDebug                    # builds the debug APK
./gradlew :app:installDebug                     # installs it on a connected device or emulator
```

## Debug library

The debug build can show a fake library of 10,000 titles, to test scrolling, the letter scrubber and filters. Start the app with an intent extra. Release builds ignore it.

```sh
adb shell am start -n app.navigator.android.debug/app.navigator.MainActivity --ei app.navigator.FAKE_LIBRARY 10000
```

The titles, years, genres and watch states are the same on every run. The images are flat colours.

## Design

Follow [Native sheets and drawers](../DESIGN.md#native-sheets-and-drawers) for every sheet, drawer and menu. The Swift app follows the same rules. On Android:

- Use `FloatingSheet` or `FloatingDrawer`. Do not build another sheet container.
- Change the glass in `GlassSurface.kt`, never for one surface. Then run `LayeredMaterialTest`, which checks the text contrast.
- Take motion from `Motion.kt` and the dark glass shadow from `glassShadow` in `GlassSurface.kt`. Compose draws a shadow with a sigma of 0.577 times its radius, and SwiftUI uses the radius itself, so a Swift radius does not copy over.
- Use `glassMutedForeground` and `glassDestructive` for text directly on glass. Use `mutedForeground` and `destructive` on solid rows and pages.
- Use `rememberTitlePrefetch` on a card, or `TitlePrefetch.showGrid` for a grid that has come to rest, so its title page is ready before a tap. The rules are the same as in the Swift app (see `prefetchesTitle` in [`../apple/docs/design-system.md`](../apple/docs/design-system.md)). One difference: Android keeps a prefetched logo on disk and decodes it when the card is pressed, because the memory cache is smaller.
- Pass `urgent` when an open page loads art through `ImagePipeline`. It then has its own connection and does not wait behind posters.
- Never draw the text title before a logo. Pass `waitsForLogo` to `TitleWordmark` while a logo may still come.

## Porting rules

- Port concepts and behavior, not Swift syntax. Keep the Swift type and member names so the two apps stay easy to compare.
- Each NavigatorKit test file has a Kotlin counterpart with the same test cases and fixtures. When both apps get the same input, they must give the same output.
- Swift `async` becomes `suspend`, `@Observable` stores become classes that expose `StateFlow`, and `Codable` becomes `kotlinx.serialization`.
- Platform services (Keychain, haptics, on-device models) are interfaces in `core` with Android implementations in `app`.
- Feature parity with the Swift app is tracked in [`../parity`](../parity/README.md). Run `python3 scripts/parity.py check` from the repository root before you commit, and end a commit that changes only `android/` with a `Parity:` trailer.
