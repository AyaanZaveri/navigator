# Seerr requests

Navigator can connect a [Seerr](https://github.com/seerr-team/seerr) server, the successor to Jellyseerr and Overseerr. People can then request movies and shows that their Jellyfin server doesn't have. This matters most in Jellyfin-only mode, where Home, Search and Libraries show only the server's titles, but cast, collection and "More like this" still lead to titles that aren't on it.

The web app and the desktop app have it. The iOS and Android apps don't yet ([parity row](../parity/FEATURES.md) `settings.seerr-requests`).

## How it works

### Connecting

**Settings → Connections → Requests → Connect Seerr** opens the same sheet as Navigator's sign-in (a dialog on wider screens, a drawer on phones). It takes a server address and one of two sign-ins:

- **Sign in** (default) with a username or email and password. Navigator calls `POST /api/v1/auth/jellyfin` first. For an email, it also tries `POST /api/v1/auth/local`, which covers Seerr's own accounts. Seerr answers with a `connect.sid` session cookie. Requests then go out under the person's own Seerr user, with that user's permissions, quotas and approval rules.
- **API key** from Seerr's Settings → General, checked with `GET /api/v1/auth/me`. Seerr acts as the key's owner, usually the admin, so requests are approved at once and every request shows the admin as the requester. This suits a single-user setup.

Before any credential goes out, `GET /api/v1/status` confirms the address is Seerr. That check may follow an http to https redirect. A redirect to a different host is refused, and authenticated calls never follow redirects. The address accepts `host:port`, a reverse-proxy path, and a pasted `/api/v1` suffix.

The session cookie or key is stored only in an encrypted, httpOnly `navigator-seerr` cookie, sealed the same way as the Jellyfin session. Client code never sees it. Server actions in [`app/actions/seerr.ts`](../app/actions/seerr.ts) make every Seerr call through `outboundFetch`. As with Jellyfin, the hosted app reaches only public addresses, while the desktop app and `next dev` can reach home network ones. Signing out of Navigator, or clearing its session, deletes the cookie.

Going through the server is also what makes this work on the web at all: Seerr sends no CORS headers, so a browser can't call it directly.

### Title pages

Movie and show pages get a button next to Play once Seerr is connected. Episode pages don't, because Seerr requests whole titles or seasons. The button reads `GET /api/v1/movie/{tmdbId}` or `GET /api/v1/tv/{tmdbId}`. When a page has no TMDB ID, the IMDb ID is resolved through TMDB `find`.

| Seerr media and request state | Button |
| --- | --- |
| Media `AVAILABLE` (5) | Hidden: the title can play |
| No media row, `UNKNOWN` (1) or `DELETED` (7) | **Request** |
| Media `PARTIALLY_AVAILABLE` (4), with seasons still open | **Request more** |
| Newest request `PENDING` (1) | **Requested**, disabled |
| Request `APPROVED` (2), or media `PROCESSING` (3) | **Downloading**, disabled |
| Newest request `DECLINED` (3) or `FAILED` (4) | **Request again** |
| Media `BLOCKLISTED` (6) | **Blocked**, disabled |
| Seerr user lacks `REQUEST`, `REQUEST_MOVIE`/`REQUEST_TV` or `ADMIN` | Shown, disabled |

4K requests are a separate queue. They never mark the regular copy as requested.

A movie request is `POST /api/v1/request {mediaType: "movie", mediaId}`. For a show, a dialog lists the regular seasons (specials are left out, as in Seerr's own picker) with each season's state. Every season that can still be requested starts out checked, and the request sends `{mediaType: "tv", mediaId, seasons: [...]}`. Errors become plain messages: 409 means it's already requested, 403 means a quota or permission problem, and 5xx means Seerr couldn't reach Radarr or Sonarr.

The state is read again whenever the tab gets focus, so a request approved somewhere else shows up when the person comes back. An expired Seerr session or an unreachable server hides the button rather than showing an error on the title page.

## Testing

No public Seerr demo exists. [`scripts/seerr-mock.mjs`](../scripts/seerr-mock.mjs) is a small server shaped after Seerr's OpenAPI file (`seerr-api.yml`):

```sh
node scripts/seerr-mock.mjs        # http://localhost:5055
```

Connect `localhost:5055` in Settings (in `next dev` or the desktop app) with user `demo` and password `demo` (requests need approval) or API key `mock-api-key` (admin, approved at once). It has seeded titles: Fight Club (`tmdb:550`) is available, The Matrix (`tmdb:603`) was declined, and Game of Thrones (`tmdb:1399`) has seasons 1 and 2 available and season 3 requested. `node scripts/test-seerr.cjs` covers the state rules and the API client and runs in `npm run test:security`.

To test against a real server, run `seerr/seerr` in Docker with any Jellyfin server and finish Seerr's setup. The test address and credentials stay out of the repository.

## What iOS and Android need

The native apps talk to Jellyfin directly, with no Navigator server in between, so each one calls Seerr itself:

1. **Storage**: keep the server address in settings and the `connect.sid` value or API key in the Keychain on iOS and in EncryptedSharedPreferences or a Keystore-backed DataStore on Android. Never put it in plain preferences.
2. **Client** (NavigatorKit and `android/core`, ported file for file): `status`, `auth/jellyfin`, `auth/local`, `auth/me`, `auth/logout`, `movie/{id}`, `tv/{id}` and `POST request`. Reuse the status mapping above; `lib/seerr.ts` is small enough to port line for line, along with its tests. Native apps have no CORS limit, but they must still send the cookie by hand (`Cookie: connect.sid=…`), since URLSession and OkHttp cookie jars shouldn't share it with other hosts.
3. **Sign-in reuse**: the person's Jellyfin username is already known. The Seerr sign-in form can fill it in, and offer "use my Jellyfin password" right after Jellyfin sign-in, without storing the Jellyfin password.
4. **TMDB IDs**: native title pages come from Jellyfin items, whose `ProviderIds.Tmdb` gives the ID. Titles reached through TMDB recommendations already have one.
5. **UI**: a Request button in the title page's action row, using the existing secondary pill (no new badge style), and a season sheet: a SwiftUI `List` with toggles in a sheet on iOS, and a Material 3 modal bottom sheet with checkboxes on Android. Requested and Downloading show in the same pill, disabled.
6. **Local network**: Seerr is often on the home network, so iOS needs the local network usage description (already present for Jellyfin), and Android needs cleartext allowed for the user's own LAN addresses, as for Jellyfin.
7. **Later**: a "Requests" list (`GET /api/v1/request?requestedBy={me}`, with titles from `/movie` and `/tv`) and push or local notifications when a request becomes available. Web could take the list too.
