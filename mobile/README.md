# Navigator Mobile

This is the Expo app for Android, iPhone and iPad. The [native Apple app](../apple/README.md) is a separate SwiftUI project.

The default build connects to Jellyfin. To use Stremio add-ons instead, set `NAVIGATOR_DISTRIBUTION=full` when you build the app and start Metro. See [how the app selects a media source](lib/media-source.ts).

## Development

Home, Search and Settings use native bottom tabs. On iOS 26 the tab bar uses system Liquid Glass. In development builds, open Settings to preview the design system or test local media and direct HTTPS videos in the playback lab.

```sh
cd mobile
npm ci
npm run typecheck
npm test
npm run dev:client
```

Use the Expo SDK 56 development environment and Navigator’s custom development client. Fast Refresh avoids rebuilding the native application for JavaScript-only changes. NativeWind 4 and React Native Reusables are paired intentionally with the upstream minimal template. Do not prebuild or install native packages from the repository root.

Add more local components with `npx @react-native-reusables/cli@0.7.1 add <component>` from this directory. Do not overwrite an adapted component without reviewing its changes. The template was downloaded from [upstream revision ecdc14b](https://github.com/founded-labs/react-native-reusables-templates/tree/ecdc14b50fa9ad4d905085dc394cf783d48ad66d/minimal). Registry and template code is MIT licensed; see `REUSABLES-LICENSE`. The bundled Sunghyun Sans fonts are decoded copies of the web app's original WOFF2 assets, with the original license included.

Appearance (System, Light or Dark) and haptic feedback are saved on the device and restored before the first screen opens. Signing out of Stremio does not reset these preferences. The metadata source, Prefer add-on metadata setting, and provider credentials remain in secure storage. By default, installed add-on catalogs use the selected TMDB or Cinemeta metadata and posters. Enable Prefer add-on metadata to use available add-on data instead. Preferences do not sync between devices. The NativeWind appearance patch keeps explicit Light and Dark overrides active when iOS or Android emits a different native appearance event. It is applied by npm postinstall and changes JavaScript only.

## Fast native UI iteration

Use Navigator's custom Expo development client, not Expo Go. It includes the
native modules needed for the app. On a device with the client installed,
`npm run dev:client` serves current JavaScript through Metro and enables Fast
Refresh. Rebuild the client when its native fingerprint changes.

The development client is a separate app variant, as described in
[Expo app variants](https://docs.expo.dev/build-reference/variants/). The npm
`dev`, `android`, `ios` and `dev:client` scripts set `APP_VARIANT=development`.
The client is then called Navigator Dev, with the ID `app.navigator.mobile.dev`
and the `navigator-mobile-dev` scheme. It installs beside the release app,
which keeps `app.navigator.mobile`. Both apps keep separate sign-in and
settings. CI tests and release builds leave `APP_VARIANT` unset.

[Expo mobile visual previews](../.github/workflows/mobile-development.yml)
runs automatically for mobile changes on development branches. Its first run
builds Android and iPhone development clients. It stores the native APK and
simulator app archive in GitHub Actions artifacts keyed by platform-specific
Expo Fingerprint and native toolchain compatibility. Subsequent runs restore the
matching native client and connect it to Metro using that run's current source.
No native compilation is needed on a verified cache hit. The walkthroughs
capture native H.264 videos and screenshots after the actual Home UI renders.
The cache expires after 30 days; a miss rebuilds the client. Cached binaries
are only restored from the same trusted workflow, repository and branch.

Use the [standalone release checks](../.github/workflows/mobile-expo.yml) for
final verification. They run on mobile changes merged to main or when
manually dispatched. They check release builds on Android, iPhone and iPad.
Development-client recordings are useful for visual iteration, but do not
establish release animation performance or physical haptic feel.

References: [Expo development builds](https://docs.expo.dev/develop/development-builds/use-development-builds/),
[SDK 56 DevClient](https://docs.expo.dev/versions/v56.0.0/sdk/dev-client/),
[Expo Fingerprint](https://docs.expo.dev/versions/v56.0.0/sdk/fingerprint/).

## Tests

- `npm test` checks theme synchronization and platform interaction policy.
- `npm run typecheck` checks native TypeScript independently of Next.js.
- `npm exec expo install -- --check` checks the installed SDK dependency versions.
- [Expo mobile checks](../.github/workflows/mobile-expo.yml) uses standard GitHub-hosted runners to compile and install the standalone app on Android, iPhone and iPad simulators. Actual screenshots use ADB and simctl before the Maestro interaction suite. CI uses live Cinemeta data, not fixture media. The Android suite tests increased text size and a system edge-back gesture. The native predictive stack is experimental in SDK 56. Artifacts stay in GitHub Actions for seven days. No signing, deployment or desktop build runs in this workflow.
- Emulator and simulator results check interaction behavior and layouts. They do not establish actual tactile feedback, hardware HDR, device playback quality, or frame pacing.

## Playback

The default build uses your Jellyfin server for playback and watch progress. Connect it in Settings.

In the Stremio build, Home, Search and title details use Cinemeta by default or TMDB with a configured token. Play opens the sign-in drawer for guests and the stream selector for signed-in users. You can sign in with device linking or email. The app gets your add-on list from Stremio and requests streams directly from the add-ons. It stores your Stremio session key in SecureStore and never sends it to add-ons.

The [native player](docs/playback.md) uses Media3 ExoPlayer on Android and AetherEngine by default on iOS. Set `NAVIGATOR_IOS_AETHER=0` at build time to compare AVPlayer on iOS. External links open in the system browser or associated app.

Existing development clients from before SecureStore was added need one native rebuild. Later JavaScript-only changes can reuse the matching client.

See [DESIGN.md](DESIGN.md) for current scope and [MOBILE-ROADMAP.md](MOBILE-ROADMAP.md) for the batches and platform-specific visual work.

See [Native playback implementation and test plan](docs/playback.md) for engine research, codec fixtures, preview cache behavior and native CI scope.
