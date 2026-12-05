# Native playback implementation and test plan

## First playback batch

Playback lab in Settings opens synthetic local clips or a user-supplied HTTPS video URL. It does not resolve catalog titles, add-ons, credentials or watch history. Those require the account and stream selection integration.

The SDK 56-compatible `expo-video` 56.1.4 dependency supplies the Android player and the iOS comparison baseline:

- Android: AndroidX Media3 ExoPlayer 1.9.0, with Media3 HLS, DASH and OkHttp data sources. The Jellyfin FFmpeg audio decoder (1.9.0+1) adds AC-3, E-AC-3, DTS, DTS-HD, TrueHD, FLAC and ALAC support. PCM-only outputs prefer FFmpeg audio decoding to avoid silent or unsupported platform decoders. Outputs that support surround bitstreams prefer the platform renderer. FFmpeg decodes to PCM and does not preserve Atmos metadata. Video decoding remains on the platform path. A player is released on unmount by the Expo hook.
- iOS: AVFoundation AVPlayer. This is a comparison baseline, not a decision to replace VLC or AetherEngine for broad container and codec support.

The lab reports the first rendered-frame event, native duration and clock updates, play/pause state, seek position, extraction errors and displayed preview images. It pauses on background and releases the source session on navigation away. Local test clips loop until paused so automation does not depend on simulator speed. A cached development client without the native video module reports the need to rebuild.

References:

- [Expo Video SDK 56](https://docs.expo.dev/versions/v56.0.0/sdk/video/)
- [Expo Video upstream code](https://github.com/expo/expo/tree/main/packages/expo-video)
- [Expo Asset SDK 56](https://docs.expo.dev/versions/v56.0.0/sdk/asset/)
- [Media3 getting started](https://developer.android.com/media/media3/exoplayer/hello-world)
- [Media3 supported formats](https://developer.android.com/media/media3/exoplayer/supported-formats)
- [Media3 surface selection](https://developer.android.com/media/media3/ui/playerview#surfacetype)
- [Jellyfin FFmpeg decoder source and build instructions](https://github.com/jellyfin/jellyfin-androidx-media/tree/v1.9.0%2B1) (GPL-3.0, including linked FFmpeg libraries)
- [Expo development builds](https://docs.expo.dev/develop/development-builds/use-development-builds/)

The mobile `postinstall` script applies the Android-only patch to the pinned Expo Video package. It checks the Expo Video and Media3 versions before editing either native source file. Android autolinking explicitly builds Expo Video from source instead of using its precompiled AAR. The Android development client fingerprint includes the patch so cached APKs without the decoder are not reused. The phone APK workflow checks for the FFmpeg native library and decoder classes. Install a new native Android build to use the decoder. A Metro reload alone cannot add it.

## AetherEngine on iOS

AetherEngine is the default playback engine for iPhone and iPad, in both the catalog player and Playback lab. Generate the iOS project with Xcode 27. The native app requires iOS 18 or later. The device IPA and development client workflows use Xcode 27. Android continues to use Media3 ExoPlayer. An explicit `NAVIGATOR_IOS_AETHER=0` build is available for AVPlayer comparison tests only. The lab can still select AVPlayer in an Aether-enabled build. If an older native app lacks the Aether module, the catalog player reports that a new build is required instead of silently using AVPlayer.

The Aether-enabled build starts React Native from a UIKit scene and forwards scene events to Expo's app delegate. Xcode 27 builds require this lifecycle to launch on iOS 27. [Apple's UIKit migration guide](https://developer.apple.com/documentation/uikit/transitioning-to-the-uikit-scene-based-life-cycle) · [Expo's scene support guide](https://github.com/expo/fyi/blob/main/ios-scene-lifecycle.md)

The [Expo inline module](https://docs.expo.dev/modules/inline-modules-reference/) hosts AetherEngine’s UIKit player view and passes first-frame, native seek landing, clock, chapter, audio and subtitle-track data to the shared player controls. The catalog passes the selected stream URL and request headers to Aether. The player displays active embedded text and bitmap subtitles and allows selection or disabling of tracks. It stops the engine when the view leaves the window. Chapter times come from the source metadata. The build plugin links the same exact AetherEngine version as the desktop adapter, 7.76.0, with the default package traits. The hosted iOS job checks that the app embeds the dynamic FFmpeg frameworks. Review upstream redistribution requirements before shipping an Aether-enabled build.

Primary sources at the pinned revision:

- [Installation and toolchain requirements](https://github.com/superuser404notfound/AetherEngine/blob/7.76.0/docs/installation.md)
- [UIKit host guide and state](https://github.com/superuser404notfound/AetherEngine/blob/7.76.0/docs/guide.md)
- [API reference, including previews and chapters](https://github.com/superuser404notfound/AetherEngine/blob/7.76.0/docs/api.md)
- [Container/codec support](https://github.com/superuser404notfound/AetherEngine/blob/7.76.0/docs/formats.md)
- [License and redistribution](https://github.com/superuser404notfound/AetherEngine/blob/7.76.0/docs/licensing.md)

## Preview and chapter-image path

One pipeline per source keeps the visible playback clock unchanged. The Android install-time patch samples the decoded thumbnail before passing its native image reference to Expo Image. If the platform retriever returns only black or transparent samples, it releases that retriever and switches to Media3 FrameExtractor for the source. This handles successful extraction calls that return unusable pixels without retrying the same decoder for every scrub. Expo Video 56.1.4 uses MediaMetadataRetriever on Android and AVAssetImageGenerator on iOS. AetherEngine uses a frame extractor for bundled files and the active playback cache for remote previews. All three paths send native image references directly to Expo Image. The lab limits images to 320 × 180, serializes extraction, shares duplicate requests and uses a 24-entry cache with an 8 MiB decoded-size budget. Scrub requests use one-second buckets and have priority over the eight available chapter slots. Source replacement disposes pending requests and ignores late results.

### Seek bar previews for streams

For an HTTP(S) title, the seek bar uses the NavigatorPreview native module (`native/preview`, contract in `lib/native-preview.ts`). It reads keyframes from the origin with HTTP range requests, apart from the player's connection and buffer, as the desktop app does. It reads the Matroska cues or MP4 sample tables, fetches each keyframe alone, and decodes it with VideoToolbox on iOS or MediaCodec on Android. The iOS module uses a copy of the desktop `KeyframePreviewer.swift`, and a unit test keeps the copy equal to the desktop file. The Android module is a Kotlin port of the same rules:

- While the finger moves, the nearest cached keyframe within 20 to 90 seconds (1% of the title) shows at once. The exact keyframe replaces it when it arrives.
- When the finger moves to another keyframe, reads less than half done and more than three keyframes away stop, so the newest target gets the link.
- While nobody scrubs and playback has at least 10 seconds buffered, a background grid fetches one keyframe at a time: dense near the playhead, then across the title. It stops at 320 frames.

Local files, and titles the module cannot read or decode (for example, a device without a 10-bit HEVC decoder), use the player's extractor described above. The `Mobile preview latency` workflow measures both platforms against a throttled 4K origin with the desktop A/B scenarios (`lib/preview-bench.ts`).

Expo Video uses the known fixture timestamps for the chapter test. AetherEngine reads the embedded chapter names and timestamps. The lab displays the elapsed time between the first preview request and image display, then repeats that measurement for a cache hit. The measurement includes UI work and provides a sample for the current runner.

- [Expo native thumbnails](https://docs.expo.dev/versions/v56.0.0/sdk/video/#generatethumbnailsasynctimes-options)
- [Android MediaMetadataRetriever](https://developer.android.com/reference/android/media/MediaMetadataRetriever)
- [Apple AVAssetImageGenerator](https://developer.apple.com/documentation/avfoundation/avassetimagegenerator)
- [Existing desktop preview session/cache](../../lib/desktop/mpv-controller.ts)
- [Existing desktop thumbnail worker](../../desktop/src/thumbnails.rs)

## Test coverage

The fixture job fully decodes the synthetic audio and video. It also checks chapters and verifies the exact subtitle text and timing in the MKV AV1/FLAC/SubRip clip. The native matrix checks each engine’s first frame, advancing clock, duration, pause/resume, seek and rendered preview. The Aether suite runs on iPhone and iPad, using iOS 27 when the runner offers it. It requires playback of MKV and WebM through the normal catalog player as well as the lab, including a remote HTTP-range MKV fixture. It also checks embedded chapter discovery, audio-track selection, subtitle selection, an active subtitle cue displayed over the video, and disabling subtitles. Audio output quality and external add-on subtitles still require separate checks.

The adaptive fixtures use synthetic H.264/AAC and a loopback HTTP origin that runs only for the CI matrix. HLS runs on all three adapters. DASH runs on Android and records a compatibility result on iOS. Normal builds keep HTTPS validation for manually entered video URLs.

The tests do not establish physical device HDR or Dolby Vision, audio quality, HDMI passthrough, thermal performance, exact frame-accurate seeking, chapter extraction from unknown files, or authenticated stream handling. Follow up with physical iPhone/iPad and Android devices, HLS/DASH, multiple audio and subtitle tracks, HTTP range sources, stream interruption, audio focus, orientation changes and long-form media.
