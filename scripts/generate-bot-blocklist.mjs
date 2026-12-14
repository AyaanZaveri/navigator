#!/usr/bin/env node
// Builds the crawler block list in lib/blocked-bots.json and the matching
// deny routes in vercel.json. Run it again to pick up new bots:
//   node scripts/generate-bot-blocklist.mjs
//
// Sources:
//   https://github.com/ai-robots-txt/ai.robots.txt (AI crawlers and agents)
//   https://github.com/monperrus/crawler-user-agents (search, SEO, ad, scanner,
//   archive, monitoring and other crawlers)
//   https://github.com/microlink-io/top-user-agents (real browsers, used only to
//   reject patterns that would block people)
import { readFile, writeFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const SOURCES = {
    ai: "https://raw.githubusercontent.com/ai-robots-txt/ai.robots.txt/main/robots.json",
    crawlers: "https://raw.githubusercontent.com/monperrus/crawler-user-agents/master/crawler-user-agents.json",
    browsers: "https://cdn.jsdelivr.net/npm/top-user-agents/src/index.json",
};

// words that only crawlers put in a user agent. this one pattern catches most
// of the 2,000+ known bots, including ones no list has seen yet.
const GENERIC = [
    "bot\\b", "bot[/_;:-]", "crawl", "spider", "scrap(?:e|er|ing|y)", "slurp", "archiver",
    "indexer", "fetcher", "headless", "phantomjs", "puppeteer", "playwright", "selenium",
    "webdriver", "lighthouse", "pagespeed", "ptst/",
];

// never blocked. link previews fetch one page when someone shares a link, and
// vercel's own fetchers draw the dashboard thumbnails. cubot is a phone brand
// whose browser user agent contains "bot".
const ALLOW = [
    "facebookexternalhit", "facebot", "twitterbot", "discordbot", "slackbot", "slack-imgproxy",
    "telegrambot", "whatsapp", "linkedinbot", "redditbot", "skypeuripreview", "iframely",
    "embedly", "mastodon/", "bluesky cardyb", "vercel", "cubot",
];

// http libraries and media players are not crawlers here: external players
// (mpv, vlc, infuse, exoplayer and okhttp) open playback links on this server.
const SKIPPED_TAGS = new Set(["social-preview", "http-library"]);

// names from ai.robots.txt that are ordinary words or app names. matched
// loosely they would block people (vs code's webview says "Code/1.95").
const AMBIGUOUS_AI_NAMES = new Set([
    "code", "codex", "cursor", "dot", "muse", "operator", "instinct", "trae", "lcc", "yak",
    "spider", "openai", "nbot", "terra cotta", "terracotta", "anomura", "hunyuan", "devin",
]);

// above this size vercel may reject or slow a header regex, so the list is
// split across several deny routes.
const CHUNK_CHARS = 900;

const escape = (text) => text.replace(/[.*+?^${}()|[\]\\/]/g, "\\$&");

function unsafeRegex(source) {
    // pcre (vercel) and javascript (proxy) must read the pattern the same way.
    return /\(\?<?[=!]|\(\?<\w|\\[pPkK]|\(\?[a-z]/.test(source);
}

async function json(url) {
    const response = await fetch(url, { headers: { "user-agent": "navigator-bot-blocklist" } });
    if (!response.ok) throw new Error(`${url}: HTTP ${response.status}`);
    return response.json();
}

const [aiList, crawlerList, browsers] = await Promise.all([json(SOURCES.ai), json(SOURCES.crawlers), json(SOURCES.browsers)]);

const generic = new RegExp(GENERIC.join("|"), "i");
const allow = new RegExp(ALLOW.map(escape).join("|"), "i");
const isPerson = (pattern) => browsers.some((ua) => pattern.test(ua));
if (isPerson(generic)) throw new Error("The generic bot pattern matches a real browser.");

const patterns = new Set();
const rejected = [];
const covered = (sample) => generic.test(sample) || allow.test(sample);

for (const entry of crawlerList) {
    if ((entry.tags ?? []).some((tag) => SKIPPED_TAGS.has(tag))) continue;
    const instances = entry.instances ?? [];
    if (instances.length && instances.every(covered)) continue;
    const source = entry.pattern.trim();
    let regex;
    try { regex = new RegExp(source, "i"); } catch { rejected.push(source); continue; }
    if (unsafeRegex(source) || regex.test("") || isPerson(regex)) { rejected.push(source); continue; }
    if (instances.some((ua) => allow.test(ua))) continue;
    patterns.add(source);
}

for (const name of Object.keys(aiList)) {
    const key = name.trim().toLowerCase();
    if (!key || key.startsWith("_") || AMBIGUOUS_AI_NAMES.has(key) || covered(name)) continue;
    const source = `\\b${escape(name.trim())}\\b`;
    if (isPerson(new RegExp(source, "i"))) { rejected.push(source); continue; }
    patterns.add(source);
}

// case-insensitive duplicates add size without catching anything new.
const unique = [...new Map([...patterns].map((p) => [p.toLowerCase(), p])).values()].sort((a, b) => a.localeCompare(b));
const chunks = [GENERIC.join("|")];
let current = [];
for (const pattern of unique) {
    if (current.length && [...current, pattern].join("|").length > CHUNK_CHARS) {
        chunks.push(current.join("|"));
        current = [];
    }
    current.push(pattern);
}
if (current.length) chunks.push(current.join("|"));

const list = {
    $comment: "Generated by scripts/generate-bot-blocklist.mjs. Do not edit by hand.",
    sources: Object.values(SOURCES),
    allow: ALLOW.map(escape).join("|"),
    block: chunks,
};
await writeFile(join(root, "lib/blocked-bots.json"), JSON.stringify(list, null, 2) + "\n");

// each chunk becomes one deny route. the firewall drops the request before any
// function runs, so blocked crawlers cost no cpu. robots.txt stays readable so
// crawlers that obey it learn to stop asking.
const vercelPath = join(root, "vercel.json");
const vercel = JSON.parse(await readFile(vercelPath, "utf8"));
const isBotRoute = (route) => route.mitigate && route.has?.some((has) => has.type === "header" && has.key === "user-agent");
// vercel does not say whether "re" must match the whole header, so the
// pattern matches the whole header either way.
const wholeHeader = (pattern) => `(?i)^.*(?:${pattern}).*$`;
const botRoutes = chunks.map((chunk) => ({
    src: "^/(?!robots\\.txt$).*$",
    has: [{ type: "header", key: "user-agent", value: { re: wholeHeader(chunk) } }],
    missing: [{ type: "header", key: "user-agent", value: { re: wholeHeader(list.allow) } }],
    mitigate: { action: "deny" },
}));
vercel.routes = [...botRoutes, ...(vercel.routes ?? []).filter((route) => !isBotRoute(route))];
await writeFile(vercelPath, JSON.stringify(vercel, null, 2) + "\n");

console.log(`${unique.length} named patterns + generic words in ${chunks.length} deny routes.`);
if (rejected.length) console.log(`Skipped ${rejected.length} patterns that were invalid, unsafe or matched a browser.`);
