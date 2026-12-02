import { searchDiscovery } from "@/lib/discovery";
import { searchAddonCatalogs } from "@/lib/addon-search";
import { searchResponseStream } from "@/lib/search-response-stream";
import type { SearchCatalogSection } from "@/types/stremio";

type SuggestionEvent = { sections: SearchCatalogSection[] } | { error: string };

/** Provider and add-on catalog responses arrive independently. */
export async function GET(request: Request) {
    const query = new URL(request.url).searchParams.get("q")?.trim() ?? "";
    if (!query || query.length > 300) return new Response(null, { status: 400 });
    return searchResponseStream<SuggestionEvent>(request, async (publish, signal) => {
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
