import { redirect } from "next/navigation";
import { getAuthData } from "@/lib/server/auth";
import { loadJellyfinLibraries } from "@/lib/server/jellyfin/library";
import { JellyfinLibrariesMessage } from "@/components/jellyfin-libraries";

/** Opens the first Jellyfin library. */
export default async function LibrariesPage() {
    const session = await getAuthData().catch(() => null);
    if (!session?.jellyfin) redirect("/");
    const libraries = await loadJellyfinLibraries(session.jellyfin).catch(() => null);
    if (libraries?.length) redirect(`/libraries/${encodeURIComponent(libraries[0].id)}`);
    return libraries
        ? <JellyfinLibrariesMessage title="No movie or TV libraries" hint="Add a Movies or TV Shows library on your Jellyfin server." />
        : <JellyfinLibrariesMessage title="Couldn’t load your libraries" hint="Check that your Jellyfin server is on, then try again." retry />;
}
