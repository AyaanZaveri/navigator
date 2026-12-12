# Posting Navigator on Reddit

## Recommended first post

Use the five dark squares on [r/jellyfin](https://www.reddit.com/r/jellyfin/) with the Client flair if available. Start with the Severance cover. Use the full-width grid in a README or as a separate overview. On a 390 px feed the small tiles in that grid are only about 94 px wide. Individual slides give people room to read and inspect them.

1. Use the files in [dark/gallery](dark/gallery/) or unzip Gallery-Dark.zip and select the five files in filename order. Gallery-Light.zip contains the same sequence in light mode.
2. The third file is an animated GIF. [Reddit supports up to 20 images or GIFs in one gallery](https://redditinc.com/news/introducing-reddit-image-galleries). If the composer rejects the animation or shows it incorrectly, replace slide three with the [dark still](dark/seek-still.png) or the [light still](light/seek-still.png). Playback can vary by client. The [current Help page](https://support.reddithelp.com/hc/en-us/articles/15484546290068-Community-settings) describes galleries as static slideshows and lists video as a separate post type.
3. Use the MP4 as a standalone post where native video is enabled. Each is a silent 41-second loop, 1080 × 1080 at 60 fps. The iPad opens Pluribus from Search, scrolls to the episodes and moves across the row. A long press on an episode card reveals Download episode and Download Season 1. The camera stays on the selected episode as its progress ring, transferred size and speed update. The phone passes in front of the iPad. The camera follows the seek preview, moves in on the Skip intro press and pulls back as playback resumes. Ask Navigator answers “Who created Severance?” before the film returns to the cover.
4. Describe what people can try now, how they can install it and one specific question for feedback. The [Apple README](https://github.com/AyaanZaveri/navigator/tree/main/apple) describes a prototype. Keep the distribution status accurate. The existing 250+ star line refers to the overall Navigator repository.
5. Write the post in your own words. Describe the actual use of AI in development and in preparing the screenshots, layouts, animation and draft. See [Jellyfin’s project policy](https://jellyfin.org/docs/general/contributing/llm-policies/) and the moderator reminder on this [recent client announcement](https://www.reddit.com/r/jellyfin/comments/1wcn6wn/). Keep server addresses, account details and credentials out of demonstrations.

## Community fit

The media columns reflect public community settings retrieved for this review. The community name links to its settings. Moderators may apply further restrictions. These checks do not establish account eligibility. No post or upload was made.

| Community | Gallery | Native video | Recommendation |
|---|---|---|---|
| [r/jellyfin](https://www.reddit.com/r/jellyfin/about.json) | Yes | Yes | First choice. Show a real use case like skip timings when the server has no marker. Follow the [rules](https://www.reddit.com/r/jellyfin/about/rules.json). A [recent client post](https://www.reddit.com/r/jellyfin/comments/1wcn6wn/) used four images. |
| [r/JellyfinCommunity](https://www.reddit.com/r/JellyfinCommunity/about.json) | Yes | Yes | Strong fit for a substantive third-party client update. Consolidate updates and avoid sales copy or repeated promotion. See [rules](https://www.reddit.com/r/JellyfinCommunity/about/rules.json) and [example](https://www.reddit.com/r/JellyfinCommunity/comments/1wcnj61/). |
| [r/aiostreams](https://www.reddit.com/r/aiostreams/about.json) | Yes | Yes | Only after testing Navigator with its [Jellyfin server](https://aiostreams.org/apps/jellyfin/). Use Development flair, show stream selection, hide the secret picker URL and answer questions. [Rules](https://www.reddit.com/r/aiostreams/about/rules.json) and [iOS example](https://www.reddit.com/r/aiostreams/comments/1xt0e36/). |
| [r/selfhosted](https://www.reddit.com/r/selfhosted/about.json) | Yes | No | Wait for a usable release with installation docs. The [rules](https://www.reddit.com/r/selfhosted/about/rules.json) reserve projects under three months old for the [current New Project Megathread](https://www.reddit.com/r/selfhosted/search/?q=%22New%20Project%20Megathread%22&sort=new). Use a comment with a demo link there. The native Apple client is newer than the repository. The rule does not say which date counts in that case. Once eligible for a standalone companion post, Wednesday with the appropriate flair is the safest choice. See [companion example](https://www.reddit.com/r/selfhosted/comments/1uwq1rk/). |
| [r/iOSProgramming](https://www.reddit.com/r/iOSProgramming/about.json) | Yes | No | [App Saturday](https://www.reddit.com/r/iOSProgramming/wiki/app-saturday/) requires the stack, a technical challenge and solution, and AI disclosure. [One app post per year](https://www.reddit.com/r/iOSProgramming/about/rules.json). A writeup on thumbnail seeking would fit. |
| [r/iosapps](https://www.reddit.com/r/iosapps/about.json) | Yes | Yes | [Check eligibility](https://www.reddit.com/r/iosapps/about/rules.json). Main feed promotion requires at least 300 karma, a 90-day account, 30 days on the App Store or TestFlight, and a further qualifying criterion. Disclose developer status, include pricing flair and explain problem, comparison and pricing. Write it yourself. Official distribution only. Consider the App Shelf thread if eligible there. |
| [r/TestFlight](https://www.reddit.com/r/TestFlight/about.json) | No | No | [TestFlight links only](https://www.reddit.com/r/TestFlight/about/rules.json). Save this for a public beta. |
| [r/apple](https://www.reddit.com/r/apple/about.json) | No | No | Developers may use a Sunday text post, California time, if they meet the [activity requirements](https://www.reddit.com/r/apple/wiki/rules/). |
| [r/homelab](https://www.reddit.com/r/homelab/about.json) | Yes | No | Lower priority. [Software project requirements](https://www.reddit.com/r/homelab/about/rules.json) include local karma, designated flair, AI disclosure and specific project questions. |
| [r/sideloaded](https://www.reddit.com/r/sideloaded/about.json) | Yes | Yes | Only if there is a useful sideloading workflow to explain. [Read the rules](https://www.reddit.com/r/sideloaded/about/rules.json) before linking any build. |

Skip a generic Jellyfin launch post in [r/Stremio](https://www.reddit.com/r/Stremio/) or [r/StremioAddons](https://www.reddit.com/r/StremioAddons/). The native Apple client needs a specific connection to those communities. No AIOStreams compatibility test was performed.

## Visual choices

The video uses the same front views as the gallery. Custom 3D geometry adds the sides and edge reflections during turns. The device sides are approximations. The cover uses a still capture. The feature shots use recordings from Navigator on iPhone and iPad simulators. Touch indicators mark the poster tap, the episode hold, Download episode and Send. The Skip intro button shows its native glass animation. The video uses camera motion blur and a speed ramp during seeking. The background glow picks up the Pluribus artwork, then follows the thumbnail and the player. The glow is part of the video edit. The edit skips file selection and cuts ahead in a real transfer. It retimes scrolling, seeking and typing. It trims buffering, the tail of the opening credits and the wait for the answer. The camera settles before typing starts and again before the result card opens. The edit keeps the recorded question visible across a five-frame gap as the card expands. The timing does not measure app performance.

The [2024 Apple keynote grids](https://512pixels.net/2024/06/wwdc24-the-os-bento-boxes/) and [2025 examples](https://www.macstories.net/news/wwdc-2025-all-the-small-things-bento-box-version/) informed the narrow gutters, shared radius and flat surfaces. The new banners are 2954 × 1492 pixels.

| Element | Before | After |
|---|---|---|
| Gap between tiles | 40 px | 22 px |
| Outer margin | 80 px | 26 px |
| Corner radius | 120 px and 81 px | 54 px on every banner tile |
| Elevation | Two shadows and an outline | None |
| Light surround | #f3f5f7 to #e8edf1 | #e9e9eb |
| Dark surround | #1c2024 to #101317 | #000000 |
| Dark cover | Blue glow from the Severance artwork | 68% glow strength with a wider fade from blue to charcoal beside the phone |
| Dark Skip tile | Copper glow | 71% of the original glow |
| Dark Ask tile | Olive and teal glow | 81% of the original glow |
| Light cover | #f8fcfb with blue gradients | #fdfefe with 30% of the original tint |
| Light download and player tiles | Cream, peach and copper gradients | #ffffff |
| Light Ask tile | #f8fcfb with olive and teal gradients | #ffffff with 17% of the original tint |

The least favorable measured contrast for the light slide copy was 6.82:1 on the compressed GIF. Light cover teal reached 7.18:1. These measurements concern the marketing copy outside the devices. The original screens and playback controls remain as captured. Offline file checks covered the embedded downloads, simulated gallery controls and reduced motion. Browser rendering and playback on Reddit were not tested.
