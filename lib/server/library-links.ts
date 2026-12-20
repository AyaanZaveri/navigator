import "server-only";
import type { AccountSession } from "@/lib/server/auth";
import { loadJellyfinLibraries } from "@/lib/server/jellyfin/library";
import { getUserLibraries } from "@/app/actions/utils";

/** One library in the chip row: a Jellyfin library or an add-on's catalogs. */
export interface LibraryLink { name: string; href: string }

export function addonLibraryHref(transportUrl: string) {
    return `/library/${encodeURIComponent(transportUrl)}`;
}

export function jellyfinLibraryHref(id: string) {
    return `/libraries/${encodeURIComponent(id)}`;
}

/** Every library the account can browse. Jellyfin libraries come first, then add-on catalogs.
 * `jellyfinFailed` is set when a connected Jellyfin server did not answer. */
export async function loadLibraryLinks(session: AccountSession): Promise<{ links: LibraryLink[]; jellyfinFailed: boolean }> {
    const [jellyfin, addons] = await Promise.all([
        session.jellyfin ? loadJellyfinLibraries(session.jellyfin).catch(() => null) : Promise.resolve([]),
        // Jellyfin-only accounts have no add-ons, so this returns nothing for them.
        session.backends.length ? getUserLibraries() : Promise.resolve([]),
    ]);
    return {
        links: [
            ...(jellyfin ?? []).map(library => ({ name: library.name, href: jellyfinLibraryHref(library.id) })),
            ...addons.map(library => ({ name: library.Name, href: addonLibraryHref(library.Id) })),
        ],
        jellyfinFailed: jellyfin === null,
    };
}
