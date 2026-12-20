export type SkipSegmentKind = "intro" | "recap" | "credits";
export type SkipTimingProvider = "theintrodb" | "introdb" | "skipdb";
/** The provider priority before the viewer changes it. SkipDB matches the release, so it leads. */
export const DEFAULT_SKIP_TIMING_ORDER: readonly SkipTimingProvider[] = ["skipdb", "theintrodb", "introdb"];

/** Known providers once each in the given order, then any missing ones in the default order. */
export function normalizeSkipTimingOrder(value: unknown): SkipTimingProvider[] {
    const listed = Array.isArray(value) ? value : [];
    return [...new Set([...listed, ...DEFAULT_SKIP_TIMING_ORDER])]
        .filter((provider): provider is SkipTimingProvider => DEFAULT_SKIP_TIMING_ORDER.includes(provider as SkipTimingProvider));
}

export interface SkipSegment {
    kind: SkipSegmentKind;
    start: number;
    end: number;
    provider: SkipTimingProvider | "jellyfin";
    confidence?: number;
    verification?: "unverified" | "corroborated";
}

export interface SkipLookup {
    id: string;
    type: "movie" | "series";
    season?: number;
    episode?: number;
    duration: number;
    /** Original stream before routing through a playback proxy. */
    streamUrl?: string;
}

type JsonRecord = Record<string, unknown>;
const MAX_UNVERIFIED_INTRO_SECONDS = 120;
const INTRO_AGREEMENT_TOLERANCE_SECONDS = 3;
const record = (value: unknown): JsonRecord => value && typeof value === "object" && !Array.isArray(value)
    ? value as JsonRecord : {};

export function formatSkipTime(seconds: number): string {
    if (!Number.isFinite(seconds)) return "unknown";
    const milliseconds = Math.round(Math.abs(seconds) * 1000);
    return `${seconds < 0 ? "-" : ""}${Math.floor(milliseconds / 60000)}:${String(Math.floor(milliseconds / 1000) % 60).padStart(2, "0")}.${String(milliseconds % 1000).padStart(3, "0")}`;
}

/** Keep provider confidence/match fields alongside human-readable timestamps. */
function providerTimings(value: unknown): unknown {
    if (Array.isArray(value)) return value.map(providerTimings);
    if (!value || typeof value !== "object") return value;
    return Object.fromEntries(Object.entries(value).map(([key, field]) => [key,
        key.endsWith("_ms") && typeof field === "number" ? formatSkipTime(field / 1000) : providerTimings(field),
    ]));
}

/** Opt in to labelled uncertain intro candidates; credits and recaps keep strict runtime checks. */
export function normalizeSkipSegments(data: unknown, provider: SkipTimingProvider, duration: number, includeUnverifiedIntros = false): SkipSegment[] {
    if (!Number.isFinite(duration) || duration <= 0) return [];
    const result: SkipSegment[] = [];
    const body = provider === "skipdb" ? record(record(data).segments) : record(data);
    // TheIntroDB can fall back to a popular release even when no runtime matches.
    const runtimeMismatch = provider === "theintrodb" && typeof body.group_duration_ms === "number" && body.group_duration_ms > 0
        && Math.abs(body.group_duration_ms - duration * 1000) > 15000;
    for (const kind of ["intro", "recap", "credits"] as const) {
        const value = body[kind === "credits" && provider !== "theintrodb" ? "outro" : kind];
        const candidates = Array.isArray(value) ? value : value ? [value] : [];
        for (const candidate of candidates) {
            const segment = record(candidate);
            let unverified = runtimeMismatch;
            const confidence = segment.confidence;
            if (confidence !== undefined && (typeof confidence !== "number" || !Number.isFinite(confidence)
                || confidence <= 0 || confidence > 1)) continue;
            if (provider === "skipdb") {
                // A runtime mismatch lowers trust in an intro, but must never
                // turn uncertain credits/recaps into skippable story ranges.
                const { match, confidence, offset_ms: offset } = segment;
                if (typeof confidence !== "number" || !Number.isFinite(confidence) || confidence < 0.5 || confidence > 1
                    || typeof offset !== "number" || !Number.isFinite(offset)) continue;
                if (match === "exact" || match === "shifted") {
                    // With adjust=none SkipDB labels an unshifted nearby
                    // release "exact" even when its offset exceeds two seconds.
                    if (segment.adjusted === true || Math.abs(offset) > 15000
                        || (match === "exact" && Math.abs(offset) > 2000 && segment.adjusted !== false)) continue;
                    unverified = confidence < 0.8;
                } else if (match === "out-of-range" || match === "agnostic") {
                    // Only use the original boundaries; do not invent a shift
                    // from a total runtime difference (which may be at the end).
                    if (segment.adjusted === true || (match === "agnostic" && offset !== 0)) continue;
                    unverified = true;
                } else continue;
            }
            const { start_ms: startMs, end_ms: endMs } = segment;
            // Missing fields and a declared absence (null/null) are not segments.
            if (startMs === undefined || endMs === undefined || (startMs === null && endMs === null)) continue;
            if ((startMs !== null && (typeof startMs !== "number" || !Number.isFinite(startMs)))
                || (endMs !== null && (typeof endMs !== "number" || !Number.isFinite(endMs)))) continue;
            const start = startMs === null ? 0 : (startMs as number) / 1000;
            const end = endMs === null ? duration : (endMs as number) / 1000;
            // Never silently clamp a timestamp from a different/longer release.
            if (start < 0 || end > duration || end <= start) continue;
            // Last-resort manual skips are limited to concrete, short opening
            // ranges. Null/open boundaries and season estimates are not usable.
            if (unverified && (!includeUnverifiedIntros || kind !== "intro" || startMs === null || endMs === null
                || end - start > MAX_UNVERIFIED_INTRO_SECONDS || end > duration / 2)) continue;
            // A provider can return 0/null for credits, marking the entire story
            // as skippable, or put credits halfway through an episode.
            if (kind === "credits" && (start < duration / 2 || end - start > duration / 2)) continue;
            result.push({ kind, start, end, provider, ...(typeof confidence === "number" ? { confidence } : {}),
                ...(unverified ? { verification: "unverified" as const } : {}) });
        }
    }
    return result.sort((a, b) => a.start - b.start);
}

/** Match the direct-play URLs from jellyfin/streams.ts. The item is the actual
 * episode or movie, not the catalog title or the selected file version. */
async function jellyfinTimings(streamUrl: string, duration: number, signal: AbortSignal, fetcher: typeof fetch): Promise<SkipSegment[]> {
    try {
        const url = new URL(streamUrl);
        const match = /\/Videos\/([a-zA-Z0-9_-]{1,128})\/stream$/.exec(url.pathname);
        if (!match || url.searchParams.get("static") !== "true" || !url.searchParams.get("mediaSourceId")
            || !url.searchParams.get("ApiKey")) return [];
        // Compare the base path with the signed-in server. Never forward the stream query or token.
        const server = url.origin + url.pathname.slice(0, match.index);
        const response = await fetcher("/api/skip-segments/jellyfin", {
            method: "POST", credentials: "same-origin", headers: { "Content-Type": "application/json" },
            signal: AbortSignal.any([signal, AbortSignal.timeout(5000)]),
            body: JSON.stringify({ server, itemId: match[1], duration }),
        });
        const segments = response.ok ? await response.json() : null;
        return Array.isArray(segments) ? segments : [];
    } catch { return []; }
}

export function creditsReachEnd(segment: SkipSegment, duration: number): boolean {
    return segment.kind === "credits" && duration - segment.end <= 5;
}

/** Prefer matched/corroborated timings; uncertain intros are a labelled last resort, per kind. */
export async function fetchSkipSegments(
    lookup: SkipLookup,
    signal: AbortSignal,
    resolveIMDb: (_id: string, _type: "movie" | "series") => Promise<string | null>,
    fetcher: typeof fetch = fetch,
    onUpdate?: (_segments: SkipSegment[]) => void,
    order: readonly SkipTimingProvider[] = DEFAULT_SKIP_TIMING_ORDER,
    disabled: readonly SkipTimingProvider[] = [],
): Promise<SkipSegment[]> {
    const { type, season, episode, duration } = lookup;
    if (signal.aborted || !Number.isFinite(duration) || duration <= 0) return [];
    const server = lookup.streamUrl ? await jellyfinTimings(lookup.streamUrl, duration, signal, fetcher) : [];
    if (signal.aborted) return [];
    const ranked = normalizeSkipTimingOrder(order).filter(provider => !disabled.includes(provider));
    const supplied = new Set(server.map(segment => segment.kind));
    if (!ranked.length || (supplied.has("intro") && supplied.has("recap") && supplied.has("credits"))) return server;
    if (type === "series" && (!Number.isInteger(season) || season! < 0 || !Number.isInteger(episode) || episode! < 1)) return server;
    let id: string;
    try { id = decodeURIComponent(lookup.id); } catch { return server; }
    const imdb = /^(tt\d+)(?::|$)/.exec(id)?.[1];
    const tmdb = /^tmdb:(\d+)(?::\d+:\d+)?$/.exec(id)?.[1];
    if (!imdb && !tmdb) return server;
    if (server.length) onUpdate?.(server);
    const numbers: Record<string, string> = type === "series" ? { season: String(season), episode: String(episode) } : {};
    const read = async (url: string): Promise<unknown> => {
        try {
            const response = await fetcher(url, {
                signal: AbortSignal.any([signal, AbortSignal.timeout(5000)]),
                credentials: "omit",
            });
            return response.ok ? await response.json() : null;
        } catch { return null; }
    };
    const primaryParams = new URLSearchParams({
        ...(imdb ? { imdb_id: imdb } : { tmdb_id: tmdb! }),
        ...numbers,
        duration_ms: String(Math.round(duration * 1000)),
        details: "true",
        merge_unknown: "false",
    });
    const data = new Map<SkipTimingProvider, unknown>();
    const merge = () => {
        const merged = [...server];
        // A mislabeled online range must not overwrite a different Jellyfin kind either.
        const candidates = ranked.flatMap(provider => normalizeSkipSegments(data.get(provider), provider, duration, true))
            .filter(segment => !supplied.has(segment.kind) && !server.some(item =>
                Math.min(item.end, segment.end) - Math.max(item.start, segment.start) > 2));
        const checked = candidates.map(segment => segment.verification === "unverified" && candidates.some(other =>
            other.provider !== segment.provider && other.kind === "intro"
            && Math.abs(other.start - segment.start) <= INTRO_AGREEMENT_TOLERANCE_SECONDS
            && Math.abs(other.end - segment.end) <= INTRO_AGREEMENT_TOLERANCE_SECONDS)
            ? { ...segment, verification: "corroborated" as const } : segment);
        // Three trust tiers; within each, the viewer's provider order decides.
        // Only TheIntroDB averages submissions, so only its low confidence is weak consensus.
        const weak = (segment: SkipSegment) => segment.provider === "theintrodb"
            && segment.confidence !== undefined && segment.confidence < 0.5;
        const tier = (test: (_segment: SkipSegment) => boolean) =>
            ranked.map(provider => checked.filter(segment => segment.provider === provider && test(segment)));
        const groups = [
            ...tier(segment => segment.verification !== "unverified" && !weak(segment)),
            ...tier(segment => segment.verification !== "unverified" && weak(segment)),
            ...tier(segment => segment.verification === "unverified"),
        ];
        for (const group of groups) {
            merged.push(...group.filter(segment => !merged.some(item => item.kind === segment.kind)));
        }
        return merged.sort((a, b) => a.start - b.start);
    };
    const settle = async (provider: SkipTimingProvider, request: Promise<unknown>) => {
        data.set(provider, await request);
        // A slow/unavailable fallback must not delay a fast provider's skip button.
        if (!signal.aborted) {
            const selected = merge();
            console.log("[Navigator skips] Provider result", {
                id, season, episode, provider, duration: formatSkipTime(duration),
                received: providerTimings(data.get(provider)),
                accepted: normalizeSkipSegments(data.get(provider), provider, duration, true).map(segment => ({
                    ...segment, start: formatSkipTime(segment.start), end: formatSkipTime(segment.end),
                })),
                selected: selected.map(segment => ({
                    ...segment, start: formatSkipTime(segment.start), end: formatSkipTime(segment.end),
                })),
            });
            onUpdate?.(selected);
        }
    };
    const primary = ranked.includes("theintrodb") && settle("theintrodb", read(`https://api.theintrodb.org/v4/media?${primaryParams}`));
    const fallbackId = (async () => {
        if (!ranked.includes("introdb") && !ranked.includes("skipdb")) return null;
        try {
            const id = imdb || await resolveIMDb(`tmdb:${tmdb}`, type);
            return !signal.aborted && id && /^tt\d+$/.test(id) ? id : null;
        } catch { return null; }
    })();
    const fallback = ranked.includes("introdb") && settle("introdb", (async () => {
        const id = await fallbackId;
        if (!id) return null;
        const params = new URLSearchParams({ imdb_id: id, ...numbers });
        if (type === "movie") params.set("is_movie", "true");
        // IntroDB only allows its own website origin in CORS responses.
        return read(`/api/skip-segments/introdb?${params}`);
    })());
    const skipdb = ranked.includes("skipdb") && settle("skipdb", (async () => {
        const id = await fallbackId;
        if (!id) return null;
        // A longer/shorter file may differ only in its closing credits. Ask for
        // original boundaries and match metadata, never a runtime-based shift.
        const params = new URLSearchParams({ imdb_id: id, ...numbers, duration: String(duration), adjust: "none" });
        const result = await read(`https://api.skipdb.tv/api/segments?${params}`);
        const body = record(result);
        if (body.imdb_id !== id || (type === "series" && (body.season !== season || body.episode !== episode))) return null;
        return result;
    })());
    await Promise.all([primary, fallback, skipdb]);
    return signal.aborted ? [] : merge();
}

export function activeSkipSegment(segments: SkipSegment[], time: number, skipped: SkipSegment[] = [], introLeadSeconds = 0): SkipSegment | undefined {
    const eligible = segments.filter(segment => !skipped.some(previous => previous.kind === segment.kind
        && previous.start < segment.end && segment.start < previous.end));
    // A currently playing recap/other segment takes priority over an upcoming intro.
    return eligible.find(segment => time >= segment.start && time < segment.end)
        ?? eligible.find(segment => segment.kind === "intro" && time >= Math.max(0, segment.start - introLeadSeconds) && time < segment.start);
}
