# Posting Navigator on Reddit

## Recommended first post

Use the five dark squares on [r/jellyfin](https://www.reddit.com/r/jellyfin/) with the Client flair if available. Start with the Severance cover. Use the full-width grid in a README or as a separate overview. On a 390 px feed the small tiles in that grid are only about 94 px wide. Individual slides give people room to read and inspect them.

1. Use the files in [dark/gallery](dark/gallery/) or unzip Gallery-Dark.zip and select the five files in filename order. Gallery-Light.zip contains the same sequence in light mode.
2. The third file is an animated GIF. [Reddit supports up to 20 images or GIFs in one gallery](https://redditinc.com/news/introducing-reddit-image-galleries). If the composer rejects the animation or shows it incorrectly, replace slide three with the [dark still](dark/seek-still.png) or the [light still](light/seek-still.png). Playback can vary by client. The [current Help page](https://support.reddithelp.com/hc/en-us/articles/15484546290068-Community-settings) describes galleries as static slideshows and lists video as a separate post type.
3. Use one MP4 where the community allows video. Start with the 16:9 film (1920 × 1080). Use the square edit (1080 × 1080) for a taller view in a narrow feed. The dark edit runs for 52.7 seconds. The light edit runs for 48 seconds. Both play at 60 fps without sound. If the player lets you choose a thumbnail, use the matching PNG. It shows the app name, platform and iPad at 11.70 seconds in dark mode and 11.95 seconds in light mode.
4. Describe what people can try now, how they can install it and one specific question for feedback. The [Apple README](https://github.com/AyaanZaveri/navigator/tree/main/apple) describes a prototype. Keep the distribution status accurate. The existing 250+ star line refers to the overall Navigator repository.
5. Write the post in your own words. Describe the actual use of AI in development and in preparing the screenshots, layouts, animation and draft. See [Jellyfin’s project policy](https://jellyfin.org/docs/general/contributing/llm-policies/) and the moderator reminder on this [recent client announcement](https://www.reddit.com/r/jellyfin/comments/1wcn6wn/). Keep server addresses, account details and credentials out of demonstrations.

## Community fit

The media columns reflect public community settings retrieved for this review. The community name links to its settings. Moderators may apply further restrictions. These checks do not establish account eligibility. No post was made on Reddit.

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

The dark 16:9 film places the Spindle logo and platform line to the left of the iPad and iPhone. The square edit places the logo and text above both devices. The mark and name scale together. See the [films and thumbnails](README.md) for both themes.

A beam of light passes through smoke and hits black sand. The camera stays low for the first second, then rises as the grains gather into two rings. A fixed beam lights the raised grains and the darker sand around them. The rings form six linked loops and settle into the [Spindle S11 mark](../../../assets/identity/navigator-mark.svg). At 7.30 seconds the diagonal of the mark lines up with the iPad rim. The camera follows the edge as the iPad turns to face the viewer. The iPhone rises into place in front of it.

Blender Cycles renders the sand, smoke and shadows. The animation matches 65,536 grains from the opening shot to the Chladni simulation. The grains collide and stack as the pattern changes. A local Metal renderer draws the dark sand bed, the haze behind the iPad, reflections, device models, screen recordings and motion blur. The device models are custom approximations made in Blender. The light film keeps its earlier opening.

“Watch offline.” opens on the Pluribus page. The camera moves closer as the page scrolls to the episode row. Episodes 4 and 6 are already downloading. The viewer presses and holds episode 5, then taps Download episode. The camera tilts and follows the row from episode 4 to episode 6. All three progress rings, sizes and speeds come from the same iPad simulator session.

The screens come from iPad and iPhone simulators. The dark film and gallery replace the old tab and composer symbols with the current Spindle artwork. The dark film uses the app’s own feedback for taps and the episode hold. The background picks up a faint tint from the artwork, seek preview and player. The filter samples frames on both sides of each displayed frame to keep the light in sync.

“Find the moment.” appears one word at a time. The camera follows the seek preview and softens the image behind it. The landscape phone stays level as the blue Brooklyn Nine-Nine title comes into focus. “Skip the intro.” appears above the phone and fades before the close view of the button. After playback resumes, Ask Navigator fills the frame. The title clears for the upright phone. The viewer can read the question and answer without a second block of text. The 4.3-second closing shot keeps the play triangle, name and credit in place. The outer compass turns and settles as the sand rises. The name and credit stay fully visible together for 2.63 seconds.

The feature headings in the dark film settle at Sunghyun Sans SemiBold (600). The Ask title has no subtitle. The dark gallery uses “Runs on your device” above the name of Apple’s Foundation Models framework.

The dark edit retimes the recorded key presses and removes the changing keyboard suggestions. The edit skips file selection, shortens the wait for transfer speeds and smooths the recorded swipe. It shortens scrolling, typing, buffering, the opening credits and the wait for the answer. The scrub uses 36 cached previews from two recordings of the same episode. The edit keeps each preview sharp as the video behind it goes out of focus. The Skip intro shot uses one take from the first controls through the tap. The Ask sequence keeps the question in view as the panel expands. It omits the brief Finding and Reading messages. The full Severance card fades in before the answer. The timing does not measure app performance.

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

The least favorable measured contrast for the light slide copy was 6.82:1 on the compressed GIF. Light cover teal reached 7.18:1. These measurements concern the marketing copy outside the devices. The light screens and playback controls remain as captured. Offline file checks covered the embedded downloads, simulated gallery controls and reduced motion. Browser rendering and playback on Reddit were not tested.
