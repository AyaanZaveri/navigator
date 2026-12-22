import { searchDiscovery } from "@/lib/discovery";
import { jellyfinOnlySearchPage, jellyfinOnlySession } from "@/lib/server/jellyfin/library";
import { currentSeerrSession } from "@/lib/server/seerr/session";
import { searchSeerrTitles } from "@/lib/server/seerr/titles";
import { appendAddonSearchItems } from "@/lib/search-item-identity";
import { searchAddonCatalogs } from "@/lib/addon-search";
import { searchResponseStream } from "@/lib/search-response-stream";
import type { SearchInitialEvent, SearchMediaFilter } from "@/lib/search-presentation";

/** One page of Seerr's search. Each title costs one more call for its IMDb ID. */
const SEERR_RESULTS = 20;
const filters: SearchMediaFilter[] = ["all", "movie", "series", "person"];

/** The initial pages for all filters and every installed add-on stream in
 * parallel, without making fast providers wait for slower sources. */
export async function GET(request: Request) {
    const query = new URL(request.url).searchParams.get("q")?.trim() ?? "";
    if (!query || query.length > 300) return Response.json({ error: "Invalid search request." }, { status: 400 });
    // Jellyfin-only accounts search their own library first. With Seerr connected, the titles
    // their server doesn't have follow, so they can be requested.
    const library = await jellyfinOnlySession();
    return searchResponseStream<SearchInitialEvent>(request, async (publish, signal) => {
        if (library) {
            const titles = jellyfinOnlySearchPage(library, query, undefined, 1, signal);
            const seerr = await currentSeerrSession();
            // seerr is an extra here: when it is slow or down, the library's results still stand
            const missing = seerr ? searchSeerrTitles(seerr, query, SEERR_RESULTS, signal).catch(() => []) : null;
            await Promise.all(filters.map(async filter => {
                try {
                    const all = await titles;
                    const send = (items: typeof all.results, partial?: true) => {
                        const results = filter === "person" ? [] : filter === "all" ? items : items.filter(item => item.type === filter);
                        publish({ kind: "provider", filter, provider: all.provider, ...(partial && { partial }),
                            page: { results, totalPages: results.length ? 1 : 0, totalResults: results.length } });
                    };
                    if (missing) send(all.results, true);
                    send(missing ? appendAddonSearchItems(all.results, await missing) : all.results);
                } catch {
                    publish({ kind: "error", filter, message: "Couldn’t search your Jellyfin library." });
                }
            }));
            return;
        }
        await Promise.all([
            ...filters.map(async filter => {
                try {
                    const page = await searchDiscovery(query, signal, filter === "all" ? undefined : filter, 1, partial => {
                        publish({ kind: "provider", filter, page: partial, partial: true, provider: partial.provider });
                    });
                    publish({ kind: "provider", filter, page, provider: page.provider });
                } catch (error) {
                    publish({ kind: "error", filter, message: error instanceof Error ? error.message : "Search is unavailable." });
                }
            }),
            searchAddonCatalogs(query, signal, undefined, items => {
                if (items.length) publish({ kind: "addon", items });
            }).catch(() => []),
        ]);
    });
}
