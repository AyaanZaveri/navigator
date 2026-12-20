import "server-only";
import { cinemetaMetadata } from "@/lib/cinemeta";
import { cinemetaTitleArtwork, publicArtworkUrl } from "@/lib/artwork";
import { releaseYear } from "@/lib/media/release-year";
import { fetchTMDB } from "@/lib/tmdb";
import { tmdbGenreNames } from "@/lib/tmdb-discovery";
import { getTMDBArtworkWithToken } from "@/lib/tmdb-artwork";
import { getTMDBToken } from "@/lib/tmdb-credentials";
import { getMetadataProvider, getPreferAddonMetadata, type MetadataProvider } from "./metadata-provider";

export type AddonMetadataPreference = {
    provider: MetadataProvider;
    token?: string;
    preferAddonMetadata: boolean;
};

export async function readAddonMetadataPreference(): Promise<AddonMetadataPreference> {
    const [provider, token, preferAddonMetadata] = await Promise.all([
        getMetadataProvider(), getTMDBToken(), getPreferAddonMetadata(),
    ]);
    return { provider, token, preferAddonMetadata };
}

type CatalogTitle = {
    id: string; type: string; name?: string; imdbId?: string; tmdbId?: number;
    poster?: string; background?: string; logo?: string; description?: string;
    year?: number; releaseInfo?: string; released?: string | null; imdbRating?: string; communityRating?: number;
    ratingSource?: string; voteCount?: number; genres?: string[];
};
type TMDBTitle = {
    id: number; title?: string; name?: string; overview?: string;
    poster_path?: string; backdrop_path?: string; release_date?: string; first_air_date?: string;
    vote_average?: number; vote_count?: number;
    genre_ids?: number[]; genres?: { id: number; name: string }[];
};

const tmdbImage = (path: string | undefined, size: string) => path ? publicArtworkUrl(`https://image.tmdb.org/t/p/${size}${path}`) : undefined;

/** Keep the add-on's identity and routing fields. Prefer the same display
 * metadata and artwork as discovery; use add-on data for unmapped titles. */
export async function normalizeAddonTitle<T extends CatalogTitle>(
    item: T, preference: AddonMetadataPreference, signal?: AbortSignal,
): Promise<T> {
    if (item.type !== "movie" && item.type !== "series") return item;
    const type = item.type;
    let imdbId = /^tt\d+$/.test(item.id) ? item.id : item.imdbId && /^tt\d+$/.test(item.imdbId) ? item.imdbId : undefined;
    const nativeId = /^tmdb:[1-9]\d*$/.test(item.id) ? Number(item.id.slice(5)) : Number.isSafeInteger(item.tmdbId) && item.tmdbId! > 0 ? item.tmdbId : undefined;
    const { provider, token, preferAddonMetadata } = preference;
    signal?.throwIfAborted();
    // Explicit opt-in retains the artwork that the add-on supplies.
    if (preferAddonMetadata) {
        const poster = publicArtworkUrl(item.poster) ?? (provider === "cinemeta" ? cinemetaTitleArtwork(imdbId ?? "", "poster") : undefined)
            ?? await getTMDBArtworkWithToken(token, item.id, type, "poster") ?? cinemetaTitleArtwork(imdbId ?? "", "poster");
        return { ...item, poster };
    }
    if (token && provider === "cinemeta" && !imdbId && nativeId) {
        const ids = await fetchTMDB<{ imdb_id?: string }>(`${type === "series" ? "tv" : "movie"}/${nativeId}/external_ids`, token, signal);
        if (ids?.imdb_id && /^tt\d+$/.test(ids.imdb_id)) imdbId = ids.imdb_id;
        signal?.throwIfAborted();
    }
    if (token && (provider !== "cinemeta" || !imdbId)) {
        const record = nativeId
            ? await fetchTMDB<TMDBTitle>(`${type === "series" ? "tv" : "movie"}/${nativeId}?language=en-US`, token, signal)
            : imdbId ? await fetchTMDB<{ movie_results?: TMDBTitle[]; tv_results?: TMDBTitle[] }>(`find/${imdbId}?external_source=imdb_id&language=en-US`, token, signal)
                .then(data => (type === "movie" ? data?.movie_results : data?.tv_results)?.[0]) : undefined;
        signal?.throwIfAborted();
        if (record && Number.isSafeInteger(record.id) && record.id > 0) {
            const date = type === "movie" ? record.release_date : record.first_air_date;
            return { ...item, tmdbId: record.id, name: record.title || record.name || item.name,
                poster: tmdbImage(record.poster_path, "w500") ?? cinemetaTitleArtwork(imdbId ?? "", "poster"),
                background: tmdbImage(record.backdrop_path, "w1280") ?? cinemetaTitleArtwork(imdbId ?? "", "backdrop"),
                logo: undefined, description: record.overview, genres: tmdbGenreNames(record), year: releaseYear(undefined, date), releaseInfo: date, released: date,
                imdbRating: undefined, communityRating: record.vote_count ? record.vote_average : undefined,
                ratingSource: "TMDB", voteCount: record.vote_count };
        }
    }
    if (imdbId) {
        const meta = await cinemetaMetadata(type, imdbId, signal).catch(() => null);
        signal?.throwIfAborted();
        if (meta) return { ...item, imdbId, name: meta.name, description: meta.description, genres: meta.genres,
            year: releaseYear(meta.year, meta.releaseInfo), releaseInfo: meta.releaseInfo, released: meta.released, imdbRating: meta.imdbRating,
            communityRating: undefined, ratingSource: undefined, voteCount: undefined,
            poster: publicArtworkUrl(meta.poster) ?? cinemetaTitleArtwork(imdbId, "poster"),
            background: publicArtworkUrl(meta.background) ?? cinemetaTitleArtwork(imdbId, "backdrop"),
            logo: publicArtworkUrl(meta.logo) ?? cinemetaTitleArtwork(imdbId, "logo") };
        // A provider outage must not bring add-on artwork back for IMDb titles.
        return { ...item,
            poster: (provider !== "cinemeta" ? await getTMDBArtworkWithToken(token, item.id, type, "poster") : undefined) ?? cinemetaTitleArtwork(imdbId, "poster"),
            background: cinemetaTitleArtwork(imdbId, "backdrop"), logo: cinemetaTitleArtwork(imdbId, "logo") };
    }
    // Some add-ons have their own IDs and no canonical match.
    return item;
}

export async function normalizeAddonTitles<T extends CatalogTitle>(
    items: T[], preference?: AddonMetadataPreference, signal?: AbortSignal, onItem?: (_item: T) => void,
): Promise<T[]> {
    const settings = preference ?? await readAddonMetadataPreference();
    const results = new Array<T>(items.length);
    let next = 0;
    await Promise.all(Array.from({ length: Math.min(items.length, 6) }, async () => {
        while (next < items.length) {
            signal?.throwIfAborted();
            const index = next++;
            results[index] = await normalizeAddonTitle(items[index], settings, signal);
            signal?.throwIfAborted();
            onItem?.(results[index]);
        }
    }));
    return results;
}
