import "server-only";
import { seerr } from "./api";
import type { SeerrSession } from "./session";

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
