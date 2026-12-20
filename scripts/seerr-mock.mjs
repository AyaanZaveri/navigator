#!/usr/bin/env node
// a tiny stand-in for a seerr (jellyseerr, overseerr) server, shaped after seerr-api.yml, for testing
// the request flow without a real instance. run it, then connect http://localhost:5055 in settings
// (the dev server and the desktop app allow localhost):
//   node scripts/seerr-mock.mjs [port]
// accounts: user "demo" / password "demo" (may request, needs approval)
//           API key "mock-api-key" (admin, requests are approved right away)
import { createServer } from "node:http";
import { randomUUID } from "node:crypto";

const port = Number(process.argv[2] || process.env.PORT || 5055);
const MEDIA = { UNKNOWN: 1, PENDING: 2, PROCESSING: 3, PARTIAL: 4, AVAILABLE: 5 };
const REQUEST = { PENDING: 1, APPROVED: 2, DECLINED: 3 };
const users = {
    1: { id: 1, displayName: "Admin", permissions: 2 },
    2: { id: 2, displayName: "Demo", jellyfinUsername: "demo", permissions: 32 },
};
const sessions = new Map();
let nextRequest = 1;

// seeded titles: a movie on the server, a declined movie, a show with some seasons on the server
const media = new Map([
    ["movie:550", { status: MEDIA.AVAILABLE, requests: [], seasons: [] }],
    ["movie:603", { status: MEDIA.UNKNOWN, requests: [{ status: REQUEST.DECLINED, is4k: false }], seasons: [] }],
    ["tv:1399", { status: MEDIA.PARTIAL, requests: [{ status: REQUEST.PENDING, is4k: false, seasons: [{ seasonNumber: 3 }] }],
        seasons: [{ seasonNumber: 1, status: MEDIA.AVAILABLE }, { seasonNumber: 2, status: MEDIA.AVAILABLE }, { seasonNumber: 3, status: MEDIA.PENDING }] }],
]);
for (const item of media.values()) for (const request of item.requests) request.id = nextRequest++;

const seasonCounts = { 1399: [10, 10, 10, 10, 10, 10, 7, 6], 95396: [9, 10], 136315: [8, 10, 10, 10] };
const seasonsOf = id => (seasonCounts[id] ?? [8, 8, 8]).map((episodeCount, index) => ({
    id: Number(id) * 100 + index + 1, seasonNumber: index + 1, name: `Season ${index + 1}`, episodeCount,
}));
// seerr lists specials as season 0 too; navigator must leave them out
const tvSeasons = id => [{ id: Number(id) * 100, seasonNumber: 0, name: "Specials", episodeCount: 3 }, ...seasonsOf(id)];

function send(res, status, body, headers = {}) {
    res.writeHead(status, { "Content-Type": "application/json", ...headers });
    res.end(body === undefined ? "" : JSON.stringify(body));
}

function userOf(req) {
    if (req.headers["x-api-key"] === "mock-api-key") return users[1];
    const sid = /(?:^|;\s*)connect\.sid=([^;]+)/.exec(req.headers.cookie || "")?.[1];
    return sid && sessions.has(sid) ? users[sessions.get(sid)] : null;
}

async function body(req) {
    let text = "";
    for await (const chunk of req) text += chunk;
    try { return text ? JSON.parse(text) : {}; } catch { return {}; }
}

function signIn(res, userId) {
    const sid = `s%3A${randomUUID()}`;
    sessions.set(sid, userId);
    send(res, 200, users[userId], { "Set-Cookie": `connect.sid=${sid}; Path=/; HttpOnly; SameSite=Lax; Max-Age=2592000` });
}

createServer(async (req, res) => {
    const url = new URL(req.url, `http://${req.headers.host}`);
    const path = url.pathname.replace(/^\/api\/v1/, "");
    console.log(req.method, url.pathname);
    if (!url.pathname.startsWith("/api/v1/")) return send(res, 200, { app: "seerr-mock" });
    if (req.method === "GET" && path === "/status") return send(res, 200, { version: "2.7.3", commitTag: "mock" });
    if (req.method === "POST" && path === "/auth/jellyfin") {
        const { username, password } = await body(req);
        return username === "demo" && password === "demo" ? signIn(res, 2) : send(res, 401, { message: "Unauthorized" });
    }
    if (req.method === "POST" && path === "/auth/local") {
        const { email, password } = await body(req);
        return email === "demo@example.com" && password === "demo" ? signIn(res, 2) : send(res, 403, { message: "Access denied." });
    }
    const user = userOf(req);
    // seerr answers 403 for a missing or expired session
    if (!user) return send(res, 403, { message: "You do not have permission to access this endpoint." });
    if (req.method === "GET" && path === "/auth/me") return send(res, 200, user);
    if (req.method === "POST" && path === "/auth/logout") return send(res, 200, { status: "ok" });
    const title = /^\/(movie|tv)\/(\d+)$/.exec(path);
    if (req.method === "GET" && title) {
        const [, type, id] = title;
        const info = media.get(`${type}:${id}`);
        const mediaInfo = info && { id: Number(id), tmdbId: Number(id), status: info.status, requests: info.requests, seasons: info.seasons };
        return send(res, 200, type === "movie" ? { id: Number(id), mediaInfo } : { id: Number(id), seasons: tvSeasons(id), mediaInfo });
    }
    if (req.method === "POST" && path === "/request") {
        const { mediaType, mediaId, seasons } = await body(req);
        if (!["movie", "tv"].includes(mediaType) || !Number.isInteger(mediaId)) return send(res, 400, { message: "Invalid request" });
        if (mediaType === "tv" && (!Array.isArray(seasons) || !seasons.length)) return send(res, 202, { message: "No seasons available to request" });
        const key = `${mediaType}:${mediaId}`;
        const info = media.get(key) ?? { status: MEDIA.UNKNOWN, requests: [], seasons: [] };
        const open = info.requests.filter(request => request.status === REQUEST.PENDING || request.status === REQUEST.APPROVED);
        if (mediaType === "movie" && open.length) return send(res, 409, { message: "Request for this media already exists." });
        const approved = (user.permissions & 2) === 2;
        const request = {
            id: nextRequest++, status: approved ? REQUEST.APPROVED : REQUEST.PENDING, is4k: false,
            requestedBy: user, ...(mediaType === "tv" ? { seasons: seasons.map(seasonNumber => ({ seasonNumber })) } : {}),
        };
        info.requests.unshift(request);
        const seasonStatus = approved ? MEDIA.PROCESSING : MEDIA.PENDING;
        if (mediaType === "tv") for (const seasonNumber of seasons) {
            const existing = info.seasons.find(item => item.seasonNumber === seasonNumber);
            if (existing) existing.status = seasonStatus; else info.seasons.push({ seasonNumber, status: seasonStatus });
        }
        if (info.status !== MEDIA.PARTIAL && info.status !== MEDIA.AVAILABLE) info.status = seasonStatus;
        media.set(key, info);
        return send(res, 201, { ...request, media: { tmdbId: mediaId, status: info.status } });
    }
    send(res, 404, { message: "Not found" });
}).listen(port, () => console.log(`seerr mock on http://localhost:${port}`));
