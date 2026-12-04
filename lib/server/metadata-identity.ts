import "server-only";
import { cache } from "react";
import { getAuthData } from "./auth";
import { getInstalledAddons } from "@/app/actions/auth";
import { getTMDBToken } from "@/lib/tmdb-credentials";
import { getMDBListKey } from "@/lib/mdblist-credentials";
import { opaqueMetadataIdentity } from "./metadata-cache";
import { getMetadataProvider, getPreferAddonMetadata } from "./metadata-provider";

export const metadataIdentity = cache(async () => {
    const session = await getAuthData().catch(() => null);
    const [addons, token, provider, mdbKey, preferAddonMetadata] = await Promise.all([
        session ? getInstalledAddons() : Promise.resolve([]), getTMDBToken(), getMetadataProvider(), getMDBListKey(), session ? getPreferAddonMetadata() : false,
    ]);
    const scope = session ? `${session.user._id}:${session.scopeKey}` : "anonymous";
    return {
        scope, provider, preferAddonMetadata, tmdbConfigured: Boolean(token),
        revision: opaqueMetadataIdentity([scope, addons.map(addon => [addon.transportUrl, addon.manifest.id]), token, provider, mdbKey, preferAddonMetadata, "en-US"]),
    };
});
