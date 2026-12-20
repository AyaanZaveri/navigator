# Skip segments and next episode

Status: built on 2026-12-10, steps 1 to 5 of section 6. Step 6 (later work) is open. The skip pill and Up Next card sit on a thumb anchor (`PlayerSkipAnchor` in `PlayerLayoutMetrics.swift`): 32 % of the window height up on phones in landscape, 20 % on tablets (just above the chrome), between the two for other window sizes. They do not move when the chrome shows or hides.

This plan covers four things:

- Skipping intros, recaps, credits and previews.
- Playing the next episode.
- A "still watching" check.
- Online skip timings for segments missing from Jellyfin. Viewers can turn them off.

It draws on four sources:

- The desktop app (`lib/media/skip-segments.ts`, `lib/media/use-episode-continuation.ts` and their tests in `scripts/test-skip-*.cjs`).
- jellyfin-web 12.4.
- Jellyfin Android TV.
- Swiftfin 1.7, Streamyfin, Infuse and Plex.

## 1. Decisions

| Topic | Decision | Why |
|---|---|---|
| First source | Jellyfin `/MediaSegments/{itemId}` | Server data, no privacy cost, matches the file. Intro Skipper, Chapter Segments and the TheIntroDB plugin all write here. |
| Online sources | On by default. Viewers can turn off all lookups or individual providers, and drag providers into their own priority order. | Providers receive public title IDs and, for shows, season and episode numbers. TheIntroDB and SkipDB also receive the runtime. |
| Merging | Per segment type. A Jellyfin segment of a type wins over every online one. Online ranges that overlap a Jellyfin segment by more than 2 s are dropped. | Infuse shows two Skip Intro buttons when sources disagree. Never do that. |
| Default actions | Intro: ask. Recap: ask. Credits: ask. Preview and commercial: off. | Same as jellyfin-web and Android TV. |
| Auto-skip | Opt-in per type. It skips at once and turns the pill into "Undo" for 5 s. | Faster than a countdown, and safe because one tap reverses it. |
| Online data | Never auto-skips unless the match is exact (SkipDB `exact`, confidence of 0.8 or more). Otherwise it can only ask. | Online timings can come from another release. |
| Next episode | `/Shows/{seriesId}/Episodes?startItemId=&limit=2&isMissing=false`, take the second item. | Follows the server's order across seasons and specials. `/Shows/NextUp` returns the current episode until it passes 90 %. |
| Autoplay setting | The server's `UserConfiguration.EnableNextEpisodeAutoPlay`. | It stays in step with jellyfin-web and Swiftfin. |
| Up Next timing | Credits start (an outro that reaches the last 5 s of the file). Without one: 30, 35 or 40 s before the end, for runtimes of 10, 40 and 50 minutes or more. | jellyfin-web values. Credits start first, as Netflix and Plex do. |
| Countdown | 10 s, never longer than the time left. "Watch credits" stops it. At the real end, a 5 s countdown runs once more. | Streamyfin and Netflix. The desktop app's 5 s end countdown covers "Watch credits". |
| Advance | The player stays on screen. A new `PlayerModel` replaces the old one behind the loading view, with the next episode's backdrop and logo. | No fade out and back in between episodes. |
| Marking watched | Advancing from the credits marks the episode played. | Jellyfin only marks played at 90 %, and long credits start earlier, so the episode would stay in Continue Watching. |
| Still watching | On by default. After 3 episodes in a row, or 90 minutes, with no touch or remote input, the card asks "Still watching?" and does not count down. | jellyfin-web "default" preset. It keeps a sleeping viewer's history clean. |
| VoiceOver | No auto-advance and no auto-hide while VoiceOver runs. | WCAG 2.2.1: time limits must be adjustable. |

## 2. Data layer (NavigatorKit)

New files, all pure where possible, with unit tests.

### `SkipSegment.swift`

```swift
public struct SkipSegment: Hashable, Sendable {
    public enum Kind: String, Sendable { case intro, recap, credits, preview, commercial }
    public enum Source: String, Sendable { case jellyfin, theIntroDB, skipDB, introDB }
    public enum Trust: Sendable { case exact, verified, unverified }
    public var kind: Kind
    public var start: Double   // seconds
    public var end: Double     // seconds, exclusive
    public var source: Source
    public var trust: Trust
}
```

### `SkipSegmentPlan.swift`

This is the resolver. It is pure and owns every rule.

- `merge(jellyfin:online:duration:) -> [SkipSegment]`:
  - Clamp each segment to `[0, duration]` and treat a null end as the duration.
  - Drop a segment that ends at or before its start.
  - Drop intros and recaps that start after half the runtime.
  - Drop credits that start before half the runtime or last longer than half of it.
  - Join touching segments of the same type, as Swiftfin does.
  - Then apply the priority and overlap rules from section 1.
  - Online priority, from the desktop tests:
    1. SkipDB, verified or corroborated.
    2. TheIntroDB with confidence of 0.5 or more.
    3. IntroDB.
    4. The unverified rest.
  - An unverified intro is corroborated when a second source agrees on both edges within 3 s.
- `active(at:segments:skipped:) -> SkipSegment?`:
  - The segment under the playhead.
  - Ignore Skip segments under 1 s and Ask segments under 3 s.
- `rearm(after seek:)`:
  - A seek back before a skipped segment offers it again.
  - A seek that lands within 0.25 s of a segment's end does not (the stale seek echo bug in desktop commit 5aed0108).
- `autoSkipAllowed(_:)`: only when playback crosses the start, never after a seek into the middle.
- `upNextTime(segments:duration:) -> Double?`: the credits start, or the jellyfin-web fallback.
- `completesItem(position:duration:creditsStart:) -> Bool`:
  - True at 90 % or at the credits start, whichever comes first.
  - A credits start before 50 % is ignored.

Port the desktop fixtures and cases as Swift Testing tests:

- `scripts/fixtures/modern-family-s08e16-skips.json`
- credits at 0
- opening titles labelled as credits
- a post-credits scene between two credits ranges
- an `ended` event at 47 %

### `JellyfinService+Segments.swift`

- `segments(itemID:)` calls `Paths.getItemSegments`. Read `MediaSourceInfo.hasSegments` from PlaybackInfo first and skip the request when it is false.
- Run it in parallel with `playbackSession(for:)`. Playback never waits for it.
- `nextEpisode(after item:) async throws -> MediaItem?`:
  - Uses the Episodes query above.
  - Skips episodes that have not aired or have no media.
  - Returns nil at the end of the series.
- `autoplayNextEpisode` reads and writes `EnableNextEpisodeAutoPlay` through the user configuration.
- `PlaybackSession` gains `segments` loading state and `seriesProviderIDs` (IMDb, TMDB, TVDB) for online lookups. These come from one series `getItem` with `fields=[.providerIDs, .displayOrder]`, cached per series.

### `SkipTimingProviders.swift`

- One small client per provider. Endpoints and checks follow the desktop code:
  - **TheIntroDB:** `api.theintrodb.org/v4/media` with `tvdb_id` or `tmdb_id` or `imdb_id`, `season`, `episode`, `duration_ms` and `details=true`.
  - **SkipDB:** `api.skipdb.tv/api/segments` with `adjust=none`, `duration`, and a check that the echoed IDs match the request.
  - **IntroDB:** `api.introdb.app/segments`. No proxy is needed in a native app.
- Each request has a 5 s timeout.
- Results arrive one by one. The plan re-merges as each provider answers, so a slow one never delays the first pill.
- Disk cache:
  - Hits are kept 30 days, misses 3 days. TheIntroDB answers last one day, because its terms allow only temporary caching.
  - The key is the provider, the ID, season, episode, and the runtime rounded to 10 s.
- Respect 429 responses and `X-RateLimit-Reset`.
- No API keys.
- Movies are looked up too: credits matter for them. Intros rarely do.
- AniSkip is left out. It needs a MyAnimeList ID, which Jellyfin rarely stores. Revisit with an ID map.

## 3. Player

### State

`PlayerModel` gains a `SkipController`, which holds the segments, the skipped set and the auto-skip "undo" window. It also gains an `EpisodeContinuation`, which holds the next item, its prepared session, the card phase and the countdown deadline. Both are driven from the existing 250 ms `tick()`. Seeks go through `seek(to:)`, so `rearm` hooks in there.

Card phases: `hidden → offered (countdown) → dismissed ("Watch credits") → ended (5 s countdown) → advancing`, plus `stillWatching`.

### Advance

`PlayerScreen` owns `@State model`. To advance:

1. Close the old model with an ended stop report, and mark the episode played when `completesItem` says so.
2. Make a new `PlayerModel` for the next item. Pass the prepared session and segments when they are ready.
3. Show `PlayerLoadingView` with the next episode's artwork until its first frame.

The screen, orientation and PiP host stay put.

Preload:

- When the card is about 5 minutes or 25 % from showing (desktop values), fetch the next episode's PlaybackInfo, segments and artwork.
- Warm the first 8 MB of the next episode's file once its PlaybackInfo arrives, as the title page does. The warm follows the Playback prefetch setting and skips cellular and capped quality. The next player waits up to 3 seconds for a warm still downloading.
- Keep the same version when the item has several: match the current source's name and technical line, as the desktop release preference does.

Home reloads once, after the final close, not after each episode.

### Skip pill

- A glass capsule at the bottom trailing edge. It uses `PlayerChromeButton` in its pill form, as the Retry button does, with a Lucide `chevrons-right` icon.
- Labels, in sentence case per `DESIGN.md`: "Skip intro", "Skip recap", "Skip credits", "Skip preview", "Skip ad".
- Position:
  - With the chrome hidden, it sits on the utility row's baseline.
  - With the chrome up, it lifts above the utility circles. It uses the same measured `utilityCircleTop` the subtitles use, and the same `PlayerStyle.ease(0.2)`.
- Timing:
  - It shows at the segment start, or 2 s before an intro (desktop lead-in).
  - With the chrome hidden, it stays 8 s and then fades.
  - It comes back whenever the chrome shows, until the segment ends.
- Motion:
  - Enter: fade with a 0.96 to 1 scale over 240 ms.
  - Exit: 160 ms.
  - Press: 0.97.
  - Reduce Motion: fade only.
- Auto-skip: the pill morphs to "Undo" with a `rotate-ccw` icon for 5 s. Undo seeks back to the segment start and marks the segment as asked.
- Haptics: a selection tick on skip.
- Accessibility:
  - On appear, announce "Skip intro available".
  - Identifier: `player-skip-<kind>`.
- On the timeline: draw each segment as a faint range on the pill bar, as the desktop app does.

When an Up Next card is possible, "Skip credits" becomes the card's job. The pill does not show for credits that reach the end.

### Up Next card

- A small glass panel at the bottom trailing edge, above the utility row. Its parts:
  - The episode's still, through the existing episode image path.
  - "Up next".
  - `S1 E3 · Title`.
  - A play button wrapped in a draining ring.
  - A text button: "Watch credits", or "Cancel" when the card shows without credits.
- The ring drains linearly over the countdown. With Reduce Motion it is static, and a label reads "Plays in 10 s".
- Tap the card or the play button to advance now.
- If the server autoplay setting is off, the card shows "Play next" with no ring.
- Seeking back before the card time hides it, and it can come back.
- A drawer opening hides it.
- tvOS: the card is a `focusSection` and takes preferred focus, Menu dismisses it, and Play/Pause never advances.
- Identifiers: `player-up-next`, `player-up-next-play`, `player-up-next-dismiss`.

A "Next episode" button (Lucide `skip-forward`) joins the utility row for episodes that have a next one. It is always available, as on desktop.

### Still watching

- Count the episodes that advanced on their own and the minutes since the last touch, remote or keyboard input.
- At the threshold, the card shows "Still watching?" with "Continue" and "Stop". "Stop" closes the player.
- No countdown in this state.

## 4. Settings

A new "Playback" section in Settings:

| Row | Control | Default |
|---|---|---|
| Autoplay next episode | Toggle (saved on the server) | Server value |
| Intros | Menu: Ask, Skip automatically, Off | Ask |
| Recaps | Menu | Ask |
| Credits | Menu | Ask |
| Previews | Menu | Off |
| Still watching check | Menu: Off, After 2, 3 or 5 episodes | After 3 episodes |
| Online skip timings | Toggle, then one row per provider with its logo and a toggle | On |

Navigator uses the default when there is no saved choice. It keeps a saved opt-out and each provider setting across launches. Turning off online skip timings limits lookups to Jellyfin. The skip action for each segment type stays independent of the timing source.

## 5. Credits

Add TheIntroDB, SkipDB and IntroDB to the "Data and services" group on the licenses screen, with these notices:

- **IntroDB:** "Contains data from IntroDB (introdb.app), available under the ODbL." Use the same logo as the web credits (`public/logo/credits/introdb.svg`) only to identify the service. Its design policy asks apps not to clone the IntroDB website or branding.
- **SkipDB:** ODbL 1.0 with its reciprocity clause; read-only display is exempt. The logo is `skipdb_256.png`.
- **TheIntroDB:** the logo is CC BY-SA 4.0 from `TheIntroDB/theintrodb-assets`. Its data license is in section 4 of its terms (`theintrodb.org/docs/terms`, updated 2026-09-20):
  - A limited, revocable license for client-side, non-commercial apps. Requests must come from the viewer's device.
  - Attribution is asked for, not required: the name and a link to `theintrodb.org`.
  - No storing or caching to rebuild the database. Temporary client-side caching for performance is allowed. The 30-day cache keeps one answer per episode for playback only, but check this reading before shipping.

## 6. Build order

1. NavigatorKit: `SkipSegment`, `SkipSegmentPlan`, Jellyfin segments, `nextEpisode`, the autoplay flag, and tests.
2. Player: the skip pill (ask and auto-skip with Undo), timeline ranges and the Next episode button.
3. Player: the Up Next card, the in-place advance, marking played, and preload.
4. Settings "Playback" section and still watching.
5. Online providers, cache and credits.
6. Later: AniSkip, auto-skip in Picture in Picture, and the tvOS focus pass.

Steps 1 and 2 can run in parallel once the `SkipSegment` type is fixed. Step 5 only needs the `SkipSegment` type, so it can run beside steps 2 to 4.

## 7. Checks

- Unit tests for every rule in `SkipSegmentPlan` and the next-episode query mapping.
- The demo server has no segments. Check on the owner's server, which needs a segment provider such as Intro Skipper and a completed "Media Segment Scan".
- Maestro: `skip-intro.yaml` (pill appears, skip lands after the intro) and `up-next.yaml` (seek near the end, card appears, Play now opens the next episode with `player-first-frame`).
