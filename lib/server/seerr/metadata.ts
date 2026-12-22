import "server-only";
import { createMetadataCache, opaqueMetadataIdentity } from "@/lib/server/metadata-cache";
import { seerr, SeerrError } from "./api";
import type { SeerrSession } from "./session";

/** TMDB's titles, text and artwork through a connected Seerr server. Seerr reads TMDB with its own
 * access and answers with the same data under camelCase names, so `lib/tmdb-discovery.ts` asks here
 * when there is no TMDB token and reads the answer as if TMDB had sent it. */

type Params = Record<string, string | number | boolean | undefined>;
type Fields = Record<string, unknown>;
type Route = {
    path: string;
    query?: Record<string, string | number | undefined>;
    /** Turns Seerr's answer into the one TMDB gives for the path. */
    shape?: (_body: Fields) => unknown;
};

const rows = (body: Fields, type: string) =>
    (Array.isArray(body.results) ? body.results as Fields[] : []).filter(row => row?.media_type === type);

/** What to ask Seerr for one TMDB path, or null when Seerr has no such data. The routes hold only
 * parameters in Seerr's API file, because Seerr answers 400 to any other. */
export function seerrRoute(path: string, params: Params = {}): Route | null {
    const [kind, id, part, number, sub, episode, ...rest] = path.split("/");
    if (!kind || !id || rest.length) return null;
    const query = { language: typeof params.language === "string" ? params.language : undefined };
    if (kind === "find" && !part) return {
        path: "/search", query: { query: `imdb:${id}` },
        shape: body => ({ movie_results: rows(body, "movie"), tv_results: rows(body, "tv") }),
    };
    if (kind === "search" && !part) return {
        path: "/search",
        // "imdb:" and similar prefixes are lookups in seerr, not words to search for
        query: { ...query, query: String(params.query ?? "").replace(/\b(imdb|tmdb|tvdb|year):/gi, "$1 "), page: Number(params.page) || 1 },
        shape: body => id === "multi" ? body : { ...body, results: rows(body, id) },
    };
    if (!/^[1-9]\d*$/.test(id)) return null;
    const details = `/${kind}/${id}`;
    if (kind === "collection" && !part) return { path: details, query };
    if (kind === "person") {
        if (!part) return { path: details, query, shape: body => ({ ...body, external_ids: { imdb_id: body.imdb_id } }) };
        return part === "combined_credits" && !number ? { path: `/${path}`, query } : null;
    }
    if (kind !== "movie" && kind !== "tv") return null;
    if (!part) return { path: details, query };
    if (kind === "tv" && part === "season" && /^\d+$/.test(number ?? "")) {
        const season = `${details}/season/${number}`;
        if (!sub) return { path: season, query };
        // seerr has no page for one episode, so its season answers
        return sub === "episode" ? { path: season, query, shape: body =>
            (Array.isArray(body.episodes) ? body.episodes as Fields[] : []).find(item => item.episode_number === Number(episode)) } : null;
    }
    if (number) return null;
    if (part === "recommendations") return { path: `/${path}`, query };
    // seerr keeps these inside the title's details
    const field = { external_ids: "external_ids", credits: "credits", aggregate_credits: "credits",
        release_dates: "release_dates", content_ratings: "content_ratings" }[part];
    return field ? { path: details, query, shape: body => body[field] } : null;
}

/** Seerr's names for fields that are more than TMDB's in camelCase. */
const RENAMED: Record<string, string> = { collection: "belongs_to_collection", releases: "release_dates" };
/** Seerr's own additions, which are large and never read as metadata. */
const DROPPED = new Set(["mediaInfo", "relatedVideos", "watchProviders", "keywords"]);

export function toTMDB(value: unknown): unknown {
    if (Array.isArray(value)) return value.map(toTMDB);
    if (!value || typeof value !== "object") return value;
    return Object.fromEntries(Object.entries(value).filter(([key]) => !DROPPED.has(key)).map(([key, field]) => {
        const name = RENAMED[key] ?? key.replace(/[A-Z]/g, letter => `_${letter.toLowerCase()}`);
        // tmdb sends the file path alone, and seerr sends a full address for an episode's still
        if (name === "still_path") return [name, typeof field === "string" ? `/${field.split("/").pop()}` : field];
        return [name, toTMDB(field)];
    }));
}

/** Servers that did not answer, and until when to leave them alone. One page makes several requests, and a
 * home server that is asleep would hold each of them for the whole timeout. */
const resting = new Map<string, number>();
const TIMEOUT_MS = 5000, REST_MS = 30_000;

async function readServer(session: SeerrSession, route: Route, shared: AbortSignal): Promise<Fields> {
    const account = opaqueMetadataIdentity([session.server, session.secret]);
    if ((resting.get(account) ?? 0) > Date.now()) throw new SeerrError("Seerr did not answer.");
    try {
        return toTMDB(await seerr<Fields>(session, route.path, { query: route.query, signal: AbortSignal.any([shared, AbortSignal.timeout(TIMEOUT_MS)]) })) as Fields;
    } catch (error) {
        // a status means that the server is awake
        if (!(error instanceof SeerrError)) {
            if (resting.size >= 500) resting.clear();
            resting.set(account, Date.now() + REST_MS);
        }
        throw error;
    }
}

// one page reads the same title for its details, cast, seasons and collection
const answers = createMetadataCache();

/** Reads one TMDB path from Seerr. Throws a `SeerrError`, with status 404 for what Seerr does not have. */
export async function readSeerrMetadata<T>(session: SeerrSession, path: string, params: Params = {}, signal?: AbortSignal): Promise<T> {
    const route = seerrRoute(path, params);
    if (!route) throw new SeerrError("Seerr has no such data.", 404);
    // the credential is part of the key, so one person's server never answers for another
    const key = opaqueMetadataIdentity([session.server, session.secret, route.path, route.query]);
    const body = await answers.read(key, shared => readServer(session, route, shared), signal);
    const answer = body && (route.shape ? route.shape(body) : body);
    if (!answer) throw new SeerrError("Seerr has no such data.", 404);
    return answer as T;
}
