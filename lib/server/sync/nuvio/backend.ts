import "server-only";
import type { StremioAddon } from "@/types/stremio";
import type { LibraryItemRecord, SyncBackend } from "../types";
import { inList, nuvioRpc, nuvioSelect } from "./api";
import { pullNuvioProfiles } from "./profiles";
import { FINISHED_RATIO } from "@/lib/playback-completion";
import type { NuvioSession } from "./session";

type ProgressRow = {
    content_id: string; content_type: string; video_id: string | null;
    season: number | null; episode: number | null;
    position: number; duration: number; last_watched: number;
};
type WatchedRow = { content_id: string; content_type: string; title: string | null; season: number | null; episode: number | null; watched_at: number };
type LibraryRow = { content_id: string; content_type: string; name: string | null; poster: string | null; poster_shape: string | null; added_at: number | null };
type AddonRow = { url: string; name: string | null; enabled: boolean | null; sort_order: number | null };

const PROGRESS_COLUMNS = "content_id,content_type,video_id,season,episode,position,duration,last_watched";
const WATCHED_COLUMNS = "content_id,content_type,title,season,episode,watched_at";
const LIBRARY_COLUMNS = "content_id,content_type,name,poster,poster_shape,added_at";
// Nuvio counts 90% as finished and records it as watched history, the same
// ratio Navigator uses.
const ID_CHUNK = 40;
const MANIFEST_TTL_MS = 10 * 60_000;

type Rows = { progress: ProgressRow[]; watched: WatchedRow[]; library: LibraryRow[] };

const manifests = new Map<string, { expires: number; addon: Promise<StremioAddon | null> }>();

/** Nuvio stores only add-on URLs. Load each manifest so add-ons work like
 * Stremio's collection. A manifest that fails is skipped, not deleted. */
function loadManifest(url: string): Promise<StremioAddon | null> {
    const cached = manifests.get(url);
    if (cached && cached.expires > Date.now()) return cached.addon;
    const addon = import("@/lib/addon-install").then(({ loadAddonForInstall }) => loadAddonForInstall(url))
        .catch(error => { console.error("Couldn’t load a Nuvio add-on manifest:", error); return null; });
    manifests.set(url, { expires: Date.now() + MANIFEST_TTL_MS, addon });
    if (manifests.size > 200) manifests.delete(manifests.keys().next().value!);
    return addon;
}

function chunks<T>(values: T[]): T[][] {
    const result: T[][] = [];
    for (let index = 0; index < values.length; index += ID_CHUNK) result.push(values.slice(index, index + ID_CHUNK));
    return result;
}

/** Splits `tt1:2:3` into season 2, episode 3 for title `tt1`. */
export function episodeOf(titleId: string, videoId: unknown): { season: number; episode: number } | null {
    if (typeof videoId !== "string") return null;
    const match = videoId.startsWith(`${titleId}:`) ? /^(\d+):(\d+)$/.exec(videoId.slice(titleId.length + 1))
        : /^__nuvio_episode__:(\d+):(\d+)$/.exec(videoId);
    return match ? { season: Number(match[1]), episode: Number(match[2]) } : null;
}

const iso = (ms: number | null | undefined) => typeof ms === "number" && ms > 0 ? new Date(ms).toISOString() : undefined;

/** Builds one Stremio-shaped record per title from Nuvio's per-row tables. */
export function toLibraryRecords({ progress, watched, library }: Rows): LibraryItemRecord[] {
    const titles = new Map<string, Rows>();
    const group = (type: string, id: string) => {
        const key = `${type}:${id}`;
        let rows = titles.get(key);
        if (!rows) titles.set(key, rows = { progress: [], watched: [], library: [] });
        return rows;
    };
    progress.forEach(row => group(row.content_type, row.content_id).progress.push(row));
    watched.forEach(row => group(row.content_type, row.content_id).watched.push(row));
    library.forEach(row => group(row.content_type, row.content_id).library.push(row));
    const records: LibraryItemRecord[] = [];
    for (const [key, rows] of titles) {
        const type = key.slice(0, key.indexOf(":"));
        const id = key.slice(type.length + 1);
        if (type !== "movie" && type !== "series") continue;
        const latest = rows.progress.reduce<ProgressRow | null>((best, row) => !best || row.last_watched > best.last_watched ? row : best, null);
        const saved = rows.library[0];
        const movieWatched = type === "movie" && rows.watched.some(row => row.season === null);
        const episodes = type === "series" ? rows.watched.filter(row => row.season !== null && row.episode !== null)
            .map(row => `${id}:${row.season}:${row.episode}`) : [];
        const finished = !!latest && latest.duration > 0 && latest.position >= latest.duration * FINISHED_RATIO;
        let videoId = latest?.video_id || null;
        if (type === "series" && latest && latest.season !== null && latest.episode !== null
            && (!videoId || !videoId.startsWith(`${id}:`))) videoId = `${id}:${latest.season}:${latest.episode}`;
        const modified = Math.max(latest?.last_watched ?? 0, ...rows.watched.map(row => row.watched_at || 0), saved?.added_at ?? 0);
        const lastWatched = Math.max(latest?.last_watched ?? 0, ...rows.watched.map(row => row.watched_at || 0));
        records.push({
            _id: id, type,
            name: saved?.name || rows.watched.find(row => row.season === null)?.title || "",
            poster: saved?.poster || null,
            posterShape: saved?.poster_shape?.toLowerCase() || "poster",
            removed: !saved, temp: !saved,
            ...(iso(saved?.added_at) ? { _ctime: iso(saved?.added_at) } : {}),
            _mtime: iso(modified) ?? new Date(0).toISOString(),
            state: {
                lastWatched: iso(lastWatched) ?? null,
                timeOffset: latest && !finished ? Math.max(0, Math.round(latest.position)) : 0,
                duration: latest ? Math.max(0, Math.round(latest.duration)) : 0,
                video_id: type === "movie" ? (latest ? id : null) : videoId,
                flaggedWatched: movieWatched || (finished && type === "movie") ? 1 : 0,
                timesWatched: movieWatched ? 1 : 0,
                ...(type === "series" ? { watchedVideoIds: episodes } : {}),
            },
        });
    }
    return records;
}

export function nuvioBackend(session: NuvioSession): SyncBackend {
    const token = session.accessToken;
    const profile = session.profileId;
    const origin = `navigator-${session.user.id.replace(/[^\w-]/g, "").slice(0, 36)}`;

    async function readRows(ids: string[] | null): Promise<Rows> {
        if (ids === null) {
            // Continue Watching only needs recent progress and saved titles.
            const [progress, library] = await Promise.all([
                nuvioRpc<ProgressRow[]>(token, "sync_pull_watch_progress", { p_profile_id: profile, p_limit: 200 }),
                nuvioRpc<LibraryRow[]>(token, "sync_pull_library", { p_profile_id: profile, p_limit: 500, p_offset: 0 }),
            ]);
            return { progress: Array.isArray(progress) ? progress : [], watched: [], library: Array.isArray(library) ? library : [] };
        }
        const unique = [...new Set(ids)].filter(Boolean);
        const parts = await Promise.all(chunks(unique).map(async batch => {
            const filter = { profile_id: `eq.${profile}`, content_id: inList(batch) };
            const [progress, watched, library] = await Promise.all([
                nuvioSelect<ProgressRow>(token, "watch_progress", { select: PROGRESS_COLUMNS, ...filter }),
                nuvioSelect<WatchedRow>(token, "watched_items", { select: WATCHED_COLUMNS, ...filter }),
                nuvioSelect<LibraryRow>(token, "library_items", { select: LIBRARY_COLUMNS, ...filter }),
            ]);
            return { progress, watched, library };
        }));
        return {
            progress: parts.flatMap(part => part.progress),
            watched: parts.flatMap(part => part.watched),
            library: parts.flatMap(part => part.library),
        };
    }

    /** Profiles can share profile 1's add-ons, like the Nuvio apps do. */
    async function addonProfile() {
        if (profile === 1) return 1;
        const rows = await pullNuvioProfiles(session);
        return rows.find(row => row.profile_index === profile)?.uses_primary_addons ? 1 : profile;
    }

    async function addonRows(profileId: number) {
        return nuvioSelect<AddonRow>(token, "addons", { select: "url,name,enabled,sort_order", profile_id: `eq.${profileId}`, order: "sort_order" });
    }

    async function visibleAddons(rows: AddonRow[]) {
        const loaded = await Promise.all(rows.map(row => row.enabled === false ? null : loadManifest(row.url)));
        return loaded.filter((addon): addon is StremioAddon => !!addon);
    }

    return {
        provider: "nuvio",
        key: `nuvio:${session.user.id}:${profile}`,
        async readAddons() {
            return visibleAddons(await addonRows(await addonProfile()));
        },
        async writeAddons(addons) {
            // The push replaces the whole list. Keep disabled add-ons and any
            // whose manifest failed to load, since Navigator never showed them.
            const profileId = await addonProfile();
            const rows = await addonRows(profileId);
            const shown = new Set((await visibleAddons(rows)).map(addon => addon.transportUrl));
            const wanted = new Set(addons.map(addon => addon.transportUrl));
            const hidden = rows.filter(row => !shown.has(row.url) && !wanted.has(row.url));
            const next = [
                ...addons.map(addon => ({ url: addon.transportUrl, name: addon.manifest.name || rows.find(row => row.url === addon.transportUrl)?.name || addon.manifest.id, enabled: true })),
                ...hidden.map(row => ({ url: row.url, name: row.name ?? undefined, enabled: row.enabled !== false })),
            ].map((addon, index) => ({ ...addon, sort_order: index }));
            await nuvioRpc(token, "sync_push_addons", { p_profile_id: profileId, p_addons: next });
        },
        async readLibrary(ids) {
            return toLibraryRecords(await readRows(ids));
        },
        async writeLibrary(changes) {
            const titles = changes.filter(item => item.type === "movie" || item.type === "series");
            if (!titles.length) return;
            const current = await readRows(titles.map(item => item._id));
            const progressPush: Record<string, unknown>[] = [];
            const progressDelete: string[] = [];
            const watchedPush: Record<string, unknown>[] = [];
            const watchedDelete: Record<string, unknown>[] = [];
            const libraryPush: Record<string, unknown>[] = [];

            for (const item of titles) {
                const id = item._id, type = item.type, state = item.state ?? {};
                const change = item.navigatorChange ?? {};
                const rows = {
                    progress: current.progress.filter(row => row.content_id === id && row.content_type === type),
                    watched: current.watched.filter(row => row.content_id === id && row.content_type === type),
                    library: current.library.filter(row => row.content_id === id && row.content_type === type),
                };
                const now = Date.now();
                const lastWatched = Date.parse(String(state.lastWatched ?? "")) || Date.parse(item._mtime ?? "") || now;
                const offset = Math.max(0, Math.round(Number(state.timeOffset) || 0));
                const duration = Math.max(0, Math.round(Number(state.duration) || 0));
                const episode = type === "series" ? episodeOf(id, state.video_id) : null;
                const progressKey = episode ? `${id}_s${episode.season}e${episode.episode}` : id;

                // Resume position.
                if (change.clearProgress) {
                    for (const row of rows.progress) progressDelete.push(row.season !== null && row.episode !== null ? `${id}_s${row.season}e${row.episode}` : id);
                } else if (type === "movie" || episode) {
                    const existing = rows.progress.find(row => (episode ? row.season === episode.season && row.episode === episode.episode : row.season === null));
                    if (offset > 0) {
                        if (!existing || existing.position !== offset || lastWatched > existing.last_watched) progressPush.push({
                            content_id: id, content_type: type, video_id: type === "movie" ? id : state.video_id,
                            ...(episode ?? {}), position: offset, duration, last_watched: lastWatched,
                        });
                    } else if (existing && lastWatched >= existing.last_watched) {
                        // Stremio clears the offset when a video finishes or restarts.
                        progressDelete.push(progressKey);
                    }
                }

                // Watched history. Merged reads only ever add history, so a
                // removal happens only when the user asked for it.
                if (type === "movie") {
                    const has = rows.watched.some(row => row.season === null);
                    if (change.unwatchedMovie) { if (has) watchedDelete.push({ content_id: id }); }
                    else if (Number(state.flaggedWatched) > 0 && !has) {
                        watchedPush.push({ content_id: id, content_type: type, title: item.name || undefined, watched_at: lastWatched });
                    }
                } else {
                    const have = new Set(rows.watched.filter(row => row.season !== null).map(row => `${id}:${row.season}:${row.episode}`));
                    const listed = Array.isArray(state.watchedVideoIds) ? state.watchedVideoIds : [];
                    const removed = new Set(change.unwatchedVideoIds ?? []);
                    for (const videoId of listed) {
                        const parsed = episodeOf(id, videoId);
                        if (parsed && !have.has(videoId) && !removed.has(videoId)) {
                            watchedPush.push({ content_id: id, content_type: type, title: item.name || undefined, ...parsed, watched_at: lastWatched });
                        }
                    }
                    for (const videoId of removed) {
                        const parsed = episodeOf(id, videoId);
                        if (parsed && have.has(videoId)) watchedDelete.push({ content_id: id, ...parsed });
                    }
                }

                // Library membership. Navigator never removes a saved title.
                if (item.removed === false && !item.temp && !rows.library.length && item.name) {
                    libraryPush.push({
                        content_id: id, content_type: type, name: item.name,
                        ...(typeof item.poster === "string" && item.poster ? { poster: item.poster } : {}),
                        poster_shape: (item.posterShape || "poster").toUpperCase(),
                        added_at: Date.parse(item._ctime ?? "") || now,
                    });
                }
            }

            // Deletes go first, so a same-request push is not undone.
            await Promise.all([
                progressDelete.length ? nuvioRpc(token, "sync_delete_watch_progress", { p_profile_id: profile, p_keys: [...new Set(progressDelete)] }) : null,
                watchedDelete.length ? nuvioRpc(token, "sync_delete_watched_items", { p_profile_id: profile, p_keys: watchedDelete }) : null,
            ]);
            await Promise.all([
                progressPush.length ? nuvioRpc(token, "sync_push_watch_progress", { p_profile_id: profile, p_entries: progressPush }) : null,
                watchedPush.length ? nuvioRpc(token, "sync_push_watched_items", { p_profile_id: profile, p_items: watchedPush }) : null,
                libraryPush.length ? nuvioRpc(token, "sync_push_library_items", { p_profile_id: profile, p_items: libraryPush, p_origin_client_id: origin }) : null,
            ]);
        },
    };
}
