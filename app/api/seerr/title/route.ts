import { getSeerrTitleStatus } from "@/app/actions/seerr";

/** The title's request state, as a GET so a card can ask ahead of a click. Server actions run one at a
 * time in the browser, so asking through one would hold up the click it is meant to speed up. */
export async function GET(request: Request) {
    const params = new URL(request.url).searchParams;
    const id = params.get("id") ?? "", type = params.get("type"), tmdbId = params.get("tmdbId");
    if ((type !== "movie" && type !== "series") || !/^[\w:-]{1,128}$/.test(id) || (tmdbId !== null && !/^[1-9]\d{0,9}$/.test(tmdbId))) {
        return new Response(null, { status: 400 });
    }
    return Response.json(await getSeerrTitleStatus({ type, id, tmdbId: tmdbId ? Number(tmdbId) : undefined }),
        { headers: { "Cache-Control": "no-store" } });
}
