# Playback prefetch

Status: built on 2026-12-10. Code: `Navigator/Player/PlaybackPrefetch.swift`,
`Packages/NavigatorKit/Sources/NavigatorKit/PlaybackPrefetchPolicy.swift`.

## Why Play was slow

On a Stremio-backed server (AIOMetadata), the first PlaybackInfo request for a
title gathers the releases from every add-on. Later requests use the
server's cache.

| Step | Cold | Warm |
| --- | --- | --- |
| POST PlaybackInfo (Play) | 11.3 s | 0.35 s |
| GET PlaybackInfo (stream list) | 5.8 s | 0.34 s |
| First 1 MiB of the stream (debrid link) | 2.8 to 3.2 s | 1.6 s |

The stream list felt fast because it paid the cold request while the viewer
read the list. Play paid it after the tap. The Jellyfin session also had a
15 s idle timeout, so a title with many add-ons failed with an error.

## What changed

- PlaybackInfo requests wait up to 60 s
  (`JellyfinService.playbackInfoTimeout`).
- A title page starts Play's lookup after 1.2 s on the page. When it
  arrives, AetherEngine warms the file's first 8 MiB and its Matroska cues or
  MP4 index (`AetherEngine.prewarm`).
- The same default lookup then keeps the title's version list
  (`PlaybackPrefetch.versions`), after the lookup, so the server gathers
  only once. The chevron's stream page and the Download button open with
  it ready.
- The stream list (Play, not Download) does the same for its first two
  streams after 0.4 s. A filter change restarts it.
- The player takes the prefetched session (`PlaybackPrefetch.take`) and joins
  a lookup still in flight. The stream URL carries the play session ID, and
  AetherEngine keys warmed bytes by the exact URL, so the player must load
  the same session for the bytes to count.

## Limits

- A lookup lasts 5 minutes. Playing a title drops its other lookups,
  because the resume point moves.
- AetherEngine keeps at most 64 MB of warmed bytes across all sources,
  drops the oldest first, and releases them under memory pressure.
- Settings > Playback > "Load before you press Play" is on by default.
- Low Data Mode turns it off. On cellular, only the lookup runs, not the
  bytes.
- AVPlayer (the fallback engine) does not use prefetched sessions.

## Measured on the iPhone 17 simulator

Cold titles on the AIOMetadata server, 15 s on the title page, Play to the
first frame. Times include about 0.5 s of test tool overhead.

| Title | Prefetch | First frame |
| --- | --- | --- |
| Weapons | off | 8.4 s |
| Bugonia | off | 7.5 s |
| One Battle After Another | on | 2.1 s |
| The Long Walk | on | 1.3 s |

Stream list, second card, server already warm: 2.0 s off, 1.4 s on (one run
each).

Chevron to the stream list showing its cards, cold titles, 15 s on the title
page: 3.9 s and 3.6 s off, 1.1 s and 1.1 s on. The 1.1 s includes the
page's zoom transition.

## Not done yet

- The next episode's bytes are not warmed during playback. The desktop app
  does this near the end, once 20 s is buffered.
- Continue Watching cards do not prefetch.
