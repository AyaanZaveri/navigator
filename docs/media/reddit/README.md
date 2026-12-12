# Navigator for iPhone and iPad

These are the final Reddit layouts for the [native Apple client](../../../apple/README.md). Each gallery folder contains exactly five files in upload order. The overview and video are separate formats.

| Theme | Five slides | Wide overview | Launch film | Still for slide 3 |
| --- | --- | --- | --- | --- |
| Dark | [Gallery](dark/gallery/) | [PNG](dark/overview.png) | [MP4](dark/demo.mp4) | [PNG](dark/seek-still.png) |
| Light | [Gallery](light/gallery/) | [PNG](light/overview.png) | [MP4](light/demo.mp4) | [PNG](light/seek-still.png) |

![Dark overview of Navigator, downloads, seeking, intro skipping and Ask Navigator](dark/overview.png)

![Light overview of the same five slides](light/overview.png)

## Prepare a post

Start with the Severance cover. Slide three is an animated GIF. If the Reddit preview does not play it, replace it with the matching still.

For a video post, choose one of the 48-second silent films. Light passes through smoke and falls on fine black sand. An iPad rises into the beam. The library appears as the screen wakes. A long press on an episode opens the download options. After a tap on Download episode, the card shows the progress ring, transfer size and speed.

“Find the moment.” introduces thumbnail seeking. “Skip the intro.” appears above the landscape phone. After playback resumes, the Ask Navigator title fills the frame. It clears before the user types the question. The films use edited simulator recordings. The edit skips file selection, shortens waits and fills three brief gaps in the seek preview. The timing does not measure app performance.

Review the [draft text](post.txt) and [community guide](posting-guide.md) before posting. Check the release status, star count and current subreddit rules. Describe the development process and AI assistance in your own words.

The device screenshots show the app as captured. The [Foundation Models icon](https://developer.apple.com/assets/elements/icons/foundationmodel/foundationmodel-128x128_2x.png) beside “On-device AI” comes from [Apple’s framework page](https://developer.apple.com/foundation-models-framework/). The icon is part of the slide layout, outside the phone. Confirm permission for promotional use before publishing. See [Apple’s trademark guidelines](https://www.apple.com/legal/intellectual-property/guidelinesfor3rdparties.html). Third-party artwork and marks belong to their respective owners.

## Export the previews and ZIP files

From the repository root, run the following command with Python 3. No external packages or server are needed.

```sh
python3 docs/media/reddit/export.py
```

Open `exports/Preview-Dark.html` or `exports/Preview-Light.html` in this folder. Each offline preview includes the post draft, the slide downloads and the corresponding ZIP. The script also writes `Gallery-Dark.zip` and `Gallery-Light.zip` in `exports/`. Git ignores this directory to avoid storing the same media three times.

The exporter packages the finished slides. If a screenshot changes, update the corresponding overview and video as well.
