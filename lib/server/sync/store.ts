import "server-only";
import type { StremioAddon } from "@/types/stremio";
import { getAuthData } from "@/lib/server/auth";
import { readAll, writeAll } from "./fanout";
import { mergeAddons, mergeLibraryItems } from "./merge";
import type { LibraryItemRecord, SyncBackend } from "./types";

export async function syncBackends(): Promise<SyncBackend[]> {
    return (await getAuthData()).backends;
}

export async function readLibrary(ids: string[] | null): Promise<LibraryItemRecord[]> {
    const backends = await syncBackends();
    return mergeLibraryItems(await readAll(backends, backend => backend.readLibrary(ids)));
}

export async function writeLibrary(changes: LibraryItemRecord[]): Promise<void> {
    if (!changes.length) return;
    await writeAll(await syncBackends(), backend => backend.writeLibrary(changes));
}

export async function readAddons(): Promise<StremioAddon[]> {
    const backends = await syncBackends();
    return mergeAddons(await readAll(backends, backend => backend.readAddons()));
}
