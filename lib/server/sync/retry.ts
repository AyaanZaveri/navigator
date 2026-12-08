import "server-only";
import { libraryItemModified } from "./merge";
import type { LibraryBackend, LibraryChange, LibraryItemRecord } from "./types";

/** Each service that misses a change gets it again on its own schedule: after 30 seconds, 2, 10 and 30 minutes. */
export const RETRY_DELAYS_MS = [30_000, 120_000, 600_000, 1_800_000] as const;
const MAX_PENDING = 500;

type Pending = { backend: LibraryBackend; change: LibraryItemRecord; attempt: number; timer?: ReturnType<typeof setTimeout> };
const pending = new Map<string, Pending>();

const keyOf = (backend: LibraryBackend, change: LibraryItemRecord) => `${backend.key}|${change.type}:${change._id}`;

/** A newer change replaces an older one, but keeps the older one's explicit removals. They are
 * instructions, not state, so a later progress report does not repeat them. */
export function combineChanges(newer: LibraryItemRecord, older: LibraryItemRecord): LibraryItemRecord {
    const before = older.navigatorChange, now = newer.navigatorChange ?? {};
    if (!before) return newer;
    const state = newer.state ?? {};
    const watchedAgain = new Set(Array.isArray(state.watchedVideoIds) ? state.watchedVideoIds : []);
    const unwatched = [...new Set([...(before.unwatchedVideoIds ?? []), ...(now.unwatchedVideoIds ?? [])])]
        .filter(id => now.unwatchedVideoIds?.includes(id) || !watchedAgain.has(id));
    const change: LibraryChange = {
        // Playing again after removing a title from Continue Watching starts a new resume point.
        ...(now.clearProgress || (before.clearProgress && !(Number(state.timeOffset) > 0)) ? { clearProgress: true } : {}),
        ...(now.unwatchedMovie || (before.unwatchedMovie && !(Number(state.flaggedWatched) > 0)) ? { unwatchedMovie: true } : {}),
        ...(unwatched.length ? { unwatchedVideoIds: unwatched } : {}),
    };
    return { ...newer, ...(Object.keys(change).length ? { navigatorChange: change } : { navigatorChange: undefined }) };
}

/** The changes to send a service, with any it is still waiting for folded in. */
export function withPending(backend: LibraryBackend, changes: LibraryItemRecord[]): LibraryItemRecord[] {
    return changes.map(change => {
        const waiting = pending.get(keyOf(backend, change));
        return waiting ? combineChanges(change, waiting.change) : change;
    });
}

/** The service has these changes now. Nothing for those titles needs a retry. */
export function delivered(backend: LibraryBackend, changes: LibraryItemRecord[]) {
    for (const change of changes) {
        const key = keyOf(backend, change);
        clearTimeout(pending.get(key)?.timer);
        pending.delete(key);
    }
}

/** Schedules another try for a service that missed these changes. */
export function retryLater(backend: LibraryBackend, changes: LibraryItemRecord[], attempt = 0) {
    for (const change of changes) {
        const key = keyOf(backend, change);
        const waiting = pending.get(key);
        clearTimeout(waiting?.timer);
        pending.delete(key);
        if (attempt >= RETRY_DELAYS_MS.length) {
            console.error(`Couldn’t update ${backend.provider} after ${attempt} tries`);
            continue;
        }
        const entry: Pending = { backend, change: waiting ? combineChanges(change, waiting.change) : change, attempt };
        entry.timer = setTimeout(() => void retry(key, entry), RETRY_DELAYS_MS[attempt]);
        // A waiting retry must not keep a server process alive.
        (entry.timer as { unref?: () => void }).unref?.();
        pending.set(key, entry);
        if (pending.size > MAX_PENDING) {
            const [oldest, value] = pending.entries().next().value!;
            clearTimeout(value.timer);
            pending.delete(oldest);
        }
    }
}

async function retry(key: string, entry: Pending) {
    if (pending.get(key) !== entry) return;
    pending.delete(key);
    const { backend, change, attempt } = entry;
    try {
        const current = (await backend.readLibrary([change._id]))
            .find(record => record.type === change.type && (record._id ?? record.id) === change._id);
        // The service changed the title since, for example in its own app. Its newer data wins,
        // but an explicit removal from Navigator still applies.
        if (current && libraryItemModified(current) > libraryItemModified(change)) {
            if (!change.navigatorChange) return;
            await backend.writeLibrary([{ ...current, navigatorChange: change.navigatorChange }]);
            return;
        }
        await backend.writeLibrary([change]);
    } catch {
        retryLater(backend, [change], attempt + 1);
    }
}

/** For tests: the titles waiting for each service. */
export function pendingRetries() {
    return [...pending.entries()].map(([key, entry]) => ({ key, attempt: entry.attempt, change: entry.change }));
}
