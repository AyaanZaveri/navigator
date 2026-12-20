import { Suspense } from "react";
import { ContinueWatchingSection } from "@/components/home-continue-watching";
import { HomeFeatured, HomeHeroSkeleton } from "@/components/home-hero";
import { HomeInitialPalette } from "@/components/home-palette-provider";
import { MediaSection } from "@/components/media-section";
import { MediaSectionSkeleton } from "@/components/media-section-skeleton";
import { JellyfinNextUp } from "@/components/jellyfin-next-up";
import { JellyfinHomeUnavailable } from "@/components/jellyfin-home-unavailable";
import { mediaArtwork } from "@/lib/artwork";
import { hasTMDBDiscovery } from "@/lib/discovery";
import { selectHomeHeroItems } from "@/lib/home-hero";
import { enrichHomeHeroItems } from "@/lib/server/home-hero";
import {
    loadJellyfinLibraries, loadJellyfinLibraryRow, loadJellyfinNextUp, loadJellyfinRecentlyAdded,
} from "@/lib/server/jellyfin/library";
import type { JellyfinSession } from "@/lib/server/jellyfin/session";
import { isMergedLibrary, type JellyfinLibrary } from "@/lib/jellyfin-library";
import type { MediaItem } from "@/types/stremio";
import homeStyles from "@/app/(main)/home-page.module.css";

async function NextUpRow({ items }: { items: Promise<MediaItem[] | null> }) {
    const loaded = await items;
    return loaded?.length ? <JellyfinNextUp items={loaded} /> : null;
}

async function RecentRow({ items }: { items: Promise<MediaItem[] | null> }) {
    const loaded = await items;
    if (!loaded?.length) return null;
    const artwork = mediaArtwork(loaded[0]);
    return <>
        <HomeInitialPalette primary={artwork.poster} fallback={artwork.background} />
        <MediaSection sectionName="Recently added" mediaItems={loaded} />
    </>;
}

async function LibraryRow({ session, library }: { session: JellyfinSession; library: JellyfinLibrary }) {
    const items = await loadJellyfinLibraryRow(session, library).catch(() => null);
    if (!items?.length) return null;
    return <MediaSection sectionName={library.name} mediaItems={items} href={`/libraries/${encodeURIComponent(library.id)}`} />;
}

async function LibraryRows({ session, libraries, recent }: {
    session: JellyfinSession; libraries: Promise<JellyfinLibrary[] | null>; recent: Promise<MediaItem[] | null>;
}) {
    const [loaded, recentItems] = await Promise.all([libraries, recent]);
    // Neither the libraries nor the newest titles came back: the server is not answering.
    if (!loaded && !recentItems) return <JellyfinHomeUnavailable />;
    // The merged "Movies" and "TV shows" chips belong to the Libraries page only.
    const rows = (loaded ?? []).filter(library => !isMergedLibrary(library.id));
    if (!rows.length && !recentItems?.length) return <section className="relative z-10 mb-8">
        <h2 className="mb-2 text-xl sm:text-2xl font-semibold">Your library is empty</h2>
        <p className="text-sm text-muted-foreground">Add movies or TV shows to your Jellyfin server, then they show here.</p>
    </section>;
    return rows.map(library => <Suspense key={library.id} fallback={<MediaSectionSkeleton sectionName={library.name} />}>
        <LibraryRow session={session} library={library} />
    </Suspense>);
}

/**
 * Home for a person signed in to Jellyfin alone: rows from their own server
 * instead of the public catalogs, as the Swift app's Home does. Every title
 * here can play from the server.
 */
export function JellyfinHome({ session }: { session: JellyfinSession }) {
    const libraries = loadJellyfinLibraries(session).catch(() => null);
    const recent = loadJellyfinRecentlyAdded(session).catch(() => null);
    const nextUp = loadJellyfinNextUp(session).catch(() => null);
    const hero = recent.then(async items => {
        if (!items) return null;
        return enrichHomeHeroItems(selectHomeHeroItems([{ items }]), await hasTMDBDiscovery() ? "tmdb" : "cinemeta");
    }).catch(() => null);

    return <div data-home-page className={homeStyles.page}>
        <h1 className="sr-only">Home</h1>
        <Suspense fallback={<HomeHeroSkeleton />}>
            <HomeFeatured items={hero} />
        </Suspense>
        <div className={homeStyles.rows}>
            <ContinueWatchingSection />
            <Suspense fallback={null}><NextUpRow items={nextUp} /></Suspense>
            <Suspense fallback={<MediaSectionSkeleton sectionName="Recently added" />}><RecentRow items={recent} /></Suspense>
            <Suspense fallback={<MediaSectionSkeleton />}>
                <LibraryRows session={session} libraries={libraries} recent={recent} />
            </Suspense>
        </div>
    </div>;
}
