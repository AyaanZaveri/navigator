import "server-only";
import { getAuthData } from "@/lib/server/auth";
import { resolveArtworkList } from "@/lib/server/media-artwork";
import { selectLibraryPage, type LibraryPageData, type LibraryQuery } from "@/lib/library-page";
import {
    isMergedLibrary, jellyfinMediaItems, libraryChips, libraryItemTypes, providerTitleIds,
    type JellyfinItem, type JellyfinLibrary, type JellyfinView,
} from "@/lib/jellyfin-library";
import type { MediaItem } from "@/types/stremio";
import { jellyfin, JellyfinError } from "./api";
import type { JellyfinSession } from "./session";
import { jellyfinTitleIds } from "./streams";

/** The fields a card shows. Images stay off: cards use the public catalog art. */
const CARD_FIELDS = "ProviderIds,ProductionYear,PremiereDate,Overview,Genres,CommunityRating";
const ROW_LIMIT = 24;
/** A slow home server must not hold Home back for long. */
const HOME_TIMEOUT_MS = 10_000;
const LIBRARY_TIMEOUT_MS = 20_000;
const SEARCH_TIMEOUT_MS = 8_000;
const SEARCH_LIMIT = 60;

export class JellyfinLibraryNotFound extends Error {}

/**
 * The Jellyfin session when Jellyfin is the only service signed in. Home,
 * Search and Libraries then show the person's own library instead of the
 * public catalogs. Null for Stremio and Nuvio accounts, with or without Jellyfin.
 */
export async function jellyfinOnlySession(): Promise<JellyfinSession | null> {
    const account = await getAuthData().catch(() => null);
    return account?.primary === "jellyfin" ? account.jellyfin : null;
}

type Items = { Items?: JellyfinItem[] };

function listItems(session: JellyfinSession, query: Record<string, string | number | boolean | undefined>, signal: AbortSignal) {
    return jellyfin<Items>(session, "/Items", {
        signal,
        query: {
            userId: session.userId, recursive: true, fields: CARD_FIELDS,
            enableImages: false, enableUserData: false, enableTotalRecordCount: false, ...query,
        },
    }).then(result => result?.Items ?? []);
}

/** Servers before 10.9 keep user routes under `/Users/{id}`. */
async function withLegacyRoute<T>(current: () => Promise<T>, legacy: () => Promise<T>): Promise<T> {
    try { return await current(); }
    catch (error) {
        if (error instanceof JellyfinError && error.status === 404) return legacy();
        throw error;
    }
}

const titleIndex = (session: JellyfinSession, signal: AbortSignal) =>
    jellyfinTitleIds(session, signal).catch(() => new Map<string, string[]>());

/** The title IDs for shows of episodes that the library index does not list.
 * Some servers, such as AIOMetadata, index only part of a large catalog. */
async function withShowIds(session: JellyfinSession, items: JellyfinItem[], titles: Map<string, string[]>, signal: AbortSignal) {
    const missing = [...new Set(items.flatMap(item => item.Type === "Episode" && item.SeriesId && !titles.has(item.SeriesId) ? [item.SeriesId] : []))];
    if (!missing.length) return titles;
    const shows = await listItems(session, { ids: missing.join(","), fields: "ProviderIds" }, signal).catch(() => []);
    const known = new Map(titles);
    for (const show of shows) if (show.Id) known.set(show.Id, providerTitleIds(show.ProviderIds));
    return known;
}

/** Cards for items, with TMDB art for titles that have no IMDb ID. */
async function cards(items: JellyfinItem[], titles: Map<string, string[]>): Promise<MediaItem[]> {
    const mapped = jellyfinMediaItems(items, titles);
    if (!mapped.some(item => !item.poster)) return mapped;
    return resolveArtworkList(mapped).catch(() => mapped);
}

/** The person's movie, show and mixed libraries, with merged chips when there are several of a kind. */
export async function loadJellyfinLibraries(session: JellyfinSession, signal = AbortSignal.timeout(HOME_TIMEOUT_MS)): Promise<JellyfinLibrary[]> {
    const userId = encodeURIComponent(session.userId);
    const result = await withLegacyRoute(
        () => jellyfin<{ Items?: JellyfinView[] }>(session, "/UserViews", { signal, query: { userId: session.userId } }),
        () => jellyfin<{ Items?: JellyfinView[] }>(session, `/Users/${userId}/Views`, { signal }),
    );
    return libraryChips(result?.Items ?? []);
}

/** Titles added most recently, across every library. A show with new episodes counts as new. */
export async function loadJellyfinRecentlyAdded(session: JellyfinSession): Promise<MediaItem[]> {
    const signal = AbortSignal.timeout(HOME_TIMEOUT_MS);
    const query = {
        userId: session.userId, limit: ROW_LIMIT, includeItemTypes: "Movie,Series,Episode", groupItems: true,
        fields: CARD_FIELDS, enableImages: false, enableUserData: false,
    };
    const [latest, titles] = await Promise.all([
        withLegacyRoute(
            () => jellyfin<JellyfinItem[]>(session, "/Items/Latest", { signal, query }),
            () => jellyfin<JellyfinItem[]>(session, `/Users/${encodeURIComponent(session.userId)}/Items/Latest`, { signal, query }),
        ),
        titleIndex(session, signal),
    ]);
    const items = Array.isArray(latest) ? latest : [];
    const found = await cards(items, await withShowIds(session, items, titles, signal));
    if (found.length) return found;
    // Some servers, such as AIOMetadata, answer Latest with nothing. Sort by the date added instead, as the Swift app does.
    return cards(await listItems(session, {
        includeItemTypes: "Movie,Series", sortBy: "DateCreated,SortName", sortOrder: "Descending,Ascending", limit: ROW_LIMIT,
    }, signal), titles);
}

/** Jellyfin's Next Up: the next episode of each show in progress. Each card opens its show. */
export async function loadJellyfinNextUp(session: JellyfinSession): Promise<MediaItem[]> {
    const signal = AbortSignal.timeout(HOME_TIMEOUT_MS);
    const [result, titles] = await Promise.all([
        jellyfin<Items>(session, "/Shows/NextUp", {
            signal, query: {
                userId: session.userId, limit: ROW_LIMIT, fields: "ProviderIds", enableImages: false,
                enableUserData: false, enableTotalRecordCount: false,
            },
        }),
        titleIndex(session, signal),
    ]);
    const items = result?.Items ?? [];
    return cards(items, await withShowIds(session, items, titles, signal));
}

/** A Home row for one library: its best-rated titles. "See all" opens the full library. */
export async function loadJellyfinLibraryRow(session: JellyfinSession, library: JellyfinLibrary): Promise<MediaItem[]> {
    const signal = AbortSignal.timeout(HOME_TIMEOUT_MS);
    const [items, titles] = await Promise.all([
        listItems(session, {
            parentId: library.id, includeItemTypes: libraryItemTypes(library),
            sortBy: "CommunityRating,SortName", sortOrder: "Descending,Ascending", limit: ROW_LIMIT,
        }, signal),
        titleIndex(session, signal),
    ]);
    return cards(items, titles);
}

const snapshots = new Map<string, { expires: number; items: MediaItem[] }>();
const pending = new Map<string, Promise<MediaItem[]>>();
const SNAPSHOT_TTL_MS = 30_000;
const SNAPSHOT_LIMIT = 8;

/** Every title in a library, read once and reused for a short time so paging,
 * sorting and searching do not read the library again. */
function libraryTitles(session: JellyfinSession, library: JellyfinLibrary): Promise<MediaItem[]> {
    const key = JSON.stringify([session.server, session.userId, library.id]);
    const snapshot = snapshots.get(key);
    if (snapshot && snapshot.expires > Date.now()) {
        snapshots.delete(key); snapshots.set(key, snapshot);
        return Promise.resolve(snapshot.items);
    }
    let request = pending.get(key);
    if (!request) {
        const signal = AbortSignal.timeout(LIBRARY_TIMEOUT_MS);
        request = Promise.all([
            listItems(session, {
                ...(isMergedLibrary(library.id) ? {} : { parentId: library.id }),
                includeItemTypes: libraryItemTypes(library), sortBy: "SortName", sortOrder: "Ascending",
                fields: "ProviderIds,ProductionYear,CommunityRating",
            }, signal),
            titleIndex(session, signal),
        ]).then(([items, titles]) => {
            // Only card metadata belongs in this cache and its pages.
            const list = jellyfinMediaItems(items, titles)
                .map(({ id, type, name, year, releaseInfo, communityRating, poster, background, logo, genres }) =>
                    ({ id, type, name, year, releaseInfo, communityRating, poster, background, logo, genres: genres?.slice(0, 1) }));
            snapshots.set(key, { expires: Date.now() + SNAPSHOT_TTL_MS, items: list });
            if (snapshots.size > SNAPSHOT_LIMIT) snapshots.delete(snapshots.keys().next().value!);
            return list;
        }).finally(() => pending.delete(key));
        pending.set(key, request);
    }
    return request;
}

/** One page of a library for the Libraries page. */
export async function loadJellyfinLibraryPage(session: JellyfinSession, libraryId: string, query: LibraryQuery):
    Promise<LibraryPageData & { library: JellyfinLibrary }> {
    const library = (await loadJellyfinLibraries(session)).find(candidate => candidate.id === libraryId);
    if (!library) throw new JellyfinLibraryNotFound("Library not found");
    return { ...selectLibraryPage(await libraryTitles(session, library), query), library };
}

/** Library movies and shows whose names match `query`, for Search in Jellyfin-only mode. */
export async function searchJellyfinLibrary(session: JellyfinSession, query: string, type: "movie" | "series" | undefined, signal?: AbortSignal) {
    const term = query.trim();
    if (!term) return [];
    const timeout = AbortSignal.timeout(SEARCH_TIMEOUT_MS);
    const combined = signal ? AbortSignal.any([signal, timeout]) : timeout;
    const [items, titles] = await Promise.all([
        listItems(session, {
            searchTerm: term.slice(0, 300), limit: SEARCH_LIMIT,
            includeItemTypes: type === "movie" ? "Movie" : type === "series" ? "Series" : "Movie,Series",
        }, combined),
        titleIndex(session, combined),
    ]);
    return cards(items, titles);
}

/**
 * A Search answer from the library in place of the public catalog. Every
 * result can play. People are left out, because their pages list catalog
 * titles. The "Cinemeta" label keeps the People filter hidden.
 */
export async function jellyfinOnlySearchPage(session: JellyfinSession, query: string, type: "movie" | "series" | "person" | undefined,
    page: number, signal?: AbortSignal) {
    const results = type === "person" || page !== 1 ? [] : await searchJellyfinLibrary(session, query, type, signal);
    return { results, page, totalPages: results.length ? 1 : 0, totalResults: results.length, provider: "Cinemeta" as const };
}
