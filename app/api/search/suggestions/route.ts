import { searchDiscovery } from "@/lib/discovery";
import { jellyfinOnlySession, searchJellyfinLibrary } from "@/lib/server/jellyfin/library";
import { currentSeerrSession } from "@/lib/server/seerr/session";
import { searchSeerrTitles } from "@/lib/server/seerr/titles";
import { sameSearchTitle } from "@/lib/search-item-identity";
import { searchAddonCatalogs } from "@/lib/addon-search";
import { searchResponseStream } from "@/lib/search-response-stream";
import type { MediaItem, SearchCatalogSection } from "@/types/stremio";

type SuggestionEvent = { sections: SearchCatalogSection[] } | { error: string };

/** Provider and add-on catalog responses arrive independently. */
export async function GET(request: Request) {
    const query = new URL(request.url).searchParams.get("q")?.trim() ?? "";
    if (!query || query.length > 300) return new Response(null, { status: 400 });
    // Jellyfin-only accounts search their own library, then Seerr when it is connected.
    const library = await jellyfinOnlySession();
    return searchResponseStream<SuggestionEvent>(request, async (publish, signal) => {
        if (library) {
            const seerr = await currentSeerrSession();
            const missing = seerr ? searchSeerrTitles(seerr, query, 6, signal).catch(() => []) : null;
            let owned: MediaItem[] = [];
            try {
                const items = await searchJellyfinLibrary(library, query, undefined, signal);
                owned = items;
                if (items.length) publish({ sections: [{ key: "jellyfin", title: library.serverName || "Jellyfin", catalogId: "jellyfin", catalogType: "multi", items }] });
            } catch {
                publish({ error: "Couldn’t search your Jellyfin library." });
            }
            // titles the server doesn't have, which open with a Request button
            const items = (await missing ?? []).filter(item => !owned.some(other => sameSearchTitle(item, other)));
            if (items.length) publish({ sections: [{ key: "seerr", title: "Seerr", catalogId: "seerr", catalogType: "multi", items }] });
            return;
        }
        let failure: string | undefined;
        let received = false;
        const emit = (key: string, title: string, items: SearchCatalogSection["items"]) => {
            if (!items.length) return;
            received = true;
            publish({ sections: [{ key, title, catalogId: key, catalogType: "multi", items }] });
        };
        await Promise.all([
            searchDiscovery(query, signal, undefined, 1, partial => {
                emit("cinemeta-partial", partial.provider, partial.results);
            }).then(result => emit(result.provider.toLowerCase(), result.provider, result.results))
                .catch(error => { failure = error instanceof Error ? error.message : "Search is unavailable."; }),
            searchAddonCatalogs(query, signal, undefined, items => emit("addons", "Add-ons", items))
                .catch(() => []),
        ]);
        if (!received && failure) publish({ error: failure });
    });
}
