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
type Index = { movie: Map<string, string>; series: Map<string, string> };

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
        const built: Index = { movie: new Map(), series: new Map() };
        for (const item of result?.Items ?? []) {
            const target = item.Type === "Movie" ? built.movie : item.Type === "Series" ? built.series : null;
            if (!target || typeof item.Id !== "string") continue;
            for (const key of indexKeys(item.ProviderIds)) if (!target.has(key)) target.set(key, item.Id);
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

const PLAYABLE_FIELDS = "MediaSources,Path";

async function findItem(session: JellyfinSession, type: string, id: string, signal?: AbortSignal): Promise<PlayableItem | null> {
    const parsed = parseMediaId(id);
    if (!parsed || (type !== "movie" && type !== "series")) return null;
    const index = await libraryIndex(session, signal);
    if (type === "movie") {
        const itemId = parsed.season === undefined ? index.movie.get(parsed.key) : undefined;
        if (!itemId) return null;
        const result = await jellyfin<{ Items?: PlayableItem[] }>(session, "/Items", {
            signal, query: { userId: session.userId, ids: itemId, fields: PLAYABLE_FIELDS, enableImages: false },
        });
        return result?.Items?.[0] ?? null;
    }
    const seriesId = index.series.get(parsed.key);
    if (!seriesId || parsed.season === undefined || parsed.episode === undefined) return null;
    const result = await jellyfin<{ Items?: PlayableItem[] }>(session, `/Shows/${encodeURIComponent(seriesId)}/Episodes`, {
        signal, query: { userId: session.userId, season: parsed.season, fields: PLAYABLE_FIELDS, enableImages: false, enableUserData: false },
    });
    const episode = parsed.episode;
    // One file can hold several episodes, such as a double-length premiere.
    return (result?.Items ?? []).find(item => item.ParentIndexNumber === parsed.season && typeof item.IndexNumber === "number"
        && item.IndexNumber <= episode && episode <= (item.IndexNumberEnd ?? item.IndexNumber)) ?? null;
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
    return path?.split(/[\\/]/).pop() || undefined;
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
