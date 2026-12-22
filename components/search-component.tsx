"use client";

import { ArtworkImage } from "@/components/artwork-image";

import { useState, useEffect, useLayoutEffect, useRef, useMemo, useCallback } from "react";
import { Film, Star, Tv, UserRound } from "lucide-react";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { PrefetchKind } from "next/dist/client/components/router-reducer/router-reducer-types";
import { groupSearchSuggestions } from "@/lib/search-suggestion-groups";
import { appendAddonSearchItems, mergeSearchSources, uniqueSearchItems } from "@/lib/search-item-identity";
import { fetchSearchSuggestions } from "@/lib/search-catalog-stream";
import { ExpandingSearch, type ExpandingSearchControl, type ExpandingSearchItem } from "@/components/arc/expanding-search/expanding-search";
import { rememberSearchReturn, takeSearchReturn } from "@/lib/search-return";
import { useMetadataWarmup } from "@/components/stream-query-provider";
import { useIsPlayerVisible } from "@/contexts/MediaPlayerContext";
import type { SearchResult } from "@/types/stremio";
import { routePrefetchAllowed, scheduleRoutePrefetch } from "@/lib/route-prefetch";
import { warmSeerrStatus } from "@/lib/seerr-client";
import { useAccountAccess } from "@/contexts/account-context";

interface SearchBarProps {
  className?: string;
  initialQuery?: string;
  compact?: boolean;
  keyboardShortcut?: boolean;
  placeholder?: string;
}

export function SearchBar({ className = "", initialQuery = "", compact = false, keyboardShortcut = !compact,
    placeholder = "Search movies, TV shows, and people…" }: SearchBarProps) {
    const [searchQuery, setSearchQuery] = useState(initialQuery.trim());
    const [suggestions, setSuggestions] = useState<SearchResult[]>([]);
    const [isLoading, setIsLoading] = useState(false);
    const [searchError, setSearchError] = useState<string | null>(null);
    const router = useRouter();
    const { requestSignIn, requiresSignIn } = useAccountAccess();
    const pathname = usePathname();
    const searchParams = useSearchParams();
    const isPlayerVisible = useIsPlayerVisible();
    const metadataWarmup = useMetadataWarmup();
    const searchTimeout = useRef<ReturnType<typeof setTimeout> | null>(null);
    const searchRequestIdRef = useRef(0);
    const skipNextSuggestSearchRef = useRef(false);
    const lastAppliedUrlQueryRef = useRef<string | null>(null);
    const urlQuery = (searchParams.get("q") ?? "").trim();
    const search = searchParams.toString();
    const href = search ? `${pathname}?${search}` : pathname;
    const searchControl = useRef<ExpandingSearchControl>(null);
    const poppedHistoryRef = useRef(false);
    const [reopenRequest, setReopenRequest] = useState(0);

    const cancelPrefetch = useRef<(() => void) | null>(null);
    const latestSuggestions = useRef(suggestions);
    useLayoutEffect(() => { latestSuggestions.current = suggestions; }, [suggestions]);
    const cancelItemIntent = useCallback(() => {
        cancelPrefetch.current?.();
        cancelPrefetch.current = null;
    }, []);
    const handleItemIntent = useCallback((item: ExpandingSearchItem | null) => {
        cancelItemIntent();
        if (!item || isPlayerVisible) return;
        const target = latestSuggestions.current.find(result => `${result.type}:${result.id}` === item.id);
        if (target?.type === "movie" || target?.type === "series" || target?.type === "person") {
            const href = `/${target.type}/${target.id}`;
            if (requiresSignIn(href)) return;
            // Auto prefetch stops at the loading boundary for dynamic titles.
            const cancelRoute = scheduleRoutePrefetch(href, () => router.prefetch(href, { kind: PrefetchKind.FULL }));
            // Like media cards, metadata warming has its own dwell. Next's
            // route budget/deduplication must not suppress title or artwork data.
            const { id, type, name } = target;
            const metadataTimer = metadataWarmup && (type === "movie" || type === "series")
                ? setTimeout(() => {
                    if (!routePrefetchAllowed()) return;
                    warmSeerrStatus({ type, id });
                    const current = latestSuggestions.current.find(result => `${result.type}:${result.id}` === item.id);
                    if (current) metadataWarmup.enqueue({ id, type, name: current.name || name,
                        details: { ...current, type }, backdropUrl: current.background }, true);
                }, 120) : undefined;
            cancelPrefetch.current = () => { cancelRoute(); clearTimeout(metadataTimer); };
        }
    }, [router, metadataWarmup, isPlayerVisible, cancelItemIntent, requiresSignIn]);
    useEffect(() => cancelItemIntent, [cancelItemIntent]);
    useEffect(() => { if (isPlayerVisible) cancelItemIntent(); }, [isPlayerVisible, cancelItemIntent]);

    useEffect(() => {
        if (pathname !== "/search") {
            lastAppliedUrlQueryRef.current = null;
            return;
        }

        const queryFromUrl = (urlQuery || initialQuery).trim();
        if (lastAppliedUrlQueryRef.current === queryFromUrl) return;
        lastAppliedUrlQueryRef.current = queryFromUrl;

        cancelItemIntent();
        skipNextSuggestSearchRef.current = true;
        searchRequestIdRef.current += 1;
        setSearchQuery(queryFromUrl);
        setSuggestions([]);
        setIsLoading(false);
    }, [pathname, urlQuery, initialQuery, cancelItemIntent]);

    // Back and Forward fire popstate before the router renders the page.
    useEffect(() => {
        const handlePopState = () => { poppedHistoryRef.current = true; };
        window.addEventListener("popstate", handlePopState);
        return () => window.removeEventListener("popstate", handlePopState);
    }, []);

    // Going Back from a title opened through a suggestion restores that search.
    // This runs after the /search URL sync above, so the restored query wins.
    useEffect(() => {
        const popped = poppedHistoryRef.current;
        poppedHistoryRef.current = false;
        const saved = takeSearchReturn<SearchResult>(href, popped);
        if (!saved || isPlayerVisible) return;
        cancelItemIntent();
        skipNextSuggestSearchRef.current = true;
        searchRequestIdRef.current += 1;
        setSearchQuery(saved.query);
        setSuggestions(saved.suggestions);
        setIsLoading(false);
        setSearchError(null);
        setReopenRequest(request => request + 1);
    }, [href, isPlayerVisible, cancelItemIntent]);

    useEffect(() => {
        if (!reopenRequest) return;
        // Open after the restored query renders. Expanding flushes its own state.
        const frame = requestAnimationFrame(() => searchControl.current?.open());
        return () => cancelAnimationFrame(frame);
    }, [reopenRequest]);

    // Debounced search
    useEffect(() => {
        const controller = new AbortController();
        setSearchError(null);
        if (skipNextSuggestSearchRef.current) {
            skipNextSuggestSearchRef.current = false;
            return;
        }

        if (searchTimeout.current) {
            clearTimeout(searchTimeout.current);
        }

        if (searchQuery.trim().length > 0) {
            setIsLoading(true);
            const requestId = ++searchRequestIdRef.current;
            searchTimeout.current = setTimeout(async () => {
                let receivedResults = false;
                try {
                    const trimmedQuery = searchQuery.trim();
                    // Each source can finish independently. Keep provider rank
                    // authoritative and use add-ons to supplement the shortlist.
                    let addonItems: SearchResult[] = [], providerItems: SearchResult[] = [];

                    await fetchSearchSuggestions(trimmedQuery, (sections) => {
                        if (requestId !== searchRequestIdRef.current) return;
                        if (sections.some(section => section.items.length > 0)) receivedResults = true;
                        for (const section of sections) {
                            if (section.key === "addons") addonItems = appendAddonSearchItems(addonItems, section.items);
                            else if (section.key === "cinemeta") providerItems = uniqueSearchItems(section.items);
                            else providerItems = uniqueSearchItems([...providerItems, ...section.items]);
                        }

                        setSuggestions(groupSearchSuggestions(mergeSearchSources(addonItems, providerItems)));
                    }, controller.signal);
                } catch (error) {
                    if (controller.signal.aborted) return;
                    console.error("Search failed:", error);
                    if (requestId === searchRequestIdRef.current && !receivedResults) {
                        setSuggestions([]);
                        setSearchError(error instanceof Error ? error.message : "Search is unavailable.");
                    }
                } finally {
                    if (requestId === searchRequestIdRef.current) setIsLoading(false);
                }
            }, 300);
        } else {
            searchRequestIdRef.current += 1;
            setSuggestions([]);
            setIsLoading(false);
        }

        return () => {
            controller.abort();
            searchRequestIdRef.current += 1;
            if (searchTimeout.current) {
                clearTimeout(searchTimeout.current);
            }
        };
    }, [searchQuery]);

    const handleQueryChange = (query: string) => {
        cancelItemIntent();
        skipNextSuggestSearchRef.current = false;
        searchRequestIdRef.current += 1;
        setSearchQuery(query);
        setSuggestions([]);
        setIsLoading(query.trim().length > 0);
    };

    const handleSearch = (query: string) => {
        cancelItemIntent();
        if (query.trim()) router.push(`/search?q=${encodeURIComponent(query.trim())}`);
    };

    const handleSelect = (selected: ExpandingSearchItem) => {
        cancelItemIntent();
        const item = suggestions.find(result => `${result.type}:${result.id}` === selected.id);
        if (!item) return;
        if (item.type === "movie" || item.type === "series" || item.type === "person") {
            // A compact field clears itself as it closes. This render's values
            // still hold the search the person chose from.
            if (requiresSignIn(`/${item.type}/${item.id}`)) { requestSignIn(); return; }
            rememberSearchReturn({ from: href, query: searchQuery, suggestions });
            router.push(`/${item.type}/${item.id}`);
        }
        else handleSearch(item.name);
    };

    const items = useMemo<ExpandingSearchItem[]>(() => suggestions.map(item => {
        const year = item.year || item.releaseInfo;
        const score = Number(item.communityRating ?? item.imdbRating);
        const rating = Number.isFinite(score) && score > 0 ? score.toFixed(1) : undefined;
        return {
            id: `${item.type}:${item.id}`,
            title: item.name,
            group: item.type === "movie" ? "Movies" : item.type === "series" ? "TV shows" : "People",
            meta: item.type === "person" ? item.department || "" : [year, rating ? `${rating} out of 10` : ""].filter(Boolean).join(" · "),
            metaContent: item.type === "person" ? item.department ? <span>{item.department}</span> : undefined : year || rating ? <span className="inline-flex items-center gap-1.5">
                {year && <span>{year}</span>}
                {year && rating && <span aria-hidden="true">·</span>}
                {rating && <span className="inline-flex items-center gap-1 tabular-nums" role="img" aria-label={`${item.ratingSource || "Rating"} ${rating} out of 10`}>
                    <Star aria-hidden="true" className="size-3 shrink-0 fill-yellow-400 text-yellow-400" />
                    <span>{rating}</span>
                </span>}
            </span> : undefined,
            icon: item.poster
                ? <ArtworkImage src={item.poster} alt="" draggable={false} loading="lazy" width={30} height={44} className="h-11 w-[30px] rounded object-cover" fallbackText="" />
                : item.type === "person" ? <UserRound size={18} /> : item.type === "movie" ? <Film size={18} /> : <Tv size={18} />,
        };
    }), [suggestions]);

    if (isPlayerVisible) return null;

    return (
        <ExpandingSearch
            className={className}
            keyboardShortcut={keyboardShortcut}
            label="Search movies, TV shows, and people"
            placeholder={placeholder}
            value={searchQuery}
            onValueChange={handleQueryChange}
            items={items}
            loading={isLoading}
            filterResults={false}
            minQueryLength={1}
            controlRef={searchControl}
            onSelect={handleSelect}
            onItemIntent={handleItemIntent}
            onSubmit={handleSearch}
            emptyHint={searchError || "Try another title or name, or press Enter to see all results"}
            expandedWidth={576}
            persistent={!compact}
            anchor={compact ? "end" : "start"}
        />
    );
}
