"use client";

import React, { useState, useEffect, useRef } from "react";
import { MediaCard } from "@/components/media-card";
import { HomeInitialPalette } from "@/components/home-palette-provider";
import { INITIAL_LIBRARY_QUERY, libraryQueryParams, type LibraryPageData, type LibrarySort } from "@/lib/library-page";
import { useLibraryLayout, type LibraryLayout } from "@/lib/library-layout";
import type { MediaItem } from "@/types/stremio";
import {
    DropdownMenu,
    DropdownMenuContent,
    DropdownMenuGroup,
    DropdownMenuItem,
    DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import {
    Tooltip,
    TooltipContent,
    TooltipProvider,
    TooltipTrigger,
} from "@/components/ui/tooltip";
import {
    ChevronDown,
    Search,
    Type,
    Dice6,
    Star,
    Calendar,
    ArrowUp,
    ArrowDown,
    Dices,
    LayoutGrid,
    GalleryVertical,
} from "lucide-react";
import { Button } from "@/components/ui/button";
import { useActionMenuHighlight } from "@/components/use-action-menu-highlight";
import { Input } from "@/components/ui/input";

type SortField = { value: LibrarySort; label: string };
type SortOrder = "asc" | "desc";

const sortFieldIcons = { name: Type, random: Dice6, rating: Star, year: Calendar } satisfies Record<LibrarySort, unknown>;
const sortFieldIcon = (fieldValue: LibrarySort) => {
    const Icon = sortFieldIcons[fieldValue] ?? Type;
    return <Icon className="h-4 w-4" aria-hidden="true" />;
};

const sortFields: SortField[] = [
    { value: "name", label: "Name" }, { value: "random", label: "Random" },
    { value: "rating", label: "Rating" }, { value: "year", label: "Year" },
];

/** Where pages come from: an add-on catalog by transport URL, or a Jellyfin library by ID. */
export type LibrarySource = { addon: string } | { jellyfin: string };
interface LibraryMediaListProps { initialPage: LibraryPageData; addonUrl?: string; source?: LibrarySource }

/** The titles loaded so far for one query: its first page and every page after it. */
interface LoadedPages { key: string; items: MediaItem[]; page: number; total: number; pageSize: number }

const layouts: { value: LibraryLayout; label: string; icon: typeof LayoutGrid }[] = [
    { value: "posters", label: "Posters", icon: LayoutGrid },
    { value: "landscape", label: "Landscape", icon: GalleryVertical },
];

export function LibraryMediaList({ initialPage, addonUrl, source = { addon: addonUrl ?? "" } }: LibraryMediaListProps) {
    const [sourceName, sourceId] = "jellyfin" in source ? ["jellyfin", source.jellyfin] : ["addon", source.addon];
    const [layout, setLayout] = useLibraryLayout(`${sourceName}:${sourceId}`);
    const [sortField, setSortField] = useState<LibrarySort>("name");
    const [sortOrder, setSortOrder] = useState<SortOrder>("asc");
    const [searchQuery, setSearchQuery] = useState("");
    const [seed, setSeed] = useState(0);
    const [retry, setRetry] = useState(0);
    // Errors name the query and the page that failed, so a retry asks for that page again.
    const [error, setError] = useState<{ key: string; message: string } | null>(null);
    const requestKey = libraryQueryParams({ search: searchQuery, sort: sortField, order: sortOrder, page: 1, seed }).toString();
    const [loaded, setLoaded] = useState<LoadedPages>({
        key: libraryQueryParams(INITIAL_LIBRARY_QUERY).toString(), items: initialPage.items,
        page: initialPage.page, total: initialPage.totalRecordCount, pageSize: initialPage.pageSize,
    });
    // The page the reader has scrolled toward. It applies only to the query it was asked for.
    const [wanted, setWanted] = useState({ key: "", page: 1 });
    const sentinelRef = useRef<HTMLDivElement>(null);
    const current = loaded.key === requestKey;
    const busy = !current && error?.key !== `${requestKey}#1`;
    const nextPage = loaded.page + 1;
    const hasMore = current && loaded.page * loaded.pageSize < loaded.total;
    const moreError = error?.key === `${requestKey}#${nextPage}`;
    const loadingMore = hasMore && !moreError && wanted.key === requestKey && wanted.page >= nextPage;

    // A new search, sort or shuffle replaces the grid with its first page.
    useEffect(() => {
        if (requestKey === loaded.key) return;
        const controller = new AbortController();
        const params = new URLSearchParams(requestKey);
        params.set(sourceName, sourceId);
        const timer = setTimeout(async () => {
            try {
                const response = await fetch(`/api/library?${params}`, { signal: controller.signal, cache: "no-store" });
                if (!response.ok) throw new Error("Couldn’t load this library");
                const result = await response.json() as LibraryPageData;
                controller.signal.throwIfAborted();
                setLoaded({ key: requestKey, items: result.items, page: result.page, total: result.totalRecordCount, pageSize: result.pageSize });
            } catch (cause) {
                if (!controller.signal.aborted) setError({ key: `${requestKey}#1`, message: cause instanceof Error ? cause.message : "Couldn’t load this library" });
            }
        }, new URLSearchParams(loaded.key).get("q") === searchQuery ? 0 : 150);
        return () => { clearTimeout(timer); controller.abort(); };
    }, [requestKey, loaded.key, sourceName, sourceId, retry, searchQuery]);

    // Scrolling near the end adds the next page under the titles already shown.
    useEffect(() => {
        if (!loadingMore) return;
        const key = loaded.key, page = nextPage;
        const controller = new AbortController();
        const params = new URLSearchParams(key);
        params.set("page", String(page));
        params.set(sourceName, sourceId);
        void (async () => {
            try {
                const response = await fetch(`/api/library?${params}`, { signal: controller.signal, cache: "no-store" });
                if (!response.ok) throw new Error("Couldn’t load more titles");
                const result = await response.json() as LibraryPageData;
                controller.signal.throwIfAborted();
                setLoaded(previous => {
                    if (previous.key !== key || previous.page !== page - 1) return previous;
                    // The server returns its last page when the library shrank. Stop there.
                    if (result.page !== page) return { ...previous, total: previous.items.length };
                    return { ...previous, items: [...previous.items, ...result.items], page, total: result.totalRecordCount };
                });
            } catch (cause) {
                if (!controller.signal.aborted) setError({ key: `${key}#${page}`, message: cause instanceof Error ? cause.message : "Couldn’t load more titles" });
            }
        })();
        return () => controller.abort();
    }, [loadingMore, loaded.key, nextPage, sourceName, sourceId, retry]);

    const loadMore = () => { if (hasMore) setWanted({ key: requestKey, page: nextPage }); };

    // The sentinel sits below the grid. Pages load before the reader reaches it.
    useEffect(() => {
        const target = sentinelRef.current;
        if (!target || !hasMore || moreError) return;
        if (typeof IntersectionObserver === "undefined") return;
        const observer = new IntersectionObserver(entries => {
            if (entries.some(entry => entry.isIntersecting)) setWanted({ key: requestKey, page: nextPage });
        }, { root: target.closest("[data-page-scroll]"), rootMargin: "800px 0px" });
        observer.observe(target);
        return () => observer.disconnect();
    }, [hasMore, moreError, requestKey, nextPage]);

    const handleReroll = () => setSeed(value => (value + 1) >>> 0);
    const retryFailed = () => { setError(null); setRetry(value => value + 1); };
    const count = (value: number) => `${value} ${value === 1 ? "item" : "items"}`;
    const status = busy ? "Updating…" : loadingMore ? "Loading more…" : hasMore ? `${loaded.items.length} of ${count(loaded.total)}` : count(loaded.total);

    const selectedFieldLabel =
    sortFields.find((f) => f.value === sortField)?.label || "Name";
    const SelectedOrderIcon = sortOrder === "asc" ? ArrowUp : ArrowDown;
    // The hover highlight glides between rows, as in the player's right-click menu.
    const sortMenu = useActionMenuHighlight();

    return (
        <div className="flex flex-col gap-4">
            {/* As on Search, the background opens in the first title's colors. Hovering a card changes them. */}
            <HomeInitialPalette primary={loaded.items[0]?.poster} fallback={loaded.items[0]?.background} resetInteraction />
            <div className="flex flex-col sm:flex-row gap-4 items-start sm:items-center justify-between">
                <div className="relative flex-1 max-w-sm">
                    <Search aria-hidden="true" className="pointer-events-none absolute left-3 top-1/2 z-10 transform -translate-y-1/2 text-muted-foreground h-4 w-4" />
                    <Input
                        placeholder="Search this library…"
                        value={searchQuery}
                        onChange={(e) => setSearchQuery(e.target.value)}
                        maxLength={300}
                        aria-label="Search this library"
                        className="pl-9"
                    />
                </div>

                <div className="flex flex-wrap items-center gap-2">
                    {/* The size of the whole library. It sits with the controls, under the chip that names it. */}
                    <p className="basis-full text-sm font-medium tabular-nums text-foreground/80 sm:mr-2 sm:basis-auto">{count(initialPage.totalLibraryCount)}</p>
                    <DropdownMenu onOpenChange={open => { if (!open) sortMenu.resetHighlight(); }}>
                        <DropdownMenuTrigger asChild>
                            <Button variant="outline" size="sm" className="gap-2">
                                {sortFieldIcon(sortField)}
                Sort: {selectedFieldLabel}
                                <ChevronDown className="h-4 w-4" />
                            </Button>
                        </DropdownMenuTrigger>
                        <DropdownMenuContent align="end" className="isolate w-48">
                            <DropdownMenuGroup {...sortMenu.groupProps}>
                            {sortMenu.highlightElement}
                            {sortFields.map((field) => {
                                return (
                                    <DropdownMenuItem
                                        key={field.value}
                                        data-card-menu-item=""
                                        onClick={() => setSortField(field.value)}
                                        // The chosen row's fill sits beneath the gliding highlight, so the highlight never hides behind it.
                                        className={`gap-2 rounded-[6px] focus:bg-transparent ${
                                            sortField === field.value ? "before:absolute before:inset-0 before:-z-10 before:rounded-[6px] before:bg-accent" : ""
                                        }`}
                                    >
                                        {sortFieldIcon(field.value)}
                                        {field.label}
                                    </DropdownMenuItem>
                                );
                            })}
                            </DropdownMenuGroup>
                        </DropdownMenuContent>
                    </DropdownMenu>

                    {sortField !== "random" && (
                        <Button
                            variant="outline"
                            size="sm"
                            className="gap-2"
                            onClick={() => setSortOrder(sortOrder === "asc" ? "desc" : "asc")}
                        >
                            <SelectedOrderIcon className="h-4 w-4" />
                            {sortOrder === "asc" ? "Ascending" : "Descending"}
                        </Button>
                    )}

                    {sortField === "random" && (
                        <TooltipProvider>
                            <Tooltip>
                                <TooltipTrigger asChild>
                                    <Button
                                        variant="outline"
                                        size="sm"
                                        onClick={handleReroll}
                                        aria-label="Shuffle titles"
                                        className="gap-2"
                                    >
                                        <Dices className="h-4 w-4" />
                                    </Button>
                                </TooltipTrigger>
                                <TooltipContent>
                                    <p>Shuffle titles</p>
                                </TooltipContent>
                            </Tooltip>
                        </TooltipProvider>
                    )}

                    <div role="group" aria-label="View" className="flex items-center gap-1">
                        {layouts.map(({ value, label, icon: Icon }) => (
                            <TooltipProvider key={value}>
                                <Tooltip>
                                    <TooltipTrigger asChild>
                                        <Button
                                            variant={layout === value ? "default" : "secondary"}
                                            size="icon"
                                            aria-label={label}
                                            aria-pressed={layout === value}
                                            onClick={() => setLayout(value)}
                                        >
                                            <Icon className="h-4 w-4" />
                                        </Button>
                                    </TooltipTrigger>
                                    <TooltipContent>
                                        <p>{label}</p>
                                    </TooltipContent>
                                </Tooltip>
                            </TooltipProvider>
                        ))}
                    </div>
                </div>
            </div>

            {/* Landscape cards need about twice a poster's width to keep their titles readable. */}
            <div aria-busy={busy} className={`grid gap-4 auto-rows-max ${layout === "landscape" ? "grid-cols-[repeat(auto-fill,minmax(280px,1fr))]" : "grid-cols-[repeat(auto-fill,minmax(150px,1fr))]"}`}>
                {loaded.items.map((item, index) => (
                    <MediaCard
                        key={`${item.type}:${item.id}:${item.addonName ?? "unknown"}:${item.catalogName ?? "unknown"}:${index}`}
                        item={item}
                        fullWidth
                        landscape={layout === "landscape"}
                        wordmark={layout === "landscape"}
                        titleLines={layout === "landscape" ? 2 : undefined}
                    />
                ))}
            </div>

            <div ref={sentinelRef} className="flex flex-wrap items-center justify-between gap-3">
                {/* Matches the library count. Muted text is too faint over the Jellyfin page gradient. */}
                <p role="status" aria-live="polite" className="text-sm font-medium tabular-nums text-foreground/80">{status}</p>
                {/* Without scrolling (or IntersectionObserver), this button loads the next page. */}
                {hasMore && !moreError && !loadingMore && <Button variant="secondary" size="sm" onClick={loadMore}>Load more</Button>}
            </div>
            {(error?.key === `${requestKey}#1` || moreError) && <div role="alert" className="flex items-center gap-3 text-sm text-destructive">
                <span>{error!.message}</span><Button variant="secondary" size="sm" onClick={retryFailed}>Try again</Button>
            </div>}

            {current && loaded.total === 0 && (
                <div className="flex items-center justify-center py-12">
                    <div className="text-center">
                        <div className="text-muted-foreground text-lg mb-2">
                            {searchQuery
                                ? "No matching items found"
                                : "Nothing on the shelves yet"}
                        </div>
                        <div className="text-muted-foreground text-sm">
                            {searchQuery
                                ? `No media items match “${searchQuery}”`
                                : sourceName === "jellyfin" ? "Add titles to this library on your Jellyfin server" : "Try another catalog"}
                        </div>
                    </div>
                </div>
            )}
        </div>
    );
}
