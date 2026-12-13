# Navigator for iPhone and iPad

Use the **16:9 launch film** for the [native Apple client](../../../apple/README.md) on the web and in landscape players. The square edit gives the phone more space in a narrow feed. The dark edit runs for 52.7 seconds. The light edit runs for 48 seconds. Both formats play at 60 fps without sound.

| Theme | 1920 × 1080 | 1080 × 1080 |
| --- | --- | --- |
| Dark | [Film](dark/demo-16x9.mp4) · [Thumbnail](dark/thumbnail-16x9.png) | [Film](dark/demo.mp4) · [Thumbnail](dark/thumbnail.png) |
| Light | [Film](light/demo-16x9.mp4) · [Thumbnail](light/thumbnail-16x9.png) | [Film](light/demo.mp4) · [Thumbnail](light/thumbnail.png) |

The dark films show the Spindle logo beside both devices in widescreen and above them in square. The dark thumbnails show the iPad and iPhone at 11.70 seconds. The light thumbnails show the earlier edit at 11.95 seconds.

## Reddit galleries

Each gallery folder contains five files in upload order. The overview is a separate image. The dark gallery uses the [Spindle S11 logo](../../../assets/identity/README.md) and Sunghyun Sans SemiBold headings. The light gallery keeps the earlier artwork.

| Theme | Five slides | Wide overview | Still for slide 3 |
| --- | --- | --- | --- |
| Dark | [Gallery](dark/gallery/) | [PNG](dark/overview.png) | [PNG](dark/seek-still.png) |
| Light | [Gallery](light/gallery/) | [PNG](light/overview.png) | [PNG](light/seek-still.png) |

![Dark overview of Navigator, downloads, seeking, intro skipping and Ask Navigator](dark/overview.png)

![Light overview of the same five slides](light/overview.png)

## Prepare a post

Start with the Severance cover. Slide three is an animated GIF. If the Reddit preview does not play it, replace it with the matching still.

For a video post, choose one film. In the dark edit, two rings of black sand form six linked loops, then the [Spindle S11 mark](../../../assets/identity/navigator-mark.svg). The tip lines up with the edge of the iPad. The iPad opens on Home. The iPhone rises into view beside it.

“Watch offline.” follows three Pluribus downloads on the iPad. Episodes 4 and 6 are already downloading when the viewer presses and holds episode 5. The camera moves closer, tilts and pans across all three progress rings and transfer speeds.

“Find the moment.” introduces thumbnail seeking. “Skip the intro.” appears above the landscape phone. The Ask Navigator title clears before the viewer sees the question and answer. The closing shot lasts 4.3 seconds. The outer compass turns around the fixed play triangle. The name and credit stay centered as the sand rises.

Both edits use simulator recordings. The dark edit updates the tab and composer symbols, retimes the recorded key presses and hides keyboard suggestions. Both edits skip file selection and shorten waits. The dark edit uses cached previews from two recordings of the same episode. The full Severance card fades in before the answer. The timing does not measure app performance.

Review the [draft text](post.txt) and [community guide](posting-guide.md) before posting. Check the release status, star count and current subreddit rules. Describe the development process and AI assistance in your own words.

The dark gallery uses simulator screenshots. The edit replaces the previous symbol in the tab bar and the Ask field with the current Spindle artwork. The [Foundation Models icon](https://developer.apple.com/assets/elements/icons/foundationmodel/foundationmodel-128x128_2x.png) beside “Runs on your device” in the dark gallery comes from [Apple’s framework page](https://developer.apple.com/foundation-models-framework/). The icon is part of the slide layout, outside the phone. Confirm permission for promotional use before publishing. See [Apple’s trademark guidelines](https://www.apple.com/legal/intellectual-property/guidelinesfor3rdparties.html). Third-party artwork and marks belong to their respective owners.

## Export the previews and ZIP files

From the repository root, run the following command with Python 3. No external packages or server are needed.

```sh
python3 docs/media/reddit/export.py
```

Open `exports/Preview-Dark.html` or `exports/Preview-Light.html` in this folder. Each offline preview includes the post draft, the slide downloads and the corresponding ZIP. The script also writes `Gallery-Dark.zip` and `Gallery-Light.zip` in `exports/`. Git ignores this directory to avoid storing the same media three times.

The exporter packages the finished slides. If a screenshot changes, update the corresponding overview and both video formats.
