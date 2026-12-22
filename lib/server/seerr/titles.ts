import "server-only";
import { seerr } from "./api";
import type { SeerrSession } from "./session";
import type { MediaItem } from "@/types/stremio";

type SearchRow = {
    id?: unknown; mediaType?: unknown; title?: unknown; name?: unknown; releaseDate?: unknown; firstAirDate?: unknown;
    posterPath?: unknown; backdropPath?: unknown; overview?: unknown;
};
type SearchPage = { results?: SearchRow[] };

const tmdbId = (value: unknown) => typeof value === "number" && Number.isSafeInteger(value) && value > 0 ? value : undefined;
const text = (value: unknown) => typeof value === "string" && value.trim() ? value.trim() : undefined;
export const seerrImage = (path: unknown, size: string) =>
    typeof path === "string" && /^\/[\w.-]+\.(jpg|jpeg|png|webp)$/i.test(path) ? `https://image.tmdb.org/t/p/${size}${path}` : undefined;

/** The TMDB ID behind an IMDb ID. Seerr looks it up with its own TMDB access, so it works without a
 * token in Navigator. One IMDb ID can match both a movie and an unrelated show, so the type decides. */
export async function seerrTMDBId(session: SeerrSession, imdbId: string, type: "movie" | "series", signal?: AbortSignal): Promise<number | undefined> {
    const page = await seerr<SearchPage>(session, "/search", { query: { query: `imdb:${imdbId}` }, signal });
    const mediaType = type === "series" ? "tv" : "movie";
    return tmdbId(page?.results?.find(row => row.mediaType === mediaType)?.id);
}

/** Movies and shows from Seerr's search, which covers every title and not just the server's. Each gets
 * its IMDb ID, so it opens without a TMDB token and matches the same title in the library. */
export async function searchSeerrTitles(session: SeerrSession, query: string, limit: number, signal?: AbortSignal): Promise<MediaItem[]> {
    const timeout = AbortSignal.timeout(8000);
    const combined = signal ? AbortSignal.any([signal, timeout]) : timeout;
    // "imdb:" and similar prefixes are lookups in seerr, not words to search for
    const term = query.trim().replace(/\b(imdb|tmdb|tvdb|year):/gi, "$1 ");
    if (!term) return [];
    const page = await seerr<SearchPage>(session, "/search", { query: { query: term, page: 1 }, signal: combined });
    const rows = (page?.results ?? []).filter(row => (row.mediaType === "movie" || row.mediaType === "tv") && tmdbId(row.id)).slice(0, limit);
    return Promise.all(rows.map(async (row): Promise<MediaItem> => {
        const id = tmdbId(row.id)!;
        const details = await seerr<{ externalIds?: { imdbId?: unknown } }>(session, `/${row.mediaType}/${id}`, { signal: combined }).catch(() => null);
        const imdbId = text(details?.externalIds?.imdbId);
        const year = Number((text(row.releaseDate) ?? text(row.firstAirDate))?.slice(0, 4)) || undefined;
        return {
            id: imdbId && /^tt\d+$/.test(imdbId) ? imdbId : `tmdb:${id}`, tmdbId: id,
            type: row.mediaType === "tv" ? "series" : "movie",
            name: text(row.title) ?? text(row.name) ?? "Untitled", year,
            poster: seerrImage(row.posterPath, "w500"), background: seerrImage(row.backdropPath, "w1280"), description: text(row.overview),
        };
    }));
}
