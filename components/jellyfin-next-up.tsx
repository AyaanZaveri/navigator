"use client";

import { useQuery } from "@tanstack/react-query";
import { fetchResumeItems } from "@/app/actions/media";
import { continueWatchingOptions } from "@/lib/media/continue-watching-query";
import { useStreamQueries } from "@/components/stream-query-provider";
import { MediaSection } from "@/components/media-section";
import { nextUpLabel } from "@/lib/jellyfin-library";
import type { MediaItem } from "@/types/stremio";

const CONTINUE_WATCHING_VISIBLE = 20;

/** Jellyfin's Next Up row. A show already in Continue Watching stays there
 * only, so the two rows never show the same show twice. */
export function JellyfinNextUp({ items }: { items: MediaItem[] }) {
    const queries = useStreamQueries();
    // The same query as Continue Watching, so this reads its cached answer.
    const { data } = useQuery(continueWatchingOptions(queries?.scope ?? "anonymous", fetchResumeItems));
    // Continue Watching shows its first 20 titles. A show past those belongs here.
    const resumed = new Set((data ?? []).slice(0, CONTINUE_WATCHING_VISIBLE).map(item => `${item.type}:${item.id}`));
    const visible = items.filter(item => !resumed.has(`${item.type}:${item.id}`));
    if (!visible.length) return null;
    return <MediaSection sectionName="Next Up" mediaItems={visible} cardSubtitles={visible.map(item => nextUpLabel(item))} />;
}
