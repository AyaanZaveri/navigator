"use client";

import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { useStreamQueries } from "@/components/stream-query-provider";
import { useIsPlayerVisible } from "@/contexts/MediaPlayerContext";
import { useSettings } from "@/contexts/settings-context";
import { desktopBridge } from "@/lib/desktop/bridge";
import { prepareNextEpisode } from "@/lib/media/prefetch-next-episode";
import { preloadNextVideo } from "@/lib/media/preload-next-video";
import { createTitlePlaybackWarmup, titleWarmupKey } from "@/lib/media/title-playback-warmup";
import { routePrefetchAllowed } from "@/lib/route-prefetch";
import type { MediaToPlay } from "@/lib/atoms";

/** A person who stays this long on a title page will likely press Play. */
const TITLE_DWELL_MS = 1200;

/**
 * Prepares the Play button's stream on a title page: after a short stay, or at
 * once when the pointer or focus reaches Play. Play then starts the prepared
 * stream, whose opening bytes are already loaded. With web stream checks on,
 * only intent on Play starts it.
 */
export function useTitlePlaybackWarmup(target: MediaToPlay, enabled: boolean) {
    const streamQueries = useStreamQueries();
    const playing = useIsPlayerVisible();
    const { playbackPreferences } = useSettings();
    const latest = useRef({ target, streamQueries });
    useLayoutEffect(() => { latest.current = { target, streamQueries }; });
    const [warmup] = useState(() => createTitlePlaybackWarmup({
        prepare: (media, signal) => {
            const queries = latest.current.streamQueries;
            return prepareNextEpisode(media, Boolean(desktopBridge()), signal, queries?.speculate, queries?.metadata?.details);
        },
        warm: (media, signal) => preloadNextVideo(media, Boolean(desktopBridge()), 0, signal),
    }));
    const allowed = enabled && playbackPreferences.titlePrefetch && !playing;
    // Web stream checks decode each candidate, so they wait for intent on Play.
    const dwell = allowed && (Boolean(desktopBridge()) || !playbackPreferences.autoSelectWebStream);
    const key = titleWarmupKey(target);
    useEffect(() => {
        if (!allowed) { warmup.cancel(); return; }
        if (!dwell) return;
        const timer = setTimeout(() => { if (routePrefetchAllowed()) warmup.warm(latest.current.target); }, TITLE_DWELL_MS);
        return () => clearTimeout(timer);
    }, [allowed, dwell, key, warmup]);
    useEffect(() => () => warmup.cancel(), [warmup]);
    return {
        intent() { if (allowed && routePrefetchAllowed()) warmup.warm(latest.current.target); },
        /** The prepared media for Play. Unfinished work stops, so it cannot compete with playback. */
        take(media: MediaToPlay) {
            const prepared = allowed ? warmup.take(media) : undefined;
            if (!prepared) warmup.cancel();
            return prepared;
        },
    };
}
