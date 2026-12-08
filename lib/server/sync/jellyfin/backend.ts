import "server-only";
import { jellyfin, JellyfinError } from "@/lib/server/jellyfin/api";
import type { JellyfinSession } from "@/lib/server/jellyfin/session";
import { findItemId, indexKeys, jellyfinTitleIds, titleIdOf, titleKey } from "@/lib/server/jellyfin/streams";
import { SyncRequestError, type LibraryBackend, type LibraryItemRecord, type LibraryItemState } from "../types";

/** Jellyfin counts time in ticks of 100 nanoseconds. Navigator's records use milliseconds. */
const TICKS_PER_MS = 10_000;
/** Under a second is Navigator's "start the next episode here" marker, not a resume point. */
const MIN_RESUME_MS = 1_000;
/** Continue Watching waits for every service, so a slow home server must not hold it back for long. */
const RECENT_TIMEOUT_MS = 4_000;
const READ_TIMEOUT_MS = 8_000;
const WRITE_TIMEOUT_MS = 12_000;
/** After a server fails to answer, skip it for a short time instead of waiting on it again. */
const OFFLINE_MS = 60_000;
/** A read of many titles, such as watched marks for a page of cards, uses only the library index. */
const LOOKUP_LIMIT = 4;
const RECENT_LIMIT = 100;
const FAVORITES_LIMIT = 500;
const CONCURRENCY = 4;
/** Other services can carry a long episode history. Copy it over a few calls instead of one large burst. */
const MAX_UPDATES = 200;

type UserData = { PlaybackPositionTicks?: number; Played?: boolean; LastPlayedDate?: string | null; IsFavorite?: boolean };
type Item = {
    Id?: string; Name?: string; Type?: string; SeriesId?: string; SeriesName?: string;
    ParentIndexNumber?: number; IndexNumber?: number; IndexNumberEnd?: number; RunTimeTicks?: number;
    PremiereDate?: string; ProviderIds?: Record<string, string | undefined>; UserData?: UserData;
};
type Items = { Items?: Item[] };
type Update = { Played?: boolean; PlaybackPositionTicks?: number; LastPlayedDate?: string; IsFavorite?: boolean };

const offline = new Map<string, number>();

const ms = (ticks: unknown) => typeof ticks === "number" && ticks > 0 ? Math.round(ticks / TICKS_PER_MS) : 0;
const time = (value: unknown) => typeof value === "string" ? Date.parse(value) || 0 : 0;
const iso = (value: number) => value > 0 ? new Date(value).toISOString() : undefined;
const position = (item: Item) => ms(item.UserData?.PlaybackPositionTicks);
const lastPlayed = (item: Item) => time(item.UserData?.LastPlayedDate);
/** IMDb IDs first, since the accounts store most titles under them. */
const preferred = (ids: string[] | undefined) => ids?.find(id => id.startsWith("tt")) ?? ids?.[0];
/** Jellyfin favorites are the saved library. Other services keep it as titles not `removed` or `temp`. */
const favorite = (item: Item | undefined) => item?.UserData?.IsFavorite === true;
const saved = (record: LibraryItemRecord) => record.removed === false && !record.temp;
const membership = (inLibrary: boolean) => ({ removed: !inLibrary, temp: !inLibrary });

/** Navigator's IDs for one Jellyfin episode. A file can hold several episodes. */
export function episodeIds(titleId: string, item: Item): string[] {
    const season = item.ParentIndexNumber, first = item.IndexNumber;
    if (typeof season !== "number" || typeof first !== "number") return [];
    const last = typeof item.IndexNumberEnd === "number" && item.IndexNumberEnd >= first ? Math.min(item.IndexNumberEnd, first + 10) : first;
    return Array.from({ length: last - first + 1 }, (_, index) => `${titleId}:${season}:${first + index}`);
}

const order = (item: Item) => (item.ParentIndexNumber ?? 0) * 100_000 + (item.IndexNumber ?? 0);

/** The episode after `current` that has aired. Specials count only after a special. */
function followingEpisode(episodes: Item[], current: Item, now = Date.now()): Item | null {
    const special = current.ParentIndexNumber === 0;
    return episodes
        .filter(item => order(item) > order(current) && (special || item.ParentIndexNumber !== 0)
            && !item.UserData?.Played && !(time(item.PremiereDate) > now))
        .sort((a, b) => order(a) - order(b))[0] ?? null;
}

/** A movie as a Stremio-shaped record. Null when Jellyfin has no playback or favorite for it. */
export function movieRecord(titleId: string, item: Item): LibraryItemRecord | null {
    const played = item.UserData?.Played === true, offset = position(item), last = lastPlayed(item);
    if (!played && !offset && !last && !favorite(item)) return null;
    return {
        _id: titleId, type: "movie", name: item.Name ?? "", poster: null, ...membership(favorite(item)),
        _mtime: iso(last) ?? new Date(0).toISOString(),
        state: {
            lastWatched: iso(last) ?? null, timeOffset: offset, duration: ms(item.RunTimeTicks), video_id: titleId,
            flaggedWatched: played ? 1 : 0, timesWatched: played ? 1 : 0,
        },
    };
}

/** A title in the library with nothing played or saved. An unmark in Jellyfin can leave a title like this. */
export function placeholder(titleId: string, type: "movie" | "series"): LibraryItemRecord {
    return {
        _id: titleId, type, name: "", poster: null, ...membership(false), _mtime: new Date(0).toISOString(),
        state: type === "series" ? { watchedVideoIds: [] } : { flaggedWatched: 0, timesWatched: 0 }, navigatorPlaceholder: true,
    };
}

/** A show as a Stremio-shaped record, from some or all of its episodes. Played episodes become
 * watched episode IDs. A finished latest episode hands Continue Watching to the next one, as Navigator does.
 * `series` is the show itself, which says whether it is a favorite. */
export function seriesRecord(titleId: string, episodes: Item[], next?: Item | null, series?: Item): LibraryItemRecord | null {
    const watchedVideoIds = [...new Set(episodes.filter(item => item.UserData?.Played).flatMap(item => episodeIds(titleId, item)))];
    // Copied history can give many episodes one date. The highest episode is the latest then.
    const latest = episodes.reduce<Item | null>((best, item) => {
        const date = lastPlayed(item), bestDate = best ? lastPlayed(best) : 0;
        return date > bestDate || (date > 0 && date === bestDate && order(item) > order(best!)) ? item : best;
    }, null);
    if (!latest && !watchedVideoIds.length && !favorite(series)) return null;
    const state: LibraryItemState = { watchedVideoIds, timeOffset: 0, duration: 0, video_id: null, lastWatched: null, flaggedWatched: 0 };
    const last = latest ? lastPlayed(latest) : 0;
    if (latest) {
        const offset = position(latest);
        state.video_id = episodeIds(titleId, latest)[0] ?? null;
        state.timeOffset = offset;
        state.duration = ms(latest.RunTimeTicks);
        state.lastWatched = iso(last) ?? null;
        if (latest.UserData?.Played && !offset) {
            const following = next === undefined ? followingEpisode(episodes, latest) : next;
            const id = following ? episodeIds(titleId, following)[0] : undefined;
            if (id) Object.assign(state, { video_id: id, timeOffset: 1 });
            else state.flaggedWatched = 1;
        }
    }
    return {
        _id: titleId, type: "series", name: series?.Name || episodes.find(item => item.SeriesName)?.SeriesName || "",
        poster: null, ...membership(favorite(series)), _mtime: iso(last) ?? new Date(0).toISOString(), state,
    };
}

/** The Jellyfin changes that bring one movie in line with a record. */
export function movieUpdate(record: LibraryItemRecord, item: Item): Update | null {
    const state = record.state ?? {}, change = record.navigatorChange ?? {};
    const last = time(state.lastWatched) || time(record._mtime);
    const offset = Math.max(0, Math.round(Number(state.timeOffset) || 0));
    const update: Update = {};
    if (change.unwatchedMovie) { if (item.UserData?.Played) update.Played = false; }
    else if (Number(state.flaggedWatched) > 0 && !item.UserData?.Played) update.Played = true;
    Object.assign(update, positionUpdate(item, offset, last, change.clearProgress));
    // A title saved in another service becomes a favorite. Like the other services, Navigator never unsaves one.
    if (saved(record) && !favorite(item)) update.IsFavorite = true;
    return finish(update, last);
}

/** Moves a resume point. A record without one clears Jellyfin's, unless Jellyfin played it more recently. */
function positionUpdate(item: Item, offset: number, last: number, clear?: boolean): Update {
    const current = position(item);
    if (clear) return current > 0 ? { PlaybackPositionTicks: 0 } : {};
    if (offset >= MIN_RESUME_MS) return Math.abs(current - offset) >= MIN_RESUME_MS ? { PlaybackPositionTicks: offset * TICKS_PER_MS } : {};
    return current > 0 && last >= lastPlayed(item) ? { PlaybackPositionTicks: 0 } : {};
}

function finish(update: Update, last: number): Update | null {
    if (!Object.keys(update).length) return null;
    // Jellyfin's Next Up and resume order follow the date. Clearing a position or unmarking leaves it alone.
    if ((update.Played === true || (update.PlaybackPositionTicks ?? 0) > 0) && last > 0) update.LastPlayedDate = iso(last);
    return update;
}

/** The Jellyfin changes that bring a show's episodes in line with a record, keyed by Jellyfin item ID. */
export function seriesUpdates(record: LibraryItemRecord, episodes: Item[]): Map<string, Update> {
    const id = record._id, state = record.state ?? {}, change = record.navigatorChange ?? {};
    const last = time(state.lastWatched) || time(record._mtime);
    const offset = Math.max(0, Math.round(Number(state.timeOffset) || 0));
    const byVideo = new Map<string, Item>();
    for (const item of episodes) for (const videoId of episodeIds(id, item)) if (!byVideo.has(videoId)) byVideo.set(videoId, item);
    const current = typeof state.video_id === "string" ? byVideo.get(state.video_id) : undefined;
    const updates = new Map<string, Update>();
    const add = (item: Item, update: Update) => { if (item.Id) updates.set(item.Id, { ...updates.get(item.Id), ...update }); };

    // Watched history. Merged reads only add history, so an episode is unmarked only when the user asked.
    const removed = new Set(change.unwatchedVideoIds ?? []);
    for (const videoId of Array.isArray(state.watchedVideoIds) ? state.watchedVideoIds : []) {
        const item = typeof videoId === "string" && !removed.has(videoId) ? byVideo.get(videoId) : undefined;
        if (item && !item.UserData?.Played) add(item, { Played: true });
    }
    for (const videoId of removed) {
        const item = byVideo.get(videoId);
        if (item?.UserData?.Played) add(item, { Played: false });
    }

    // Resume points.
    if (change.clearProgress) {
        for (const item of episodes) if (position(item) > 0) add(item, { PlaybackPositionTicks: 0 });
    } else if (current) {
        add(current, positionUpdate(current, offset, last));
    }
    // A finished episode leaves Jellyfin's resume list. Only the episode in progress keeps its position.
    for (const item of episodes) {
        const update = item.Id ? updates.get(item.Id) : undefined;
        if (update?.Played && position(item) > 0 && !(item === current && offset >= MIN_RESUME_MS)) update.PlaybackPositionTicks = 0;
    }
    for (const [itemId, update] of updates) {
        const done = finish(update, last);
        if (done) updates.set(itemId, done); else updates.delete(itemId);
    }
    return updates;
}

async function inBatches<T>(values: T[], run: (_value: T) => Promise<void>) {
    let next = 0;
    await Promise.all(Array.from({ length: Math.min(CONCURRENCY, values.length) }, async () => {
        while (next < values.length) await run(values[next++]);
    }));
}

export function jellyfinBackend(session: JellyfinSession): LibraryBackend {
    const server = `${session.server}|${session.userId}`;
    const userId = session.userId;

    /** Jellyfin errors can carry the server address. Keep it out of shared logs. */
    async function guard<T>(run: () => Promise<T>): Promise<T> {
        if ((offline.get(server) ?? 0) > Date.now()) throw new SyncRequestError("Jellyfin is not answering");
        try { return await run(); }
        catch (error) {
            const status = error instanceof JellyfinError ? error.status : undefined;
            if (!status) offline.set(server, Date.now() + OFFLINE_MS);
            throw new SyncRequestError(status ? `Jellyfin rejected the request (${status})` : "Jellyfin is not answering", undefined, status);
        }
    }

    function items(ids: string[], signal: AbortSignal) {
        return jellyfin<Items>(session, "/Items", {
            signal, query: { userId, ids: ids.join(","), fields: "ProviderIds", enableImages: false, enableUserData: true },
        }).then(result => result?.Items ?? []);
    }

    function episodes(seriesId: string, signal: AbortSignal) {
        return jellyfin<Items>(session, `/Shows/${encodeURIComponent(seriesId)}/Episodes`, {
            signal, query: { userId, enableImages: false, enableUserData: true },
        }).then(result => result?.Items ?? []);
    }

    async function setUserData(itemId: string, update: Update, signal: AbortSignal) {
        const id = encodeURIComponent(itemId);
        try {
            await jellyfin(session, `/UserItems/${id}/UserData`, { method: "POST", query: { userId }, body: update, signal });
        } catch (error) {
            if (!(error instanceof JellyfinError) || ![404, 405].includes(error.status)) throw error;
            // Servers before 10.9 have no user data endpoint. Mark played there, and stop playback at the position.
            if (update.Played !== undefined) {
                await jellyfin(session, `/Users/${encodeURIComponent(userId)}/PlayedItems/${id}`, { method: update.Played ? "POST" : "DELETE", signal });
            }
            if (update.PlaybackPositionTicks !== undefined) {
                await jellyfin(session, "/Sessions/Playing/Stopped", { method: "POST", body: { ItemId: itemId, PositionTicks: update.PlaybackPositionTicks }, signal });
            }
            if (update.IsFavorite) await jellyfin(session, `/Users/${encodeURIComponent(userId)}/FavoriteItems/${id}`, { method: "POST", signal });
        }
    }

    /** Recent playback, for Continue Watching: items in progress, recently played items and Next Up. */
    async function readRecent(signal: AbortSignal): Promise<LibraryItemRecord[]> {
        const recent = (filters: string) => jellyfin<Items>(session, "/Items", {
            signal, query: {
                userId, recursive: true, includeItemTypes: "Movie,Episode", filters, sortBy: "DatePlayed", sortOrder: "Descending",
                limit: RECENT_LIMIT, fields: "ProviderIds", enableImages: false, enableUserData: true, enableTotalRecordCount: false,
            },
        }).then(result => result?.Items ?? []);
        const [resumable, played, nextUp, titles, favorites] = await Promise.all([
            recent("IsResumable"), recent("IsPlayed"),
            jellyfin<Items>(session, "/Shows/NextUp", {
                signal, query: { userId, limit: RECENT_LIMIT, enableImages: false, enableUserData: true, enableTotalRecordCount: false },
            }).then(result => result?.Items ?? []),
            jellyfinTitleIds(session, signal),
            jellyfin<Items>(session, "/Items", {
                signal, query: {
                    userId, recursive: true, includeItemTypes: "Movie,Series", filters: "IsFavorite", limit: FAVORITES_LIMIT,
                    fields: "ProviderIds", enableImages: false, enableUserData: true, enableTotalRecordCount: false,
                },
            }).then(result => result?.Items ?? []),
        ]);
        const favoriteShows = new Map(favorites.filter(item => item.Type === "Series" && item.Id).map(item => [item.Id!, item]));
        const all = [...new Map([...resumable, ...played, ...favorites.filter(item => item.Type === "Movie")]
            .filter(item => item.Id).map(item => [item.Id!, item])).values()];
        const records: LibraryItemRecord[] = [];
        for (const item of all) {
            if (item.Type !== "Movie") continue;
            const titleId = preferred(titles.get(item.Id!)) ?? preferred(indexKeys(item.ProviderIds).map(titleIdOf));
            const record = titleId && movieRecord(titleId, item);
            if (record) records.push(record);
        }
        const shows = new Map<string, Item[]>([...favoriteShows.keys()].map(id => [id, []]));
        for (const item of all) {
            if (item.Type !== "Episode" || !item.SeriesId) continue;
            const group = shows.get(item.SeriesId);
            if (group) group.push(item); else shows.set(item.SeriesId, [item]);
        }
        // A show missing from the index, on a server that lists only part of its catalog, needs its IDs.
        const unknown = [...shows.keys()].filter(id => !titles.has(id) && !favoriteShows.has(id));
        for (const [id, item] of favoriteShows) if (!titles.has(id)) titles.set(id, indexKeys(item.ProviderIds).map(titleIdOf));
        const extra = new Map<string, string[]>();
        if (unknown.length) for (const item of await items(unknown, signal)) {
            if (item.Id) extra.set(item.Id, indexKeys(item.ProviderIds).map(titleIdOf));
        }
        for (const [seriesId, group] of shows) {
            const titleId = preferred(titles.get(seriesId) ?? extra.get(seriesId));
            const next = nextUp.find(item => item.SeriesId === seriesId) ?? null;
            const record = titleId && seriesRecord(titleId, group, next, favoriteShows.get(seriesId));
            if (record) records.push(record);
        }
        return records;
    }

    /** One record per title the library has. Only small reads search the server for titles outside the index. */
    async function readTitles(ids: string[], signal: AbortSignal): Promise<LibraryItemRecord[]> {
        const unique = [...new Set(ids)].filter(id => titleKey(id));
        const lookup = unique.length <= LOOKUP_LIMIT;
        const found = await Promise.all(unique.map(async id => {
            const key = titleKey(id)!;
            const [movie, series] = await Promise.all([
                findItemId(session, "movie", key, signal, { lookup }),
                findItemId(session, "series", key, signal, { lookup }),
            ]);
            return { id, movie, series };
        }));
        const records: LibraryItemRecord[] = [];
        // One request reads the movies and the shows themselves, which carry the favorite flag.
        const itemIds = [...new Set(found.flatMap(title => [title.movie, title.series]).filter((id): id is string => !!id))];
        const byId = new Map(itemIds.length ? (await items(itemIds, signal)).map(item => [item.Id, item]) : []);
        for (const title of found) {
            const item = title.movie ? byId.get(title.movie) : undefined;
            if (item) records.push(movieRecord(title.id, item) ?? placeholder(title.id, "movie"));
        }
        await inBatches(found.filter(title => title.series), async title => {
            const record = seriesRecord(title.id, await episodes(title.series!, signal), undefined, byId.get(title.series!));
            records.push(record ?? placeholder(title.id, "series"));
        });
        return records;
    }

    async function writeTitle(record: LibraryItemRecord, signal: AbortSignal) {
        const key = titleKey(record._id);
        if (!key || (record.type !== "movie" && record.type !== "series")) return;
        const itemId = await findItemId(session, record.type, key, signal);
        if (!itemId) return;
        if (record.type === "movie") {
            const [item] = await items([itemId], signal);
            const update = item && movieUpdate(record, item);
            if (update) await setUserData(itemId, update, signal);
            return;
        }
        const [list, [series]] = await Promise.all([episodes(itemId, signal), saved(record) ? items([itemId], signal) : Promise.resolve([])]);
        const updates = [...seriesUpdates(record, list)].slice(0, MAX_UPDATES);
        // A show saved in another service becomes a favorite.
        if (series && !favorite(series)) updates.push([itemId, { IsFavorite: true }]);
        await inBatches(updates, ([episodeId, update]) => setUserData(episodeId, update, signal));
    }

    return {
        provider: "jellyfin",
        key: `jellyfin:${session.serverId}:${session.userId}`,
        readLibrary(ids) {
            return guard(() => ids === null
                ? readRecent(AbortSignal.timeout(RECENT_TIMEOUT_MS))
                : readTitles(ids, AbortSignal.timeout(READ_TIMEOUT_MS)));
        },
        writeLibrary(changes) {
            const signal = AbortSignal.timeout(WRITE_TIMEOUT_MS);
            return guard(async () => {
                const results = await Promise.allSettled(changes.map(record => writeTitle(record, signal)));
                const failed = results.find((result): result is PromiseRejectedResult => result.status === "rejected");
                if (failed) throw failed.reason;
            });
        },
    };
}
