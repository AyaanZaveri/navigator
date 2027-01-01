# Offline downloads on iOS and iPadOS

Navigator uses Foundation background URLSession download tasks. It does not depend on another download manager. AetherEngine plays the original downloaded file. Downloads do not require FFmpeg conversion on the phone.

## Supported sources

- Movies and individual episodes with an exact, authorized original file version.
- Original Jellyfin library files use `GET /Items/{fileItemID}/Download`. Multiple file versions have separate IDs. Navigator checks the account policy and selected item's download permission.
- A Jellyfin-compatible server can also authorize a finite remote file through its official download endpoint. AIOMetadata provides this through `/Items/{itemID}/Download?MediaSourceId={sourceID}`. Navigator checks explicit item permission, resolves the selected source and its authorized HTTPS redirect without forwarding Jellyfin credentials, and checks the upstream file length. [AIOMetadata route, 6108b26](https://github.com/cedya77/aiometadata/blob/6108b26b92ea0afbda9ea30cd77178429d962dad/addon/lib/jellyfin/index.ts#L2424-L2503).
- Live streams, disc folders, playlist manifests, remote streams that cannot supply a finite length, and sources that require arbitrary upstream request headers are not supported. Navigator never substitutes a playback endpoint to override a download denial.

The original-file path preserves the source's video and embedded tracks. No lower-quality transcode or HLS packaging is performed.

## User experience

One ring control (`Navigator/Downloads/DownloadRing.swift`) shows download state everywhere: the title page Download pill, episode cards, the season row, stream rows and the Downloads tab. It has one glyph for each state:

| State | Ring |
| --- | --- |
| Not saved | Arrow |
| Finding versions (or "Searching" when the pill is narrow), waiting to start | Turning quarter arc, with shimmer text beside it. The title pill shows the system spinner instead. |
| Cannot move now: "Waiting for Wi-Fi", "Low Data Mode is on", "Trying again soon" | The same turning arc, with the reason as the label |
| Downloading | The arc fills. Rings 32 points and larger show the percent as a number, with no percent sign. Smaller rings stay empty, and the label beside them shows the percent. |
| Paused | The same arc with a small filled square |
| Failed | Retry glyph in the destructive color |
| Ready | Closed ring and a check in the ring's own color |

A file is "Waiting to start" until its first bytes arrive, because iOS moves two files at a time and does not say which. `DownloadWait` holds the reason for a wait. A failed file keeps its reason ("Could not reach the server"), which its card and its menu show.

`DownloadSummary` gives a show one state from all its files. A finished episode keeps its share of the percent, so the number never jumps back. One failure does not hide the others: the card says "1 failed" when the rest has ended.

Shimmer means that the app does not know how long the wait will be. The ring means that it knows how far the download has gone. The two never run together.

1. Open a movie or episode and choose Download. With one version, the download starts at once. With several versions, the Streams page opens in download mode, zooming from the button you pressed. It shows the same stream cards as Play, with each file's name, details and size, under "Download from" and the server name. The cards span the full width, with a small download ring after the size. Tap a card to start that file. The page closes. A file already on the device is not saved again. The pill becomes the progress: its ring fills and the label counts up with the speed ("Downloading 42% · 25.6 MB/s"). When the line is too narrow, the speed is left out. When the file is ready, the pill shows "Downloaded" and opens a menu to play, pause, resume or remove the file.
   The Streams page opened from the chevron beside Play has no download buttons: a tap plays. Touch and hold a card for Play or Download. The page stays open, and a saved or downloading file shows its ring after the size.
2. Episode cards show a small ring in the corner while they download and after they are saved. Touch and hold a card to download that episode. The same menu has Download Season, which saves every episode of the season that is not on the device yet, using its default version, after a confirmation.
   On a show, touch and hold the Download pill for more options: the next 3 episodes, the selected season, unwatched episodes, or all episodes. A tap still downloads the episode on the Play button. An episode card's Download Season does the same for its season. These options skip virtual episodes and any episode already in Downloads. Unwatched episodes include partially watched episodes that the server has not marked as played. The next 3 episodes start at the episode on the Play button and count episodes already in Downloads.

   Batch downloads use "Match selected release" (`ReleaseMatcher` in NavigatorKit, ported from the web player's episode release matching) and the same Streams page as one download (`EpisodeBatchDownload`). The page opens for the first episode under "Download 3 episodes" with a note, and the viewer taps the version to save. With only one version, Navigator takes it. For each other episode, Navigator rules out versions with a different resolution, source, HDR format, bit depth, video or audio codec, release group or show. It then prefers the same file naming after the episode number, then the same release group and format, then a unique matching version name, then the closest token or probe match. A close match must win by a clear margin. Each episode is matched to the chosen version, never to the previous episode. Matched episodes start at once, in episode order. An episode with no close match opens the Streams page again ("Choose a version for S1 E3"). Closing the page stops the batch and keeps the episodes already queued. Out of space, unavailable storage or a changed account stop the rest of the batch. Other failures are counted and reported at the end. Each episode uses the same permission, account and storage checks as an individual download.
3. The Downloads tab is a shelf of poster cards, one for each movie or show, with the most recently added title first. A card shows what the title's card shows on Home. With TMDB or Cinemeta and a TMDB token, that is a textless picture with the logo and the first genre. With Jellyfin as the source, or Cinemeta without a token, it is the plain poster. With no connection, the saved pictures take the same form: the backdrop cropped to 2:3 under the logo, or the saved poster. A show's episodes save the show's genres, poster, backdrop and logo. While files download, a small ring and the percent replace the genre, or show at the foot of a plain poster. A paused download keeps the same ring with a small filled square inside it. Under the poster, a card shows the title and the year, or how many episodes are saved. It shows no file sizes; the title's page and Settings show those. Touch and hold a card to play, open or remove the title.
4. A card opens the title's offline page (`DownloadedTitleScreen`). It is the title page with the download: the same facts, synopsis, credits, buttons and lower sections (`TitleActions` and `TitleLowerSections` draw both pages), so a new fact or section on one page shows on the other. Play plays the movie or the first episode you have not finished. The Download pill under it shows the combined progress, or "Downloaded". Its menu pauses, resumes or retries every file of the title at once, and removes them. A title with nothing to play yet, movie or show, has the Download pill in place of Play, with the same menu. Watched marks the saved files, also with no connection, and the next sync tells the server. Shuffle picks a saved episode. With two saved versions, the menu lists each one with its quality and size, to play or remove it alone. A show shows only its downloaded episodes, on the title page's own episode cards, in one rail for each season. A card draws the episode's saved still and shows the time left or runtime and the file size. An episode on its way shows a small ring, the amount received and the speed in the facts line ("1.09 GB of 2.3 GB · 25.6 MB/s"). When the line is too narrow, the total is left out first, then the speed. Tap a ready episode to play it. Tap one on its way to pause, resume or retry it. Touch and hold a card to remove the file.
   The page works with no connection. `DownloadDetailsStore` keeps each title's facts in Application Support for as long as it has files, because the title page's own cache forgets them after 7 days. `DownloadDetailsLoader` loads them when a download starts, and at launch for a download that has none. Opening either page refreshes them. The loader also saves the first 40 cast photos of each title as files, because the image cache drops old pictures. A person with no photo on the server shows initials. The collection and More like this need the server.
   Pictures, names and facts follow the metadata source. A download saves those of the source that is selected when it starts. When you change the source, `DownloadDetailsLoader` loads the facts and pictures of every download again from the new one. A download's pictures change all at once or not at all, so a card never mixes two sources. Until then, the page and the card load the new source's pictures from the network, and the saved ones show with no connection.
   In light mode, the page draws the title's one-color logo in near-black ink, as the title page does with every source. That logo is a picture of its own, so the loader saves it too.
5. When a file finishes, its ring closes and a check swaps in, in the same color as the text beside it. There is no accent color or glow. On a poster card, the percent lifts and blurs away, and "Downloaded" rises in, sharpens and settles on a soft spring. The checked ring arrives with the word, as one label. Two seconds later, the genre replaces it the same way. The labels never morph into each other, and they overlap only while both are blurred. Reduce Motion uses plain fades. The app plays one success haptic (if Haptic feedback is on) and VoiceOver announces the finished title. The Downloads tab has no badge: progress shows on the Downloads page and the title's ring. Reduce Motion replaces the check's scale and blur with a fade.
6. Play uses the saved file wherever it is: on the title page, an episode card, Home and Downloads. A version that you pick on the Streams page still streams, unless that version is saved. At the end of an episode, the next saved episode starts. When it is not saved, the player asks the server for it, but not on cellular or in Low Data Mode. Skip buttons work when the server can be reached.
   Play a ready file without opening a server playback session. The local resume point survives app relaunch. When the app can contact the server again, it reconciles local progress against the last-played timestamp. It does not overwrite a newer server update that it observes. Before a saved file starts, the app asks the server for a newer position, for 1.5 seconds at most.

Downloads use Wi-Fi by default and respect Low Data Mode. Settings has a Downloads section with the space the files use, the space available on the device and this rule. Several independent media files can be submitted to the same background session. iOS controls the actual scheduling and connection count. The first implementation does not use within-file parallel ranges.

To review the design without a server, launch a Debug build with the `-NavigatorDemoDownloads` argument. Sample movies and episodes with public Cinemeta artwork replace the library in memory. Their transfers move on their own, and they have no video file.

## Live Activity

While files download, one Live Activity shows them on the Lock Screen and in the Dynamic Island. It covers the whole batch, not one card for each file. The parts are:

| Part | Role |
| --- | --- |
| `DownloadActivityContent` and `DownloadActivityBatch` in NavigatorKit | Turn the download records into what the card says. Tests cover them. |
| `Navigator/Downloads/DownloadActivityController.swift` | Starts, updates and ends the activity. |
| `DownloadActivityShared` | The state and the button's intent, compiled into the app and the extension. |
| `DownloadActivity` | The widget extension that draws the card. It does not link NavigatorKit. |

A small ring beside the time left is the progress, as on the app's poster cards: a little taller than the digits, a line as heavy as the text's strokes, and the text's own gray. The system's ring draws only a thin line, so the moving one is two rings, one just inside the other. The artwork is always in full color. It showed the progress until 2026-12-31 by gaining its color, but a gray picture looked broken on the Lock Screen.

- **Lock Screen, one title:** the backdrop runs off the leading edge and fades out before the text.
- **Lock Screen, two or three titles:** a small fan of posters, with the moving file in front.
- **Open island:** the poster, or the same fan.
- **Apple Watch and CarPlay:** the poster. The ring is on the title's row, because the time left needs the whole line.
- **Small island:** the poster, and Navigator's mark, which fills from tail to tip. If the download pauses, fails or ends, a ring with a sign takes its place. A failure shows an exclamation point in a closed red ring, as in the app. A retry arrow shows only on the button that retries.

The card and the open island also show Navigator's mark, the title and one line with the ring and the status. The card's top row has the episode and the size of the batch. The open island has room for one of them, and shows the episode when there is one. The mark is alone, not the app icon, because Apple asks for a logo without its container. The one button pauses, resumes or retries, and goes away once the download is done. A tap anywhere else opens the Downloads tab.

Every picture is drawn at the exact pixels of its place on that screen. iOS swaps a larger one for an empty box and logs only `Max size exceeded ... using placeholder image`. The limit follows the screen, so a picture that shows on a 3x iPhone can be empty on a 2x iPad (384 pixels high on a 13-inch iPad Pro). Check the card on both.

With Settings > Face ID & Passcode > Allow Access When Locked > Live Activities off, iOS draws the words and pictures of every app's activity as gray boxes until the device is unlocked. A simulator has no passcode, so it never shows this. The card keeps the mark, the ring, the status and the button readable then, and leaves the title and the artwork hidden.

iOS suspends the app about 30 seconds after you leave it, and the transfers go on without it. The card can get no update then, so it shows only what stays true:

- The ring, the mark and the time left run on a time range that the system animates. They are estimates from the measured speed, a little on the slow side.
- There is no percent and no byte count, because these would freeze.
- If the estimate runs out first, the card says "Not finished yet", the ring empties and the mark goes gray. The file can be slow, out of Wi-Fi or stopped, and the card cannot know which.
- A force quit stops the downloads, so the card ends as "Paused". It leaves the island and stays on the Lock Screen for 15 minutes. Its button continues the downloads. iOS tells only a running app that it quits: when the app was suspended, the card runs until its estimate ends.

When the transfers end, iOS wakes the app. The card then plays an alert, says "Downloaded", "Download failed" or how many of the batch failed, and stays on the Lock Screen for 15 minutes. If the app is open, the card goes away with no alert.

Limits to keep in mind:

- iOS starts an activity only while the app is open, or from the card's own button. A card that you swipe away stays away until the next batch.
- The attributes and state must stay under 4 KB, which leaves about 2.3 KB for pictures. That looks blurred, so the app writes a sharp strip to an App Group folder (`DownloadActivityArtwork`) and the state holds its name. A sideloaded build has no App Group, so the state also keeps the small strip, and the card falls back to it.
- Navigator does not use `BGContinuedProcessingTask`. It brings the system's own card, which cannot be hidden or styled.
- A simulator never suspends the app and does not draw the camera. Check the open island's top row and long downloads on a phone.
- Screenshots from XCTest leave out the island. Use the device screenshot instead.

The extension's bundle ID is the app's ID plus `.downloadactivity`. Change `NAVIGATOR_BUNDLE_ID`, not `PRODUCT_BUNDLE_IDENTIFIER`, so that both follow.

To see the card without a server, launch a Debug build with `-NavigatorDemoDownloads`, then go to the Home Screen.

## Persistence and recovery

`NavigatorKit/Downloads` owns durable records, account scopes, request resolution, native tasks, progress and transfer recovery. A generation identifier is persisted before each transfer. Late callbacks cannot publish a removed or replaced file. A completed file is moved into account-scoped Application Support storage and validated before it becomes playable. Redownloadable files are excluded from device backup.

The app delegate forwards background URLSession completion events. When Navigator relaunches, it reconciles the manifest with pending system tasks and local files. If iOS can resume an interrupted download, Navigator uses the opaque system resume data. If the resource, authorization or signed URL changes, the transfer starts again instead of combining different files.

A server token is not written into the download manifest. Opaque resume data is protected. Downloaded records are visible only to their owning signed-in account. Changing accounts cancels or pauses outstanding transfers from the previous account. Signing out does not delete downloaded media; sign in to the same account to access it again.

Artwork and external WebVTT subtitles are optional, bounded foreground sidecars. They are fetched sequentially per title to avoid concurrent subtitle extraction problems. They do not wait for Wi-Fi as the video does, so a file that waits already has its poster. If iOS suspends the app before an optional sidecar finishes, the video remains playable using its embedded tracks and fallback artwork.

Pictures that did not arrive are asked for again: when the app opens, becomes active or gets a network. `DownloadRecord.artworkRevision` names the metadata source that the saved pictures came from, and is empty until all of them arrived. A picture that the server says does not exist counts as answered. Missing subtitles are not asked for again.

Some servers keep no images. AIOStreams answers every image request with a redirect to TMDB, Metahub or another public host. `ArtworkRedirects` follows it, over HTTPS only and with a new request, so the account's token never leaves its server. Subtitles and media keep their stricter rules. The rest of the app follows such redirects too, so a picture that the app can show can also be saved.

Native background transfers can continue while the app is suspended or terminated by the system. A user force-quit cancels background execution until the app is launched again. The app then continues the interrupted files by itself. A file that you paused stays paused. iOS can also start the app in the background after a force quit; the files wait until the app is open or you tap the card's button.

A server error or a lost connection is tried again up to three times. The background session holds the retry (`earliestBeginDate`), so it also runs while the app is suspended.

iOS never says that a background transfer waits for a network. `DownloadNetworkMonitor` watches for a Wi-Fi path instead, and the records say why they wait. Do not guarantee that a provider's signed link or temporary file remains valid indefinitely.

## Local tests

The fixture server creates two different MP4 files, a poster and an external subtitle. It supports the Jellyfin login, item, playback-info, permission, download and user-data routes needed by the app. It listens only on loopback. It rejects network playback routes, so an offline playback test cannot silently stream the source. With `--redirect-images` it answers image requests with a redirect to a public picture, as AIOStreams does. The movie and the show then have the names and IDs of real titles, so you can change the metadata source too. Use that mode to check the shelf, the page and the Live Activity: a server that sends its images itself does not show the same faults.

Requires Swift and Python 3.9+, and FFmpeg to generate the synthetic videos.

From the repository root, start the fixture server:

```sh
python3 apple/scripts/download-fixture.py --port 18767 --rate 128
```

To check how a download finishes without waiting for the whole file, add `--fast-until 80`. The server sends the first 80% of each file at full speed, then applies `--rate` to the rest. To see a retry, add `--fail-first 1`: the server refuses the first download with a 503.

In a separate terminal:

```sh
cd apple/Packages/NavigatorKit
NAVIGATOR_DOWNLOAD_FIXTURE=http://127.0.0.1:18767 swift test
```

The fixture integration test signs in to the local synthetic server, chooses the alternate version, pauses, resumes, verifies SHA-256, restores the saved file and sidecars, verifies the local playback request and progress conflict behavior, and removes the file. Normal `swift test` also runs the mock-transport and request-resolution tests without needing the fixture.

For iOS simulator testing, build a signed, disposable debug bundle. Use a different bundle ID and the fixture's separate Keychain service so the tests cannot change the normal Navigator account:

```sh
xcodebuild -project apple/Navigator.xcodeproj -scheme Navigator \
  -configuration Debug -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath /tmp/navigator-download-lab \
  CODE_SIGN_IDENTITY=- NAVIGATOR_BUNDLE_ID=app.navigator.apple.downloadlab build
```

Install that app on a test simulator. Run `apple/maestro/downloads-fixture.yaml` against the running fixture, then stop the fixture server and run `apple/maestro/downloads-offline.yaml`. The first flow signs in to the synthetic account, downloads an alternate version and exercises pause/resume. The second flow is intended to verify decoded frames and playback progress with the server offline. The debug launch argument `NavigatorDownloadFixture=YES` selects the fixture Keychain only in the lab bundle. The additional `NavigatorDownloadFixtureURL` argument can sign in with the synthetic credentials only at a loopback HTTP address. Release builds ignore both arguments.

iOS relaunches the app with no launch arguments when a background download ends. To test that, save the argument as a default first, or the lab opens signed out and pauses the transfer: `xcrun simctl spawn <udid> defaults write app.navigator.apple.downloadlab NavigatorDownloadFixture -bool YES`. Then start a download, go to the Home Screen and kill the process.

The movie ID is `22222222222222222222222222222222`; the alternate is `33333333333333333333333333333333`. The fixture username is `fixture` with an empty password.

The server also has a show with two episodes, `55555555555555555555555555555555`. Open it with `-NavigatorDownloadFixture YES -NavigatorOpenTitle series:55555555555555555555555555555555`. Download the season, stop the server and play episode 1: episode 2 must follow from its saved file. Start the server again and open the app: both episodes must be watched there.

For a real, authorized Jellyfin-compatible server, `DownloadServerProbeTests` is an opt-in metadata and HEAD-only test. Provide the server URL, user and password in the `NAVIGATOR_DOWNLOAD_PROBE_SERVER`, `NAVIGATOR_DOWNLOAD_PROBE_USERNAME` and `NAVIGATOR_DOWNLOAD_PROBE_PASSWORD` environment variables, and run:

```sh
swift test --filter DownloadServerProbeTests
```

The probe uses a separate session, does not enqueue media, prints only the delivery type and size, and signs out. Do not put credentials in test files or command-line arguments.

Physical-device checks for suspension, system termination, force-quit, network changes and energy use remain separate from macOS and simulator tests.

## Verification on 2026-12-10

- NavigatorKit: 267 tests in 64 suites passed with the synthetic HTTP fixture enabled. The full transfer verified SHA-256 and observed HTTP 206 after pause/resume. The test also restored the offline media, artwork, subtitle and playback position, and checked newer server progress resolution.
- NavigatorPlayer: 45 tests in 8 suites passed.
- iOS 27.2 Simulator debug builds (including the separate signed lab) and the tvOS simulator build passed.
- A separate opt-in live server probe passed against an authorized AIOMetadata instance. The resolved delivery was `authorizedRemote`; a separate provider HEAD reported the actual length of 3,665,478,555 bytes. No full remote media file was downloaded.
- The Downloads tab was opened on the iPhone 17e simulator. The initial Maestro run exposed a sign-in keyboard timing problem, so the isolated lab now accepts the loopback fixture launch argument. The subsequent lab installation was blocked by `DEVICE_IN_USE`; the final Maestro transfer/playback flows were not completed. They remain available for the next simulator run.

## Future work

A setting for cellular downloads (a background session cannot change its rule, so it needs a second session), reduced-quality downloads, recovery of missing subtitles, and adaptive concurrency tuning are separate features. Only consider range sharding after a real permitted network bottleneck is measured. It adds disk and recovery complexity.
