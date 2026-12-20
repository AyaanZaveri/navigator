import { getAuthData } from "@/lib/server/auth";
import { loadLibraryPage, LibraryNotFound } from "@/lib/server/library-page";
import { JellyfinLibraryNotFound, loadJellyfinLibraryPage } from "@/lib/server/jellyfin/library";
import { parseLibraryQuery } from "@/lib/library-page";

export async function GET(request: Request) {
    const params = new URL(request.url).searchParams;
    const addon = params.get("addon");
    // A Jellyfin library ID, from the Libraries page.
    const jellyfin = params.get("jellyfin");
    if ((!addon && !jellyfin) || (addon?.length ?? 0) > 4000 || (jellyfin?.length ?? 0) > 200
        || (params.get("q")?.length ?? 0) > 300) return new Response(null, { status: 400 });
    let session;
    try { session = await getAuthData(); } catch { return new Response(null, { status: 401 }); }
    try {
        if (jellyfin) {
            if (!session.jellyfin) return new Response(null, { status: 404, headers: { "Cache-Control": "no-store" } });
            const { library: _library, ...page } = await loadJellyfinLibraryPage(session.jellyfin, jellyfin, parseLibraryQuery(params));
            request.signal.throwIfAborted();
            return Response.json(page, { headers: { "Cache-Control": "private, no-store" } });
        }
        const data = await loadLibraryPage(addon!, parseLibraryQuery(params));
        request.signal.throwIfAborted();
        return Response.json(data, { headers: { "Cache-Control": "private, no-store" } });
    } catch (error) {
        const missing = error instanceof LibraryNotFound || error instanceof JellyfinLibraryNotFound;
        return new Response(null, { status: missing ? 404 : 503, headers: { "Cache-Control": "no-store" } });
    }
}
