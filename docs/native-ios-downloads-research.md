# Native iOS downloads: research and implementation plan

Research date: 2026-12-10.

Target: the standalone SwiftUI and AetherEngine app under `apple/` on `native-apple-prototype` (inspected at `e977ac8c3b73219175a8ed738b63a5c4556e6d78`). The Expo app on `main` is a separate product. This research and the transport lab do not change either app.

## Decision

Build a small native download service around **one persistent background URLSession**. Use one download task per original media file. Let iOS transfer the bytes to disk, recover temporary network failures, and schedule work in the background.

Start with original-quality, finite Jellyfin video files. AetherEngine already plays local files and supports substantially more formats than AVPlayer alone. Original downloads preserve embedded audio, subtitle and video tracks without server transcoding or device remuxing. Store artwork, external subtitles and enough metadata to browse and play without an Internet connection.

Do not start with a custom HTTP engine, a per-file parallel range downloader, FFmpeg conversion on the phone, HLS segment concatenation or another download library. Each adds work that the first version does not need. Test server-side reduced quality and parallel ranges as separate features after the original-file implementation is reliable.

## 1. What other Jellyfin clients do

The following implementation details come from source snapshots, not throughput measurements of the apps.

| Client | Transfer method | Scheduling | Recovery and limits |
| --- | --- | --- | --- |
| Streamyfin | Native Swift background URLSession on iOS | One media file at a time | Stable session identifier, saved task mapping, relaunch reconciliation, progress throttled to 500 ms. |
| Jellyfin iOS | Expo FileSystem download task | Up to three files | Persists download state, but does not resume an interrupted transfer. Experimental progressive transcode. |
| Finamp | Flutter background_downloader | Configurable, default five (music) | Persistent Isar queue, reconciles disk and native tasks, retries three times, Wi-Fi-only setting. |
| Swiftfin | Experimental open PR #2497 | One foreground worker | Ephemeral session and in-memory resume data. Not merged into Swiftfin at the time of research. |

### Streamyfin is the closest reference

- [Native session setup and task creation, 0131bd1](https://github.com/streamyfin/streamyfin/blob/0131bd19810be4e019e3d72f5483fb7b1574d2fb/modules/background-downloader/ios/BackgroundDownloaderModule.swift#L359-L416): background configuration, launch events, non-discretionary transfer, custom headers and persistent mapping before `resume()`.
- [Completion and progress](https://github.com/streamyfin/streamyfin/blob/0131bd19810be4e019e3d72f5483fb7b1574d2fb/modules/background-downloader/ios/BackgroundDownloaderModule.swift#L467-L609): limits progress events, validates responses and moves completed temporary files. [Queue](https://github.com/streamyfin/streamyfin/blob/0131bd19810be4e019e3d72f5483fb7b1574d2fb/modules/background-downloader/ios/BackgroundDownloaderModule.swift#L666-L689) starts one file at a time.
- [Task store](https://github.com/streamyfin/streamyfin/blob/0131bd19810be4e019e3d72f5483fb7b1574d2fb/modules/background-downloader/ios/DownloadTaskStore.swift#L14-L82): a task missing from `getAllTasks()` can still have completion events awaiting delivery. Do not erase its record immediately.
- [Download operations](https://github.com/streamyfin/streamyfin/blob/0131bd19810be4e019e3d72f5483fb7b1574d2fb/providers/Downloads/hooks/useDownloadOperations.ts#L120-L254) persist metadata and sidecars before scheduling the media. [Subtitle extraction](https://github.com/streamyfin/streamyfin/blob/0131bd19810be4e019e3d72f5483fb7b1574d2fb/providers/Downloads/additionalDownloads.ts#L85-L143) serializes first-time server extraction because concurrent extraction can fail.
- [Stream resolution](https://github.com/streamyfin/streamyfin/blob/0131bd19810be4e019e3d72f5483fb7b1574d2fb/utils/jellyfin/media/getStreamUrl.ts#L305-L360) uses the selected media source's ID for an original download, or Jellyfin's returned transcoding URL. The [download profile](https://github.com/streamyfin/streamyfin/blob/0131bd19810be4e019e3d72f5483fb7b1574d2fb/utils/profiles/download.ts#L14-L41) requests progressive HTTP MP4, not HLS.

For Navigator, use these patterns without copying the React Native module. Improve recovery by storing a credential reference for queued transfers and resolving fresh authorization when a task needs to be recreated. Do not save bearer tokens in plain-text job metadata.

### Other references

- [Official Jellyfin iOS transfer code, e6eaa6c](https://github.com/jellyfin/jellyfin-ios/blob/e6eaa6ccb6596baf83e2806738d5515872913d76/features/downloads/hooks/useDownloadHandler.ts#L31-L208) and [state restoration](https://github.com/jellyfin/jellyfin-ios/blob/e6eaa6ccb6596baf83e2806738d5515872913d76/stores/DownloadStore.ts#L89-L98).
- [Finamp backend, c5038f6](https://github.com/jmshrv/finamp/blob/c5038f6d66ac679bf84bec8df13b3a78de660fc7/lib/services/downloads_service_backend.dart#L245-L385), [network policy](https://github.com/jmshrv/finamp/blob/c5038f6d66ac679bf84bec8df13b3a78de660fc7/lib/services/downloads_service.dart#L317-L334) and [default concurrency](https://github.com/jmshrv/finamp/blob/c5038f6d66ac679bf84bec8df13b3a78de660fc7/lib/models/finamp_models.dart#L227-L247). Its audio-specific endpoints are not Navigator's video download endpoints.
- [Swiftfin PR #2497](https://github.com/jellyfin/Swiftfin/pull/2497) and [proposed transfer implementation, 02c1c04](https://github.com/PioneerSwine996/Swiftfin/blob/02c1c041fdc2d22dec4e0694d2825a9f46a72863/Swiftfin/Services/Downloads/DownloadManager.swift#L242-L285). Useful as a Swift reference, but not evidence of a released background implementation.
- The clients use MPL-2.0: [Streamyfin](https://github.com/streamyfin/streamyfin/blob/0131bd19810be4e019e3d72f5483fb7b1574d2fb/LICENSE.txt), [Jellyfin iOS](https://github.com/jellyfin/jellyfin-ios/blob/e6eaa6ccb6596baf83e2806738d5515872913d76/LICENSE), [Finamp](https://github.com/jmshrv/finamp/blob/c5038f6d66ac679bf84bec8df13b3a78de660fc7/LICENSE), [Swiftfin](https://github.com/jellyfin/Swiftfin/blob/97aca4cb2f9351dba42f4e78a8249096b9061f42/LICENSE.md). Write new code for Navigator's GPL-3.0-only project rather than transplant files.

## 2. Jellyfin: get the correct original file

Use the official download endpoint:

```http
GET /Items/{selectedFileItemID}/Download
Authorization: MediaBrowser Client="Navigator", ..., Token="..."
```

The server's [LibraryController at the inspected v12.4 tag](https://github.com/jellyfin/jellyfin/blob/83d0d0e7f76e23e2e085c8ff67d28b772d35967d/Jellyfin.Api/Controllers/LibraryController.cs#L669-L720) enforces its Download authorization policy and the item's `CanDownload` check. It returns a physical file with range processing enabled. The pinned Jellyfin Swift SDK 3.4.0 exposes `Paths.getDownload(itemID:)`. Navigator's existing Jellyfin API client uses a normal session, not a durable transfer session, so use its URL and authorization information with a dedicated download session.

**Choose the version strictly.** For file-backed alternate versions, Jellyfin enumerates the associated library items and sets `MediaSourceInfo.Id` to that item's ID ([version enumeration](https://github.com/jellyfin/jellyfin/blob/83d0d0e7f76e23e2e085c8ff67d28b772d35967d/MediaBrowser.Controller/Entities/Video.cs#L845-L883), [source construction](https://github.com/jellyfin/jellyfin/blob/83d0d0e7f76e23e2e085c8ff67d28b772d35967d/MediaBrowser.Controller/Entities/BaseItem.cs#L1180-L1253)). Thus a selected alternate file can have a different download item ID from the parent movie. Use the selected, authorized, file-backed source ID. Validate this on a real server with two different files under one title before release.

- Check `UserPolicy.enableContentDownloading` in the signed-in account. The server's [authorization policy](https://github.com/jellyfin/jellyfin/blob/83d0d0e7f76e23e2e085c8ff67d28b772d35967d/Jellyfin.Server/Extensions/ApiServiceCollectionExtensions.cs#L63-L78) is authoritative, as is its actual HTTP response.
- Accept only finite, file-backed video sources in the first version. Exclude live streams, remote or plugin sources, virtual items, unopened sources, shortcut files and Blu-ray/DVD folders. Jellyfin's [source construction](https://github.com/jellyfin/jellyfin/blob/83d0d0e7f76e23e2e085c8ff67d28b772d35967d/MediaBrowser.Controller/Entities/BaseItem.cs#L1263-L1274) can change the apparent file protocol to a remote protocol for shortcuts; [Video.CanDownload](https://github.com/jellyfin/jellyfin/blob/83d0d0e7f76e23e2e085c8ff67d28b772d35967d/MediaBrowser.Controller/Entities/Video.cs#L444-L452) has additional restrictions.
- If the exact version is gone or permission is denied, report the error. Never silently choose the first version or switch to `/File` or `/Videos/stream?static=true` to work around a denial.
- Use the current account's normal authorization header. Avoid access tokens in URLs, filenames and logs. Test server and reverse-proxy redirects for correct credential isolation. Background URLSession follows redirects automatically, so do not rely on a redirect delegate to enforce a policy.
- An HTTP range-capable endpoint is not proof that every deployment will resume. Verify the response headers, validators and behavior through the user's server and proxy. Respect a valid unknown size without inventing a percentage.
- The download endpoint does not start a playback session. Do not send playback progress merely because a file is being downloaded.

## 3. Transport and performance

### Primary engine

Use Apple's [background file download API](https://developer.apple.com/documentation/foundation/downloading-files-in-the-background):

- One stable background session identifier for the app. Enable launch events. Use a serial delegate queue for transfer callbacks and make job state changes through one owner.
- One native file task per original media file. Set `isDiscretionary = false` for explicit user requests. Allow the system to schedule optional prefetching. Work submitted while already backgrounded can be scheduled at the system's discretion. [Scheduling behavior](https://developer.apple.com/documentation/foundation/urlsessionconfiguration/isdiscretionary).
- Submit the user-selected batch together instead of creating the next task after every background wake. Apple rate-limits repeated wake-and-enqueue cycles. Admit only jobs that fit available disk space and account policy. Start performance tuning around one file per task and a conservative two-file concurrency target when the app is active. The system controls actual background concurrency. `httpMaximumConnectionsPerHost` is not a reliable HTTP/2 or HTTP/3 task limit ([configuration](https://developer.apple.com/documentation/foundation/urlsessionconfiguration/httpmaximumconnectionsperhost)).
- Default to Wi-Fi only. Give users an explicit cellular option. Respect expensive/constrained networks and system connectivity waiting. [Waiting for connectivity](https://developer.apple.com/documentation/foundation/urlsessionconfiguration/waitsforconnectivity), [Low Data Mode](https://developer.apple.com/documentation/foundation/urlsessionconfiguration/allowsconstrainednetworkaccess).
- Provide expected receive-byte estimates when known. Reuse one session instead of recreating sessions for each file. Store media to disk, not `Data` in memory. Batch small support downloads and limit update frequency to the screen to about twice per second. [Apple networking power guidance](https://developer.apple.com/documentation/xcode/reducing-networking-and-bluetooth-power-usage).
- Record bytes, duration, time to first byte, retries, HTTP status and protocol with `URLSessionTaskMetrics` where populated. Never log tokens, full signed URLs, or resume blobs. [Task metrics](https://developer.apple.com/documentation/foundation/urlsessiontaskmetrics).

### Pause and connection recovery

A background session can continue when the app is suspended or the system terminates it. If the user force-quits Navigator, iOS cancels its background transfers and does not relaunch it until the user opens it. Do not promise otherwise. [Background configuration behavior](https://developer.apple.com/documentation/foundation/urlsessionconfiguration/background(withidentifier:)).

Use the system's automatic connectivity recovery. On explicit pause, call `cancel(byProducingResumeData:)`. On a resumable failure, also check `NSURLSessionDownloadTaskResumeData`. Persist the opaque resume data securely. Resume with `downloadTask(withResumeData:)`, or rebuild the authenticated request and restart safely if the blob is absent or invalid. Apple requires a stable GET resource, range support, ETag and/or Last-Modified, and an existing temporary file. [Pausing and resuming](https://developer.apple.com/documentation/foundation/pausing-and-resuming-downloads), [resume requirements](https://developer.apple.com/documentation/foundation/urlsessiondownloadtask/cancel(byproducingresumedata:)).

Retries need bounded backoff and jitter for temporary network, 429 and 5xx failures, honoring Retry-After where appropriate. Do not retry permanent 401/403/404 errors indefinitely. Authentication failures need a new valid session; disk-space failures need free space. Do not start competing jobs while iOS is already recovering a stalled task.

### Other download managers

| Project | Useful pattern | Decision |
| --- | --- | --- |
| Tiercel | Native background URLSession, serial delegate queue, persistent task recovery and duplicate reconciliation | Closest general Swift reference. No dependency needed. |
| Alamofire | Convenient foreground downloads | Its Session initializer rejects background configurations. Not suitable as the primary engine. |
| MZDownloadManager | Native background session with task restoration | Older metadata restoration patterns; use Foundation directly. |
| aria2 | Separates whole-file concurrency from per-file splitting | Useful for benchmarking ideas; do not embed a new downloader. |

Source: [Tiercel session](https://github.com/Danie1s/Tiercel/blob/2c025a7937ab65bc5b110c62c35ec1f2f72d4b5d/Sources/General/SessionManager.swift#L265-L286), [reconciliation](https://github.com/Danie1s/Tiercel/blob/2c025a7937ab65bc5b110c62c35ec1f2f72d4b5d/Sources/General/SessionManager.swift#L722-L834), [resume](https://github.com/Danie1s/Tiercel/blob/2c025a7937ab65bc5b110c62c35ec1f2f72d4b5d/Sources/General/DownloadTask.swift#L511-L523), [Alamofire background restriction](https://github.com/Alamofire/Alamofire/blob/e2b7fd322870326a017e5612c99d66862e4256d2/Source/Core/Session.swift#L133-L146), [MZDownloadManager](https://github.com/mzeeshanid/MZDownloadManager/blob/fb63907773715c56ff5c477784eb6d5f746fa3b6/Sources/MZDownloadManager/Classes/MZDownloadManager.swift#L255-L275), [aria2 manual](https://aria2.github.io/manual/en/html/aria2c.html#cmdoption-x) (the default maximum connection count per server for each download is one).

### Should Navigator adopt Tiercel?

**Decision: no, use Foundation directly.** Tiercel 3.3.0 is a useful, maintained MIT-licensed framework with no external package dependencies. It could save generic task orchestration work. It is not a separate faster transfer engine: its tasks still use Apple's background URLSession.

A second source review of [Tiercel 3.3.0, commit 2c025a7](https://github.com/Danie1s/Tiercel/tree/2c025a7937ab65bc5b110c62c35ec1f2f72d4b5d) found several differences from Navigator's intended download contract:

| Feature | Tiercel 3.3.0 | Navigator requirement |
| --- | --- | --- |
| Request credentials | Writes the supplied HTTP headers into the persisted task property list. | Keep application-level credentials in Keychain. Resolve fresh authorization on restart; protect opaque system resume data separately. |
| Task identity | Maps logical tasks by URL inside each manager. | Identify by account, item, exact version and attempt. A URL alone cannot distinguish accounts with different authorization. |
| Persistent destination | Uses a cache directory by default; custom directories are supported. | Durable account-scoped Application Support storage with capacity, backup and file-protection policies. |
| Resume | Decodes Apple's private resume-data keys and copies the temporary partial file for recovery. | Prefer opaque resume data and avoid an extra partial-file copy unless its reliability benefit justifies the cost for multi-gigabyte media. |
| Task persistence and validation | Debounces plist writes; writes without an explicit atomic option. Completion accepts a successful HTTP status; optional checksum validation is a separate step. | Persist identity before starting a transfer, verify the complete expected file, and make publication recoverable before marking a title ready. |
| Platforms | Swift 5 package declares iOS 12+. | Native iOS/iPadOS targets plus a separate tvOS build and macOS-testable core. |

Evidence: [task encoding, including headers](https://github.com/Danie1s/Tiercel/blob/2c025a7937ab65bc5b110c62c35ec1f2f72d4b5d/Sources/General/Task.swift#L179-L198), [URL-keyed task map](https://github.com/Danie1s/Tiercel/blob/2c025a7937ab65bc5b110c62c35ec1f2f72d4b5d/Sources/General/SessionManager.swift#L682-L705), [cache paths](https://github.com/Danie1s/Tiercel/blob/2c025a7937ab65bc5b110c62c35ec1f2f72d4b5d/Sources/General/Cache.swift#L52-L90), [private resume-data keys](https://github.com/Danie1s/Tiercel/blob/2c025a7937ab65bc5b110c62c35ec1f2f72d4b5d/Sources/General/DownloadResumeData.swift#L17-L48), [task persistence and partial-file backup](https://github.com/Danie1s/Tiercel/blob/2c025a7937ab65bc5b110c62c35ec1f2f72d4b5d/Sources/General/Cache.swift#L282-L338), [transport completion](https://github.com/Danie1s/Tiercel/blob/2c025a7937ab65bc5b110c62c35ec1f2f72d4b5d/Sources/General/DownloadTask.swift#L719-L737), and [package manifest](https://github.com/Danie1s/Tiercel/blob/2c025a7937ab65bc5b110c62c35ec1f2f72d4b5d/Package.swift).

These are integration differences, not claims that Tiercel cannot be used safely in any app. Its [unit tests](https://github.com/Danie1s/Tiercel/blob/2c025a7937ab65bc5b110c62c35ec1f2f72d4b5d/TiercelTests/TiercelTests.swift) offer good examples of stale callback and cancellation cases.

**Local compatibility check:** typechecked the unmodified 3.3.0 Swift sources with Swift 6.4.2 in the package's Swift 5 language mode. This was an isolated source check, not a Navigator app build.

| Target | Result |
| --- | --- |
| arm64 macOS 15 | Pass, MD5 deprecation warning |
| arm64 iOS 18 Simulator, SDK 27.2 | Pass, MD5 and legacy network indicator deprecation warnings |
| arm64 tvOS 18 Simulator, SDK 27.2 | Fail: [FileManager capacity extension](https://github.com/Danie1s/Tiercel/blob/2c025a7937ab65bc5b110c62c35ec1f2f72d4b5d/Sources/Extensions/FileManager%2BAvailableCapacity.swift#L29-L37) uses an unavailable resource property |

The tvOS result is expected for an iOS-focused package. An iOS-only dependency condition could isolate it, so this alone does not disqualify Tiercel. However, Navigator would still need its own media store, credentials, account handling, validated file publication, offline progress and player integration. Adopting Tiercel would likely require changes to its persistence and recovery layer, which reduces its main advantage. Use it as a reference instead, keep a small transport interface so the implementation is replaceable, and revisit only if the native service becomes hard to maintain. No Tiercel runtime, iOS background lifecycle or comparative speed test has been performed.

### When parallel ranges are useful

A per-request speed limit can leave link capacity unused. Two or four simultaneous ranges can raise aggregate throughput in that particular situation. If a single connection already fills the available bandwidth, splitting cannot raise the link capacity. It adds requests, temporary files, assembly, retry state and I/O.

Only test splitting against a controlled server and explicitly permitted transfers. Prefer whole-file concurrency between episodes over splitting one episode. Do not use parallel requests to circumvent an intentional server or provider limit.

If a later optimization is justified, require a known length, a strong ETag and successful byte-range responses. Send `If-Range`, validate exact `206 Content-Range`, length and validator on every part. If the server returns a full 200, 416, a changed validator or an invalid range, discard the affected partials and safely restart with one request. Merge in order with bounded memory, not a whole-file buffer. [HTTP Range and If-Range, RFC 9110](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.5).

## 4. Local experiment

See the [download lab](../scripts/ios-download-lab/run.py) and its [Swift probe](../scripts/ios-download-lab/DownloadProbe.swift). They use a private loopback HTTP fixture with deterministic bytes, no server credentials, and no dependencies other than Swift 6 and Python 3.9+. Run on macOS or a macOS GitHub Actions runner:

```sh
python3 scripts/ios-download-lab/run.py --json /tmp/download-results.json
```

The fixture sends identical data using an unrestricted connection, a shared aggregate bandwidth cap and an independent cap per request. The Swift client downloads one file or two/four disjoint ranges using Foundation download tasks. Parallel mode performs the complete bounded-memory merge before stopping the timer. Python independently verifies SHA-256 of every completed output. It also tests cancellation, resume data, fallback without validators and rejection of bad server responses.

### Measurements

Mac arm64, macOS 27.3, Swift 6.4.2. A 32 MiB synthetic file, three runs per strategy per network profile. Median verified throughput, including file assembly for split transfers:

| Fixture profile | One request | Two ranges | Four ranges |
| --- | ---: | ---: | ---: |
| Unrestricted loopback | 2,258.61 MiB/s | 1,347.43 MiB/s | 1,339.19 MiB/s |
| Shared 8 MiB/s total | 7.98 MiB/s | 7.96 MiB/s | 7.96 MiB/s |
| 8 MiB/s per request | 7.98 MiB/s | 15.83 MiB/s | 30.97 MiB/s |

All 27 throughput runs and both pause/recovery runs produced the exact fixture SHA-256. The four negative tests rejected a wrong or ignored range, a changed ETag and an HTTP 404 without publishing a completed file.

- With a valid strong ETag, a pause after about 2 MiB produced 8,321 bytes of opaque resume data. Foundation resumed with `Range: bytes=2359296-` and got HTTP 206. The final file matched the original.
- Without an ETag or Last-Modified, the system returned no resume data. The probe restarted with a full GET and still verified the final file.
- With a shared bandwidth cap, splitting did not improve throughput. With a per-request cap, two ranges achieved about 1.98 times and four about 3.88 times the single-request result. In unrestricted loopback, the single-file path was faster in the median. The split path includes extra assembly and move work, and the unrestricted results also reflect local timing noise.

See the [raw measurement record](media/ios-download-lab-2026-12-10.json) (33 trials).

This is a foreground macOS Foundation probe, not an iOS background-session or AetherEngine benchmark. Loopback throughput reflects local process, filesystem and timer behavior, not a real Wi-Fi or cellular link. The artificial per-request limit is a model of connection-limited throughput, not a recommendation to override a server's policy. The test does not measure energy, on-device throughput, actual Jellyfin endpoints, or background wake latency.

## 5. Navigator architecture

All paths in this section are relative to the standalone native app on `native-apple-prototype`.

| Existing path or symbol | Change |
| --- | --- |
| `apple/Packages/NavigatorKit/Sources/NavigatorKit/MediaSources.swift` | Resolve a downloadable version by its exact ID. The existing `JellyfinMediaSource` contains ID, item ID, size, container and filename. Retain download eligibility from the original DTO. |
| `JellyfinService+Playback.swift` | Add a download-specific request builder and metadata snapshot. Reuse the existing authorization header, not the playback URL or play session. The current `source(in:id:)` falls back to another version; downloads must not. |
| `NavigatorKit/StartupCache.swift` | Keep the current seven-day, size-limited cache separate. Downloads need a durable local library. |
| `apple/Navigator/NavigatorApp.swift` | Own and inject one app-level download service independent of view lifetime. |
| `apple/Navigator/Player/PlayerOrientation.swift` | Extend the existing `NavigatorAppDelegate` to route background session launch events. |
| `NavigatorKit/AppModel.swift` | Reconcile on launch, activate the signed-in account, and isolate records on sign-out or account changes. |
| `apple/Navigator/Shell/Navigation.swift` and `MainTabView.swift` | Add an iOS/iPadOS Downloads entry and local playback route. No tvOS download feature. |
| `apple/Navigator/Title/TitleScreen.swift` and `Streams/StreamScreen.swift` | Add single-title, episode and version-specific download actions. Later, a season batch. |
| `apple/Navigator/Player/PlayerModel.swift` | Add a local playback branch before requiring service or requesting a network playback session. |
| `apple/Packages/NavigatorPlayer/Sources/NavigatorPlayer/AetherPlayerEngine.swift` and `AVPlayerEngine.swift` | Reuse the existing file URL path. For offline fallback, pass the same local file, not a remote HLS URL. |
| `NavigatorKit/JellyfinService+Details.swift` | Reuse the user-data update endpoint for later progress reconciliation. |

### Persistent records

Create independent Swift value models and a small Foundation download core, either a dedicated target in NavigatorKit or a `Downloads/` module in that package. UIKit lifecycle glue stays in the app. The following are proposed responsibilities, not existing types:

- `DownloadID`: server identity (including server address where appropriate), user ID, library item ID, selected media source ID and variant (original or a future quality profile).
- `DownloadRecord`: job UUID, state, attempt generation, expected/actual byte count, relative file path, timestamps, sanitized error, persistent task identity, resume-data reference and metadata snapshot.
- `DownloadStore`: durable transactional manifest, disk accounting, migration, recovery and local playback lookup. A SQLite-backed store is a good fit for many episodes; atomic Codable manifests are sufficient for a small first implementation if crash recovery is tested. Do not add a database dependency solely for the first transport experiment.
- `BackgroundDownloadService`: session and delegate ownership, request construction, task mapping, validation, progress, cancellation, retries and reconciliation.
- SwiftUI observable projection: only the visible file or group observes transfer progress. Keep persistent records independent of view lifetime and publish infrequent progress snapshots on the main actor.

Use explicit states, not independent booleans:

```text
queued -> transferring -> validating -> ready
             |              |
             v              v
       waiting / paused   failed
             |              |
             +---- queued <-+
Any non-deleted state -> deleting -> removed
```

Model waiting for network, disk, authentication and user pause separately where it changes the next action. Store an attempt UUID/generation so a late callback cannot mark a deleted or replaced download ready.

### Storage

Place downloaded files under Application Support (for example, `Downloads/<account>/<jobUUID>/`), with temporary/partial, sidecar and final paths derived from validated local IDs. Keep paths relative so the app survives sandbox relocation. Do not trust a server-supplied filename as a path. Exclude redownloadable files from device backup. Check `volumeAvailableCapacityForImportantUsage` and reserve enough room for in-flight jobs, sidecars and finalization. Account for temporary copies or merge space if required. [Capacity](https://developer.apple.com/documentation/foundation/urlresourcevalues/volumeavailablecapacityforimportantusage), [backup exclusion](https://developer.apple.com/documentation/foundation/urlresourcevalues/isexcludedfrombackup).

Test file protection that supports background finalization after the first unlock without exposing files to other apps. [Complete until first authentication](https://developer.apple.com/documentation/foundation/fileprotectiontype/completeuntilfirstuserauthentication). Keep tokens in the existing Keychain, and treat system resume data as sensitive. Cancel transfers and prevent access to another account's files on logout; define and test whether confirmed sign-out removes its downloads.

Save the minimal offline snapshot: the `Codable` item (title, type, episode/season/series identity), selected version, duration, local video path, initial resume position, playback stream descriptors, chapters, locally cached poster/backdrop/still and external subtitles. Persist local relative paths, not the online `PlaybackSession`; current external subtitle URLs contain authentication query values. Embedded tracks stay in the original file. Fetch desired external text subtitles with authorization, throttle server extraction, retain them as local sidecars and expose them to the player.

### Lifecycle and crash consistency

1. Persist the record and destination before resuming the native task. Put the job UUID and attempt generation in `taskDescription`. A task ID alone is not a persistent job ID.
2. In `urlSession(_:downloadTask:didFinishDownloadingTo:)`, check the HTTP response. Move the temporary file into a durable staging path **before returning**. The OS can delete it as soon as the callback returns. [Delegate contract](https://developer.apple.com/documentation/foundation/urlsessiondownloaddelegate/urlsession(_:downloadtask:didfinishdownloadingto:)).
3. Validate file length where known, response status and identity, and necessary metadata. Do not mark an HTML/JSON error body or a truncated response ready. A resumed task's final file must match the whole resource. A media probe can identify an invalid container. Do not require hashing multi-gigabyte files on the phone unless a trusted server checksum is available.
4. Publish the validated file and transition the record to ready. Use a recoverable staging/finalization transaction so a crash between file movement and manifest update does not produce a false ready state.
5. After launch, recreate the exact background session. Recover the manifest, inspect files and reconcile with `getAllTasks()`. Handle duplicate attempts and unknown tasks, and allow pending completion callbacks to arrive before concluding a task was lost. Recover orphaned staged files or clean them up under the correct account.
6. For `application(_:handleEventsForBackgroundURLSession:completionHandler:)`, store the completion handler for the matching session. Call it on the main queue when `urlSessionDidFinishEvents(forBackgroundURLSession:)` fires and the durable completion writes have finished. Call it exactly once.
7. On deletion, first cancel active tasks and invalidate their attempt generations. Remove related files and database records, respecting a currently playing local file. A late callback must never recreate a deleted record.

### Offline playback and progress

Make downloaded playback a distinct input to the existing `PlaybackRequest` / `PlaybackController` instead of masquerading as a live Jellyfin stream. Select the local record and construct `PlayerLoadRequest` using its file URL, sanitized snapshot and local progress. Do not contact the media server first. AetherEngine already checks for file URLs and has local frame extraction. The HTTP-only `OriginPreviewSession` skips file URLs; let local engine preview extraction answer instead.

Add local-file paths to artwork, now-playing artwork, external subtitles and chapter images. Do not depend on URLSession for loading file URLs. Verify that Aether's local container/track support matches the existing streaming path. If the preferred engine fails, AVPlayer may open the same local supported file. Do not silently fall back to an online transcode.

During offline playback, persist local position periodically and on important transitions (pause, seek, close, completion). The current `PlayerModel` reports through the network and discards errors. An offline queue needs account-scoped durable updates. Later, read server user data and compare its last-played timestamp before applying the latest offline update via `Paths.updateItemUserData`. Do not overwrite a newer server playback event or increment play count repeatedly on retries. Use absolute, idempotent changes to position and played state. Avoid fabricated start/stop events and prefer local progress when opening a download.

## 6. Quality selection after original downloads

| Format | Benefit | Tradeoff |
| --- | --- | --- |
| Original file | No server encoding; all embedded tracks and original quality | Large files, some codecs rely on AetherEngine |
| Progressive MP4 transcode | Lower storage and potentially broader native compatibility | Server CPU/GPU cost, can lose tracks/quality, size may be unknown, interruption can require restart |
| Offline HLS VOD | Apple's native offline HLS and media-selection support | Separate AVFoundation transfer/playback path, server segment lifetime, more complex track/package handling |

Streamyfin and the official Jellyfin iOS app negotiate a progressive HTTP output using PlaybackInfo. Jellyfin's [transcoded file helper](https://github.com/jellyfin/jellyfin/blob/83d0d0e7f76e23e2e085c8ff67d28b772d35967d/Jellyfin.Api/Helpers/FileStreamResponseHelpers.cs#L123-L166) explicitly sends `Accept-Ranges: none` and streams an evolving temporary file. Treat such transfers as a separate job type with an indeterminate size and restarting behavior. Do not shard or promise reliable native resume for them. Clean up server transcode sessions when a job ends.

For HLS, investigate [AVAssetDownloadURLSession](https://developer.apple.com/documentation/avfoundation/avassetdownloadurlsession) and [Apple's play-and-persist HLS sample](https://developer.apple.com/documentation/avfoundation/using-avfoundation-to-play-and-persist-http-live-streams). Use a separate stable AVFoundation session, configuration and delegate. Qualify variants by quality/bitrate, retain requested media selections, persist the system's downloaded asset location, and check `AVAssetCache.isPlayableOffline` plus selected audio/subtitle availability. The asset must be VOD, not a live stream. Do not assume AetherEngine can open an offline HLS asset package; evaluate an AVPlayer-specific path.

For Stremio-backed Jellyfin sources, first establish that the provider authorizes local downloads and that a finite, stable file is exposed through the official authorized download mechanism. Remote sources may be short-lived, non-resumable or not downloadable.

**Verified AIOMetadata compatibility:** [AIOMetadata's Jellyfin download handler, 6108b26](https://github.com/cedya77/aiometadata/blob/6108b26b92ea0afbda9ea30cd77178429d962dad/addon/lib/jellyfin/index.ts#L2424-L2503) supports `/Items/{parentItemID}/Download?MediaSourceId={exactSourceID}`. It checks the profile download permission and viewing restrictions, matches the selected source, and redirects to the issued file URL. An authorized live server check found remote HTTP sources, explicit account and item download permissions, an official HTTP 302 matching the selected source, then an independent HTTPS HEAD with a known actual file length, byte-range support and a validator. The source catalog size did not equal that actual length.

This permits a narrow extension to the original-file transport. Resolve the exact authorized redirect in a foreground session without following it with the Jellyfin token. Require explicit download permission and an exact source match. Validate the finite file with a separate credential-free HTTPS HEAD, use its actual content length, and give the native background session a credential-free GET of the authorized file. Never persist the signed link in plain-text job records or reuse resume data when the signed URL changes. Reject a denied download endpoint, live source or unsafe redirect. No alternative playback route is needed.

## 7. Implementation sequence and acceptance criteria

**Phase 1: Original download transport and durable store**

- Download one authorized movie version or episode. Persist/reconcile tasks, pause/resume/retry/cancel/delete, validate bytes before ready, handle account and disk policy.
- Verify using the existing macOS SwiftPM tests and a real HTTP fixture. Add a controlled Jellyfin server containing two distinguishable movie versions and an episode. Confirm endpoint permissions, content length, range and validator behavior, exact selected file, and no alternate-version fallback.
- Gate the feature on iOS/iPadOS. No app UI dependency in the transfer tests.

**Phase 2: Offline library and playback**

- Downloads screen with local metadata, progress, status, sizes, storage controls and actions. Add download entry points to the movie, episode and version picker. Use existing native tab/navigation and design tokens.
- Airplane-mode playback, seeking, audio/subtitle switching and local artwork must work from a cold launch. Verify a local file never makes a playback-info or origin-preview request. Offline resume position survives relaunch.
- Test deletion while playing, stale callbacks, server/user switching, loss of metadata and unavailable asset files.

**Phase 3: Batches and network policies**

- Download selected episodes or a season in one action. Deduplicate by exact version, check total capacity first where known, and group progress.
- Check background suspension, lock screen, Wi-Fi-to-cellular transitions, temporary disconnection, OS relaunch, manual force-quit, post-restart reconciliation and completion while the app is closed.
- Tune whole-file scheduling using 1/2/4 independent media files. Measure aggregate throughput, battery/network cost, server load, free space and foreground playback stalls. Favor interactive playback over downloads when they compete.

**Phase 4: Quality and optional transport improvements**

- Controlled test of progressive MP4 versus original with a real Jellyfin server (time until ready, server transcode cost, size, track retention, interruption recovery).
- Evaluate HLS VOD only if users need reliable reduced-quality asset downloads and AVPlayer playback is appropriate.
- Consider within-file splitting only after a repeatable real-network bottleneck is understood and the gain exceeds complexity, disk and power costs.

### Test split

- `apple/Packages/NavigatorKit/Tests/NavigatorKitTests/`: Swift Testing for identity, state transitions, exact source selection, HTTP response validation, retry decisions, manifest migration, disk budget, crash recovery, account isolation and offline progress conflict rules. Existing `DataServiceTests.swift` uses a mocked URLProtocol for the API client. Use real HTTP for native background-session tests.
- `apple/Packages/NavigatorPlayer/Tests/NavigatorPlayerCoreTests/`: local request construction and player-independent rules. Add actual local MP4/MKV test assets with distinct embedded tracks and subtitle sidecars for integration.
- `apple/NavigatorUITests/` and `apple/maestro/`: repeatable download/ready/offline-play/delete UI flows. Simulator coverage can validate integration, not physical-device power, suspension or cellular behavior.
- A small macOS GitHub Actions job can run `python3 scripts/ios-download-lab/run.py --mib 16 --repeats 1` and targeted package tests without preparing a signed IPA. The current native branch has an unsigned IPA workflow (`.github/workflows/native-ios-ipa.yml`); it is not necessary for the Foundation lab.
- Use a physical iPhone for final iOS background lifecycle, throughput and energy validation. Record metrics with the phone unplugged when measuring overall device power ([Apple Power Profiler](https://developer.apple.com/documentation/xcode/measuring-your-app-s-power-use-with-power-profiler)). Report results independently from simulator and macOS tests.

The first release should prioritize correctness, background recovery and a fully offline playback path over speculative throughput improvements.
