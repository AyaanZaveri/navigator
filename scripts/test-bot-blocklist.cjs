// Checks the crawler block list: real browsers, media players and link
// previews pass; known crawlers are blocked; vercel.json matches the list.
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");

const root = path.join(__dirname, "..");
const list = JSON.parse(fs.readFileSync(path.join(root, "lib/blocked-bots.json"), "utf8"));
const vercel = JSON.parse(fs.readFileSync(path.join(root, "vercel.json"), "utf8"));
const blocked = new RegExp(list.block.join("|"), "i");
const allowed = new RegExp(list.allow, "i");
const isBlockedBot = (ua) => !!ua && blocked.test(ua) && !allowed.test(ua);

const people = [
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36",
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0",
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:146.0) Gecko/20100101 Firefox/146.0",
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.1 Safari/605.1.15",
    "Mozilla/5.0 (iPhone; CPU iPhone OS 26_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.1 Mobile/15E148 Safari/604.1",
    "Mozilla/5.0 (iPad; CPU OS 26_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.1 Mobile/15E148 Safari/604.1",
    "Mozilla/5.0 (iPhone; CPU iPhone OS 26_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/143.0.0.0 Mobile/15E148 Safari/604.1",
    "Mozilla/5.0 (iPhone; CPU iPhone OS 26_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) FxiOS/146.0 Mobile/15E148 Safari/605.1.15",
    "Mozilla/5.0 (Linux; Android 16; Pixel 10 Pro XL) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Mobile Safari/537.36",
    "Mozilla/5.0 (Linux; Android 14; SAMSUNG SM-S928B) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/28.0 Chrome/130.0.0.0 Mobile Safari/537.36",
    "Mozilla/5.0 (Linux; Android 13; CUBOT KINGKONG 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Mobile Safari/537.36",
    "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/143.0.0.0 Mobile Safari/537.36",
    "Mozilla/5.0 (Linux; Android 14; 23127PN0CG Build/UKQ1.230804.001) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Mobile Safari/537.36 XiaoMi/MiuiBrowser/18.0",
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 OPR/120.0.0.0",
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 YaBrowser/25.10.0.0 Safari/537.36",
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Navigator/1.0.0 Chrome/142.0.0.0 Electron/39.0.0 Safari/537.36",
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36",
];
// external players and update checks call this server directly.
const clients = [
    "mpv 0.40.0", "VLC/3.0.21 LibVLC/3.0.21", "Infuse/8.2", "Lavf/61.7.100", "ExoPlayerLib/2.19.1",
    "AppleCoreMedia/1.0.0.23B85 (iPhone; U; CPU OS 26_1 like Mac OS X; en_us)", "okhttp/4.12.0",
    "Navigator/1.0 Sparkle/2.8.0", "curl/8.7.1",
];
const previews = [
    "facebookexternalhit/1.1 (+http://www.facebook.com/externalhit_uatext.php)",
    "facebookexternalhit/1.1 Facebot Twitterbot/1.0", "Twitterbot/1.0",
    "Mozilla/5.0 (compatible; Discordbot/2.0; +https://discordapp.com)",
    "Slackbot-LinkExpanding 1.0 (+https://api.slack.com/robots)", "TelegramBot (like TwitterBot)",
    "WhatsApp/2.23.20.0", "LinkedInBot/1.0 (compatible; Mozilla/5.0; Apache-HttpClient +http://www.linkedin.com)",
    "Mozilla/5.0 (compatible; vercel-screenshot/1.0)",
];
const bots = [
    "meta-webindexer/1.1 (+https://developers.facebook.com/docs/sharing/webmasters/crawler)",
    "meta-externalagent/1.1 (+https://developers.facebook.com/docs/sharing/webmasters/crawler)",
    "Mozilla/5.0 AppleWebKit/537.36 (KHTML, like Gecko; compatible; GPTBot/1.2; +https://openai.com/gptbot)",
    "Mozilla/5.0 AppleWebKit/537.36 (KHTML, like Gecko); compatible; ChatGPT-User/1.0; +https://openai.com/bot",
    "Mozilla/5.0 AppleWebKit/537.36 (KHTML, like Gecko; compatible; ClaudeBot/1.0; +claudebot@anthropic.com)",
    "Mozilla/5.0 AppleWebKit/537.36 (KHTML, like Gecko; compatible; Claude-User/1.0; +Claude-User@anthropic.com)",
    "Mozilla/5.0 AppleWebKit/537.36 (KHTML, like Gecko; compatible; PerplexityBot/1.0; +https://perplexity.ai/perplexitybot)",
    "Mozilla/5.0 AppleWebKit/537.36 (KHTML, like Gecko; compatible; Perplexity-User/1.0; +https://perplexity.ai/perplexity-user)",
    "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)",
    "Mozilla/5.0 (Linux; Android 6.0.1; Nexus 5X Build/MMB29P) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Mobile Safari/537.36 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)",
    "Mozilla/5.0 AppleWebKit/537.36 (KHTML, like Gecko; compatible; bingbot/2.0; +http://www.bing.com/bingbot.htm) Chrome/116.0.1938.76 Safari/537.36",
    "Mozilla/5.0 (Linux; Android 5.0) AppleWebKit/537.36 (KHTML, like Gecko) Mobile Safari/537.36 (compatible; Bytespider; spider-feedback@bytedance.com)",
    "Mozilla/5.0 (compatible; AhrefsBot/7.0; +http://ahrefs.com/robot/)",
    "Mozilla/5.0 (compatible; SemrushBot/7~bl; +http://www.semrush.com/bot.html)",
    "CCBot/2.0 (https://commoncrawl.org/faq/)",
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15 (Applebot/0.1; +http://www.apple.com/go/applebot)",
    "Mozilla/5.0 (compatible; YandexBot/3.0; +http://yandex.com/bots)",
    "Mozilla/5.0 (compatible; Baiduspider/2.0; +http://www.baidu.com/search/spider.html)",
    "DuckDuckBot/1.1; (+http://duckduckgo.com/duckduckbot.html)",
    "Mozilla/5.0 (compatible;PetalBot;+https://webmaster.petalsearch.com/site/petalbot)",
    "Mozilla/5.0 AppleWebKit/537.36 (KHTML, like Gecko; compatible; Amazonbot/0.1; +https://developer.amazon.com/support/amazonbot) Chrome/119.0.6045.214 Safari/537.36",
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) HeadlessChrome/143.0.0.0 Safari/537.36",
    "Mozilla/5.0 (compatible; MJ12bot/v1.4.8; http://mj12bot.com/)",
    "Mozilla/5.0 (compatible; DataForSeoBot/1.0; +https://dataforseo.com/dataforseo-bot)",
    "Mozilla/5.0 (compatible; ImagesiftBot; +imagesift.com)",
    "Mozilla/5.0 (compatible; Diffbot/0.1; +http://www.diffbot.com)",
    "Mozilla/5.0 (compatible; Kangaroo Bot/1.0; +https://kangaroollm.com.au/bot)",
];

for (const ua of [...people, ...clients, ...previews]) assert.equal(isBlockedBot(ua), false, `wrongly blocked: ${ua}`);
for (const ua of bots) assert.equal(isBlockedBot(ua), true, `not blocked: ${ua}`);
assert.equal(isBlockedBot(""), false);
assert.equal(isBlockedBot(undefined), false);

// vercel.json must deny every chunk of the list at the edge, for every path but robots.txt.
const botRoutes = vercel.routes.filter((route) => route.mitigate);
assert.deepEqual(botRoutes.map((route) => route.has[0].value.re), list.block.map((chunk) => `(?i)^.*(?:${chunk}).*$`));
for (const ua of [...people, ...clients, ...previews]) {
    const edge = (re) => new RegExp(re.replace(/^\(\?i\)/, ""), "i");
    assert.equal(botRoutes.some((route) => edge(route.has[0].value.re).test(ua) && !edge(route.missing[0].value.re).test(ua)), false, `edge blocks ${ua}`);
}
for (const ua of bots) {
    const edge = (re) => new RegExp(re.replace(/^\(\?i\)/, ""), "i");
    assert.ok(botRoutes.some((route) => edge(route.has[0].value.re).test(ua) && !edge(route.missing[0].value.re).test(ua)), `edge misses ${ua}`);
}
for (const route of botRoutes) {
    assert.equal(route.mitigate.action, "deny");
    assert.equal(route.has[0].key, "user-agent");
    assert.equal(route.missing[0].value.re, `(?i)^.*(?:${list.allow}).*$`);
    // the edge rule itself, read as a regex, must agree with the proxy check.
    const edge = (re) => new RegExp(re.replace(/^\(\?i\)/, ""), "i");
    for (const ua of bots) if (edge(route.has[0].value.re).test(ua)) assert.equal(edge(route.missing[0].value.re).test(ua), false, ua);
    const src = new RegExp(route.src, "i");
    assert.ok(src.test("/") && src.test("/movie/tmdb:1") && src.test("/api/series/episodes") && src.test("/_next/data"));
    assert.equal(src.test("/robots.txt"), false);
    assert.ok(route.has[0].value.re.length < 1024, "keep each header regex short");
}
assert.equal(vercel.routes.indexOf(botRoutes[0]), 0, "bot routes run before any other route");

const proxy = fs.readFileSync(path.join(root, "proxy.ts"), "utf8");
assert.match(proxy, /isBlockedBot\(request\.headers\.get\("user-agent"\)\)/);
assert.match(proxy, /\(\?!api\|_next\|_vercel\|robots\.txt[|)]/);
assert.match(fs.readFileSync(path.join(root, "public/robots.txt"), "utf8"), /User-agent: \*\nDisallow: \/\n/);

console.log(`bot blocklist ok (${list.block.length} deny routes)`);
