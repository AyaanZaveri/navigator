"use client";

import { useEffect, useLayoutEffect, useMemo, useRef } from "react";
import { useStreamQueries } from "@/components/stream-query-provider";
import { useAccountAccess } from "@/contexts/account-context";
import { useIsPlayerVisible } from "@/contexts/MediaPlayerContext";
import { useSettings } from "@/contexts/settings-context";
import { desktopBridge } from "@/lib/desktop/bridge";
import { prepareNextEpisode } from "@/lib/media/prefetch-next-episode";
import { preloadNextVideo } from "@/lib/media/preload-next-video";
import { createTitlePlaybackWarmup, titleWarmupKey } from "@/lib/media/title-playback-warmup";
import { routePrefetchAllowed } from "@/lib/route-prefetch";
import type { MediaToPlay } from "@/lib/atoms";

/** A pointer that rests this long on a play control is a sign of intent. */
const INTENT_DELAY_MS = 150;
/** A move between two controls of one title (a row and its Play button) keeps the warmup. */
const LEAVE_GRACE_MS = 120;
/** Web stream checks decode each candidate, so a hover must rest longer before they start. */
const WEB_CHECK_DELAY_MS = 600;

// One title warms at a time across the app: a new intent replaces the last.
let owner: ReturnType<typeof createTitlePlaybackWarmup> | undefined;
let leaving: { key: string; media: MediaToPlay; timer: ReturnType<typeof setTimeout> } | undefined;
let queries: ReturnType<typeof useStreamQueries> | null = null;
const native = () => Boolean(desktopBridge());
function sharedWarmup() {
    return owner ??= createTitlePlaybackWarmup({
        // A chosen stream needs no choice; anything else picks what Play would.
        prepare: (media, signal) => media.streamUrl ? Promise.resolve(media)
            : prepareNextEpisode(media, native(), signal, queries?.speculate, queries?.metadata?.details),
        warm: (media, signal) => preloadNextVideo(media, native(), 0, signal),
    });
}

/**
 * Prepares the stream behind a play control before it is pressed: it picks
 * the stream that playback would pick and loads its opening bytes, or the
 * bytes at the resume position. Play then starts that stream at once.
 */
export function usePlaybackWarmup() {
    const streamQueries = useStreamQueries();
    const playing = useIsPlayerVisible();
    const { authenticated } = useAccountAccess();
    const { playbackPreferences } = useSettings();
    useLayoutEffect(() => { queries = streamQueries; });
    const allowed = authenticated && playbackPreferences.playbackPrefetch && !playing;
    const checksStreams = !native() && playbackPreferences.autoSelectWebStream;
    const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
    // Never compete with the player for bandwidth.
    useEffect(() => { if (playing) sharedWarmup().cancel(); }, [playing]);
    useEffect(() => () => clearTimeout(timer.current), []);
    return useMemo(() => ({
        allowed,
        /** Warms after a short rest, so a pointer that passes over does nothing. */
        intent(media: MediaToPlay, delay = INTENT_DELAY_MS) {
            clearTimeout(timer.current);
            // A series without an episode could warm the wrong one.
            if (!allowed || (media.type === "series" && !media.mediaSourceId && !media.streamUrl)) return;
            if (leaving?.key === titleWarmupKey(media)) { clearTimeout(leaving.timer); leaving = undefined; }
            const wait = checksStreams && !media.streamUrl ? Math.max(delay, WEB_CHECK_DELAY_MS) : delay;
            timer.current = setTimeout(() => { if (routePrefetchAllowed()) sharedWarmup().warm(media); }, wait);
        },
        /** The person left this control: stop its warmup. */
        leave(media: MediaToPlay) {
            clearTimeout(timer.current);
            // An earlier departure that is still pending ends now.
            if (leaving) { clearTimeout(leaving.timer); sharedWarmup().cancel(leaving.media); }
            const current = leaving = { key: titleWarmupKey(media), media, timer: setTimeout(() => {
                if (leaving === current) leaving = undefined;
                sharedWarmup().cancel(media);
            }, LEAVE_GRACE_MS) };
        },
        /** The prepared media for Play. Unfinished work stops, so it cannot compete with playback. */
        take(media: MediaToPlay) {
            clearTimeout(timer.current);
            const prepared = allowed ? sharedWarmup().take(media) : undefined;
            if (!prepared) sharedWarmup().cancel();
            return prepared;
        },
    }), [allowed, checksStreams]);
}
