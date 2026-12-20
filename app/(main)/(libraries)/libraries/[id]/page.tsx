import { notFound, redirect } from "next/navigation";
import { getAuthData } from "@/lib/server/auth";
import { JellyfinLibraryNotFound, loadJellyfinLibraryPage } from "@/lib/server/jellyfin/library";
import { INITIAL_LIBRARY_QUERY } from "@/lib/library-page";
import { LibraryMediaList } from "@/components/library-media-list";
import { LibrariesMessage } from "@/components/library-chips";

/** One Jellyfin library as a grid the person can search and sort, with every library above it. */
export default async function JellyfinLibraryPage({ params }: { params: Promise<{ id: string }> }) {
    const { id: encoded } = await params;
    let id: string;
    try { id = decodeURIComponent(encoded); } catch { notFound(); }
    const session = await getAuthData().catch(() => null);
    if (!session?.jellyfin) redirect("/");
    const page = await loadJellyfinLibraryPage(session.jellyfin, id, INITIAL_LIBRARY_QUERY).catch(error => {
        if (error instanceof JellyfinLibraryNotFound) notFound();
        return null;
    });
    if (!page) return <LibrariesMessage title="Couldn’t load this library" hint="Check that your Jellyfin server is on, then try again." retry />;
    const { library, ...initialPage } = page;

    // The shared layout draws the frame and the chip row above this.
    return (
        <>
            <div>
                <h1 className="mb-1 text-3xl font-semibold text-foreground font-poppins">{library.name}</h1>
                {/* Over the page gradient, muted text falls below 4.5:1, so the count uses 80% foreground. */}
                <p className="text-sm font-medium tabular-nums text-foreground/80">
                    {initialPage.totalLibraryCount} {initialPage.totalLibraryCount === 1 ? "title" : "titles"}
                </p>
            </div>
            <LibraryMediaList key={library.id} initialPage={initialPage} source={{ jellyfin: library.id }} />
        </>
    );
}
