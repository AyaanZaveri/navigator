import { searchDiscovery } from "@/lib/discovery";
import { jellyfinOnlySearchPage, jellyfinOnlySession } from "@/lib/server/jellyfin/library";
import { searchAddonCatalogs } from "@/lib/addon-search";
import { searchResponseStream } from "@/lib/search-response-stream";
import type { SearchInitialEvent, SearchMediaFilter } from "@/lib/search-presentation";

const filters: SearchMediaFilter[] = ["all", "movie", "series", "person"];

/** The initial pages for all filters and every installed add-on stream in
 * parallel, without making fast providers wait for slower sources. */
export async function GET(request: Request) {
    const query = new URL(request.url).searchParams.get("q")?.trim() ?? "";
    if (!query || query.length > 300) return Response.json({ error: "Invalid search request." }, { status: 400 });
    // Jellyfin-only accounts search their own library, so every result can play.
    const library = await jellyfinOnlySession();
    return searchResponseStream<SearchInitialEvent>(request, async (publish, signal) => {
        if (library) {
            const titles = jellyfinOnlySearchPage(library, query, undefined, 1, signal);
            await Promise.all(filters.map(async filter => {
                try {
                    const all = await titles;
                    const results = filter === "person" ? [] : filter === "all" ? all.results : all.results.filter(item => item.type === filter);
                    publish({ kind: "provider", filter, provider: all.provider,
                        page: { results, totalPages: results.length ? 1 : 0, totalResults: results.length } });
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
