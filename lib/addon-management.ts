import "server-only";
import { createHash } from "node:crypto";
import type { StremioAddon } from "@/types/stremio";
import { readAll, writeAll } from "@/lib/server/sync/fanout";
import { mergeAddons } from "@/lib/server/sync/merge";
import type { SyncBackend } from "@/lib/server/sync/types";

const pending = new Map<string, Promise<unknown>>();

export function addonKey(transportUrl: string) {
    return createHash("sha256").update(transportUrl).digest("hex");
}

export function addonLinks(addon: StremioAddon) {
    const url = new URL(addon.transportUrl.replace(/^stremio:\/\//iu, "https://"));
    if (!["https:", "http:"].includes(url.protocol) || url.username || url.password) {
        throw new Error("This add-on does not support web links");
    }
    const shareUrl = url.toString();
    let configureUrl: string | null = null;
    if ((addon.manifest.behaviorHints?.configurable || addon.manifest.behaviorHints?.configurationRequired)
        && /\/manifest\.json$/u.test(url.pathname)) {
        url.pathname = url.pathname.replace(/manifest\.json$/u, "configure");
        url.hash = "";
        configureUrl = url.toString();
    }
    return { shareUrl, configureUrl };
}

function friendly(error: unknown, fallback: string): never {
    if (error instanceof Error && /^(This |Stremio did|Nuvio did)/u.test(error.message)) throw error;
    throw new Error(fallback);
}

async function readOne(backend: SyncBackend) {
    try { return await backend.readAddons(); }
    catch (error) { friendly(error, "Couldn’t load your add-ons. Reload to try again."); }
}

/** The add-ons of every signed-in account, without duplicates. */
export async function readAddonCollection(backends: SyncBackend[]): Promise<StremioAddon[]> {
    // Jellyfin has no add-ons. With only Jellyfin signed in, the collection is empty.
    if (!backends.length) return [];
    return mergeAddons(await readAll(backends, readOne));
}

export function findInstalledAddon(addons: StremioAddon[], key: string) {
    const addon = addons.find((item) => addonKey(item.transportUrl) === key);
    if (!addon) throw new Error("This add-on is no longer installed. Reload the page.");
    return addon;
}

/** Collection writes replace the whole list. Serialize this server's writes
 * per account and read fresh each time. `change` returns null for no change. */
async function updateCollection(backends: SyncBackend[], change: (_addons: StremioAddon[]) => StremioAddon[] | null, verb: string) {
    if (!backends.length) throw new Error("Add-ons are saved to a Stremio or Nuvio account. Sign in to one in Settings, under Accounts.");
    await writeAll(backends, async backend => {
        const previous = pending.get(backend.key) ?? Promise.resolve();
        const operation = previous.catch(() => {}).then(async () => {
            const next = change(await readOne(backend));
            if (!next) return;
            try { await backend.writeAddons(next); }
            catch (error) { friendly(error, `Couldn’t ${verb} the add-on. Try again.`); }
        });
        pending.set(backend.key, operation);
        try { await operation; }
        finally { if (pending.get(backend.key) === operation) pending.delete(backend.key); }
    });
}

export async function removeInstalledAddon(backends: SyncBackend[], key: string) {
    const addon = findInstalledAddon(await readAddonCollection(backends), key);
    if (addon.flags?.protected) throw new Error("This protected Stremio add-on cannot be uninstalled");
    await updateCollection(backends, addons => {
        const remaining = addons.filter((item) => item.transportUrl !== addon.transportUrl);
        return remaining.length === addons.length ? null : remaining;
    }, "uninstall");
}

export async function addInstalledAddon(backends: SyncBackend[], addon: StremioAddon) {
    if ((await readAddonCollection(backends)).some(item => item.transportUrl === addon.transportUrl)) {
        throw new Error("This add-on is already installed");
    }
    await updateCollection(backends, addons => addons.some(item => item.transportUrl === addon.transportUrl)
        ? null : [...addons, addon], "install");
}
