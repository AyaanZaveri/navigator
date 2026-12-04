"use client";

import { useEffect, useLayoutEffect, useRef } from "react";
import { usePlaybackWarmup } from "@/components/use-playback-warmup";
import { useSettings } from "@/contexts/settings-context";
import { desktopBridge } from "@/lib/desktop/bridge";
import { titleWarmupKey } from "@/lib/media/title-playback-warmup";
import type { MediaToPlay } from "@/lib/atoms";

/** A person who stays this long on a title page will likely press Play. */
const TITLE_DWELL_MS = 1200;

/**
 * Prepares the Play button's stream on a title page: after a short stay, or
 * when the pointer or focus reaches Play. With saved progress it warms the
 * bytes at the resume position. With web stream checks on, only intent on
 * Play starts it, because those checks decode each candidate.
 */
export function useTitlePlaybackWarmup(target: MediaToPlay, enabled: boolean) {
    const warmup = usePlaybackWarmup();
    const { playbackPreferences } = useSettings();
    const latest = useRef(target);
    useLayoutEffect(() => { latest.current = target; });
    const allowed = enabled && warmup.allowed;
    const dwell = allowed && (Boolean(desktopBridge()) || !playbackPreferences.autoSelectWebStream);
    const key = titleWarmupKey(target);
    useEffect(() => {
        if (!dwell) return;
        warmup.intent(latest.current, TITLE_DWELL_MS);
        // Leaving the page, or a new target, stops this title's warmup.
        const current = latest.current;
        return () => warmup.leave(current);
    }, [dwell, key, warmup]);
    return {
        intent() { if (allowed) warmup.intent(latest.current, 0); },
        take(media: MediaToPlay) { return allowed ? warmup.take(media) : undefined; },
    };
}
