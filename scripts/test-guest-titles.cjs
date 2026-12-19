// Guest title pages once let crawlers render server pages for hours a day.
// These checks keep the guest gate, share cards and noindex in place.
const assert = require('node:assert/strict');
const fs = require('node:fs');

const read = file => fs.readFileSync(file, 'utf8');

// Guests open Home and Search. Title, series and person pages need an
// account unless the host sets NAVIGATOR_GUEST_TITLES=1.
const access = read('lib/guest-access.ts');
assert.match(access, /NAVIGATOR_GUEST_TITLES === "1"/);
const title = new RegExp(access.match(/const TITLE_PATH = \/(.+)\/;/)[1]);
for (const path of ['/movie/tt0111161', '/series/tmdb:1399', '/series/tmdb:1399/1/2', '/person/287', '/season/x', '/episode/x']) assert.ok(title.test(path), path);
for (const path of ['/', '/search', '/settings', '/movies', '/personal']) assert.ok(!title.test(path), path);

// A guest tap opens the sign-in sheet instead of a server render.
const provider = read('components/account-provider.tsx');
assert.match(provider, /document\.addEventListener\("click", onClick, true\)/);
assert.match(provider, /gated && <SignInForTitles/);
assert.match(read('components/intent-link.tsx'), /requiresSignIn\(href\)/, 'guests do not prefetch title pages');
assert.match(read('app/(main)/layout.tsx'), /guestTitles=\{guestTitlesAllowed\(\)\}/);

// Link previews get a cached card from /api/share, not a page render.
const bots = read('lib/blocked-bots.ts');
const preview = new RegExp(bots.match(/const LINK_PREVIEW = \/(.+)\/i;/)[1], 'i');
for (const agent of ['Mozilla/5.0 (compatible; Discordbot/2.0; +https://discordapp.com)', 'facebookexternalhit/1.1', 'Twitterbot/1.0',
    'Slackbot-LinkExpanding 1.0 (+https://api.slack.com/robots)', 'TelegramBot (like TwitterBot)', 'WhatsApp/2.23.20.0',
    'LinkedInBot/1.0', 'http.rb/5.1.1 (Mastodon/4.3.2; +https://mastodon.social/)', 'Bluesky Cardyb/1.1']) assert.ok(preview.test(agent), agent);
for (const agent of ['Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15',
    'Mozilla/5.0 (Linux; Android 10; CUBOT X30) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36',
    'Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)']) assert.ok(!preview.test(agent), agent);
const share = read('app/api/share/route.ts');
assert.match(share, /"Cache-Control": "public, s-maxage=86400/);
assert.match(share, /escape\(/);

// Shared links carry a title, summary and artwork.
for (const file of ['app/(main)/movie/[id]/page.tsx', 'app/(main)/series/[id]/layout.tsx', 'app/(main)/person/[id]/page.tsx']) {
    assert.match(read(file), /shareMetadata\(/, file);
}

// Pages a crawler reaches anyway ask not to be indexed, and static files skip the proxy.
assert.match(read('next.config.ts'), /key: "X-Robots-Tag", value: "noindex, nofollow"/);
assert.match(read('app/layout.tsx'), /robots: \{ index: false, follow: false \}/);
const matcher = new RegExp(`^${read('proxy.ts').match(/"(\/\(\(\?!.*?\)\.\*\))"/)[1]}$`);
for (const path of ['/robots.txt', '/favicon.ico', '/icon0.svg', '/icon1.png', '/apple-icon.png', '/manifest.json',
    '/web-app-manifest-192x192.png', '/logo/a.svg', '/flags/us.svg', '/images/a.webp', '/api/share']) assert.ok(!matcher.test(path), path);
for (const path of ['/', '/movie/tt1.json', '/movie/icon0.svg', '/settings']) assert.ok(matcher.test(path), path);

console.log('PASS: guests reach Home and Search, title taps open sign-in, previews get cached cards, noindex is set');
