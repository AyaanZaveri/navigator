import "server-only";
import { createHash } from "node:crypto";
import type { StremioAddon } from "@/types/stremio";
import { SyncRequestError, type LibraryItemRecord, type SyncBackend } from "../types";
import { stremioRequest } from "./api";

export function stremioBackend(authKey: string): SyncBackend {
    return {
        provider: "stremio",
        key: `stremio:${createHash("sha256").update(authKey).digest("hex").slice(0, 32)}`,
        async readAddons() {
            const result = await stremioRequest(authKey, "AddonCollectionGet", { update: true }, 8_000);
            if (!Array.isArray(result?.addons) || !result.addons.every((addon: StremioAddon) =>
                addon && typeof addon.transportUrl === "string" && addon.manifest && typeof addon.manifest.id === "string")) {
                throw new SyncRequestError("Invalid add-on collection response");
            }
            return result.addons;
        },
        async writeAddons(addons) {
            const result = await stremioRequest(authKey, "AddonCollectionSet", { addons }, 15_000);
            if (result?.success !== true) throw new SyncRequestError("Stremio did not confirm the add-on change");
        },
        async readLibrary(ids) {
            const result = await stremioRequest(authKey, "DatastoreGet", { collection: "libraryItem", ids: ids ?? [], all: ids === null });
            if (!Array.isArray(result)) throw new SyncRequestError("Invalid library response");
            return result as LibraryItemRecord[];
        },
        async writeLibrary(changes) {
            // Episode ID lists are Navigator's bridge for row-based backends.
            // Stremio keeps the same history in its own bitfield.
            changes = changes.map(({ navigatorChange: _change, ...item }) => {
                if (!item.state || !("watchedVideoIds" in item.state)) return item;
                const { watchedVideoIds: _ids, ...state } = item.state;
                return { ...item, state };
            });
            const result = await stremioRequest(authKey, "DatastorePut", { collection: "libraryItem", changes });
            if (result !== true && result?.success !== true) throw new SyncRequestError("Stremio did not confirm the library change");
        },
    };
}
