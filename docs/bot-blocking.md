# Crawler blocking

Navigator blocks web crawlers. This includes AI crawlers and agents, search engines, SEO tools, ad checkers, scanners, archivers and uptime monitors. Crawlers caused almost all of the hosted app's function CPU use.

## How it works

- `vercel.json` has deny routes that match crawler user agents. The Vercel firewall refuses these requests before a function runs, so they use no function CPU. Every Vercel deployment of this repository gets the rules.
- `proxy.ts` refuses the same user agents with status 403. This covers hosts that do not read `vercel.json`, such as Cloudflare Workers.
- `public/robots.txt` tells all crawlers to stay away. Crawlers can always read this file.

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
