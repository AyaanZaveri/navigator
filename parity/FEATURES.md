# Feature parity: iOS and Android

This file lists every user-facing feature of the two native apps: the Swift app in [`apple/`](../apple) and the Kotlin app in [`android/`](../android). The process that keeps this file correct is in [README.md](README.md).

Status values:

- `yes`: the feature works on this platform.
- `partial`: some of the feature works. The Notes column says what is missing.
- `no`: the feature is missing and should come. This is a gap.
- `skip`: the feature stays off this platform on purpose. The Notes column says why.

Each `yes` or `partial` cell needs a `// parity: <id>` comment in that app's code, at the main type or function of the feature. `python3 scripts/parity.py check` enforces this, and `python3 scripts/parity.py gaps` lists the gaps.

## Account

| ID | Feature | iOS | Android | Notes |
| --- | --- | --- | --- | --- |
| `account.password-sign-in` | Sign in with server, user and password | yes | yes | |
| `account.quick-connect` | Sign in with a Quick Connect code | yes | yes | |
| `account.authorize-device` | Approve another device's Quick Connect code | yes | yes | |
| `account.sign-out` | Sign out | yes | yes | |
| `account.avatar-button` | Account button with the profile picture; opens Settings | yes | yes | Top trailing on Home, Library, Live TV, Downloads and Search, in the same place on all of them: on iOS the bar's 44-point row under the status bar at the bar's 16-point margin (Home hides its bar and draws the pill there itself); on Android one 48dp header row 6dp under the status bar (the gap title pages leave above Back and the pill, so the pill does not move when a title opens), with the capsule's end on the grid's gutter. On Android 12 and later, the pill blurs the artwork behind it on Home and title pages, even with Liquid Glass off. It keeps a dark tint and white icons in both themes and scrolls away with Home's hero. On Library and Downloads, Liquid Glass adds a rim to the existing fill. The tab root title (Library, Live TV, Downloads, Search) stays at the leading edge on both apps: Android keeps it large in its pinned header row, and iOS shrinks it to the inline title size in place once the page scrolls, never to the middle of the bar (see `platform.page-headers`). With Ask Navigator on, one glass pill of two square slots: the Navigator mark (opens Ask) and the avatar inset 4 points. Without a picture, a gradient picked from the user ID (FNV-1a, 8 colors) with the first letter of the name. Title pages show it too, top trailing across from Back, in the same pill (Ask and avatar) as the tab roots. On Android 4dp of touch space leads the pill, so Library's view options button sits 8dp from it, the gap two round buttons keep. On tablets (iPad and Android tablets) the pill's trailing end sits on the page gutter (40 or 48 on wide windows), centered on the floating tab bar's row on iPad, so it lines up with the content's trailing edge. Account switching and sources will open from it later. |
| `account.multiple-servers` | Saved accounts and servers, with a switcher | no | no | Streamyfin has this, with PIN protection. |
| `account.custom-headers` | Custom request headers for a reverse proxy | no | no | For Cloudflare Zero Trust and similar. Streamyfin has this. |
| `account.local-address` | Switch to the server's local address on the home network | no | no | Streamyfin has this. |

## Home

| ID | Feature | iOS | Android | Notes |
| --- | --- | --- | --- | --- |
| `home.hero` | Hero carousel | yes | yes | |
| `home.rails` | Home rails and pull to refresh | yes | yes | |
| `home.continue-watching-menu` | Card menu: go to the title, remove from Continue Watching | yes | yes | Every title card holds the same way through one shared component (Swift `.titleCardMenu`, Kotlin `Modifier.titleCardMenu`): Home, Search and title page posters, and every Library cell. Go to and Play, or Go to Collection for a box set. |
| `home.library-only` | Only library titles on Home | yes | yes | |

## Title

| ID | Feature | iOS | Android | Notes |
| --- | --- | --- | --- | --- |
| `title.page` | Title page for movies and shows | yes | yes | The backdrop tries a list of sources in order: the handed art, the metadata backdrop, the server's backdrop (or poster) at the screen's size tier, then the metadata poster. Metahub's original-size backdrop is missing for new titles, so the page falls back instead of drawing black. |
| `title.episodes` | Season picker and episode carousel | yes | yes | |
| `title.cast` | Credits and cast rail | yes | yes | A cast member's name keeps up to two lines (three with no role) on phones and tablets. The name takes its height first and the role gets the rest. |
| `title.recommendations` | More like this | yes | yes | |
| `title.collection` | The movie's collection above More like this | yes | yes | A movie in a TMDB collection (such as Dune Collection) shows a rail named for it, above More like this: the collection's other movies, oldest first, as 16:9 cards with the poster card's treatment (the textless backdrop, the logo near the foot over the lower blur and dark shade, so it keeps its contrast on a bright backdrop), or, without a logo or textless backdrop, the English backdrop with its own lettering; the title on up to two lines and the year under it. A card opens the catalog title. Library and catalog movies both look it up, by TMDB ID or IMDb ID; it needs a TMDB token or a connected Seerr and hides for series, for a movie in no collection, and when the lookup fails. As on the web app. Core: `TMDBClient.movieCollection`. |
| `title.mark-watched` | Mark watched and unwatched | yes | yes | |
| `title.shuffle` | Shuffle episodes | yes | yes | |
| `title.like` | Like (stored on the device) | yes | yes | |
| `title.networks` | Facts, badges and network marks | yes | yes | |
| `title.catalog` | Page for a catalog title that is not in the library | yes | yes | |
| `title.server-favorite` | Jellyfin favorites, synced with the server | no | no | `JellyfinService.setFavorite` exists in both cores, but no screen uses it. |
| `title.trailers` | Play a trailer | no | no | |

## Search and browse

| ID | Feature | iOS | Android | Notes |
| --- | --- | --- | --- | --- |
| `search.titles` | Search with All, Movies and TV shows filters | yes | yes | The page has the other tabs' header: the title and the account pill, then the field, then the type filter in the shared filter chips where Live TV has its groups. All of it stays put and the results scroll under it. On wide windows the chips sit beside the field. Lists the Jellyfin library's matches first, including titles with no IMDb ID. Catalog titles with no poster picture go last, after an exact name match. |
| `browse.library-grid` | Library page with a grid, sort and filters | yes | yes | Library tab: movie and TV libraries, posters, landscape or list, six sorts, watched, favorites, genre, decade and rating filters, and an A to Z index for title sort. A drag on the index scrolls the grid on every letter, and a jump stops its row right under the header. The chosen letter stays lit until the grid moves off that row. Some servers list titles in their own order or count letters wrongly; the index leaves as soon as the first titles show that. Merged "Movies" and "TV shows" chips start the row (every title across libraries, only when the server has two or more libraries of that kind; saved as `all-movies` and `all-shows`). Poster and landscape titles are one line with a tail ellipsis, the row gap equals the column gap (16 points on every width, as in Search and Downloads), and the A to Z rail has its own lane. A list row centers its title (episode title role, up to two lines) and its detail line (facts role) on the poster. A held list row lifts without the row's own air above and below, so the plate's padding is even on all sides. The grid scrolls under the header, which frosts the posters behind it (iOS: the bar's scroll edge; Android: the title page's hard header edge, an even blur with 16dp under the buttons and a hairline at its foot, shown after 16dp of scroll). The title sits 12 points over the chips and the chips sit twice the row gap (at least 24) over the grid. On tablets the filters open in a floating glass drawer from the trailing edge (8 from the screen edges, under the tab bar) with the title, the live title count, Clear and a close button (its glass 20 from the panel's top and trailing edges), solid chips, and 28 between groups; the grid behind stays in view so each change shows at once. Phones keep the sheet. On iPad the tab root title sits on the tab bar's row at the content gutter, and the first row of controls follows 20 points under the tab bar. Saved per user and library. Pages load sparsely, so 10,000 titles scroll smoothly. Core: `LibraryBrowse`, `LibraryPageStore`. |
| `browse.genres` | Browse by genre | no | no | |
| `browse.collections` | Collections (box sets) | yes | yes | Box set libraries from the server are chips after the libraries. A chip shows its box sets as posters (Title and Date added sorts, no filters, A to Z rail). A box set opens a page of its movies and shows with sort, filters and the rail, a Back button and no chips. The page does not save the chip choice or the server letter check. A collection cell shows its poster and title with no year line, and speaks its name, "Collection" and its title count. In list view its second line is the title count, such as "24 titles", when the server reports one (dynamic catalogs such as AIOMetadata's do not, so those rows show only the name). Core: `LibraryView.collections`, `LibraryContent.boxSets`, `Route.Collection` (Swift `Route.collection`), `LibraryGridItem.isBoxSet`, `LibraryGridItem.titleCount` (from Jellyfin's `ChildCount`). |
| `browse.playlists` | Playlists: view, add to, reorder | no | no | |
| `browse.requests` | Request missing titles through Seerr (Jellyseerr) | yes | yes | Streamyfin's most used extra. The Request pill replaces "Not in your Jellyfin library" on missing titles; a library show missing seasons gets "Request seasons" in the season header. Season sheet for shows, with a poster on each row: a checklist of open seasons and a separate list of seasons already available or requested. The pill reads Requested until a file is really downloading, then shows the percent and the time left. Cards on screen ask Seerr early, so a title opens with its state, and a card with no poster uses the one Seerr has. Works without a TMDB token, and then also supplies search, text and artwork for titles outside the library. See [docs/seerr-requests.md](../docs/seerr-requests.md). |
| `browse.live-tv` | Live TV and guide | yes | yes | A Live TV tab after Library, shown only when the server has a live TV library. Chips for All, Favorites and the server's groups, each with its flag or icon (more than 8 choices adds a searchable group list), over a guide: a fixed column of wide logo tiles, half-hour columns and a Now button. A light haptic marks each half hour that passes the logos during a sideways swipe and its fling, at most one every 70 ms; the way back from the Now button is quiet. Programs start at the logo and slide under it. The channel's name has the first line of its row, with the start time beside it, and the title has the second. The name stays at the logo while the programs scroll, and the gap between two programs cuts it. The title of a program that has started waits at the logo and fades before its program leaves. The whole row takes a muted tint of the logo's main color, also when the tile behind the logo is white or gray: all of it for the program on now, about half for later programs and for a channel without a schedule, and a richer shade for the part that has aired. Black, white and rainbow logos give grays. A small emerald mark in the header points at now. Rows run under the title, the groups and the times, and dissolve there. While channels load, the guide shows its real times over empty tiles and programs, and what arrives fades in over them. Each logo appears with its row tint. The groups are saved, so the next launch has them at once. The rows of the last group stay, stepped back, until the new group has its channels, for up to 1.2 seconds, and then the new rows dissolve in. The last four groups are kept, so the way back is at once. A kept group asks for no schedules, and reads its list again when it comes back after 10 minutes, under its old rows. Tap the current program or the logo to watch, tap a later program to read about it, hold to change the favorite (saved on the server). The held program or logo lifts as one card with the channel's logo and the program's name. Home gets a "Favorite Channels" rail after Continue Watching; the hero stays with movies and shows. Search adds a Channels rail over the titles, with names that start with the search first. The live player has pause, 10 second jumps in what was watched (up to 30 minutes), Go live, channel up and down through the list it was opened from, that list in a Channels drawer (a button after channel up and down opens it at the channel on screen, each row has the logo, the name, and what is on now after the Continue Watching progress capsule, a choice closes it, and it also works while a channel loads or after one breaks), and the program's progress on the same bar as films, with a lighter part up to now for a viewer who went back. A channel with no guide data shows how far back the viewer can go, from that clock time to Live. The Audio & subtitles drawer lists the channel's tracks and its closed captions (CEA-608 in the picture) once their first words arrive; on or off holds for every channel (`navigator.liveTV.subtitles`). Both show each line once it is finished; Android also shows the line it has when the typing rests. Teletext subtitles do not work on Android, as Media3 has no decoder. Go live and Forward 10 follow what the viewer did (a pause of 5 seconds, a jump back, or 12 seconds of drift that lasts), not the changing buffer; a forward jump that ends within 3 seconds of live goes live. It shows the channel's tile, the program as the title, and one line over it with the channel and the picture's quality ("ABC (EAST) · 720p · 60 fps"). Both are there from the first frame and never change places: a channel without a schedule has its name as the title, and the title says "No schedule" when a schedule has nothing on now, or when the server gave no schedule in three tries (at once, after 5 seconds and after 15 more). A phone turns out of sight: the guide fades to the channel's color before the turn, and the player fades to black before the turn back. Logos sit on flat tiles in the channel's own color: a logo of one color is white or black on it, and a logo in its own colors sits on a dark shade of its main hue. A small word that is hard to read on that shade (DRAMA under HBO) gets lighter in its own hue until it has 4.5:1, a shape until 3:1, and the tile gets darker only while a word is still lost. A white logo takes the color of the server's picture. Black, white and rainbow logos (a peacock) keep the neutral tile. A title search leaves out live channels that a server lists as movies. The bottom bar is also the loader, so the title and the channel buttons stay in place while a channel opens: a light runs along the empty bar, and the bar fills when the picture comes. Until then the screen has the channel's color, strongest beside the logo. On a channel change the last channel's picture stays, dimmed, and melts into the new channel's color from the middle down. After 5 seconds the line over the title says "Still connecting…" and the old picture fades out. It opens a broken channel again up to 5 times, then says so and offers Try again. Edit in the group list hides groups, one at a time, all at once (to then show the few to keep) or all that a search finds: their channels leave the guide and Search, favorites stay. Saved per user. The group list has a flag for a group that names a country and a Lucide icon for the rest (star for Favorites). The rows on screen load first, then those a scroll reaches, then the rest of the list in order, in pages as large as the server allows, so hidden groups and servers with their own limit lose no channel; the channel list already says what is on, so no row waits for its schedule. Schedules load for the guide's whole 24 hours at once, 40 channels to a request and at most 3 requests at a time, for the rows on screen and up to 160 past them, so a sideways scroll never loads anything. A request for rows that a fling passed gives its place to the rows on screen. A row that failed is asked for again by itself, one bad channel cannot hold back the others, and a refresh keeps what is on screen until the new answer is in. Rows and cells are reused while the list moves. Finished logo tiles stay on disk for 30 days. With Automatic on an unmetered connection, the guide prepares up to 800 nearby logos while it rests. It uses only the public collections, with up to 6 requests at a time to the CDN and 2 to the other hosts. A white one also asks the server for the channel's own picture, for its color, 2 at a time. An address that gives no picture is left alone for 10 minutes, except by a row on screen. No recordings yet. Android plays the plain stream before the playlist and records it to the cache folder, since a playlist lists only a few seconds to go back over. Copies of a channel share one row, named without the provider's marks (`browse.live-versions`). Core: `LiveTVModel`, `LiveGuideStore`, `LiveLineup`, `LiveGuideTimeline`, `LiveGroupIcon`, `LiveRecovery`, `LiveEdge`, `LiveRewind`, `LogoTile`, `ChannelLogoCatalog`, `BaseItemDto.looksLikeLiveChannel`. |
| `browse.live-versions` | One row per channel, with versions in the player | yes | yes | A provider's copies of a channel ("CP24", "CA: CP 24", "ABC (EAST SD)") are one channel in the guide, Search, favorites and Home. East and West, countries and local stations stay apart; a US local station is known by its call sign. Search finds "CP24" and "CP 24" alike. A Versions button in the live player (first in the row, only with more than one version) opens a drawer: each row has the logo, the provider's own name for it, then the measured picture and the provider ("1080p · 60 fps · My Provider"). The provider is `aiostreams.addon` in the playback info, or the stream's name. The choice is saved per channel once it plays. A version that does not play gives its turn to the next one, up to 3. The picture is measured, not read from the name: the first 1 to 3 seconds of the stream give the size, and the time stamps of its frames give the rate. It is saved on the device per version. Most providers allow one stream at a time and cut off the older one, so while a version plays only other providers get measured (when the drawer is open), and the provider that played gets measured 2 seconds after the player closes, not on cellular or in Low Data Mode. A server that does not name providers is only measured after the player closes. Until then the row shows the quality in the name. A refresh button in the drawer looks at every version again: other providers at once, the one on screen after the player closes (a note says so), and all of them when the channel did not open. The row that is being read says "Checking…" with a shimmer. A version that gave no stream says "Didn't open" for an hour, or until it opens. Navigator never repeats a check by itself, since providers can take many short connections for abuse. Core: `ChannelIdentity`, `LiveChannelMerger`, `LiveTVModel.measurePictures`, `PlayerVideoFacts`, `TransportFrames`, `HLSOutline`; `StreamMeter` in NavigatorPlayer, `StreamMeter.kt` in the Android app (one OkHttp connection, `MediaExtractor` for the size). |

## Streams

| ID | Feature | iOS | Android | Notes |
| --- | --- | --- | --- | --- |
| `streams.picker` | Stream and version picker | yes | yes | This is also the version chooser on the title page. |
| `streams.filters` | Stream filters | yes | yes | |

## Downloads

| ID | Feature | iOS | Android | Notes |
| --- | --- | --- | --- | --- |
| `downloads.screen` | Downloads list and queue | yes | yes | |
| `downloads.offline-title` | Downloaded title page that works offline | yes | yes | |
| `downloads.episode-batch` | Download several episodes at once | yes | yes | |
| `downloads.storage` | Storage use in Settings | yes | yes | |
| `downloads.network-policy` | Wait for Wi-Fi, pause in Low Data Mode | yes | yes | |
| `downloads.background` | Downloads continue in the background | yes | yes | |
| `downloads.notifications` | Download progress notification | yes | yes | iOS uses a Live Activity on the Lock Screen and in the Dynamic Island. |
| `downloads.transcoded` | Download at a lower quality (server transcode) | no | no | Streamyfin has this. |

## Player

| ID | Feature | iOS | Android | Notes |
| --- | --- | --- | --- | --- |
| `player.engine` | Main engine | yes | yes | iOS: AetherEngine. Android: Media3 with the Jellyfin FFmpeg audio decoder. |
| `player.engine-fallback` | One fallback to the server's HLS transcode | yes | yes | |
| `player.tracks` | Audio and subtitle drawer | yes | yes || Full-size tablet windows (short side 700 or more) draw every player drawer (tracks, chapters, channels) a little larger: up to 480 wide, 17 row text, 54 rows, 72 by 48 channel logos, up to 120 chapter frames. Phones and split or narrow windows keep the compact sizes. Core: `PlayerDrawerSizes`. |
| `player.remembered-tracks` | Remember track choices per series | yes | yes | |
| `player.subtitle-text` | Text subtitles in the Navigator style | yes | yes | |
| `player.subtitle-bitmap` | Picture subtitles (PGS, DVB) | yes | partial | Android lets Media3 draw them, so they do not use the Navigator placement rules. |
| `player.subtitle-external` | External subtitle files | yes | yes | |
| `player.subtitle-secondary` | Second subtitle track with its own placement, size and opacity | yes | yes | Text tracks only; picture tracks (PGS, DVD) cannot be the second line. Both apps fetch the track as WebVTT from Jellyfin and draw it themselves, because the engines decode one subtitle track. It follows the main subtitle's delay, color, weight and outline. The choice lasts for one playback. A track the server cannot send says so on its row in place of the detail. |
| `player.audio-delay` | Audio delay | yes | yes | Android adds silence or drops decoded samples (`AudioDelayProcessor`). It hides the control for Dolby or DTS sent untouched to a receiver. |
| `player.subtitle-delay` | Subtitle delay | yes | yes | Android moves the text renderer's clock (`DelayedTextRenderer`). After a seek, a positive delay leaves a gap as long as the delay. |
| `player.speed` | Speed menu | yes | yes | |
| `player.hold-speed` | Hold for 2x speed | yes | yes | |
| `player.double-tap-seek` | Double-tap to seek, with feedback | yes | yes | |
| `player.brightness-volume` | Swipe for brightness and volume | yes | yes | Volume is the system media volume. Some Bluetooth speakers, car systems and TVs keep a volume of their own and drop the system's change without an error. Both apps read the volume back 0.6 seconds after a change, and when it did not move they turn down the player's own volume instead (`SwipeVolume` in both cores) until another output connects. iOS also switches at once when the system turns its volume slider off. When Android stops a raise at its safe headphone level, the system's volume panel shows once so the viewer can allow more. |
| `player.scrub-keyframes` | Scrub previews from the file's keyframes | yes | yes | |
| `player.scrub-trickplay` | Scrub previews from Jellyfin trickplay | yes | yes | |
| `player.scrub-fallback` | Scrub previews when the origin cannot be read | yes | partial | iOS falls back to AetherEngine thumbnails. Android has no engine thumbnail tier. |
| `player.auto-chapters` | Generate missing chapters and name numbered ones | yes | yes | Uses English subtitles on device with Apple Intelligence or Gemini Nano when available. Android ranks Nano's phrases and asks it to choose, since Nano orders them badly. A file that marks only its intro or credits counts as having none. A label is numbered when it is a chapter or scene word in a known language, a bare number or a timecode, or when most of the menu is one text that only counts up. |
| `player.chapters` | Chapters drawer | yes | yes | Android reads Matroska chapters itself. |
| `player.skip-segments` | Skip intro, recap and credits | yes | yes | |
| `player.up-next` | Up Next card and autoplay | yes | yes | A dismissed card keeps its label and ring while it fades out. |
| `player.still-watching` | Ask if still watching | yes | yes | |
| `player.prefetch` | Load before you press Play | yes | yes | |
| `player.progress-report` | Resume point and progress reports | yes | yes | |
| `player.pip` | Picture in Picture | yes | yes | |
| `player.background-audio` | Audio continues in the background | yes | yes | |
| `player.system-controls` | Lock screen and system media controls | yes | yes | |
| `player.airplay` | AirPlay | yes | skip | Apple only. Android needs `player.cast`. |
| `player.cast` | Google Cast (Chromecast) | no | no | |
| `player.video-fit` | Cycle fit, fill and stretch | yes | yes | |
| `player.orientation` | Landscape in the player on phones | yes | yes | |
| `player.offline` | Play a download offline | yes | yes | |
| `player.quality-picker` | Streaming quality in the player | yes | yes | |
| `player.error-retry` | Error state with Try again | yes | yes | |
| `player.loading-view` | Loading screen with artwork | yes | yes | |
| `player.subtitle-search` | Search and download subtitles (OpenSubtitles) | no | no | Streamyfin has this. |
| `player.sleep-timer` | Sleep timer | no | no | |
| `player.pinch-zoom` | Pinch to zoom the picture | no | no | |
| `player.swipe-seek` | Swipe sideways to seek | no | no | |
| `player.screen-lock` | Lock the controls against touches | no | no | |
| `player.audio-boost` | Dialogue boost and volume boost | no | no | |
| `player.syncplay` | SyncPlay (watch together) | no | no | |

## Ask Navigator

| ID | Feature | iOS | Android | Notes |
| --- | --- | --- | --- | --- |
| `ask.overlay` | Ask Navigator chat | yes | yes | |
| `ask.actions` | Tools that open and play titles | yes | yes | |
| `ask.engine` | On-device model | yes | yes | iOS: Apple Intelligence. Android: Gemini Nano through ML Kit. |
| `ask.page-context` | Ask about the title on screen | yes | yes | |
| `ask.availability` | Message when the model is not available | yes | yes | |

## Settings

| ID | Feature | iOS | Android | Notes |
| --- | --- | --- | --- | --- |
| `settings.appearance` | Appearance: system, light, dark | yes | yes | |
| `settings.haptics` | Haptic feedback | yes | yes | |
| `settings.liquid-glass` | Liquid Glass | yes | yes | On by default in both cores. iOS: the system material, with no Settings row in the store build. Android: "Liquid glass" in Settings (Android 13 and later) turns the liquid glass of the tab bar, the menus (anchored menus over the page, held card menus over their blurred backdrop) and the header buttons (Back, the account pill, Library's view options, the stream controls) on and off; off, they are frosted. With it on, the pills, round buttons and other surfaces swift draws on glass inside pages (Play, Download, Watched, Like, the hero's buttons and dots, title fact chips, stream cards, filter chips, the search field) keep their fill and gain the glass rim, as the swift app draws them on glass. Stream cards take the rim at half strength, and their format badges take none, so a list of cards stays calm. |
| `settings.playback` | Autoplay, still watching, skip actions, online skip timings, prefetch, trickplay | yes | yes | |
| `settings.skip-timing-order` | Online skip source priority | yes | yes | Each source has its own logo and a visible drag grip. Hold and drag the row or use the Move up and Move down accessibility actions. |
| `settings.streaming-quality` | Streaming quality | yes | yes | |
| `settings.channel-logos` | Source of channel names, logos and guide | yes | yes | Shown when the server has live TV. Automatic (default, with the Navigator mark on a square teal tile): the server's names without the provider's marks, the server's guide, and the best logo that opens: the channel's own from the tv-logos and iptv-org collections, then the pictures of all its copies on the server, then the logo of its series (TSN for "TSN 9"). A saved tile looks for a better logo again after a month, or after a day when an address did not answer, and shows it from the next launch. IPTV-EPG: names, logos and guide from iptv-epg.org first. Logos and names come from the channel list at the start of each country's guide file, kept for a week. That site adds thousands of channels by machine, with ids in small letters and often another channel's logo ("PULSE" for CP24), so their logos come after the collections and the server. Programs come from the whole file of each country the channels are from, loaded every two days on a connection that costs nothing, and kept from 3 hours ago to 75 hours ahead in one file that is read in place. A guide file with many programs is not read to its end: after the first 40 MB, the app stops at 100 machine-made channels in a row, since the rest of the file has only those. Channels it does not have keep the server's guide, and logos fall back to the two collections, then the server. A change of the setting or a new file updates the guide on screen. Jellyfin: the server's names, logos and guide only. Public sources recognize New Zealand tags such as (NZ) and keep the feed number for names such as Bee n Sport 3. Core: `ChannelLogoSource`, `EPGDirectory`, `EPGSchedules`, `LiveListings`, `ChannelLogoCatalog`; the name index is `ChannelLogos.tsv` from `apple/scripts/channel-logos/build_index.py`. A 4K channel whose name has no logo may use a looser match: its 4K logo, the brand without the feed number, a country code inside the name, or a rare name from one other country. |
| `settings.version-checks` | Check channel versions | yes | yes | On by default, shown when the server has live TV. Off stops the checks that Live TV makes by itself (`browse.live-versions`). The refresh button in the Versions drawer still works, and a version that plays still saves its picture. Key: `navigator.liveTV.checkVersions`. |
| `settings.languages` | Audio and subtitle language, subtitle mode, remember choices | yes | yes | |
| `settings.subtitle-appearance` | Subtitle size, color, outline, background and reset | yes | yes | Movies, shows and TV captions use the same look. Android ignores the system caption style, as iOS does. |
| `settings.metadata-sources` | Metadata provider, TMDB token, MDBList key | yes | yes | With Jellyfin as the source, titles outside the library come from a connected Seerr, then from Cinemeta. The line under the choices names the one in use. |
| `settings.seerr-requests` | Connect Seerr (Jellyseerr, Overseerr) and request missing movies and shows from title pages | yes | yes | Settings, Requests: sign in or API key, kept in the Keychain or the secure store. Web and desktop have it too (Settings, Connections, Requests). See [docs/seerr-requests.md](../docs/seerr-requests.md). |
| `settings.licenses` | Licenses | yes | yes | |
| `settings.privacy-policy` | Privacy policy | yes | yes | Settings, About. Opens [PRIVACY.md](../PRIVACY.md) in the browser. |
| `settings.version` | App version | yes | yes | |

## Platform

| ID | Feature | iOS | Android | Notes |
| --- | --- | --- | --- | --- |
| `platform.splash` | Launch screen and splash reveal | yes | yes | |
| `platform.tab-shell` | Tab bar shell | yes | yes | Home, Library and Downloads in the bar, with Search in its own circle at the end (iOS: the search role; Android: a 64 dp circle as tall as the pill, with the same material and border. On Android 13 and later the pill and the circle are liquid glass, as iOS 26 draws them: the page bends at their rim, under a light veil, with a glass rim and soft shadow; Android 12 keeps the frosted blur. There a tap or a sideways drag lifts the selection indicator into a glass lens that stands past the bar, squashes as it speeds up and brakes, and settles flat on the new tab, with a tick at each tab it crosses. Selected, it shows the pill's indicator fill and the pill's indicator fades out where it stands). No badges and no Ask button. Settings and Ask Navigator open from the account pill; title pages show the account pill across from Back. Apple TV keeps a Settings tab and has no Library or Downloads. |
| `platform.large-screen` | Tablet layout, rotation and window resize | yes | partial | Android locks the activity to portrait and adapts only the title page. |
| `platform.tv` | TV app | partial | no | tvOS guards exist in the Swift app. TV is not a focus. |
| `platform.page-headers` | Pinned page headers with a scroll edge | yes | yes | Library, Live TV, Downloads, Search, Settings and the pages under Settings keep their bar while the page scrolls under it. Once the page scrolls, the bar blurs it behind a hard edge with a hairline, as the iOS bar's scroll edge effect does. The tab root title stays large on Android, as Android top bars keep a fixed title; iOS shrinks it to the inline size at the leading edge. Settings has a large title in the list, 12dp under Back on Android. It fades as it scrolls under the bar, and the bar shows the title at its middle as the edge comes in, as the iOS inline title takes over. The pages under Settings keep an inline title after Back. Android draws the edge with its own header surface. iOS tab roots use the system bar on a phone. On iPad no page shows the system bar, because a shown bar beside the floating tab bar can drop to a second row after a push or a dismiss: Library, Live TV, Downloads and Search draw their title, buttons and account pill on the tab bar's row at the grid's gutter (a window too narrow for the title leaves it to the selected tab), with the soft scroll edge the bar drew, and a collection page draws Back, its name and view options as Settings does. Settings and its pages draw their own bar with the title page's round glass Back on the gutter, so a back swipe moves the whole page and its header together. On iPad the compact title is 20 points, 12 after Back's glass, and Back centers on the floating tab bar. |
| `platform.predictive-back` | Predictive back with the title page shrink | skip | yes | Android only. iOS uses its own back swipe. |
| `platform.deep-links` | Open a title from a link | no | no | |
| `platform.widgets` | Home screen widgets | no | no | |
| `dev.launch-hooks` | Debug launch arguments: play an item, fake segments, start time | yes | no | Android has the `debugFakeSegments` hook point but no implementation. |
