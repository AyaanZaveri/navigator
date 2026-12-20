import { searchDiscovery } from "@/lib/discovery";
import { jellyfinOnlySession, searchJellyfinLibrary } from "@/lib/server/jellyfin/library";
import { searchAddonCatalogs } from "@/lib/addon-search";
import { searchResponseStream } from "@/lib/search-response-stream";
import type { SearchCatalogSection } from "@/types/stremio";

type SuggestionEvent = { sections: SearchCatalogSection[] } | { error: string };

/** Provider and add-on catalog responses arrive independently. */
export async function GET(request: Request) {
    const query = new URL(request.url).searchParams.get("q")?.trim() ?? "";
    if (!query || query.length > 300) return new Response(null, { status: 400 });
    // Jellyfin-only accounts search their own library, so every suggestion can play.
    const library = await jellyfinOnlySession();
    return searchResponseStream<SuggestionEvent>(request, async (publish, signal) => {
        if (library) {
            try {
                const items = await searchJellyfinLibrary(library, query, undefined, signal);
                if (items.length) publish({ sections: [{ key: "jellyfin", title: library.serverName || "Jellyfin", catalogId: "jellyfin", catalogType: "multi", items }] });
            } catch {
                publish({ error: "Couldn’t search your Jellyfin library." });
            }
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
