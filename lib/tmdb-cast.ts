import "server-only";

import { normalizeCast, type CastMember, type TMDBCastCredit } from "@/lib/cast";
import { fetchTMDB, resolveTMDBId } from "@/lib/tmdb";
import { getTMDBToken } from "@/lib/tmdb-credentials";
import { getMetadataProvider } from "@/lib/server/metadata-provider";

export async function getMediaCast(id: string, type: "movie" | "series", names: string[] = []): Promise<{ members: CastMember[]; sourceUrl?: string }> {
    const fallback = { members: [...new Set(names)].slice(0, 30).map((name) => ({ id: name, name })) };
    if (await getMetadataProvider() === "cinemeta") return fallback;
    const token = await getTMDBToken();
    const mediaType = type === "series" ? "tv" : "movie";
    if (!token) {
        const { seerrInPlaceOfTMDB } = await import("@/lib/server/tmdb-source");
        if (!await seerrInPlaceOfTMDB()) return fallback;
        const { tmdbIdForTitle, tmdbRequest } = await import("@/lib/tmdb-discovery");
        const tmdbId = await tmdbIdForTitle(id, type).catch(() => undefined);
        const credits = tmdbId ? await tmdbRequest<{ cast?: TMDBCastCredit[] }>(`${mediaType}/${tmdbId}/credits`).catch(() => null) : null;
        const members = Array.isArray(credits?.cast) ? normalizeCast(credits.cast) : [];
        return members.length ? { members, sourceUrl: `https://www.themoviedb.org/${mediaType}/${tmdbId}/cast` } : fallback;
    }

    const tmdbId = await resolveTMDBId(id, type, token);
    if (!tmdbId) return fallback;

    const result = await fetchTMDB<{ cast?: TMDBCastCredit[] }>(
        `${mediaType}/${tmdbId}/${type === "series" ? "aggregate_credits" : "credits"}?language=en-US`, token,
    );
    if (!Array.isArray(result?.cast)) return fallback;
    const members = normalizeCast(result.cast);
    return members.length ? { members, sourceUrl: `https://www.themoviedb.org/${mediaType}/${tmdbId}/cast` } : fallback;
}
