# Mobile title navigation

Push the native route before loading full title metadata, artwork, or stream results. Keep one non-collapsible root view mounted while the arrival screen changes to the full detail tree. The Android experimental stack requires the native header configuration to remain its last direct child. Replacing the route root violated this requirement on a physical Pixel.

Reserve the title wordmark area during loading. Show the cached decoded logo when available. Use plain title text only if the preferred and fallback logo sources fail or are unavailable. This follows the loading behavior in [Nuvio's detail hero](https://github.com/NuvioMedia/NuvioMobile/blob/cmp-rewrite/composeApp/src/commonMain/kotlin/com/nuvio/app/features/details/components/DetailHero.kt), without copying its interface.

## Wireless ADB check

Pixel 10 Pro XL, Android 17, existing Expo development client and live Metro source, November 30, 2026. Used temporary JavaScript timestamps at the committed tap, arrival view layout callback and full detail view layout callback. These are layout callback timings, not touch-to-photon measurements. No release build, native client rebuild, or baseline comparison was performed.

| Entry point | Tap to arrival layout | Tap to detail layout |
| --- | ---: | ---: |
| Featured title | 287 ms | 578 ms |
| Home poster | 300 ms | 486 ms |
| Search movie | 195 ms | 385 ms |
| Search series | 165 ms | 310 ms |
| Continue Watching | 398 ms | 818 ms |

All five paths opened the correct destination. Continue Watching also opened the signed-in stream selector. The featured, Search movie and Home poster recordings showed the logo without a temporary plain-text title. These checks do not establish iOS, iPadOS or release-mode performance. The temporary timing markers were removed after testing.
