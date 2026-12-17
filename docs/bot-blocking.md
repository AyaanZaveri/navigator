# Crawler blocking

Navigator blocks web crawlers. This includes AI crawlers and agents, search engines, SEO tools, ad checkers, scanners, archivers and uptime monitors. Crawlers caused almost all of the hosted app's function CPU use.

## How it works

- `vercel.json` has deny routes that match crawler user agents. The Vercel firewall refuses these requests before a function runs, so they use no function CPU. Every Vercel deployment of this repository gets the rules.
- `proxy.ts` refuses the same user agents with status 403. This covers hosts that do not read `vercel.json`, such as Cloudflare Workers.
- `public/robots.txt` tells all crawlers to stay away. Crawlers can always read this file.

- Every response sends `X-Robots-Tag: noindex, nofollow`, and every page has a `robots` meta tag with the same values.
- The proxy does not run for `robots.txt`, `favicon.ico` or the `logo`, `flags`, `images` and `webgpu-player` folders, so those files start no function.

## Guests and title pages

User-agent rules stop only clients that say they are bots. A scraper that claims to be a browser passes them. Movie, series and person pages render on the server, make many provider requests, and link to each other without end, so they are the expensive target.

- Guests can open Home and Search.
- A guest who taps a title, series or person sees the sign-in dialog, or the drawer on a phone. The page does not render.
- A direct link to a title sends a guest to Home with the same sign-in sheet.
- Set `NAVIGATOR_GUEST_TITLES=1` to open these pages to guests again. The desktop app always allows them.

Shared links still get a preview card. For a guest, the proxy sends link-preview bots to `/api/share`. It makes one metadata request and returns only the title, summary and artwork. The CDN keeps each card for a day. The artwork comes straight from TMDB or the add-on, so Navigator renders no image.

## Vercel dashboard settings

Some limits exist only in the dashboard. Set them on every new project.

1. **Firewall, Bot Protection: Challenge.** This stops many scrapers that use a browser user agent.
2. **Firewall, AI Bots: Deny.**
3. **Pro plan only: Spend Management.** Set a budget and pause production deployments when it is reached. The Hobby plan pauses the project at its limit and never charges.
4. **During an attack: Attack Challenge Mode.**

Hobby keeps function metrics for 30 minutes and request logs for 12 hours. Check usage soon after it rises:

```sh
vercel billing usage
vercel logs requests --project <project> --since 6h --json
```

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
