# Seerr requests

Navigator can connect a [Seerr](https://github.com/seerr-team/seerr) server, the successor to Jellyseerr and Overseerr. People can then request movies and shows that their Jellyfin server doesn't have. This matters most in Jellyfin-only mode, where Home, Search and Libraries show only the server's titles, but cast, collection and "More like this" still lead to titles that aren't on it.

Seerr requests are available on web, desktop, [iOS and Android](#ios-and-android).

## How it works

### Connecting

**Settings → Connections → Requests → Connect Seerr** opens the same sheet as Navigator's sign-in (a dialog on wider screens, a drawer on phones). It takes a server address and one of two sign-ins:

- **Sign in** (default) with a username or email and password. Navigator calls `POST /api/v1/auth/jellyfin` first. For an email, it also tries `POST /api/v1/auth/local`, which covers Seerr's own accounts. Seerr answers with a `connect.sid` session cookie. Requests then go out under the person's own Seerr user, with that user's permissions, quotas and approval rules.
- **API key** from Seerr's Settings → General, checked with `GET /api/v1/auth/me`. Seerr acts as the key's owner, usually the admin, so requests are approved at once and every request shows the admin as the requester. This suits a single-user setup.

Before any credential goes out, `GET /api/v1/status` confirms the address is Seerr. That check may follow an http to https redirect. A redirect to a different host is refused, and authenticated calls never follow redirects. The address accepts `host:port`, a reverse-proxy path, and a pasted `/api/v1` suffix.

The session cookie or key is stored only in an encrypted, httpOnly `navigator-seerr` cookie, sealed the same way as the Jellyfin session. Client code never sees it. Server actions in [`app/actions/seerr.ts`](../app/actions/seerr.ts) make every Seerr call through `outboundFetch`. As with Jellyfin, the hosted app reaches only public addresses, while the desktop app and `next dev` can reach home network ones. Signing out of Navigator, or clearing its session, deletes the cookie.

Going through the server is also what makes this work on the web at all: Seerr sends no CORS headers, so a browser can't call it directly.

### Title pages

Movie and show pages get a button next to Play once Seerr is connected. Episode pages don't, because Seerr requests whole titles or seasons. The button reads `GET /api/v1/movie/{tmdbId}` or `GET /api/v1/tv/{tmdbId}`. When a page has no TMDB ID, the IMDb ID is resolved through TMDB `find`. Without a TMDB token, Seerr finds it with its own TMDB access: `GET /api/v1/search?query=imdb%3Att…`. The colon must be encoded, because Seerr answers 400 to a bare one.

| Seerr media and request state | Button |
| --- | --- |
| Media `AVAILABLE` (5) | Hidden: the title can play |
| No media row, `UNKNOWN` (1) or `DELETED` (7) | **Request** |
| Media `PARTIALLY_AVAILABLE` (4), with seasons still open | **Request more** |
| Newest request `PENDING` (1) | **Requested**, disabled |
| Request `APPROVED` (2), or media `PROCESSING` (3) | **Requested** with a clock, disabled |
| An entry in `mediaInfo.downloadStatus` with status `downloading` or `completed` | **Downloading 40%** with the time left, disabled |
| Newest request `DECLINED` (3) or `FAILED` (4) | **Request** (asking again is allowed) |
| Media `BLOCKLISTED` (6) | **Blocked**, disabled |
| Seerr user lacks `REQUEST`, `REQUEST_MOVIE`/`REQUEST_TV` or `ADMIN` | Shown, disabled |

`PROCESSING` only means that Radarr or Sonarr has the title. A season that airs next year is `PROCESSING` too, so it never reads as Downloading. Only `downloadStatus`, Seerr's live copy of the download queue, does. The list also holds paused, queued and failed downloads, and those stay on Requested. For a show, the button follows its seasons: with a season left to ask for it reads **Request more**, even when another season is on its way.

#### Download progress

`downloadStatus` also gives each file's `size`, `sizeLeft` and `estimatedCompletionTime`. Every app applies the same rule (`seerrProgress`): it adds up the files that are downloading, finished, queued or paused, and shows the share of the bytes that arrived. Queued files count, so a season does not run from 0 to 100 once per episode. The number stops at 99, because the import comes last. The time left is the latest estimate, and it is left out when it is in the past. Without a known size the button reads only **Downloading**.

The status comes first, and the time stands at the far end in gray, at the same size. When both do not fit on one line, the native apps put the time under the status. Seerr reads its download clients once a minute, so an open page asks again every 30 seconds while a download shows. Only short waits, "Requesting…" and "Checking Seerr", shimmer. A download can take hours, so its text stays still.

#### Changing state

The button is the same button in every state. Its words dissolve into the next ones, and its icon is one ring that changes shape: the plus draws back, an arc turns while it waits, the arc closes into a clock, and the clock opens into the progress. Reduced motion fades the parts instead. The parts are `status-glyph.tsx` and `label-swap.tsx` on the web, `StatusGlyph` and `DissolvingLabel` on iOS, and `StatusGlyph` and `DissolvingContent` on Android.

#### Asking ahead

A page should open with its button in place. On the web, resting the pointer on a card for a moment, or focusing it, asks Seerr ahead ([`lib/seerr-client.ts`](../lib/seerr-client.ts)). The web does not ask for every card in view, because each ask is a server call. The native apps talk to Seerr directly, so they ask for the cards on screen when the library lacks the title, four at a time and at most once a minute per title.

Seerr's Jellyfin scan sets a monitored season back to `UNKNOWN` until its next Sonarr scan. During that time the season reads as open, and the button can say **Request more** again.

4K requests are a separate queue. They never mark the regular copy as requested.

A movie request is `POST /api/v1/request {mediaType: "movie", mediaId}`. For a show, a drawer opens from the right, or from the foot on a phone. It shows the regular seasons (specials are left out, as in Seerr's own picker) on their posters, with each season's state. A "Select all" checkbox sits in the foot of the drawer beside the request button, away from the close button. A season without a poster uses the show's. Every season that can still be requested starts out checked, and the request sends `{mediaType: "tv", mediaId, seasons: [...]}`. Errors become plain messages: 409 means it's already requested, 403 means a quota or permission problem, and 5xx means Seerr couldn't reach Radarr or Sonarr. A 202 with only a message means that Seerr created nothing, so it is an error too. Seerr answers that way for a season with some episodes on the server, which is why such a season reads "Partly available" and can't be picked.

The state is read again whenever the tab gets focus, so a request approved somewhere else shows up when the person comes back. An expired Seerr session or an unreachable server hides the button rather than showing an error on the title page. Navigator asks twice, three seconds apart, before it hides the button, because Seerr itself fails when one TMDB call fails.

### Search

In Jellyfin-only mode without a TMDB token, web and desktop search used to show only the library, so there was nothing to request. With Seerr connected, `GET /api/v1/search` now adds the titles that the library doesn't have.

### Titles, text and artwork

A connected Seerr also stands in for TMDB. Seerr reads TMDB with its own access, so nobody needs a TMDB token to get its search, text, artwork, cast photos, seasons, collections and related titles. It is not a separate choice in Settings, because the data is TMDB's own.

| Order | Source | Used when |
| --- | --- | --- |
| 1 | The library | The title is on the Jellyfin server (iOS and Android) |
| 2 | TMDB | There is a TMDB token |
| 3 | Seerr | There is no token, and Seerr is connected |
| 4 | Cinemeta | Seerr is not connected, does not answer or finds nothing |

People who choose Cinemeta in Settings always get Cinemeta.

Seerr sends TMDB's data under camelCase names. One small adapter per platform maps a TMDB path to Seerr's and changes the names back, so the rest of the app reads the answer as if TMDB had sent it: [`lib/server/seerr/metadata.ts`](../lib/server/seerr/metadata.ts), `SeerrMetadata.swift` and `SeerrMetadata.kt`. It sends only the parameters in Seerr's API file, because Seerr answers 400 to any other.

Seerr has no image lists and no charts:

- Logos come from Cinemeta's image server by IMDb ID.
- Home and its featured titles stay on Cinemeta without a TMDB token. This also means that Home never waits for a server that may be asleep.

A home server that is asleep would hold each request until it times out. When Seerr does not answer once, the app leaves it alone for 30 seconds and uses Cinemeta. The web keeps Seerr's answers for five minutes, under a key that includes the account, so one person's server never answers for another.

## Testing

No public Seerr demo exists. [`scripts/seerr-mock.mjs`](../scripts/seerr-mock.mjs) is a small server shaped after Seerr's OpenAPI file (`seerr-api.yml`):

```sh
node scripts/seerr-mock.mjs        # http://localhost:5055
```

Connect `localhost:5055` in Settings (in `next dev` or the desktop app) with user `demo` and password `demo` (requests need approval) or API key `mock-api-key` (admin, approved at once). It has seeded titles: Fight Club (`tmdb:550`) is available, The Matrix (`tmdb:603`) was declined, and Game of Thrones (`tmdb:1399`) has seasons 1 and 2 available and season 3 requested. `node scripts/test-seerr.cjs` covers the state rules and the API client and runs in `npm run test:security`.

To test against a real server, run `seerr/seerr` in Docker with any Jellyfin server and finish Seerr's setup. Add a Sonarr server to test shows: a monitored season with no files gives Requested. For Downloading, give Sonarr a download client that reports a running job, such as a small stand-in for the SABnzbd API, then run Seerr's `sonarr-scan` and `download-sync` jobs. The test address and credentials stay out of the repository.

## iOS and Android

The native apps talk to Seerr directly, with no Navigator server in between. Both follow the web app's rules and copy:

- **Core**: `Seerr` and `SeerrClient` in NavigatorKit and `android/core`, ported file for file with the same tests. They hold the status mapping above, address cleanup, sign-in (Jellyfin first, then a local account for an email), API keys, title status and requests. The `connect.sid` cookie is sent by hand, and a call that carries a credential never follows a redirect. Checking the address follows redirects, but refuses one that leads to a different host.
- **Storage**: the session, meaning the server, the cookie or key, and the Seerr user, lives in the Keychain on iOS and in the secure store on Android. Signing out of Jellyfin also disconnects Seerr.
- **Settings → Requests**: **Connect Seerr** opens a sheet built like the app's own sign-in. It offers sign-in or API key, and the username starts as the Jellyfin user name. Once connected, the row shows the Seerr user and host, with Disconnect below.
- **Title pages** (movies and shows, never episodes): on a title missing from the library, one pill shows every state. It is empty for up to 400 ms, then says "Checking Seerr", and says "Not in your Jellyfin library" only when Seerr cannot help. Usually the card already asked, so the page opens with the right state. A library show with seasons left to ask for gets "Request seasons" at the trailing end of the episode rail's season header, and other library titles show nothing. Shows open a season sheet. Each row starts with the season's poster. Its first group, "Seasons to request", is a checklist of the open seasons, all checked at first. Its second group, "Available or requested", lists the other seasons with their state. On iOS the sheet has a round Close (X) at the leading edge of its toolbar and a round Request checkmark at the trailing edge, so the show name stays centered. A swipe down also closes it. On Android the Request pill sits at the foot of the sheet and says how many seasons it sends. The TMDB ID comes from `ProviderIds.Tmdb` or the catalog title; a Cinemeta title uses the TMDB token when there is one, and Seerr's own lookup otherwise. The status refreshes when the page appears and when the app comes back to the foreground.
- **Titles**: `TMDBClient` has a second source, `SeerrMetadata`, and `MetadataClient` picks between them. `MetadataSettings` remembers which Seerr server the saved titles came from. A new server, or none, starts new title caches.
- **Posters**: when every source of a card's poster fails, the card asks Seerr, which sends TMDB's poster without a TMDB token. This mostly helps when the first source fails for a moment. Few titles without a Cinemeta poster have one on TMDB.
- **Test on a device** against the mock: run `node scripts/seerr-mock.mjs`, then connect to `localhost:5055` from the iOS Simulator, or to `10.0.2.2:5055` from the Android emulator.

Later: a Requests list (`GET /api/v1/request?requestedBy={me}`) and notifications when a request becomes available, on every platform.
