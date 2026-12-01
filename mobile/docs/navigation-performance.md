# Mobile title navigation

Push the native route before loading full title metadata, artwork, or stream results. Keep one non-collapsible root view and the same title and toolbar mounted while the remaining detail content loads. The Android experimental stack requires the native header configuration to remain its last direct child. Replacing the route root violated this requirement on a physical Pixel.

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

## Source-screen focus optimization

The Home screen previously subscribed directly to the router's focus context. On blur it rebuilt gesture handlers, removed neighboring hero compositions and changed native texture caching before the destination could render. Keep these resources stable during the native opening animation. Defer Home visual focus loss by 400ms, cancel this work on immediate return, and keep actual status-bar focus separate. Retained carousel and Continue Watching artwork no longer subscribe individually to focus. Search isolates prefetch focus from the result grid.

A second wireless ADB test on the same Pixel and development client compared four repeated taps on the same featured title before and after the focus change. The first visit in each group includes the initial lazy detail mount. The native navigation animation was unchanged.

| Median of four taps | Before | After |
| --- | ---: | ---: |
| Committed tap to first route render | 160 ms | 54 ms |
| Committed tap to arrival layout callback | 262 ms | 105 ms |
| Committed tap to full detail layout callback | 415 ms | 257 ms |

Single follow-up checks opened a Home poster in 92ms, a Search movie in 106ms and Continue Watching in 92ms to the arrival layout callback. Continue Watching presented its stream selector. A Back action during the opening transition returned to Home. No timing markers remain in the source. These measurements demonstrate that source-screen render work contributes to navigation delay in this development session. They do not establish release-mode or iOS performance.

## Frame continuity check

A subsequent recording of the same Home poster opening on the Pixel showed the cached logo on the arrival view at frame 79, a missing logo at frame 80, and the replacement logo at frame 81. The cached backdrop appeared abruptly at frame 91.

The route now mounts a single title and toolbar. The body attaches once after the initial layout with a 120ms opacity reveal. The first backdrop uses the existing artwork reveal curve even on a late cache hit; a late cache callback cannot cancel that reveal. A shared JavaScript module warms on idle without mounting an offscreen detail page.

Reviewed 45 consecutive captured frames of the corrected poster opening, along with a featured-title recording. The logo remained continuous after its first appearance, controls entered once and the backdrop brightened gradually. Three warm featured-title layout callbacks occurred at 122ms, 122ms and 102ms after the tap. A Home poster took 132ms to its arrival layout and 276ms to its detail-content layout; the first featured title after a fresh app process took 215ms to arrival. Continue Watching also opened the stream selector. These are development-client observations only; no native rebuild or release-mode test was performed.

## Episode glass and detail backdrop arrival

Wireless ADB recordings of Black Mirror on the same Pixel showed the sharp episode still appearing before the glass raster. The lower copy area briefly had a neutral gray fill. The backdrop also gained much of its brightness in a single captured frame.

Start the leading two episode derivatives after the initial detail layout, before the secondary rail mounts. Use the same source and geometry query for the mounted card. While the raster is pending, feather the actual sharp still into the dark card surface. A delayed glass layer dissolves over 180ms, including a late cache hit. The first detail backdrop keeps its 300ms reveal with a gradual onset.

In the warm Black Mirror recording, the backdrop brightened across consecutive frames and the first displayed episode still already had its lower glass. A separate Ozark recording and a subsequent warm reopening also showed the lower material settling without the prior gray shelf. In the final Ozark recording, frames 38 through 69 captured the gradual backdrop reveal, and frames 79 through 90 captured the episode placeholders, first displayed stills and settling glass. Some frames were not captured during development-client stalls. These checks establish visual continuity in the sampled recordings, not a controlled cold-cache speed comparison or an iOS/iPadOS result.
