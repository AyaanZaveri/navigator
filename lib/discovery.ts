import "server-only";
import { cache } from "react";
import { cinemetaCatalog, cinemetaSearch } from "@/lib/cinemeta";
import { getTMDBHomeRows, searchTMDBCatalog, searchTMDBMedia } from "@/lib/tmdb-discovery";
import { getTMDBToken } from "@/lib/tmdb-credentials";
import { getMetadataProvider } from "@/lib/server/metadata-provider";
import type { HomeCatalogResult, InitialHomeCatalog } from "@/lib/home-catalogs";
import type { SearchResultPage } from "@/lib/search-presentation";

type DiscoveryPartial = (_result: SearchResultPage & { provider: "Cinemeta" }) => void;

export const hasTMDBDiscovery = cache(async () =>
    await getMetadataProvider() !== "cinemeta" && Boolean(await getTMDBToken()));

export function cinemetaHomeRows(only?: ReadonlySet<string>, signal?: AbortSignal): InitialHomeCatalog[] {
    return (["movie", "series"] as const).flatMap(type => {
        const key = `cinemeta-${type}`;
        if (only && !only.has(key)) return [];
        const sectionName = type === "movie" ? "Popular movies" : "Popular TV shows";
        const result = cinemetaCatalog(type, undefined, signal).then((items): HomeCatalogResult => ({
            status: "ready", section: { key, sectionName, mediaItems: items.slice(0, 20) },
        })).catch((): HomeCatalogResult => ({ status: "error" }));
        return [{ key, sectionName, retry: { feed: key }, result }];
    });
}

export async function discoveryHomeFeed(feed: string, signal: AbortSignal) {
    const selected = new Set([feed]);
    if (feed.startsWith("cinemeta-")) return cinemetaHomeRows(selected, signal)[0];
    if (await hasTMDBDiscovery()) return getTMDBHomeRows(selected, signal).rows[0];
}

export async function searchDiscovery(query: string, signal?: AbortSignal, type?: "movie" | "series" | "person", page = 1, onPartial?: DiscoveryPartial) {
    if (await hasTMDBDiscovery()) {
        return { ...await searchTMDBCatalog(query, signal, type, page), provider: "TMDB" as const };
    }
    if (type === "person") return { results: [], page, totalPages: 0, totalResults: 0, provider: "Cinemeta" as const };
    return searchCinemetaTitles(query, signal, type, page, onPartial);
}

export async function searchDiscoveryTitles(query: string, signal?: AbortSignal, type?: "movie" | "series", page = 1) {
    if (await hasTMDBDiscovery()) {
        return { ...await searchTMDBMedia(query, signal, type, page), provider: "TMDB" as const };
    }
    return searchCinemetaTitles(query, signal, type, page);
}

async function searchCinemetaTitles(query: string, signal: AbortSignal | undefined, type: "movie" | "series" | undefined, page: number, onPartial?: DiscoveryPartial) {
    const trimmed = query.trim();
    const types: ("movie" | "series")[] = page !== 1 || !trimmed ? []
        : type ? [type] : ["movie", "series"];
    const format = (items: Awaited<ReturnType<typeof cinemetaCatalog>>) => ({
        results: items.map(item => ({ ...item, overview: item.description, source: "Cinemeta" as const })),
        page, totalPages: items.length ? 1 : 0, totalResults: items.length, provider: "Cinemeta" as const,
    });
    // When both catalogs are requested, publish whichever finishes first.
    // The final response still uses Cinemeta's balanced movie/series ranking.
    const work = types.map(async kind => {
        const items = await (signal ? cinemetaCatalog(kind, trimmed, signal) : cinemetaSearch(kind, trimmed));
        if (onPartial && types.length > 1) onPartial(format(items));
        return items;
    });
    const settled = await Promise.allSettled(work);
    signal?.throwIfAborted();
    const failure = settled.find(result => result.status === "rejected");
    if (failure && (!onPartial || settled.every(result => result.status === "rejected"))) throw failure.reason;
    const [primary = [], secondary = []] = settled.map(result => result.status === "fulfilled" ? result.value : []);
    // Cinemeta ranks each catalog independently. Keep the top match from
    // both catalogs in the shortlist so movie hits don't crowd out TV shows.
    const results = [];
    for (let index = 0; index < Math.max(primary.length, secondary.length); index++) {
        if (primary[index]) results.push(primary[index]);
        if (secondary[index]) results.push(secondary[index]);
    }
    return format(results);
}
