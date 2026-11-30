# Mobile list performance

Use the shared rendering policy in `lib/list-render-policy.ts`. Do not select a
list engine for the whole app based on a synthetic benchmark.

- Fixed-size horizontal rails use React Native FlatList with stable keys and
  explicit item geometry. Retain complete small resume, episode and cast rails
  within their limits. Large catalogs use a bounded window, with more overscan
  during interaction. Android detaches native views outside the viewport.
- Use `useRailArtworkReadAhead` for artwork-heavy rails where the actual image
  source is known. Warm a bounded range in the disk cache, with at most two
  simultaneous requests across these rails. Do not prefetch a full catalog on
  every scroll event.
- Previously displayed artwork must not play its entrance fade again.
  Continue Watching keeps the previous backdrop visible until a replacement
  displays. Cold images retain an identifiable title or initials fallback.
- Android standalone stream results use FlashList v2, with separate recycling
  pools for provider headings and result cards. Keep row identities stable
  across filters and provider arrivals. Keep the native ScrollView and apply
  overscroll motion to individual cells. iOS retains its SectionList and glass
  layout until the recycler can be tested on an Apple device.

## Device measurements

Pixel 10 Pro XL, existing Expo development client, November 30, 2026. Android
`dumpsys gfxinfo` frame statistics from scripted rapid scrolls. These are
missed frame deadlines, not average FPS.

| Surface | Before | After |
| --- | ---: | ---: |
| Continue Watching | 7 / 445 (1.57%) | 2 / 437 (0.46%) |
| Cast | 8 / 443 (1.81%) | 5 / 479 (1.04%) |
| Catalog | 12 / 430 (2.79%) in prior session | 9 / 473 (1.90%) |
| Stream results | 24 / 368 (6.52%) | 22 / 428 (5.14%), repeat 21 / 608 (3.45%) |

A separate episode rail regression check missed 11 / 446 deadlines (2.47%).
Sampled warm cast, resume and catalog recordings showed loaded artwork during
rapid reversals.

The native SectionList per-cell motion trial missed 29 / 346 deadlines (8.38%).
The earlier nested Home FlashList trial also performed worse than FlatList.
Keep the measured hybrid approach. These samples are not release-mode
benchmarks and do not establish cold-cache or iOS performance.

## References

- [Expo SDK 56 FlashList](https://docs.expo.dev/versions/v56.0.0/sdk/flash-list/)
- [FlashList v2 usage](https://shopify.github.io/flash-list/docs/usage/)
- [React Native FlatList optimization](https://reactnative.dev/docs/0.85/optimizing-flatlist-configuration)
- [Nuvio Compose stream screen](https://github.com/NuvioMedia/NuvioMobile/blob/cmp-rewrite/composeApp/src/commonMain/kotlin/com/nuvio/app/features/streams/StreamsScreen.kt)
- [Streamyfin shared card rail](https://github.com/streamyfin/streamyfin/blob/develop/components/cards/CardRow.tsx)
