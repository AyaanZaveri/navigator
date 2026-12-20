import { cinemetaTitleArtwork } from "@/lib/artwork";
import type { MediaItem } from "@/types/stremio";

// Jellyfin-only mode: a person signed in to Jellyfin alone sees their own
// libraries instead of the public catalogs. These helpers follow the Swift
// app's LibraryBrowse.swift, so both apps offer the same libraries.

/** The kind of video a library holds, from its Jellyfin collection type. */
export type JellyfinLibraryKind = "movies" | "tvshows" | "mixed";

/** One library the person can browse: a Jellyfin user view, or a merged chip. */
export interface JellyfinLibrary {
    id: string;
    name: string;
    kind: JellyfinLibraryKind;
}

/** The "Movies" chip, which lists every movie on the server. */
export const ALL_MOVIES_ID = "all-movies";
/** The "TV shows" chip, which lists every show on the server. */
export const ALL_SHOWS_ID = "all-shows";

export type JellyfinView = { Id?: unknown; Name?: unknown; CollectionType?: unknown };

/** The kind for a `/UserViews` collection type, or null for a library the
 * app does not show (music, books, photos, Live TV, playlists, box sets). */
export function libraryKind(collectionType: unknown): JellyfinLibraryKind | null {
    const value = typeof collectionType === "string" ? collectionType.trim().toLowerCase() : "";
    if (value === "movies") return "movies";
    if (value === "tvshows") return "tvshows";
    // A mixed library reports no collection type, or "mixed" on newer servers.
    // "folders" is the plain folder library.
    return ["", "mixed", "unknown", "folders"].includes(value) ? "mixed" : null;
}

/** The movie, show and mixed libraries with an ID and a name, in the server's order. */
export function browsableLibraries(views: readonly JellyfinView[]): JellyfinLibrary[] {
    const seen = new Set<string>();
    return views.flatMap(view => {
        const id = typeof view.Id === "string" ? view.Id.trim() : "";
        const name = typeof view.Name === "string" ? view.Name.trim() : "";
        const kind = libraryKind(view.CollectionType);
        if (!id || !name || !kind || seen.has(id)) return [];
        seen.add(id);
        return [{ id, name: name.slice(0, 120), kind }];
    });
}

/** Every library the Libraries page offers, in order: "Movies" and "TV shows"
 * for all titles across libraries, each only when the server has two or more
 * libraries of that kind (one would repeat it), then the libraries. */
export function libraryChips(views: readonly JellyfinView[]): JellyfinLibrary[] {
    const libraries = browsableLibraries(views);
    const merged: JellyfinLibrary[] = [];
    if (libraries.filter(library => library.kind === "movies").length >= 2) merged.push({ id: ALL_MOVIES_ID, name: "Movies", kind: "movies" });
    if (libraries.filter(library => library.kind === "tvshows").length >= 2) merged.push({ id: ALL_SHOWS_ID, name: "TV shows", kind: "tvshows" });
    return [...merged, ...libraries];
}

export function isMergedLibrary(id: string) {
    return id === ALL_MOVIES_ID || id === ALL_SHOWS_ID;
}

/** The Jellyfin item types a library lists. */
export function libraryItemTypes(library: JellyfinLibrary): string {
    return library.kind === "movies" ? "Movie" : library.kind === "tvshows" ? "Series" : "Movie,Series";
}

type ProviderIds = Record<string, string | undefined>;

export type JellyfinItem = {
    Id?: string; Name?: string; Type?: string; SeriesId?: string; SeriesName?: string;
    ProductionYear?: number; PremiereDate?: string; Overview?: string; CommunityRating?: number;
    Genres?: string[]; ProviderIds?: ProviderIds; ParentIndexNumber?: number; IndexNumber?: number;
    LocationType?: string;
};

/** Navigator's title IDs for a Jellyfin item's provider IDs, IMDb first. */
export function providerTitleIds(ids: ProviderIds | undefined): string[] {
    const imdb: string[] = [], tmdb: string[] = [];
    for (const [name, value] of Object.entries(ids ?? {})) {
        if (typeof value !== "string" || !value) continue;
        if (name.toLowerCase() === "imdb" && /^tt\d{1,12}$/.test(value)) imdb.push(value);
        if (name.toLowerCase() === "tmdb" && /^[1-9]\d{0,11}$/.test(value)) tmdb.push(`tmdb:${value}`);
    }
    return [...imdb, ...tmdb];
}

const preferred = (ids: readonly string[] | undefined) => ids?.find(id => id.startsWith("tt")) ?? ids?.[0];

/**
 * A library movie or show as a catalog card. Navigator opens and plays titles
 * by IMDb or TMDB ID, so an item without one is left out. `titles` is the
 * library index (Jellyfin item ID to title IDs). It names a show for an episode.
 */
export function jellyfinMediaItem(item: JellyfinItem, titles?: ReadonlyMap<string, readonly string[]>): MediaItem | null {
    if (item.LocationType === "Virtual") return null;
    const episode = item.Type === "Episode";
    const type = item.Type === "Movie" ? "movie" : item.Type === "Series" || episode ? "series" : null;
    const itemId = episode ? item.SeriesId : item.Id;
    const name = (episode ? item.SeriesName : item.Name)?.trim();
    if (!type || !itemId || !name) return null;
    const id = preferred(titles?.get(itemId)) ?? (episode ? undefined : preferred(providerTitleIds(item.ProviderIds)));
    if (!id) return null;
    const year = episode ? undefined : typeof item.ProductionYear === "number" && item.ProductionYear >= 1888 ? item.ProductionYear : undefined;
    const card: MediaItem = {
        id, type, name: name.slice(0, 300),
        // Card art comes from the public catalog artwork, as the Swift app does by default.
        // Jellyfin's own images need the access token, so they never reach the page.
        poster: cinemetaTitleArtwork(id, "poster"),
        background: cinemetaTitleArtwork(id, "backdrop"),
        logo: cinemetaTitleArtwork(id, "logo"),
    };
    if (year) { card.year = year; card.releaseInfo = String(year); }
    if (!episode && typeof item.PremiereDate === "string" && /^\d{4}-\d{2}-\d{2}/.test(item.PremiereDate)) card.released = item.PremiereDate.slice(0, 10);
    if (!episode && item.Overview?.trim()) card.description = item.Overview.trim().slice(0, 2000);
    if (!episode && typeof item.CommunityRating === "number" && item.CommunityRating > 0) card.communityRating = Math.round(item.CommunityRating * 10) / 10;
    if (!episode && Array.isArray(item.Genres)) card.genres = item.Genres.filter(genre => typeof genre === "string").slice(0, 6);
    if (episode && typeof item.ParentIndexNumber === "number" && typeof item.IndexNumber === "number") {
        card.seasonNumber = item.ParentIndexNumber;
        card.episodeNumber = item.IndexNumber;
        if (item.Name?.trim()) card.episodeTitle = item.Name.trim().slice(0, 300);
    }
    return card;
}

/** Cards for a list of items, each title once, in the server's order. */
export function jellyfinMediaItems(items: readonly JellyfinItem[], titles?: ReadonlyMap<string, readonly string[]>): MediaItem[] {
    const seen = new Set<string>();
    return items.flatMap(item => {
        const card = jellyfinMediaItem(item, titles);
        const key = card && `${card.type}:${card.id}`;
        if (!card || seen.has(key!)) return [];
        seen.add(key!);
        return [card];
    });
}

/** "S2 · E5" for a Next Up card. */
export function nextUpLabel(item: Pick<MediaItem, "seasonNumber" | "episodeNumber">): string | undefined {
    if (typeof item.seasonNumber !== "number" || typeof item.episodeNumber !== "number") return undefined;
    return item.seasonNumber === 0 ? `Special ${item.episodeNumber}` : `S${item.seasonNumber} · E${item.episodeNumber}`;
}
