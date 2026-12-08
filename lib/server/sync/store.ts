import "server-only";
import type { StremioAddon } from "@/types/stremio";
import { getAuthData } from "@/lib/server/auth";
import { readAll, readMirrors, writeAll } from "./fanout";
import { mergeAddons, mergeLibraryItems } from "./merge";
import type { LibraryItemRecord, SyncBackend } from "./types";

export async function syncBackends(): Promise<SyncBackend[]> {
    return (await getAuthData()).backends;
}

/** Accounts and Jellyfin act as one library. A read combines them all, and a
 * write goes to each. An account must answer. Jellyfin is best effort. */
export async function readLibrary(ids: string[] | null): Promise<LibraryItemRecord[]> {
    const { backends, libraryMirrors = [] } = await getAuthData();
    const [accounts, mirrors] = await Promise.all([
        readAll(backends, backend => backend.readLibrary(ids)),
        readMirrors(libraryMirrors, backend => backend.readLibrary(ids)),
    ]);
    return mergeLibraryItems([...accounts, ...mirrors]);
}

export async function writeLibrary(changes: LibraryItemRecord[]): Promise<void> {
    if (!changes.length) return;
    const { backends, libraryMirrors = [] } = await getAuthData();
    // The primary account stays first, so its result decides success.
    await writeAll([...backends, ...libraryMirrors], backend => backend.writeLibrary(changes));
}

export async function readAddons(): Promise<StremioAddon[]> {
    const backends = await syncBackends();
    return mergeAddons(await readAll(backends, backend => backend.readAddons()));
}
