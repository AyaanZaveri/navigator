# Licensing and third-party code

Navigator's web application is GPL-3.0-only; see [LICENSE](LICENSE). The native
desktop shell is AGPL-3.0-only, including its adapted AIOStreams code; see
[desktop/THIRD-PARTY.md](desktop/THIRD-PARTY.md), its file-by-file provenance and
bundled AGPL texts. This does not relicense upstream components under Navigator's
license. Preserve each upstream notice when copying or distributing its files.

| Material | Source and license | Included notice |
| --- | --- | --- |
| Free Arc components in `components/arc/` | [Arc UI](https://uiarc.dev/license), MIT, copyright 2026 Elia Kuratli | [UI-Arc-MIT.txt](licenses/UI-Arc-MIT.txt) |
| Vendored skills from `emilkowalski/skills` | [Upstream MIT license](https://github.com/emilkowalski/skills/blob/main/LICENSE) | [Emil-Kowalski-skills-MIT.txt](licenses/Emil-Kowalski-skills-MIT.txt) |
| Vendored skills from `jakubkrehel/skills` | [Upstream MIT license](https://github.com/jakubkrehel/skills/blob/main/LICENSE) | [Jakub-Krehel-skills-MIT.txt](licenses/Jakub-Krehel-skills-MIT.txt) |
| Vendored `teach` and `wait-what` skills from `mattpocock/skills` | [Upstream MIT license](https://github.com/mattpocock/skills/blob/main/LICENSE) | [Matt-Pocock-skills-MIT.txt](licenses/Matt-Pocock-skills-MIT.txt) |
| Vendored `explain-code` skill from `petalas/skills` | [Plugin metadata declares MIT](https://github.com/petalas/skills/blob/main/plugins/explain-code/.codex-plugin/plugin.json), Nick Petalas | [Nick-Petalas-skills-MIT.txt](licenses/Nick-Petalas-skills-MIT.txt); preserve the additional [pstack notice and provenance](.agents/skills/explain-code/THIRD_PARTY_NOTICES.md) |
| Sunghyun Sans / Pretendard | SIL Open Font License | [Font license](app/fonts/sunghyun-sans/LICENSE) |
| Country flags | Respective upstream licenses | [3x2](public/flags/3x2/LICENSE), [circle](public/flags/circle/LICENSE) |
| Subtitle preview photograph | Simon Berger / Pexels | [Photo notice](public/images/subtitle-preview.LICENSE.txt) |
| Skip timing logos on Android | [SkipDB](https://skipdb.tv/) and [IntroDB](https://introdb.app/) trademarks. [TheIntroDB](https://github.com/TheIntroDB/theintrodb-assets) logo under CC BY-SA 4.0. | [Credit logos notice](android/app/src/main/assets/licenses/CreditLogos-NOTICE.txt) |
| Stremio sign-in mark in `public/logo/stremio.svg` | [Official Stremio brand assets](https://github.com/Stremio/stremio-brand/blob/master/logos/SVG/stremio-logo-800px.svg) | Stremio trademark; identifies the connected account provider |
| Nuvio sign-in mark in `public/logo/nuvio.svg` | Vector redraw of the [official Nuvio app icon](https://nuvio.tv/assets/Logo_1080x1080.png) | Nuvio trademark; identifies the connected account provider |
| MDBList mark in `public/logo/mdblist.png` | [Official MDBList app icon](https://mdblist.com/static/android-chrome-512x512.png), resized to 96 px | MDBList trademark; identifies the connected service |
| TorBox mark in `public/logo/torbox.svg` | [Official TorBox logo](https://torbox.app/assets/logo-bb7a9579.svg), with fills inlined | TorBox trademark; identifies the connected service |
| Allow CORS marks in `public/logo/allow-cors.png` and `components/icons/allow-cors.tsx` | "On" toolbar icon from the [Allow CORS: Access-Control-Allow-Origin](https://mybrowseraddon.com/access-control-allow-origin.html) extension package, version 0.2.3, resized to 64 px; its toolbar mark redrawn as a single-color vector | Belongs to its author; identifies the third-party extension that settings and the no-audio toast point to, not endorsement |
| Browser marks in `public/logo/browsers/` | Wikimedia Commons copies of the official logos: [Chrome (February 2022)](https://commons.wikimedia.org/wiki/File:Google_Chrome_icon_(February_2022).svg), [Firefox (2019)](https://commons.wikimedia.org/wiki/File:Firefox_logo,_2019.svg), [Microsoft Edge (2019)](https://commons.wikimedia.org/wiki/File:Microsoft_Edge_logo_(2019).svg) | Google, Mozilla and Microsoft trademarks; identify the store a link opens, not endorsement |
| Jellyfin mark in `public/logo/jellyfin.svg` | [Official Jellyfin icon](https://github.com/jellyfin/jellyfin-ux/blob/master/branding/SVG/icon-transparent.svg), unmodified with its license block | CC BY-SA 4.0, © the Jellyfin contributors; identifies the connected media server |
| Seerr mark in `public/logo/seerr.svg` | [Official Seerr icon](https://github.com/seerr-team/seerr/blob/develop/public/os_icon.svg), unmodified | © the Seerr contributors, MIT license; identifies the connected request server |
| External player icons in `public/logo/players/` | Official app icons, trimmed, resized to 64 px and saved as WebP: IINA rendered from its installed macOS app; [Infuse](https://apps.apple.com/app/id1136220934) and [VLC](https://apps.apple.com/app/id650377962) from their App Store listings; mpv from the [macOSicons](https://macosicons.com) community icon; MPC-HC from its [upstream icon](https://github.com/clsid2/mpc-hc/blob/7a030efbfc5bbda293045a69751821d3bdef6642/src/mpc-hc/res/icon.ico) (GPL-3.0 project) | VLC is a VideoLAN trademark. IINA, Infuse (Firecore), mpv and MPC-HC marks belong to their owners. They identify the player that opens a stream, not endorsement |
| WebGPU-Player mark in `docs/media/webgpu-player.svg` | [Upstream SVG](https://github.com/AIOStreams/WebGPU-Player/blob/4d57528d88ef00bf23e248e9f5627f3d3b3eb492/images/webgpu-player-logo.svg) with a taller canvas that aligns it with README text | © 2026 alchemyyy. [MIT license](licenses/WebGPU-Player-MIT.txt) |
| Android robot in `docs/media/android.svg` | [Simple Icons](https://github.com/simple-icons/simple-icons/blob/7185d367013b99211c2728d5007833a922ec12c7/icons/android.svg) with [Android green](https://developer.android.com/distribute/marketing-tools/brand-guidelines#android-robot) and adjusted vertical spacing | Android is a trademark of Google LLC. See the [Android robot attribution](#android-robot). |
| Apple and Windows marks in `docs/media/platforms/` | Apple path from [Simple Icons 16.40.0](https://github.com/simple-icons/simple-icons/blob/16.40.0/icons/apple.svg) (CC0). The Windows mark is drawn from its four-square shape. Both are recolored for light and dark themes. | Apple and Windows are trademarks of Apple Inc. and Microsoft. They identify the supported platforms. |
| README key and globe icons in `docs/media/keys/` and `docs/media/platforms/web-*.svg` | [Lucide](https://lucide.dev) `arrow-*` and `globe` paths, cropped and recolored for light and dark themes | ISC license, © Lucide contributors. See the [Lucide license](https://github.com/lucide-icons/lucide/blob/main/LICENSE). |
| AetherEngine and TMDB marks in the README | The same assets as the Apple app. The README AetherEngine copy in `docs/media/engines/` has a taller canvas that aligns it with text. See the [original artwork credits](apple/Navigator/DesignSystem/Licenses/CreditLogos-NOTICE.txt). | Each mark belongs to its owner. This product uses the TMDB API but is not endorsed or certified by TMDB. |
| TinyFish mark in `docs/media/tinyfish.png` | [TinyFish artwork](https://mintcdn.com/tinyfish/SAWuKzAHuR-ZMRAB/logo/TF_ICON.svg) rendered from the [settings icon](components/icons/tinyfish.tsx) | TinyFish trademark. Identifies the optional web search provider. |
| TorBox file selection in `lib/torbox-file-selection.ts` | Order of checks follows [NuvioTV debrid file selection](https://github.com/NuvioMedia/NuvioTV/blob/dev/app/src/main/java/com/nuvio/tv/core/debrid/DebridFileSelection.kt), GPL-3.0 | Rewritten in TypeScript under Navigator's GPL-3.0-only license; the source file credits NuvioTV |
| Tomatometer score marks in `public/logo/tomatometer-*.svg` | Rotten Tomatoes public [Fresh](https://www.rottentomatoes.com/assets/pizza-pie/images/icons/tomatometer/tomatometer-fresh.149b5e8adc3.svg) and [Rotten](https://www.rottentomatoes.com/assets/pizza-pie/images/icons/tomatometer/tomatometer-rotten.f1ef4f02ce3.svg) SVGs | Rotten Tomatoes trademarks; used to identify the review source and score. See [licensing information](https://www.rottentomatoes.com/help_desk/licensing). |
| IMDb wordmarks in `public/logo/imdb-*.svg` | [Official IMDb brand toolkit, June 2025](https://brand.imdb.com/imdb) | IMDb, IMDbPro, STARmeter, and all related logos are trademarks of IMDb.com, Inc. or its affiliates. |
| Dolby format wordmarks in `public/logo/formats/dolby-*.svg` | Wikimedia Commons vector copies of vendor artwork: [Dolby Vision](https://commons.wikimedia.org/wiki/File:Dolby_Vision_(logo).svg), [Dolby Atmos](https://commons.wikimedia.org/wiki/File:Dolby_Atmos_(logo).svg) (LG product document), [Dolby TrueHD](https://commons.wikimedia.org/wiki/File:Dolby_TrueHD.svg) (Dolby product literature) | Dolby Laboratories trademarks. Identify user-selected format metadata only; do not imply Dolby certification, endorsement or verified playback support. |
| AV1 marks in `public/logo/formats/av1-*.svg` | [Official AOMedia logo resources](https://aomedia.org/resources/logo), black and white SVGs | AV1 is a trademark of the Alliance for Open Media, a Joint Development Foundation project/The Linux Foundation. See the [trademark guidelines](https://aomedia.org/legal/trademark). The mark identifies a format filter, not certification or endorsement. |
| Blu-ray Disc and DVD wordmarks in `public/logo/formats/bluray.svg` and `dvd.svg` | [Blu-ray Disc Association artwork](https://commons.wikimedia.org/wiki/File:Blu-ray_Disc.svg); [DVD Forum artwork](https://commons.wikimedia.org/wiki/File:DVD_logo.svg) | Wikimedia Commons identifies these as public-domain text logos, subject to trademark restrictions. See [Blu-ray logo licensing](https://blu-raydisc.info/logo-faq.php). Used as descriptive filter labels, not product compliance marks. |
| HDR10+ wordmark in `public/logo/formats/hdr10plus.svg` | [Samsung product specification artwork, via Wikimedia Commons](https://commons.wikimedia.org/wiki/File:HDR10%2B_Logo.svg), attributed to Samsung Group, uploaded by Coasterghost; [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) as listed on Commons | Source SVG retained, including its small embedded gradient images. UI displays a monochrome mask. HDR10+ is a trademark of HDR10+ Technologies, LLC; this label is not a certification claim. |
| DTS:X wordmark in `public/logo/formats/dts-x.svg` | [Denon AVR-X2400H owner's manual](https://manuals.denon.com/AVRX2400H/EU/EN/), p. 261, extracted from original vector paths | DTS:X is a trademark of DTS, Inc. The SVG is cropped to the wordmark and displayed as a monochrome filter label. |
| IMAX wordmark in `public/logo/formats/imax.png`, `apple/Navigator/Assets.xcassets/format-imax.imageset/imax.png` and `android/app/src/main/res/drawable-nodpi/format_imax.png` | [IMAX wordmark on Wikimedia Commons](https://commons.wikimedia.org/wiki/File:IMAX.svg) | IMAX trademark; identifies release metadata, not certification or endorsement. |
| Mobile icons | Lucide ISC / Feather MIT | Drawn from Lucide's icon data in the iOS and Android apps. Each app ships Lucide's license |

`skills-lock.json` maps every installed skill to its source and content hash.
The `.claude/skills/` entries are links to the same vendored skills, with the same
licenses. Arc source used here is from the free MIT catalog; no Arc Pro source
is licensed or redistributed through this repository.

Native libmpv/FFmpeg distributions retain their upstream license directories.
Node.js runtime packages retain their upstream LICENSE. npm dependencies retain their own licenses: packaging collects
license and notice files from the installed dependencies alongside the app's
license and this inventory. Distribute the exact corresponding source snapshot
with binary releases; a binary package is not a substitute for source.

## Android robot

The Android robot is reproduced or modified from work created and shared by
Google and used according to terms described in the
[Creative Commons](https://creativecommons.org/licenses/by/3.0/) 3.0 Attribution License.

## Simple Icons GitHub mark

The GitHub mark in the app-update section comes from Simple Icons, licensed
under CC0 1.0: https://github.com/simple-icons/simple-icons
GitHub's name and logo remain trademarks of their respective owner.
