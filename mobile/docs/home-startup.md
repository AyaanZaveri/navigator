# Home startup and artwork recovery

Home uses a bounded stale-while-revalidate snapshot instead of waiting for
all metadata and artwork requests on each app launch.

- Restore the last successful public hero, catalogs, and recent title
  metadata from AsyncStorage before rendering the app. Keep original fetch
  timestamps so fresh queries do not repeat on a quick restart. The normal
  query stale times control background refresh.
- Persist at most seven days of data, 96 compact title artwork summaries, 32 full detail entries, and 400,000
  serialized characters. Give Home catalogs and compact artwork summaries priority over full title details.
  Never persist native image references, streams, session tokens, or
  arbitrary queries.
- Store Continue Watching and a bounded set of account catalog rows in a
  separate snapshot. Bind it to an opaque local session scope in SecureStore.
  Rotate the scope and clear the snapshot on sign-in or sign-out.
- Publish the first four resolved TMDB catalog entries before the remaining
  identity requests finish on a first load. Retain prior complete rows
  during refresh. On a genuine cold load, show static layout placeholders
  only until content is available, not a spinner over cached rows.
- Use the native Expo Image disk cache for downloaded artwork. Retry exhausted
  artwork sources twice with a staggered delay. Do not replace a usable
  fallback or replay cached reveals. Hero artwork can fall back to a
  smaller provider image, the independent public IMDb backdrop, or a poster.
  Show the selected hero's sharp image while its blur is composed. Continue
  Watching uses a textless backdrop with a separate, centered wordmark.
  Show title text only when the logo is unavailable or all logo sources fail.
  Do not use a title-bearing backdrop or poster beneath the logo.
- Retry failed logo loads and preserve a displayed logo until replacement
  metadata and image pixels are ready.

## References

- [Nuvio Home repository](https://github.com/NuvioMedia/NuvioMobile/blob/cmp-rewrite/composeApp/src/commonMain/kotlin/com/nuvio/app/features/home/HomeRepository.kt):
  retain prior content and prioritize initial catalog batches.
- [Nuvio Continue Watching enrichment cache](https://github.com/NuvioMedia/NuvioMobile/blob/cmp-rewrite/composeApp/src/commonMain/kotlin/com/nuvio/app/features/watchprogress/ContinueWatchingEnrichmentCache.kt):
  profile-scoped durable snapshots.
- [Streamyfin query persistence](https://github.com/streamyfin/streamyfin/blob/develop/utils/queryPersistence.ts):
  allowlist and bound persisted data.
- [Expo Image SDK 56](https://docs.expo.dev/versions/v56.0.0/sdk/image/):
  native memory and disk image caching.
- [TanStack Query persistence](https://tanstack.com/query/latest/docs/framework/react/plugins/persistQueryClient):
  restore before fetch, expire and version persisted data.

## Checks

On the connected Pixel, the running development client wrote a public
snapshot and an account snapshot with 24 resume entries and eight add-on
rows. Tests cover restore, cache expiry, incompatible metadata revisions,
background fetch failure, account scope changes and initial catalog batches.
The Pixel was in active playback testing, so a forced app restart was not
performed in this pass.

Home catalog posters and other plain artwork use native image cross-dissolves only for confirmed cold images. The native image view remains visible during loading; an animated parent opacity gate around clipped cells could leave cached, decoded posters invisible. Cached and previously displayed images do not replay the transition.

## Artwork transition regression checks

The Pixel development-client reload recovered cached catalog posters and
branded Continue Watching artwork. The device cache contained compact artwork
metadata for all 24 resume entries, including 23 branded backdrops. The
recorded gray startup interval included loading the Metro bundle and is not
a packaged-app cold-start benchmark.

On the Pixel, a rapid horizontal/vertical catalog scroll sample missed 19 of
604 frame deadlines (3.15%). A mixed rail-drag and thumb-swipe sample after
restoring the lightweight Android carousel preview missed 22 of 483 frame
deadlines (4.55%). Sampled active carousel FPS was mostly 100–120. Inspection
of all 474 frames of the final recording found no fully black hero artwork
frames using the same low-luma check that detected three in the preceding
recording. These are warm development-client samples, not a guarantee of
zero missed frames or iOS performance.
