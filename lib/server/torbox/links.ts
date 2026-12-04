import "server-only";
import { createHash } from "node:crypto";
import { selectTorrentFile, type FileHints } from "@/lib/torbox-file-selection";
import { addCachedTorrent, torboxCachedHashes, torrentDownloadLink, torrentFiles, TorboxError } from "./api";
import { openTorbox, sealTorbox, validTorboxKey } from "./credentials";

const PLAY_AUDIENCE = "navigator-torbox-play";
/** Play links outlive a viewing session but not a stolen copy for long. */
const PLAY_SECONDS = 12 * 60 * 60;
const CACHE_CHECK_MS = 10 * 60_000;
/** TorBox download links last several hours. Reuse one for half an hour. */
const LINK_MS = 30 * 60_000;
const MAX_ENTRIES = 2_000;

export type PlayRequest = FileHints & { hash: string; sources?: string[] };

const HASH = /^[a-f\d]{40}$/;

export function normalizeHash(value: unknown): string | null {
    if (typeof value !== "string") return null;
    const hash = value.trim().toLowerCase();
    return HASH.test(hash) ? hash : null;
}

function keyId(token: string) {
    return createHash("sha256").update(token).digest("hex").slice(0, 32);
}

function prune<T extends { expires: number }>(map: Map<string, T>) {
    const now = Date.now();
    for (const [key, value] of map) if (value.expires <= now) map.delete(key);
    while (map.size > MAX_ENTRIES) map.delete(map.keys().next().value!);
}

const cacheChecks = new Map<string, { expires: number; cached: boolean }>();

/** Which hashes TorBox has cached. Recent answers are reused, so scrolling and
 * reopening the streams list does not spend TorBox's rate limit. */
export async function cachedHashes(token: string, hashes: string[]): Promise<Set<string>> {
    const account = keyId(token);
    const now = Date.now();
    const result = new Set<string>();
    const unknown: string[] = [];
    for (const hash of new Set(hashes)) {
        const known = cacheChecks.get(`${account}:${hash}`);
        if (known && known.expires > now) { if (known.cached) result.add(hash); }
        else unknown.push(hash);
    }
    if (unknown.length) {
        const cached = await torboxCachedHashes(token, unknown);
        for (const hash of unknown) {
            cacheChecks.set(`${account}:${hash}`, { expires: now + CACHE_CHECK_MS, cached: cached.has(hash) });
            if (cached.has(hash)) result.add(hash);
        }
        prune(cacheChecks);
    }
    return result;
}

/** A play link carries the encrypted key and file hints, so a player can open
 * it without Navigator's cookies. Nobody can read the key from it. */
export function sealPlayLink(token: string, request: PlayRequest) {
    return sealTorbox(PLAY_AUDIENCE, {
        k: token, h: request.hash,
        ...(request.filename ? { f: request.filename.slice(0, 300) } : {}),
        ...(request.fileIdx !== undefined ? { i: request.fileIdx } : {}),
        ...(request.season !== undefined ? { s: request.season } : {}),
        ...(request.episode !== undefined ? { e: request.episode } : {}),
        ...(request.sources?.length ? { t: request.sources.slice(0, 20) } : {}),
    }, PLAY_SECONDS);
}

export async function openPlayLink(value: string): Promise<{ token: string; request: PlayRequest } | null> {
    const payload = await openTorbox(PLAY_AUDIENCE, value, 8192);
    const hash = normalizeHash(payload?.h);
    if (!payload || !hash || !validTorboxKey(payload.k)) return null;
    const integer = (value: unknown) => Number.isInteger(value) && (value as number) >= 0 ? value as number : undefined;
    return {
        token: payload.k,
        request: {
            hash,
            filename: typeof payload.f === "string" ? payload.f : undefined,
            fileIdx: integer(payload.i), season: integer(payload.s), episode: integer(payload.e),
            sources: Array.isArray(payload.t) ? payload.t.filter((item): item is string => typeof item === "string") : undefined,
        },
    };
}

function magnet(request: PlayRequest) {
    const trackers = (request.sources ?? []).map(source => source.replace(/^tracker:/, ""))
        .filter(tracker => /^(udp|https?|wss?):\/\//i.test(tracker));
    return `magnet:?xt=urn:btih:${request.hash}${trackers.map(tracker => `&tr=${encodeURIComponent(tracker)}`).join("")}`;
}

export type TorboxPlayFailure = "not-cached" | "no-file" | "rejected" | "unavailable";

export class TorboxPlayError extends Error {
    readonly reason: TorboxPlayFailure;
    constructor(reason: TorboxPlayFailure) {
        super(reason);
        this.name = "TorboxPlayError";
        this.reason = reason;
    }
}

const links = new Map<string, { expires: number; url: Promise<string> }>();

/** Adds the cached torrent to TorBox, picks the file and returns its link.
 * Players often open a link several times, so one result is shared. */
export function resolvePlayLink(token: string, request: PlayRequest): Promise<string> {
    const key = [keyId(token), request.hash, request.filename ?? "", request.fileIdx ?? "", request.season ?? "", request.episode ?? ""].join(":");
    const known = links.get(key);
    if (known && known.expires > Date.now()) return known.url;
    const url = (async () => {
        let torrentId: number;
        try { torrentId = await addCachedTorrent(token, magnet(request)); }
        catch (error) {
            if (error instanceof TorboxError && [401, 403].includes(error.status)) throw new TorboxPlayError("rejected");
            if (error instanceof TorboxError && (error.status === 409 || /cache/i.test(error.detail))) throw new TorboxPlayError("not-cached");
            throw new TorboxPlayError("unavailable");
        }
        const file = selectTorrentFile(await torrentFiles(token, torrentId), request);
        if (!file || !Number.isInteger(file.id)) throw new TorboxPlayError("no-file");
        return torrentDownloadLink(token, torrentId, file.id!);
    })();
    links.set(key, { expires: Date.now() + LINK_MS, url });
    url.catch(() => { if (links.get(key)?.url === url) links.delete(key); });
    prune(links);
    return url;
}
