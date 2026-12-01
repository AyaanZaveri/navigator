"use client";

import { useEffect } from "react";
import { useMutationState, useQuery } from "@tanstack/react-query";
import { fetchResumeItems, fetchResumeTextlessBackdrops } from "@/app/actions/media";
import { continueWatchingCardKey, continueWatchingKey, continueWatchingOptions, continueWatchingRemovalKey } from "@/lib/media/continue-watching-query";
import { WATCH_HISTORY_CHANGED } from "@/lib/watch-history";
import { useStreamQueries } from "@/components/stream-query-provider";
import { ContinueWatchingWarmup } from "@/components/continue-watching-warmup";
import { HomeInitialPalette } from "@/components/home-palette-provider";
import { MediaSection } from "@/components/media-section";
import { Button } from "@/components/ui/button";
import { MediaSectionSkeleton } from "@/components/media-section-skeleton";
import { mediaArtwork } from "@/lib/artwork";

export function ContinueWatchingSection() {
    const queries = useStreamQueries();
    const scope = queries?.scope ?? "anonymous";
    const { data, isPending, refetch } = useQuery(continueWatchingOptions(scope, fetchResumeItems));
    const pendingRemovals = useMutationState({
        filters: { mutationKey: continueWatchingRemovalKey(scope), exact: true, status: "pending" },
        select: mutation => mutation.state.variables,
    });
    const visible = pendingRemovals.length ? (data ?? []).filter(item => !pendingRemovals.includes(continueWatchingCardKey(item))) : data ?? [];
    const items = visible.slice(0, 20);
    const artworkTitles = items.flatMap(item => item.type === "movie" || item.type === "series" ? [{ id: item.id, type: item.type }] : [])
        .sort((a, b) => a.id.localeCompare(b.id) || a.type.localeCompare(b.type));
    const { data: textless } = useQuery({
        queryKey: [...continueWatchingKey(scope), "textless-backdrops", artworkTitles],
        queryFn: () => fetchResumeTextlessBackdrops(artworkTitles),
        enabled: artworkTitles.length > 0,
        staleTime: 60_000, gcTime: 30 * 60_000, retry: false,
    });
    useEffect(() => {
        const refresh = (event: Event) => {
            // The player owns live progress. Refresh the row when playback
            // closes instead of fetching the full library at every heartbeat.
            const playback = (event as CustomEvent).detail?.playback;
            if (playback === "progress" || playback === "start") return;
            void refetch();
        };
        window.addEventListener(WATCH_HISTORY_CHANGED, refresh);
        return () => window.removeEventListener(WATCH_HISTORY_CHANGED, refresh);
    }, [refetch]);
    if (isPending) return <MediaSectionSkeleton sectionName="Continue Watching" continueWatching />;
    if (!data) return <section className="relative z-10 mb-8"><h2 className="mb-4 text-xl sm:text-2xl font-semibold">Continue Watching</h2>
        <p role="alert" className="text-sm text-muted-foreground">Couldn’t load Continue Watching</p>
        <Button type="button" variant="outline" size="sm" onClick={() => { void refetch(); }} className="mt-2">Try again</Button>
    </section>;
    if (items.length === 0) return null;
    const artwork = mediaArtwork(items[0]);
    return <>
        {artwork && <HomeInitialPalette primary={artwork.background} fallback={artwork.poster} />}
        <ContinueWatchingWarmup items={items}><MediaSection sectionName="Continue Watching" mediaItems={items} continueWatching revealArtwork
            cardBackdrops={items.map(item => textless?.[`${item.type}:${item.id}`])} />
        </ContinueWatchingWarmup>
    </>;
}
