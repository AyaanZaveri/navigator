# Navigator Mobile roadmap

Last reviewed: 2026-12-08.

This roadmap lists the major features that Navigator web has and the Expo app
does not. It also lists a few features that a phone app needs but the web app
does not have.

The mobile app is a different product from the web app. It uses Jellyfin for
the library, playback and watch progress. It uses TMDB and Cinemeta only for
metadata and artwork. Stremio, Nuvio, add-ons and debrid services are not part
of the mobile app, so this roadmap does not compare them.

[MOBILE-ROADMAP.md](MOBILE-ROADMAP.md) records the original build plan. Some of
its notes describe the earlier Stremio direction.

## What the mobile app has now

- Home with a hero carousel, Jellyfin Continue Watching and Jellyfin library
  rails.
- Search for movies and TV shows.
- Movie and series pages with seasons, episodes, cast, ratings and related
  titles.
- A stream picker that reads Jellyfin `PlaybackInfo`.
- A native player (AetherEngine on iOS, Media3 ExoPlayer on Android) with
  chapters, audio and subtitle tracks, playback speed, video framing and
  scrub previews.
- Playback reports and resume positions sent to Jellyfin.
- Settings for appearance, haptics, the Jellyfin account and metadata.

## Summary

| Priority | Feature | Web has it | Mobile today |
|---|---|---|---|
| P0 | Next episode and autoplay | Yes | No |
| P0 | Skip intro, recap and credits | Yes | No |
| P0 | Mark as watched or unwatched | Yes | No |
| P1 | Library and favorites | Yes | Recently added rails only |
| P1 | Playback and subtitle settings | Yes | Fixed defaults |
| P1 | Subtitle timing in the player | Yes | No |
| P1 | Person pages | Yes | Cast rail only |
| P2 | Playback stats | Yes | No |
| P2 | Open in an external player | Yes | No |
| P2 | Shuffle play for a series | Yes | No |
| P1 | Picture in Picture, AirPlay, lock screen controls | Not applicable | No |
| P1 | Transcoding and a cellular quality limit | Not applicable | Direct play only |
| P2 | Downloads for offline playback | Not applicable | No |
| P2 | Quick Connect and more than one server or user | Not applicable | One server, one user |

## P0: Keep people watching

### Next episode and autoplay

The web player offers the next episode near the end of an episode and can
play it automatically. The mobile player stops at the end.

- Web reference: `lib/media/episode-continuation.ts`,
  `lib/media/prefetch-next-episode.ts`, `components/player-next-episode.tsx`.
- Work: find the next episode from the season order or Jellyfin `Shows/NextUp`.
  Show an Up Next card near the credits with a countdown. Add an autoplay
  setting. Get the next `PlaybackInfo` before the current episode ends.
- Done when: an episode moves to the next one without leaving the player, on
  both engines, and the setting can turn this off.

### Skip intro, recap and credits

The web player shows Skip buttons and timeline marks for intro and credits.
The mobile player has neither.

- Web reference: `lib/media/skip-segments.ts`,
  `components/player-skip-segments.tsx`, `components/player-skip-timeline.tsx`,
  [skip provider audit](../docs/skip-provider-audit.md).
- Work: read Jellyfin Media Segments (`/MediaSegments/{itemId}`, Jellyfin
  10.10 and later) first. Use the web's third-party providers only as a
  fallback for servers without segments. Show a Skip button and segment marks
  on the timeline. Credits can start the Up Next card.
- Done when: a title with segments shows the correct Skip button at the
  correct time, and a title without segments shows nothing.

### Mark as watched or unwatched

The web card menu can mark a movie or an episode as watched or unwatched, and
cards show a watched mark. The mobile card menu has only Resume, details and
Remove from Continue Watching.

- Web reference: `components/media-card-menu.tsx`,
  `components/watched-indicator.tsx`.
- Work: call Jellyfin `UserPlayedItems` for a movie, an episode or a whole
  season. Add the actions to the card menu, the episode menu and the detail
  page. Show a watched mark and a progress bar on episode cards. Add Play from
  beginning for titles with a resume position.
- Done when: a change on mobile appears in Jellyfin web and the reverse.

## P1: Library and settings

### Library and favorites

The web app has a page for each Jellyfin library and syncs the saved library
with Jellyfin favorites. The mobile app shows only recently added rails on
Home.

- Web reference: `app/(main)/library/[id]/page.tsx`,
  `components/library-media-list.tsx`, `lib/server/sync/jellyfin/backend.ts`.
- Work: add a Library tab or screen for each Jellyfin view. Show a full grid
  with sort (date added, name, release date, rating) and filters (genre,
  watched, unwatched). Add and remove favorites from the detail page and the
  card menu. Add a Favorites rail to Home.
- Decide: Home shows only titles with an IMDb ID. The library grid should
  probably show every item, with a simpler detail page for items without
  external IDs.

### Playback and subtitle settings

The web app has Playback and Subtitles settings. The mobile app uses fixed
defaults.

- Web reference: `components/playback-settings.tsx`,
  `components/playback-language-settings.tsx`,
  `components/subtitle-settings.tsx`, `lib/media/playback-preferences.ts`,
  `lib/media/subtitle-preference.ts`.
- Work:
  - Preferred audio and subtitle language, applied when playback starts. Start
    from the Jellyfin user configuration (`AudioLanguagePreference`,
    `SubtitleLanguagePreference`, `SubtitleMode`).
  - Skip back and skip forward intervals.
  - Subtitle size, weight, color, outline and position.
  - Split Settings into categories as on web: Accounts, Playback, Subtitles,
    Appearance and About.
- Done when: both engines apply each setting, and the setting stays after a
  restart.

### Subtitle timing in the player

The web player can move subtitles earlier or later. The mobile player cannot.

- Web reference: `components/subtitle-timing-popover.tsx`.
- Work: add a timing control to the Audio & subtitles drawer. On iOS, the app
  applies the offset to its own cue overlay. Raise
  `maximumSubtitleOffsetSeconds` (now 0 in
  `native/aether/NavigatorAether.swift`) so AetherEngine keeps bitmap cues for
  the offset range. Android needs its own path through the Expo Video patch.

### Person pages

The web app has a person page with a biography and filmography. The mobile
cast rail does not open anything.

- Web reference: `app/(main)/person/[id]/page.tsx`,
  `components/person-filmography.tsx`.
- Work: add a person route with a photo, biography and filmography. Mark the
  titles that are in the Jellyfin library.

## P2: Player extras

### Playback stats

The web player can show codec, resolution, bitrate, dropped frames and HDR
format. This helps when a stream does not play well.

- Web reference: `components/player-playback-stats.tsx`,
  `lib/media/playback-stats.ts`.

### Open in an external player

The web app can hand a stream to another player.

- Web reference: `lib/media/external-players.ts`.
- Work: offer Infuse, VLC and Outplayer on iOS, and a system share or open
  intent on Android, from the stream picker.

### Shuffle play

The web app can play a random episode of a series.

- Web reference: `lib/media/shuffle-episode.ts`.

## Phone features the web app does not need

These are not web parity items, but people expect them in a phone video app.

| Priority | Feature | Notes |
|---|---|---|
| P1 | Picture in Picture | AVKit on iOS and the Android PiP window. Check AetherEngine support first. |
| P1 | AirPlay and Chromecast | AirPlay through the iOS route picker. Chromecast can play the Jellyfin stream URL directly. |
| P1 | Lock screen and Now Playing controls | Background audio session, artwork and remote commands. |
| P1 | Transcoding and a cellular quality limit | Mobile plays only direct sources from `PlaybackInfo`. Use Jellyfin `TranscodingUrl` with `MaxStreamingBitrate` when a source cannot play or the user sets a limit. |
| P2 | Downloads for offline playback | Original file or a transcoded copy, with offline progress sent to Jellyfin later. |
| P2 | Quick Connect and more servers or users | Jellyfin Quick Connect sign-in, a user picker and saved servers. |

## Release readiness

- Check Home, details, the stream picker and the player on physical iPhone,
  iPad and Android devices.
- Do an accessibility pass: VoiceOver, TalkBack, Dynamic Type and Reduce
  Motion.
- Add Maestro flows in `tests/` for each new feature in this roadmap.
- Prepare the store listing and privacy details.

## Out of scope

- Stremio, Nuvio, add-ons, TorBox, MediaFlow and other stream sources.
- Ask Navigator, scene search, AI providers and TinyFish web research.
- Aurora, artwork color extraction and decorative backgrounds.
- Desktop-only settings, such as the playback engine, HDR peak brightness,
  keyboard shortcuts and app updates.
