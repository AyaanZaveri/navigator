# Crawler blocking

Navigator blocks web crawlers. This includes AI crawlers and agents, search engines, SEO tools, ad checkers, scanners, archivers and uptime monitors. Crawlers caused almost all of the hosted app's function CPU use.

## How it works

- `vercel.json` has deny routes that match crawler user agents. The Vercel firewall refuses these requests before a function runs, so they use no function CPU. Every Vercel deployment of this repository gets the rules.
- `proxy.ts` refuses the same user agents with status 403. This covers hosts that do not read `vercel.json`, such as Cloudflare Workers.
- `public/robots.txt` tells all crawlers to stay away. Crawlers can always read this file.

- Every response sends `X-Robots-Tag: noindex, nofollow`, and every page has a `robots` meta tag with the same values.
- The proxy does not run for `robots.txt`, `favicon.ico`, the app icons (`icon0.svg`, `icon1.png`, `apple-icon.png`), the web app manifest or the `logo`, `flags`, `images` and `webgpu-player` folders, so those files start no function. Every page load fetches the icon and the manifest, so before this change each scraper page load started the proxy two extra times.

## Guests and title pages

User-agent rules stop only clients that say they are bots. A scraper that claims to be a browser passes them. Movie, series and person pages render on the server, make many provider requests, and link to each other without end, so they are the expensive target.

- Guests can open Home and Search.
- A guest who taps a title, series or person sees the sign-in dialog, or the drawer on a phone. The page does not render.
- A direct link to a title sends a guest to Home with the same sign-in sheet.
- Set `NAVIGATOR_GUEST_TITLES=1` to open these pages to guests again. The desktop app always allows them.

Shared links still get a preview card. For a guest, the proxy sends link-preview bots to `/api/share`. It makes one metadata request and returns only the title, summary and artwork. The CDN keeps each card for a day. The artwork comes straight from TMDB or the add-on, so Navigator renders no image.

## Vercel firewall settings

Some limits exist only in the Vercel firewall, not in this repository. Set them on every new project. Changes made in the dashboard or with `vercel firewall rules` stay in a draft until you publish them, so check that nothing is pending:

```sh
vercel firewall diff
vercel firewall publish
```

Managed rulesets:

1. **Bot Protection: Challenge.** This stops many scrapers that use a browser user agent.
2. **AI Bots: Deny.**

Custom rules. The Hobby plan allows 3:

1. **Deny cloud networks and guests on title pages.** Two condition groups, either one denies the request:
   - The network is AS45102 (Alibaba Cloud), AS132203 (Tencent Cloud) or AS150436 (BytePlus). These networks sent a third of the scraper traffic in December 2026.
   - The path matches `^/(movie|series|person|season|episode)(/|$)`, the request has none of the `stremio-auth`, `navigator-nuvio` and `navigator-jellyfin` cookies, and the user agent is not a link-preview bot.

   The scraper passed the challenge on a small share of its requests. Each pass cost a proxy run, a redirect and two Home renders, so title pages get a deny, not a challenge. A guest who opens a shared title link sees a 403 page. Guests who tap a title on Home or Search stay on the page and see the sign-in sheet, so they do not reach this rule.
2. **Challenge guests on Home, Search and Library.** Challenge requests to `^/(library(/|$)|search/?$|$)` with the same cookie and user-agent conditions. Signed-in users never see the challenge.
3. **Let media players open TorBox play links.** Bypass for paths that start with `/api/debrid/torbox/play/`. External players open these links without a browser, so Bot Protection must not challenge them.

Rules for these settings:

- Do not add a time (a persistent action) to the deny or challenge rule. A persistent action marks the client IP for the whole site, before the bypass rule runs. Other clients on that IP, such as an external player on the same home network, then get the same action on every path.
- Active rules reject the `(?i)` regex flag. Write each case of a name instead, for example `[Dd]iscordbot`.
- Requests that the firewall denies or challenges do not count toward CDN Requests or Fast Data Transfer.
- On the Pro plan, also set Spend Management. The Hobby plan pauses the project at its limit and never charges.
- During an attack, turn on Attack Challenge Mode.

## Check usage

The Hobby plan has no Observability Plus, so `vercel metrics` and `vercel usage` do not work. These commands do:

```sh
# hourly requests, function invocations and transfer for the team
vercel api "/v2/usage?type=requests&granularity=hour&from=2026-12-18T00:00:00.000Z&to=2026-12-19T00:00:00.000Z"

# recent requests, with paths and status codes
vercel logs --project <project> --environment production --since 30m --json
```

Request logs go back about one hour. The logs API also gives the user agent, network (ASN), country, cache result and the time of each function run. The team's `softBlock` field (`vercel api /v2/teams/<team>`) shows when a Hobby team was paused and when it unpauses.

## What still works

- Link previews in iMessage, WhatsApp, Discord, Slack, Telegram, X, LinkedIn, Reddit and Mastodon.
- Vercel's own dashboard fetchers.
- External players (mpv, VLC, Infuse, ExoPlayer) and other HTTP clients. These open playback links, so the list does not block HTTP libraries.

## Update the list

The list comes from [ai.robots.txt](https://github.com/ai-robots-txt/ai.robots.txt) and [crawler-user-agents](https://github.com/monperrus/crawler-user-agents). The generator removes any pattern that matches a common browser, from [top-user-agents](https://github.com/microlink-io/top-user-agents).

```sh
node scripts/generate-bot-blocklist.mjs
node scripts/test-bot-blocklist.cjs
```

The generator rewrites `lib/blocked-bots.json` and the deny routes in `vercel.json`. Do not edit those parts by hand. To allow a client, add it to `ALLOW` in the generator and run it again.
