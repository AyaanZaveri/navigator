import "server-only";
import { getInstalledAddons } from "@/app/actions/auth";
import { cinemetaTitleArtwork, publicArtworkUrl } from "@/lib/artwork";
import { releaseYear } from "@/lib/media/release-year";
import { outboundFetch } from "@/lib/server/outbound-fetch";
import type { MediaItem, StremioAddon, StremioCatalogResponse } from "@/types/stremio";

const ADDON_SEARCH_TIMEOUT_MS = 3_500;
const MAX_ITEMS_PER_CATALOG = 20;
const MAX_CATALOGS = 8;
const TYPES = new Set(["movie", "series"]);

/** Searchable movie/series catalogs. A catalog that also requires another extra
 * (for example a genre) cannot answer a plain text query, so skip it. */
export function searchableAddonCatalogs(addon: StremioAddon) {
    return addon.manifest.catalogs.filter(catalog => TYPES.has(catalog.type)
        && catalog.extra?.some(extra => extra.name === "search")
        && !catalog.extra.some(extra => extra.name !== "search" && extra.isRequired));
}

async function searchCatalog(addon: StremioAddon, type: "movie" | "series", id: string, query: string, signal?: AbortSignal) {
    const timeout = AbortSignal.timeout(ADDON_SEARCH_TIMEOUT_MS);
    try {
        const base = addon.transportUrl.replace(/\/manifest\.json$/, "");
        const response = await outboundFetch(`${base}/catalog/${type}/${encodeURIComponent(id)}/search=${encodeURIComponent(query)}.json`, {
            signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
        });
        if (!response.ok) return [];
        const data = await response.json() as StremioCatalogResponse;
        return (Array.isArray(data.metas) ? data.metas : []).slice(0, MAX_ITEMS_PER_CATALOG).flatMap((meta): MediaItem[] => {
            if (typeof meta?.id !== "string" || typeof meta.name !== "string" || !meta.name.trim()) return [];
            // Addons often host artwork on their own domains, which the app does not
            // load. Fall back to Metahub artwork for IMDb ids.
            return [{
                id: meta.id, imdbId: /^tt\d+$/.test(meta.id) ? meta.id : undefined, type, name: meta.name,
                poster: publicArtworkUrl(meta.poster) ?? cinemetaTitleArtwork(meta.id, "poster"),
                background: publicArtworkUrl(meta.background) ?? cinemetaTitleArtwork(meta.id, "backdrop"),
                logo: publicArtworkUrl(meta.logo) ?? cinemetaTitleArtwork(meta.id, "logo"), description: meta.description,
                releaseInfo: meta.releaseInfo, released: meta.released, year: releaseYear(undefined, meta.releaseInfo),
                imdbRating: meta.imdbRating,
            }];
        });
    } catch {
        return [];
    }
}

/** Search the user's installed Stremio addon catalogs. Never throws: guests,
 * slow addons and failing addons simply contribute no results. */
export async function searchAddonCatalogs(query: string, signal?: AbortSignal, type?: "movie" | "series"): Promise<MediaItem[]> {
    if (!query.trim()) return [];
    let addons: StremioAddon[];
    try { addons = await getInstalledAddons(); } catch { return []; }
    const jobs = addons.flatMap(addon => searchableAddonCatalogs(addon)
        .filter(catalog => !type || catalog.type === type)
        .map(catalog => searchCatalog(addon, catalog.type as "movie" | "series", catalog.id, query, signal)))
        .slice(0, MAX_CATALOGS);
    const seen = new Set<string>();
    return (await Promise.all(jobs)).flat().filter(item => {
        const key = `${item.type}:${item.id}`;
        if (seen.has(key)) return false;
        seen.add(key);
        return true;
    });
}

const titleKey = (item: { type: string; name: string; year?: number }) =>
    `${item.type}:${item.name.toLowerCase().replace(/[^\p{L}\p{N}]+/gu, "")}:${item.year ?? ""}`;

/** Addon matches lead (they answer the query as typed, including descriptions
 * such as "movie where they go in a black hole"). Provider duplicates drop. */
export function mergeAddonResults<T extends { type: string; name: string; year?: number; id: string }>(
    addonItems: MediaItem[], provider: T[],
): (MediaItem | T)[] {
    if (!addonItems.length) return provider;
    const keys = new Set(addonItems.map(titleKey));
    return [...addonItems, ...provider.filter(item => item.type === "person" || !keys.has(titleKey(item)))];
}
