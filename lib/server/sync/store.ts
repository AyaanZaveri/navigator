import "server-only";
import type { StremioAddon } from "@/types/stremio";
import { getAuthData } from "@/lib/server/auth";
import { readAll, readMirrors, writeAll } from "./fanout";
import { mergeAddons, mergeLibraryItems } from "./merge";
import type { LibraryBackend, LibraryItemRecord, SyncBackend } from "./types";

export async function syncBackends(): Promise<SyncBackend[]> {
    return (await getAuthData()).backends;
}

/** With an account signed in, the accounts must answer and Jellyfin is best effort.
 * With only Jellyfin signed in, Jellyfin is the library. */
function libraryBackends({ backends, libraryMirrors = [] }: { backends: SyncBackend[]; libraryMirrors?: LibraryBackend[] }) {
    return backends.length ? { required: backends as LibraryBackend[], optional: libraryMirrors } : { required: libraryMirrors, optional: [] };
}

/** Accounts and Jellyfin act as one library. A read combines them all, and a
 * write goes to each. An account must answer. Jellyfin is best effort. */
export async function readLibrary(ids: string[] | null): Promise<LibraryItemRecord[]> {
    const { required, optional } = libraryBackends(await getAuthData());
    const [accounts, mirrors] = await Promise.all([
        readAll(required, backend => backend.readLibrary(ids)),
        readMirrors(optional, backend => backend.readLibrary(ids)),
    ]);
    return mergeLibraryItems([...accounts, ...mirrors]);
}

export async function writeLibrary(changes: LibraryItemRecord[]): Promise<void> {
    if (!changes.length) return;
    const { required, optional } = libraryBackends(await getAuthData());
    // The primary service stays first, so its result decides success.
    await writeAll([...required, ...optional], backend => backend.writeLibrary(changes));
}

export async function readAddons(): Promise<StremioAddon[]> {
    const backends = await syncBackends();
    return mergeAddons(await readAll(backends, backend => backend.readAddons()));
}
