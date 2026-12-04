import type { StremioStream } from "@/types/stremio";

type Result = { cached?: unknown; url?: unknown };

/** Skip the check for a minute after the server says TorBox isn't connected. */
let disconnectedUntil = 0;

/** Call after connecting or disconnecting TorBox. */
export function resetTorboxStreams() {
    disconnectedUntil = 0;
}

const TORRENT_TAG = /\[\s*(?:torrent|p2p)\s*🧲?️?\s*\]\s*/giu;

/** Comet and similar add-ons mark raw torrents with 🧲. A cached result plays
 * through TorBox, so it gets TorBox's ⚡ mark, as in Nuvio. */
export function torboxCachedName(name = "") {
    const base = name.replace(TORRENT_TAG, "").replace(/🧲️?\s*/gu, "").trim();
    return base ? `[TB⚡] ${base}` : "[TB⚡]";
}

/** Gives torrent results that TorBox has cached a playable link, and marks
 * the rest. Without a TorBox connection, the streams are returned unchanged. */
export async function withTorboxLinks(streams: StremioStream[], id: string, signal: AbortSignal, fetchFn: typeof fetch = fetch): Promise<StremioStream[]> {
    if (typeof window === "undefined" || Date.now() < disconnectedUntil) return streams;
    const torrents = streams.flatMap((stream, index) => stream.infoHash && !stream.url && !stream.externalUrl ? [index] : []);
    if (!torrents.length) return streams;
    let data: { connected?: unknown; results?: unknown } | null = null;
    try {
        const response = await fetchFn("/api/debrid/torbox/streams", {
            method: "POST", headers: { "Content-Type": "application/json" }, credentials: "same-origin", cache: "no-store",
            signal: AbortSignal.any([signal, AbortSignal.timeout(15_000)]),
            body: JSON.stringify({
                id, streams: torrents.map(index => ({
                    hash: streams[index].infoHash, fileIdx: streams[index].fileIdx,
                    filename: streams[index].behaviorHints?.filename, sources: streams[index].sources,
                })),
            }),
        });
        if (response.ok) data = await response.json();
    } catch {
        signal.throwIfAborted();
    }
    // A failed check leaves the torrents as they were. The add-on's own results still show.
    if (!data) return streams;
    if (data.connected !== true) { disconnectedUntil = Date.now() + 60_000; return streams; }
    const results = Array.isArray(data.results) ? data.results as Result[] : [];
    const next = streams.slice();
    torrents.forEach((index, position) => {
        const result = results[position];
        const stream = streams[index];
        next[index] = result?.cached === true && typeof result.url === "string" && result.url.startsWith("/api/debrid/torbox/play/")
            ? { ...stream, url: new URL(result.url, window.location.origin).href, name: torboxCachedName(stream.name), torbox: "cached" }
            : { ...stream, torbox: "uncached" };
    });
    return next;
}
