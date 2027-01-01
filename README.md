<p align="center" role="heading" aria-level="1">
  <!-- Show the smoke and sand loop only when the reader allows motion. -->
  <picture>
    <source media="(prefers-reduced-motion: no-preference)" srcset="docs/media/navigator-banner.avif" type="image/avif">
    <img src="docs/media/navigator-banner.png" width="100%" alt="Navigator, an open-source media player">
  </picture>
</p>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/media/accounts-dark.png">
    <img src="docs/media/accounts-light.png" width="305" alt="Jellyfin, Stremio and Nuvio">
  </picture>
</p>

<p align="center">
  Bring your libraries together and pick up where you left off.
</p>

<p align="center">
  <a href="https://navigator-strm.vercel.app"><strong>Web app</strong></a> &nbsp; <img src="docs/media/dot.svg" width="4" height="4" align="absmiddle" alt=""> &nbsp;
  <a href="https://github.com/AyaanZaveri/navigator/releases/latest"><strong>Desktop</strong></a> &nbsp; <img src="docs/media/dot.svg" width="4" height="4" align="absmiddle" alt=""> &nbsp;
  <a href="#mobile">Mobile</a> &nbsp; <img src="docs/media/dot.svg" width="4" height="4" align="absmiddle" alt=""> &nbsp;
  <a href="#run-locally">Run&nbsp;locally</a>
</p>

## Start watching

You can browse before signing in. To watch, connect your Jellyfin server or use your Stremio or Nuvio add-ons. If you use more than one service, add them in **Settings → Accounts**. Navigator keeps your progress in sync on web and desktop.

If Jellyfin is your only service, Home, Search and **Libraries** show only the titles on your server, so everything you see can play.

Run [Seerr](https://github.com/seerr-team/seerr), Jellyseerr or Overseerr? Connect it in **Settings → Connections → Requests** (or **Settings → Requests** in the iOS and Android apps) to request movies and shows your server doesn't have, right from their title pages. See [how requests work](docs/seerr-requests.md).

<!-- the spaces after Platform widen the column so each icon stays on the same line as its name -->
| Platform&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp; | Getting started |
| :--- | :--- |
| <picture><source media="(prefers-color-scheme: dark)" srcset="docs/media/platforms/web-dark.svg"><img src="docs/media/platforms/web-light.svg" width="15" height="18" align="absmiddle" alt=""></picture>&nbsp;[Web](https://navigator-strm.vercel.app) | Open Navigator in your browser or [watch the demo](https://github.com/user-attachments/assets/697d0384-1f3b-45df-8cd4-6d2bb6405e46). |
| <picture><source media="(prefers-color-scheme: dark)" srcset="docs/media/platforms/mac-dark.svg"><img src="docs/media/platforms/mac-light.svg" width="15" height="18" align="absmiddle" alt=""></picture>&nbsp;[Mac](https://github.com/AyaanZaveri/navigator/releases/latest) | On an Apple silicon Mac with macOS 13.5 or later, unzip the app and drag it to Applications. |
| <picture><source media="(prefers-color-scheme: dark)" srcset="docs/media/platforms/windows-dark.svg"><img src="docs/media/platforms/windows-light.svg" width="15" height="18" align="absmiddle" alt=""></picture>&nbsp;[Windows](https://github.com/AyaanZaveri/navigator/releases/latest) | On Windows 11 x64, run the setup installer or extract the entire portable ZIP. |
| <picture><source media="(prefers-color-scheme: dark)" srcset="docs/media/platforms/mac-dark.svg"><img src="docs/media/platforms/mac-light.svg" width="15" height="18" align="absmiddle" alt=""></picture>&nbsp;[iOS](#iphone-and-ipad) | On iPhone or iPad with iOS or iPadOS 18 or later, add the source to AltStore or SideStore, or install the IPA. |
| <picture><source media="(prefers-color-scheme: dark)" srcset="docs/media/platforms/android-dark.svg"><img src="docs/media/platforms/android-light.svg" width="15" height="18" align="absmiddle" alt=""></picture>&nbsp;[Android](#android) | On Android 10 or later, download the APK and open it. |

> [!TIP]
> **Jellyfin on your home network?** Use the desktop app or [run Navigator locally](#run-locally). The hosted web app needs a public server address.

## In the player

Looking for a 4K stream with Dolby Vision? Open **Filters** and select **2160p** and **Dolby Vision** together. You can also filter by source, codec and audio format.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/media/stream-filters-dark.png">
  <img src="docs/media/stream-filters-light.png" width="530" alt="Stream filters include Dolby Vision, HDR10+, Dolby Atmos, DTS:X and AV1">
</picture>

These labels describe the stream. What you can play depends on your device, display and audio setup.

- **Find your spot.** Drag the timeline to preview a scene before you jump.
- **Get to the episode.** Skip intros, recaps and credits when [timings are available](docs/skip-provider-audit.md).
- **Fix late subtitles.** Adjust the delay while you watch, or change the text size, color and outline.
- **Check how much is left.** Click the runtime to switch between total duration and time remaining.

| Platform | Playback engine |
| :--- | :--- |
| [Web](docs/webgpu-playback.md) | <img src="docs/media/webgpu-player.svg" width="15" height="18" align="absmiddle" alt=""> **WebGPU-Player** or your browser’s built-in player. |
| [Mac, Windows, Linux](desktop/README.md) | <img src="public/logo/players/mpv.webp" width="15" height="15" align="absmiddle" alt=""> **mpv** (libmpv).<br><img src="docs/media/engines/aetherengine.png" width="15" height="18" align="absmiddle" alt=""> [**AetherEngine**](desktop/README.md#experimental-aetherengine-playback-on-macos) (optional on macOS&nbsp;15+). |
| [iPhone, iPad, Apple&nbsp;TV](apple/README.md#player) | <img src="docs/media/engines/aetherengine.png" width="15" height="18" align="absmiddle" alt=""> **AetherEngine** for direct play, **AVPlayer** for HLS. |
| [Android](android/README.md) | <img src="docs/media/android.svg" width="15" height="15" align="absmiddle" alt=""> **Media3 ExoPlayer** with the Jellyfin FFmpeg audio decoder. |

<details>
<summary><strong>Player shortcuts</strong> on web and desktop</summary>

| Key | Action |
| :--- | :--- |
| <kbd>Space</kbd> or <kbd>K</kbd> | Play or pause. Hold <kbd>Space</kbd> to watch at 2× speed. |
| <kbd><picture><source media="(prefers-color-scheme: dark)" srcset="docs/media/keys/arrow-left-dark.svg"><img src="docs/media/keys/arrow-left-light.svg" width="9" height="9" align="top" alt="Left arrow"></picture></kbd> / <kbd><picture><source media="(prefers-color-scheme: dark)" srcset="docs/media/keys/arrow-right-dark.svg"><img src="docs/media/keys/arrow-right-light.svg" width="9" height="9" align="top" alt="Right arrow"></picture></kbd> | Skip back or forward 10 seconds. Hold to scrub. |
| <kbd>J</kbd> / <kbd>L</kbd> | Skip back or forward 10 seconds |
| <kbd><picture><source media="(prefers-color-scheme: dark)" srcset="docs/media/keys/arrow-up-dark.svg"><img src="docs/media/keys/arrow-up-light.svg" width="9" height="9" align="top" alt="Up arrow"></picture></kbd> / <kbd><picture><source media="(prefers-color-scheme: dark)" srcset="docs/media/keys/arrow-down-dark.svg"><img src="docs/media/keys/arrow-down-light.svg" width="9" height="9" align="top" alt="Down arrow"></picture></kbd> | Turn the volume up or down |
| <kbd>M</kbd> | Mute or unmute |
| <kbd>&lt;</kbd> / <kbd>&gt;</kbd> | Slow down or speed up |
| <kbd>0</kbd> to <kbd>9</kbd> | Jump to 0% to 90% of the video |
| <kbd>C</kbd> | Turn subtitles on or off |
| <kbd>-</kbd> / <kbd>+</kbd> | Make subtitles smaller or larger |
| <kbd>F</kbd> | Enter or leave full screen |
| <kbd>P</kbd> | Open picture in picture |
| <kbd>Esc</kbd> | Cancel Up Next |

To change how far the arrow keys skip, go to **Settings → Playback**.

</details>

## <picture><source media="(prefers-color-scheme: dark)" srcset="docs/media/ask-navigator-dark.svg"><img src="docs/media/ask-navigator-light.svg" width="25" height="29" align="absmiddle" alt=""></picture> Ask Navigator

> Play the episode of *The Office* where Dwight stages a fire drill.

Press <kbd>⌘</kbd> + <kbd>K</kbd> on Mac or <kbd>Ctrl</kbd> + <kbd>K</kbd> on Windows and describe what you remember. With subtitles, Navigator can explain a scene or [jump to a line of dialogue](docs/navigator-tool-reliability.md).

Choose an AI provider or turn off the assistant in **Settings → Navigator**. On desktop or a local development server, you can use Ollama to run a model on your computer.

<details>
<summary><strong>Optional artwork and web search</strong></summary>

<img src="apple/Navigator/Assets.xcassets/credit-tmdb.imageset/credit-tmdb.svg" width="22" align="absmiddle" alt=""> **TMDB artwork and title details**<br>
Cinemeta works without a key. A connected Seerr server adds TMDB’s search, text and artwork without a key. To use TMDB directly, save your [API Read Access Token](https://www.themoviedb.org/settings/api) in **Settings → Connections → Metadata and artwork**. Turn on **Prefer add-on metadata** to use your add-ons’ posters and descriptions when available.

<img src="docs/media/tinyfish.png" width="22" align="absmiddle" alt=""> **TinyFish web search**<br>
Save your [TinyFish API key](https://agent.tinyfish.ai/api-keys) in **Settings → Connections → Web search**. Then turn on **Use TinyFish web search** in **Settings → Navigator**.

</details>

## Mobile

Navigator is available in beta for iPhone, iPad and Android. This short film shows the app on iPhone and iPad.

<p align="center">
  <a href="docs/media/reddit/dark/demo-16x9.mp4?raw=true">
    <picture>
      <source media="(prefers-reduced-motion: no-preference)" srcset="docs/media/navigator-iphone-ipad.avif" type="image/avif">
      <img src="docs/media/navigator-iphone-ipad.png" width="100%" alt="Download the film showing Navigator on iPhone and iPad">
    </picture>
  </a>
</p>

<p align="center">
  <a href="docs/media/reddit/dark/demo-16x9.mp4?raw=true">Download the film</a> (53&nbsp;seconds, 60&nbsp;MB) &nbsp; <img src="docs/media/dot.svg" width="4" height="4" align="absmiddle" alt=""> &nbsp;
  <a href="docs/media/reddit/dark/overview.png">Screenshots</a>
</p>

### Live sports

If your Jellyfin server has live TV, open **Search**, select **Live TV**, then tap it again and choose **Sports**. Pick a sport or search for a team or league. Live games appear first, with all the channels for each matchup in one place.

<p align="center">
  <a href="docs/media/sports/iphone-premier-league.png"><img src="docs/media/sports/iphone-premier-league.png" width="32%" alt="Premier League on iPhone, with Leeds vs Everton live above upcoming fixtures"></a>
  <a href="docs/media/sports/iphone-nba.png"><img src="docs/media/sports/iphone-nba.png" width="32%" alt="NBA on iPhone, with team logos, tipoff times and channel counts for each game"></a>
  <a href="docs/media/sports/iphone-nhl.png"><img src="docs/media/sports/iphone-nhl.png" width="32%" alt="NHL on iPhone, with progress bars and time remaining for live games"></a>
</p>

### iPhone and iPad

<p>
  <a href="https://altstore.io/source/raw.githubusercontent.com/AyaanZaveri/navigator/main/apple/altstore/source.json?app=app.navigator.apple.prototype"><img src="docs/media/badges/altstore.svg" height="48" alt="Add to AltStore"></a>&nbsp;
  <a href="https://intradeus.github.io/http-protocol-redirector?r=sidestore://source?url=https://raw.githubusercontent.com/AyaanZaveri/navigator/main/apple/altstore/source.json"><img src="docs/media/badges/sidestore.svg" height="48" alt="Add to SideStore"></a>&nbsp;
  <a href="https://intradeus.github.io/http-protocol-redirector?r=livecontainer://install?url=https://github.com/AyaanZaveri/navigator/releases/download/mobile-v0.5.1/Navigator-iOS-0.5.1-unsigned.ipa"><img src="docs/media/badges/livecontainer.svg" height="48" alt="Install in LiveContainer"></a>&nbsp;
  <a href="https://github.com/AyaanZaveri/navigator/releases/download/mobile-v0.5.1/Navigator-iOS-0.5.1-unsigned.ipa"><img src="docs/media/badges/ipa.svg" height="48" alt="Download .ipa"></a>
</p>

The beta needs iOS or iPadOS 18 or later. Add the source to AltStore or SideStore to get updates. You can also install the IPA in LiveContainer or with Sideloadly, but these do not update the app. The app is not on the App Store or TestFlight yet.

In the [native Apple app](apple/README.md), tap **Download episode** to save one episode or hold it to [download a whole season](apple/docs/downloads.md). Your Jellyfin server needs to allow downloads.

If your Jellyfin server has live TV, the **Live TV** tab shows its channels and guide. You can pause a channel and go back up to 30 minutes.

On iOS and iPadOS 26 or later, Ask Navigator runs on your device when Apple Intelligence is turned on. Apple TV support is experimental.

### Android

<p>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22app.navigator.android%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FAyaanZaveri%2Fnavigator%22%2C%22author%22%3A%22AyaanZaveri%22%2C%22name%22%3A%22Navigator%22%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3Atrue%2C%5C%22fallbackToOlderReleases%5C%22%3Atrue%2C%5C%22sortMethodChoice%5C%22%3A%5C%22date%5C%22%2C%5C%22apkFilterRegEx%5C%22%3A%5C%22%5ENavigator-Android-%5B0-9.%5D%2B%5B.%5Dapk%24%5C%22%2C%5C%22versionExtractionRegEx%5C%22%3A%5C%22%5B0-9%5D%2B%28%5B.%5D%5B0-9%5D%2B%29%2B%5C%22%2C%5C%22matchGroupToUse%5C%22%3A%5C%220%5C%22%2C%5C%22versionDetection%5C%22%3Atrue%7D%22%7D"><img src="docs/media/badges/obtainium.svg" height="48" alt="Add to Obtainium"></a>&nbsp;
  <a href="https://github.com/AyaanZaveri/navigator/releases/download/mobile-v0.5.1/Navigator-Android-0.5.1.apk"><img src="docs/media/badges/apk.svg" height="48" alt="Download .apk"></a>
</p>

[Obtainium](https://github.com/ImranR98/Obtainium) is a free app that installs Navigator from this page and tells you about new versions. Install Obtainium first, then tap the button on your phone.

You can also download the `.apk` and open it. It does not update itself. Android asks you to allow installs from your browser or file app the first time.

The beta needs Android 10 or later. The [native Android app](android/README.md) has the same features as the iPhone and iPad app.

## Run locally

For the web app, you’ll need Node.js 22 or later and npm.

```sh
git clone https://github.com/AyaanZaveri/navigator.git
cd navigator
npm ci
npm run dev
```

Open [localhost:3000](http://localhost:3000). You can start browsing without API keys.

<details>
<summary><strong>Host your own web app</strong></summary>

Generate a secret with `openssl rand -hex 32`. Save the result as `NAVIGATOR_SESSION_SECRET` in your host’s secret store. Keep it private and use the same value across restarts and replicas.

**Optional settings**

- `TMDB_API_READ_ACCESS_TOKEN` enables TMDB discovery, search and artwork for guests.
- `NAVIGATOR_GUEST_TITLES=1` lets guests open title, series and person pages. By default, guests see Home and Search, and a title asks them to sign in. See [crawler blocking](docs/bot-blocking.md).
- `TMDB_WATCH_REGION` sets the region for streaming catalogs. The default is `US`. TMDB popularity sets the order of Netflix rows.
- `TINYFISH_API_KEY` provides a shared key for web search.

For a Node.js deployment, run `npm run build` and then `npm start`.

[Environment variables](.env.example) &nbsp; <img src="docs/media/dot.svg" width="4" height="4" align="absmiddle" alt=""> &nbsp; [Session configuration](docs/security-hardening.md#session-configuration) &nbsp; <img src="docs/media/dot.svg" width="4" height="4" align="absmiddle" alt=""> &nbsp; [Cloudflare Workers](docs/cloudflare.md) &nbsp; <img src="docs/media/dot.svg" width="4" height="4" align="absmiddle" alt=""> &nbsp; [Vercel analytics](docs/vercel-analytics.md) &nbsp; <img src="docs/media/dot.svg" width="4" height="4" align="absmiddle" alt=""> &nbsp; [Crawler blocking](docs/bot-blocking.md)

</details>

## Contributing

Found a bug? [Open an issue](https://github.com/AyaanZaveri/navigator/issues/new) with your device, app version and the steps to reproduce it. Please leave out tokens, private server addresses and stream URLs. Ideas and pull requests are welcome too.

The mobile apps have no ads, tracking or Navigator account. The [privacy policy](PRIVACY.md) lists what they send and to whom.

[Desktop development](desktop/README.md#development) &nbsp; <img src="docs/media/dot.svg" width="4" height="4" align="absmiddle" alt=""> &nbsp; [Desktop builds](docs/desktop-actions-builds.md) &nbsp; <img src="docs/media/dot.svg" width="4" height="4" align="absmiddle" alt=""> &nbsp; [Playback sync](docs/stremio-playback-sync.md) &nbsp; <img src="docs/media/dot.svg" width="4" height="4" align="absmiddle" alt=""> &nbsp; [Web playback](docs/webgpu-playback.md)

Navigator started as [Finetic](https://github.com/AyaanZaveri/navigator/tree/finetic-legacy). The web app uses [GPL-3.0](LICENSE) and the desktop shell uses [AGPL-3.0](desktop/THIRD-PARTY.md). See [third-party credits](THIRD-PARTY.md) for libraries, artwork and trademarks.
