import "server-only";
import { createHash } from "node:crypto";
import type { StremioAddon } from "@/types/stremio";

const INSTANCE_PREFIX = "instance:";

function instanceId(addon: StremioAddon): string {
    return INSTANCE_PREFIX + createHash("sha256").update(addon.transportUrl).digest("hex");
}

/** Configured copies of an add-on can have the same manifest ID but different
 * transport URLs and results. Preserve unique IDs for older consumers; use
 * opaque, stable instance IDs when a manifest ID is missing or shared. */
export function streamAddonIdentities(addons: StremioAddon[]) {
    const counts = new Map<string, number>();
    for (const { manifest } of addons) {
        if (manifest.id) counts.set(manifest.id, (counts.get(manifest.id) ?? 0) + 1);
    }
    return addons.map(addon => {
        const id = addon.manifest.id;
        return {
            addon,
            id: id && counts.get(id) === 1 && !id.startsWith(INSTANCE_PREFIX) ? id : instanceId(addon),
        };
    });
}

/** Only look up installed configurations. Accept older IDs and keep previously
 * listed instance IDs usable even if the other copy has since been removed. */
export function findStreamAddon(addons: StremioAddon[], id: string): StremioAddon | undefined {
    if (id.startsWith(INSTANCE_PREFIX)) {
        const instance = addons.find(addon => instanceId(addon) === id);
        if (instance) return instance;
    }
    return addons.find(addon => (addon.manifest.id || addon.transportUrl) === id);
}
