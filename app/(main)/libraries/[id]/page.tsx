import { notFound, redirect } from "next/navigation";
import { getAuthData } from "@/lib/server/auth";
import { JellyfinLibraryNotFound, loadJellyfinLibraries, loadJellyfinLibraryPage } from "@/lib/server/jellyfin/library";
import { INITIAL_LIBRARY_QUERY } from "@/lib/library-page";
import { LibraryMediaList } from "@/components/library-media-list";
import { JellyfinLibrariesMessage, JellyfinLibraryChips } from "@/components/jellyfin-libraries";

/** One Jellyfin library as a grid the person can search and sort, with every library above it. */
export default async function JellyfinLibraryPage({ params }: { params: Promise<{ id: string }> }) {
    const { id: encoded } = await params;
    let id: string;
    try { id = decodeURIComponent(encoded); } catch { notFound(); }
    const session = await getAuthData().catch(() => null);
    if (!session?.jellyfin) redirect("/");
    const [libraries, page] = await Promise.all([
        loadJellyfinLibraries(session.jellyfin).catch(() => null),
        loadJellyfinLibraryPage(session.jellyfin, id, INITIAL_LIBRARY_QUERY).catch(error => {
            if (error instanceof JellyfinLibraryNotFound) notFound();
            return null;
        }),
    ]);
    if (!page) return <JellyfinLibrariesMessage title="Couldn’t load this library" hint="Check that your Jellyfin server is on, then try again." retry />;
    const { library, ...initialPage } = page;

    return (
        <div className="relative px-[var(--page-gutter)] py-6 max-w-full overflow-hidden">
            <div className="relative z-10 flex flex-col gap-5">
                {libraries && libraries.length > 1 && <JellyfinLibraryChips libraries={libraries} selected={library.id} />}
                <div>
                    <h1 className="mb-1 text-3xl font-semibold text-foreground font-poppins">{library.name}</h1>
                    {/* Over the page gradient, muted text falls below 4.5:1, so the count uses 80% foreground. */}
                    <p className="text-sm font-medium tabular-nums text-foreground/80">
                        {initialPage.totalLibraryCount} {initialPage.totalLibraryCount === 1 ? "title" : "titles"}
                    </p>
                </div>
                <LibraryMediaList key={library.id} initialPage={initialPage} source={{ jellyfin: library.id }} />
            </div>
        </div>
    );
}
