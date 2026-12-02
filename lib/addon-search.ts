import "server-only";
import { getInstalledAddons } from "@/app/actions/auth";
import { cinemetaTitleArtwork, publicArtworkUrl } from "@/lib/artwork";
import { normalizeAddonTitles, readAddonMetadataPreference, type AddonMetadataPreference } from "@/lib/server/addon-metadata";
import { releaseYear } from "@/lib/media/release-year";
import { outboundFetch } from "@/lib/server/outbound-fetch";
import type { MediaItem, StremioAddon, StremioCatalogResponse } from "@/types/stremio";

const ADDON_SEARCH_TIMEOUT_MS = 3_500;
const ADDON_METADATA_TIMEOUT_MS = 5_000;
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

async function searchCatalog(addon: StremioAddon, type: "movie" | "series", id: string, query: string, preference: AddonMetadataPreference, signal?: AbortSignal, onItem?: (_item: MediaItem) => void) {
    const timeout = AbortSignal.timeout(ADDON_SEARCH_TIMEOUT_MS);
    const deadline = signal ? AbortSignal.any([signal, timeout]) : timeout;
    const ready: MediaItem[] = [];
    let items: MediaItem[] = [];
    try {
        const base = addon.transportUrl.replace(/\/manifest\.json$/, "");
        const response = await outboundFetch(`${base}/catalog/${type}/${encodeURIComponent(id)}/search=${encodeURIComponent(query)}.json`, {
            signal: deadline,
        });
        if (!response.ok) return [];
        const data = await response.json() as StremioCatalogResponse;
        items = (Array.isArray(data.metas) ? data.metas : []).slice(0, MAX_ITEMS_PER_CATALOG).flatMap((meta): MediaItem[] => {
            if (typeof meta?.id !== "string" || typeof meta.name !== "string" || !meta.name.trim()) return [];
            return [{
                id: meta.id, imdbId: /^tt\d+$/.test(meta.id) ? meta.id : undefined, type, name: meta.name,
                poster: publicArtworkUrl(meta.poster),
                background: publicArtworkUrl(meta.background),
                logo: publicArtworkUrl(meta.logo), description: meta.description,
                releaseInfo: meta.releaseInfo, released: meta.released, year: releaseYear(undefined, meta.releaseInfo),
                imdbRating: meta.imdbRating,
            }];
        });
        // Give metadata its own bounded deadline; a catalog that answers near
        // its request timeout must still get a chance to publish its matches.
        const metadataTimeout = AbortSignal.timeout(ADDON_METADATA_TIMEOUT_MS);
        const metadataSignal = signal ? AbortSignal.any([signal, metadataTimeout]) : metadataTimeout;
        const normalizing = normalizeAddonTitles(items, preference, metadataSignal, item => {
            ready.push(item);
            onItem?.(item);
        });
        // Some shared artwork cache fills intentionally outlive callers.
        // Stop waiting at the deadline without cancelling those shared fills.
        await new Promise<void>((resolve, reject) => {
            const abort = () => reject(metadataSignal.reason);
            const done = () => metadataSignal.removeEventListener("abort", abort);
            metadataSignal.addEventListener("abort", abort, { once: true });
            normalizing.then(() => { done(); resolve(); }, error => { done(); reject(error); });
            if (metadataSignal.aborted) { done(); abort(); }
        });
        return ready;
    } catch {
        if (signal?.aborted) return ready;
        // Keep title matches when a canonical metadata lookup stalls. Known
        // IMDb titles still get clean provider artwork instead of add-on badges.
        const published = new Set(ready.map(item => item.id));
        for (const item of items) {
            if (published.has(item.id)) continue;
            const fallback = !preference.preferAddonMetadata && /^tt\d+$/.test(item.id) ? {
                ...item, poster: cinemetaTitleArtwork(item.id, "poster"),
                background: cinemetaTitleArtwork(item.id, "backdrop"), logo: cinemetaTitleArtwork(item.id, "logo"),
            } : item;
            ready.push(fallback);
            onItem?.(fallback);
        }
        return ready;
    }
}

/** Search the user's installed Stremio addon catalogs. Never throws: guests,
 * slow addons and failing addons simply contribute no results. */
export async function searchAddonCatalogs(query: string, signal?: AbortSignal, type?: "movie" | "series", onItems?: (_items: MediaItem[]) => void): Promise<MediaItem[]> {
    if (!query.trim()) return [];
    let addons: StremioAddon[];
    try { addons = await getInstalledAddons(); } catch { return []; }
    if (!addons.length || signal?.aborted) return [];
    const preference = await readAddonMetadataPreference().catch(() => null);
    if (!preference) return [];
    const seen = new Set<string>();
    const results: MediaItem[] = [];
    const jobs = addons.flatMap(addon => searchableAddonCatalogs(addon)
        .filter(catalog => !type || catalog.type === type)
        .map(catalog => ({ addon, catalog }))).slice(0, MAX_CATALOGS)
        .map(({ addon, catalog }) => searchCatalog(addon, catalog.type as "movie" | "series", catalog.id, query, preference, signal, item => {
            if (signal?.aborted) return;
            const key = `${item.type}:${item.id}`;
            if (seen.has(key)) return;
            seen.add(key);
            results.push(item);
            onItems?.([item]);
        }));
    await Promise.all(jobs);
    return results;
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
