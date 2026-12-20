import { cookies } from "next/headers";
import type { SkipSegment } from "@/lib/media/skip-segments";
import { jellyfin } from "@/lib/server/jellyfin/api";
import { JELLYFIN_COOKIE, readJellyfinSession } from "@/lib/server/jellyfin/session";

const headers = { "Cache-Control": "private, no-store" };
const ticksPerSecond = 10_000_000;
type MediaSegment = { Type?: string; StartTicks?: number; EndTicks?: number };

/** Only return playable ranges. Never proxy a caller-supplied server or return raw Jellyfin metadata. */
export async function POST(request: Request) {
    const input = await request.json().catch(() => null);
    const { itemId, server, duration } = input ?? {};
    if (typeof itemId !== "string" || !/^[a-zA-Z0-9_-]{1,128}$/.test(itemId)
        || typeof server !== "string" || !Number.isFinite(duration) || duration <= 0) {
        return new Response(null, { status: 400, headers });
    }
    const session = await readJellyfinSession((await cookies()).get(JELLYFIN_COOKIE)?.value);
    if (!session || session.server !== server) return new Response(null, { status: 403, headers });
    try {
        const data = await jellyfin<{ Items?: MediaSegment[] }>(session, `/MediaSegments/${itemId}`, {
            signal: AbortSignal.any([request.signal, AbortSignal.timeout(4000)]),
        });
        const segments: SkipSegment[] = [];
        for (const item of Array.isArray(data?.Items) ? data.Items : []) {
            const kind = item?.Type === "Intro" ? "intro" : item?.Type === "Recap" ? "recap" : item?.Type === "Outro" ? "credits" : null;
            if (!kind || !Number.isSafeInteger(item.StartTicks) || !Number.isSafeInteger(item.EndTicks)) continue;
            const start = Math.max(0, item.StartTicks! / ticksPerSecond);
            const end = Math.min(duration, item.EndTicks! / ticksPerSecond);
            if (end <= start || end - start > duration / 2 || (kind === "credits" ? start < duration / 2 : start > duration / 2)) continue;
            segments.push({ kind, start, end, provider: "jellyfin" });
        }
        return Response.json(segments.sort((a, b) => a.start - b.start), { headers });
    } catch {
        // Older servers may have no media segment endpoint.
        return new Response(null, { status: 502, headers });
    }
}
