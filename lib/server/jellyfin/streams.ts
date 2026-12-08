import "server-only";
import type { StremioStream } from "@/types/stremio";
import { jellyfin } from "./api";
import type { JellyfinSession } from "./session";

/** The stream source ID Navigator lists next to installed add-ons. */
export const JELLYFIN_SOURCE_ID = "jellyfin";

type ProviderIds = Record<string, string | undefined>;
type IndexItem = { Id?: string; Type?: string; ProviderIds?: ProviderIds };
type MediaStream = {
    Type?: string; Index?: number; Codec?: string; Profile?: string; Width?: number; Height?: number;
    VideoRangeType?: string; Channels?: number; Language?: string; DisplayTitle?: string; Title?: string;
    IsExternal?: boolean; IsTextSubtitleStream?: boolean; BitDepth?: number;
};
type MediaSource = { Id?: string; Name?: string; Path?: string; Container?: string; Size?: number; MediaStreams?: MediaStream[] };
type PlayableItem = {
    Id?: string; Name?: string; Type?: string; IndexNumber?: number; IndexNumberEnd?: number; ParentIndexNumber?: number;
    LocationType?: string; MediaSources?: MediaSource[];
};
type Index = {
    movie: Map<string, string>; series: Map<string, string>;
    /** Navigator's title IDs for each Jellyfin movie and show, IMDb first. */
    titles: Map<string, string[]>;
    /** IDs a lookup did not find. The index expires after a few minutes, so a new title shows up then. */
    missing: Set<string>;
};

const INDEX_TTL_MS = 5 * 60_000;
const MAX_INDEXES = 32;
const indexes = new Map<string, { expires: number; index: Promise<Index> }>();

/** `tt123`, `tt123:1:2`, `tmdb:123` and `tmdb:123:1:2`. Other catalogs have no Jellyfin match. */
export function parseMediaId(id: string): { key: string; season?: number; episode?: number } | null {
    const match = /^(tt\d{1,12}|tmdb:[1-9]\d{0,11})(?::(\d{1,4}):(\d{1,5}))?$/.exec(id);
    if (!match) return null;
    const key = match[1].startsWith("tt") ? `imdb:${match[1]}` : match[1];
    return match[2] === undefined ? { key } : { key, season: Number(match[2]), episode: Number(match[3]) };
}

function indexKeys(ids: ProviderIds | undefined): string[] {
    const keys: string[] = [];
    for (const [name, value] of Object.entries(ids ?? {})) {
        if (typeof value !== "string" || !value) continue;
        if (name.toLowerCase() === "imdb" && /^tt\d+$/.test(value)) keys.push(`imdb:${value}`);
        if (name.toLowerCase() === "tmdb" && /^\d+$/.test(value)) keys.push(`tmdb:${value}`);
    }
    return keys;
}

/** One request maps the user's movies and shows by IMDb and TMDB ID. It is reused for a few minutes. */
function libraryIndex(session: JellyfinSession, signal?: AbortSignal): Promise<Index> {
    const cacheKey = `${session.server}|${session.userId}`;
    const cached = indexes.get(cacheKey);
    if (cached && cached.expires > Date.now()) return cached.index;
    const index = jellyfin<{ Items?: IndexItem[] }>(session, "/Items", {
        signal,
        query: {
            userId: session.userId, recursive: true, includeItemTypes: "Movie,Series", fields: "ProviderIds",
            enableImages: false, enableUserData: false, enableTotalRecordCount: false,
        },
    }).then(result => {
        const built: Index = { movie: new Map(), series: new Map(), titles: new Map(), missing: new Set() };
        for (const item of result?.Items ?? []) {
            const target = item.Type === "Movie" ? built.movie : item.Type === "Series" ? built.series : null;
            if (!target || typeof item.Id !== "string") continue;
            const keys = indexKeys(item.ProviderIds);
            for (const key of keys) if (!target.has(key)) target.set(key, item.Id);
            if (keys.length) built.titles.set(item.Id, keys.map(titleIdOf));
        }
        return built;
    });
    indexes.delete(cacheKey);
    indexes.set(cacheKey, { expires: Date.now() + INDEX_TTL_MS, index });
    if (indexes.size > MAX_INDEXES) indexes.delete(indexes.keys().next().value!);
    // A failed read is not cached, so the next lookup tries again.
    index.catch(() => { if (indexes.get(cacheKey)?.index === index) indexes.delete(cacheKey); });
    return index;
}

type Kind = "movie" | "series";
const ITEM_TYPES: Record<Kind, string> = { movie: "Movie", series: "Series" };
/** An ID that no title has. A server that filters by provider ID returns nothing for it. */
const UNKNOWN_ID = "imdb.tt0000000000";
const providerFilters = new Map<string, { expires: number; works: Promise<boolean> }>();

function findByProviderId(session: JellyfinSession, kind: Kind, value: string, signal?: AbortSignal) {
    return jellyfin<{ Items?: IndexItem[] }>(session, "/Items", {
        signal,
        query: {
            userId: session.userId, recursive: true, includeItemTypes: ITEM_TYPES[kind], anyProviderIdEquals: value,
            fields: "ProviderIds", limit: 2, enableImages: false, enableUserData: false, enableTotalRecordCount: false,
        },
    }).then(result => result?.Items ?? []);
}

/** Older Jellyfin versions ignore `anyProviderIdEquals` and list other titles. Ask once in a while. */
function providerFilterWorks(session: JellyfinSession, signal?: AbortSignal): Promise<boolean> {
    const cacheKey = `${session.server}|${session.userId}`;
    const cached = providerFilters.get(cacheKey);
    if (cached && cached.expires > Date.now()) return cached.works;
    const works = findByProviderId(session, "movie", UNKNOWN_ID, signal).then(items => items.length === 0);
    providerFilters.delete(cacheKey);
    providerFilters.set(cacheKey, { expires: Date.now() + INDEX_TTL_MS, works });
    if (providerFilters.size > MAX_INDEXES) providerFilters.delete(providerFilters.keys().next().value!);
    works.catch(() => { if (providerFilters.get(cacheKey)?.works === works) providerFilters.delete(cacheKey); });
    return works;
}

/** Some servers, such as AIOMetadata, list only part of a large catalog. Ask for a missing title by its ID. */
async function lookupByProviderId(session: JellyfinSession, kind: Kind, key: string, signal?: AbortSignal): Promise<string | null> {
    const items = await findByProviderId(session, kind, key.replace(":", "."), signal);
    const id = items.length === 1 ? items[0].Id : undefined;
    if (typeof id !== "string") return null;
    // A server may know a show by its IMDb ID without listing that ID in ProviderIds.
    return indexKeys(items[0].ProviderIds).includes(key) || await providerFilterWorks(session, signal) ? id : null;
}

/** `imdb:tt1` becomes `tt1`. A TMDB key is already a Navigator ID. */
function titleIdOf(key: string) {
    return key.startsWith("imdb:") ? key.slice(5) : key;
}

/** Finds the Jellyfin movie or show for an index key. Without `lookup`, only the library index is used. */
export async function findItemId(session: JellyfinSession, kind: Kind, key: string, signal?: AbortSignal,
    { lookup = true } = {}): Promise<string | null> {
    const index = await libraryIndex(session, signal);
    const titles = index[kind];
    const known = titles.get(key);
    if (known) return known;
    if (!lookup || index.missing.has(`${kind}:${key}`)) return null;
    const found = await lookupByProviderId(session, kind, key, signal);
    // Later episodes of the same show skip the lookup. A title that isn't there is not asked for again soon.
    if (found) titles.set(key, found); else index.missing.add(`${kind}:${key}`);
    return found;
}

/** Navigator's title IDs for Jellyfin movies and shows in the library index. */
export async function jellyfinTitleIds(session: JellyfinSession, signal?: AbortSignal): Promise<Map<string, string[]>> {
    return (await libraryIndex(session, signal)).titles;
}

/** The index key for a Navigator title ID, such as `imdb:tt1` for `tt1`. */
export function titleKey(id: string): string | null {
    const parsed = parseMediaId(id);
    return parsed && parsed.season === undefined ? parsed.key : null;
}

export { indexKeys, titleIdOf };

/** Jellyfin clients get playable files from PlaybackInfo. Some servers list an episode's files only here. */
function playbackSources(session: JellyfinSession, itemId: string, signal?: AbortSignal): Promise<MediaSource[]> {
    return jellyfin<{ MediaSources?: MediaSource[] }>(session, `/Items/${encodeURIComponent(itemId)}/PlaybackInfo`, {
        signal, query: { userId: session.userId },
    }).then(result => result?.MediaSources ?? []);
}

async function findItem(session: JellyfinSession, type: string, id: string, signal?: AbortSignal): Promise<PlayableItem | null> {
    const parsed = parseMediaId(id);
    if (!parsed || (type !== "movie" && type !== "series")) return null;
    if (type === "movie" ? parsed.season !== undefined : parsed.season === undefined || parsed.episode === undefined) return null;
    const itemId = await findItemId(session, type, parsed.key, signal);
    if (!itemId) return null;
    if (type === "movie") {
        const [result, sources] = await Promise.all([
            jellyfin<{ Items?: PlayableItem[] }>(session, "/Items", {
                signal, query: { userId: session.userId, ids: itemId, enableImages: false, enableUserData: false },
            }),
            playbackSources(session, itemId, signal),
        ]);
        const item = result?.Items?.[0];
        return item ? { ...item, MediaSources: sources } : null;
    }
    const result = await jellyfin<{ Items?: PlayableItem[] }>(session, `/Shows/${encodeURIComponent(itemId)}/Episodes`, {
        signal, query: { userId: session.userId, season: parsed.season, enableImages: false, enableUserData: false },
    });
    const episode = parsed.episode!;
    // One file can hold several episodes, such as a double-length premiere.
    const item = (result?.Items ?? []).find(item => item.ParentIndexNumber === parsed.season && typeof item.IndexNumber === "number"
        && item.IndexNumber <= episode && episode <= (item.IndexNumberEnd ?? item.IndexNumber));
    if (typeof item?.Id !== "string" || item.LocationType === "Virtual") return null;
    return { ...item, MediaSources: await playbackSources(session, item.Id, signal) };
}

function resolution(video: MediaStream | undefined) {
    const width = video?.Width ?? 0, height = video?.Height ?? 0;
    if (height >= 1800 || width >= 3400) return "2160p";
    if (height >= 900 || width >= 1700) return "1080p";
    if (height >= 650 || width >= 1200) return "720p";
    if (height >= 540) return "576p";
    return height > 0 ? "480p" : undefined;
}

function dynamicRange(video: MediaStream | undefined) {
    const range = video?.VideoRangeType?.toUpperCase() ?? "";
    if (range.startsWith("DOVI")) return range.includes("HDR10") ? "DV HDR10" : "DV";
    if (range === "HDR10PLUS") return "HDR10+";
    if (range === "HDR10") return "HDR10";
    if (range === "HLG") return "HLG";
    return undefined;
}

const VIDEO_CODECS: Record<string, string> = { hevc: "HEVC", h265: "HEVC", h264: "H.264", avc: "H.264", av1: "AV1", vp9: "VP9", mpeg2video: "MPEG-2" };
const AUDIO_CODECS: Record<string, string> = { truehd: "TrueHD", eac3: "EAC3", ac3: "AC3", aac: "AAC", flac: "FLAC", opus: "Opus", mp3: "MP3", pcm_s16le: "PCM", pcm_s24le: "PCM" };

function audioLabel(audio: MediaStream | undefined) {
    if (!audio?.Codec) return undefined;
    const codec = audio.Codec.toLowerCase(), profile = audio.Profile ?? "";
    const name = codec === "dts" ? /x\b|dts:x/i.test(profile) ? "DTS:X" : /hd|ma/i.test(profile) ? "DTS-HD" : "DTS"
        : AUDIO_CODECS[codec] ?? codec.toUpperCase();
    const atmos = /atmos/i.test(profile) ? " Atmos" : "";
    const channels = audio.Channels === 8 ? " 7.1" : audio.Channels === 6 ? " 5.1" : audio.Channels === 2 ? " 2.0" : "";
    return `${name}${atmos}${channels}`;
}

/** A Stremio-style technical line, so stream cards and filters read Jellyfin files like add-on results. */
export function technicalLine(source: MediaSource): string {
    const streams = source.MediaStreams ?? [];
    const video = streams.find(stream => stream.Type === "Video");
    const audio = streams.find(stream => stream.Type === "Audio");
    const codec = video?.Codec ? VIDEO_CODECS[video.Codec.toLowerCase()] ?? video.Codec.toUpperCase() : undefined;
    const bitDepth = video?.BitDepth && video.BitDepth > 8 ? `${video.BitDepth}bit` : undefined;
    return [resolution(video), dynamicRange(video), codec, bitDepth, audioLabel(audio)].filter(Boolean).join(" ");
}

const WEB_CONTAINERS = new Set(["mp4", "m4v", "webm", "mov"]);

function basename(path: string | undefined) {
    if (!path) return undefined;
    // A server may point at a remote file by URL, with an encoded name.
    if (/^https?:\/\//i.test(path)) {
        try { path = decodeURIComponent(new URL(path).pathname); } catch { return undefined; }
    }
    return path.split(/[\\/]/).pop() || undefined;
}

export function toStreams(session: JellyfinSession, item: PlayableItem): StremioStream[] {
    if (typeof item.Id !== "string" || item.LocationType === "Virtual") return [];
    const sources = (item.MediaSources ?? []).filter(source => typeof source.Id === "string");
    return sources.map(source => {
        const token = encodeURIComponent(session.token);
        const itemId = encodeURIComponent(item.Id!), sourceId = encodeURIComponent(source.Id!);
        const container = source.Container?.split(",")[0]?.toLowerCase();
        const filename = basename(source.Path);
        const subtitles = (source.MediaStreams ?? [])
            .filter(stream => stream.Type === "Subtitle" && stream.IsExternal && stream.IsTextSubtitleStream && typeof stream.Index === "number")
            .map(stream => ({
                id: `jellyfin-${source.Id}-${stream.Index}`,
                url: `${session.server}/Videos/${itemId}/${sourceId}/Subtitles/${stream.Index}/Stream.vtt?ApiKey=${token}`,
                lang: stream.Language || "und",
                label: stream.DisplayTitle || stream.Title || undefined,
            }));
        return {
            name: session.serverName || "Jellyfin",
            title: [sources.length > 1 ? source.Name || item.Name : item.Name, filename].filter(Boolean).join("\n"),
            description: technicalLine(source) || undefined,
            // Direct play: the server sends the original file without converting it.
            url: `${session.server}/Videos/${itemId}/stream?static=true&mediaSourceId=${sourceId}&ApiKey=${token}`,
            behaviorHints: {
                bingeGroup: `jellyfin-${session.serverId}`,
                ...(filename ? { filename } : {}),
                ...(typeof source.Size === "number" && source.Size > 0 ? { videoSize: source.Size } : {}),
                ...(container && !WEB_CONTAINERS.has(container) ? { notWebReady: true } : {}),
            },
            ...(subtitles.length ? { subtitles } : {}),
        } satisfies StremioStream;
    });
}

/** Streams for a title in the user's Jellyfin library, or none when the library doesn't have it. */
export async function jellyfinStreams(session: JellyfinSession, type: string, id: string, signal?: AbortSignal): Promise<StremioStream[]> {
    const item = await findItem(session, type, id, signal);
    return item ? toStreams(session, item) : [];
}
