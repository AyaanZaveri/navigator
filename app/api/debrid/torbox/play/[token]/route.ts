import { openPlayLink, resolvePlayLink, TorboxPlayError } from "@/lib/server/torbox/links";

const MESSAGES = {
    "not-cached": ["TorBox no longer has this file cached. Choose another stream.", 409],
    "no-file": ["TorBox couldn’t find the video in this torrent. Choose another stream.", 404],
    rejected: ["TorBox no longer accepts this connection. Connect TorBox again in Settings.", 403],
    unavailable: ["Couldn’t reach TorBox. Try again in a moment.", 502],
} as const;

/** Players open this link without Navigator's cookies. The encrypted token
 * carries everything needed to ask TorBox for the file's download link. */
async function play(params: Promise<{ token: string }>) {
    const headers = { "Cache-Control": "no-store", "Referrer-Policy": "no-referrer" };
    const link = await openPlayLink((await params).token);
    if (!link) return new Response("This play link expired. Open the streams list again.", { status: 410, headers });
    try {
        const url = await resolvePlayLink(link.token, link.request);
        return new Response(null, { status: 302, headers: { ...headers, Location: url } });
    } catch (error) {
        const reason = error instanceof TorboxPlayError ? error.reason : "unavailable";
        if (reason === "unavailable") console.error("TorBox play link failed:", error instanceof Error ? error.message : error);
        const [message, status] = MESSAGES[reason];
        return new Response(message, { status, headers });
    }
}

export function GET(_request: Request, { params }: { params: Promise<{ token: string }> }) {
    return play(params);
}

export function HEAD(_request: Request, { params }: { params: Promise<{ token: string }> }) {
    return play(params);
}
