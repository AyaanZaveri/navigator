"use client";

import { usePathname } from "next/navigation";
import { Skeleton } from "@/components/ui/skeleton";
import { useLibraryLayout } from "@/lib/library-layout";

/** The view key LibraryMediaList saves for the library at this path. */
function libraryKey(pathname: string) {
    const [, route, encoded = ""] = pathname.split("/");
    let id = encoded;
    try { id = decodeURIComponent(encoded); } catch { /* Keep the raw segment. */ }
    return `${route === "libraries" ? "jellyfin" : "addon"}:${id}`;
}

/** Shown under the chip row while a library loads. It keeps the toolbar and
 * grid where the page puts them, in the library's saved view. */
export function LibraryLoading() {
    const pathname = usePathname();
    const [layout] = useLibraryLayout(libraryKey(pathname));
    const landscape = layout === "landscape";
    return (
        <div role="status" aria-label="Loading library" className="flex flex-col gap-6">
            <Skeleton className="h-9 w-56 rounded-lg group-data-[chips]/libraries:hidden" />
            <div className="flex flex-col gap-4">
                <div className="flex flex-col sm:flex-row gap-4 items-start sm:items-center justify-between">
                    <Skeleton className="h-11 w-full max-w-sm rounded-[12px]" />
                    <div className="flex flex-wrap items-center gap-2">
                        <div className="basis-full sm:mr-2 sm:basis-auto"><Skeleton className="h-5 w-16" /></div>
                        <Skeleton className="h-9 w-32 rounded-[12px]" />
                        <Skeleton className="h-9 w-32 rounded-[12px]" />
                        <Skeleton className="size-9 rounded-[12px]" />
                        <Skeleton className="size-9 rounded-[12px]" />
                    </div>
                </div>
                <div className={`grid gap-4 auto-rows-max ${landscape ? "grid-cols-[repeat(auto-fill,minmax(280px,1fr))]" : "grid-cols-[repeat(auto-fill,minmax(150px,1fr))]"}`}>
                    {Array.from({ length: landscape ? 12 : 24 }, (_, index) => (
                        <div key={index}>
                            <Skeleton className={`w-full rounded-[calc(var(--radius,0.625rem)-2px)] ${landscape ? "aspect-video" : "aspect-[2/3]"}`} />
                            <div className="px-1">
                                <Skeleton className="mt-2.5 h-4 w-3/4" />
                                <Skeleton className="mt-1.5 h-3 w-10" />
                            </div>
                        </div>
                    ))}
                </div>
            </div>
        </div>
    );
}
