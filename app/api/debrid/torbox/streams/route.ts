import { cookies } from "next/headers";
import { readTorboxKey, TORBOX_COOKIE } from "@/lib/server/torbox/credentials";
import { cachedHashes, normalizeHash, sealPlayLink, type PlayRequest } from "@/lib/server/torbox/links";

const MAX_STREAMS = 400;

type Input = { hash?: unknown; fileIdx?: unknown; filename?: unknown; sources?: unknown };

function episodeOf(id: unknown) {
    const match = typeof id === "string" ? id.match(/:(\d{1,4}):(\d{1,5})$/) : null;
    return match ? { season: Number(match[1]), episode: Number(match[2]) } : {};
}

/** Marks which torrent results TorBox has cached and gives each cached one a
 * play link. Without a TorBox connection, it answers `connected: false`. */
export async function POST(request: Request) {
    const headers = { "Cache-Control": "no-store" };
    // JSON from another site needs a CORS preflight, which this route never allows.
    if (!request.headers.get("content-type")?.startsWith("application/json")) return new Response(null, { status: 415, headers });
    const token = await readTorboxKey((await cookies()).get(TORBOX_COOKIE)?.value);
    if (!token) return Response.json({ connected: false }, { headers });
    let body: { id?: unknown; streams?: unknown };
    try { body = await request.json(); } catch { return new Response(null, { status: 400, headers }); }
    if (!Array.isArray(body?.streams) || body.streams.length > MAX_STREAMS) return new Response(null, { status: 400, headers });
    const episode = episodeOf(body.id);
    const requests = (body.streams as Input[]).map((stream): PlayRequest | null => {
        const hash = normalizeHash(stream?.hash);
        if (!hash) return null;
        return {
            hash, ...episode,
            fileIdx: Number.isInteger(stream.fileIdx) && (stream.fileIdx as number) >= 0 ? stream.fileIdx as number : undefined,
            filename: typeof stream.filename === "string" && stream.filename.length <= 500 ? stream.filename : undefined,
            sources: Array.isArray(stream.sources) ? stream.sources.filter((item): item is string => typeof item === "string" && item.length <= 300).slice(0, 20) : undefined,
        };
    });
    let cached: Set<string>;
    try {
        cached = await cachedHashes(token, requests.flatMap(item => item ? [item.hash] : []));
    } catch (error) {
        console.error("TorBox cache check failed:", error instanceof Error ? error.message : error);
        return Response.json({ connected: true, error: "unavailable" }, { status: 502, headers });
    }
    const results = await Promise.all(requests.map(async item => item && cached.has(item.hash)
        ? { cached: true, url: `/api/debrid/torbox/play/${await sealPlayLink(token, item)}` }
        : { cached: false }));
    return Response.json({ connected: true, results }, { headers });
}
