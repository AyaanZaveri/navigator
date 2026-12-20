import { redirect } from "next/navigation";
import { getAuthData } from "@/lib/server/auth";
import { loadLibraryLinks } from "@/lib/server/library-links";
import { LibrariesMessage } from "@/components/library-chips";

/** Opens the first library: a Jellyfin library if one is connected, else an add-on's catalogs. */
export default async function LibrariesPage() {
    const session = await getAuthData().catch(() => null);
    if (!session || (!session.jellyfin && !session.backends.length)) redirect("/");
    const { links, jellyfinFailed } = await loadLibraryLinks(session);
    if (links.length) redirect(links[0].href);
    if (jellyfinFailed) return <LibrariesMessage title="Couldn’t load your libraries" hint="Check that your Jellyfin server is on, then try again." retry />;
    return session.jellyfin
        ? <LibrariesMessage title="No movie or TV libraries" hint="Add a Movies or TV Shows library on your Jellyfin server." />
        : <LibrariesMessage title="No libraries yet" hint="Install an add-on with catalogs from Add-ons to browse it here." />;
}
