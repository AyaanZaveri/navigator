import type { MediaToPlay } from "@/lib/atoms";
import type { EpisodePreload } from "./episode-continuation";

/** A prepared stream is reused only this long, as for the next episode. */
export const TITLE_WARMUP_TTL = 5 * 60_000;

/** The stream does not depend on the resume position, so a key leaves it out.
 * A chosen stream (a row in the stream list) is part of the key. */
export function titleWarmupKey(media: MediaToPlay) {
    return `${media.type}:${media.seriesId || media.id}:${media.mediaSourceId || ""}:${media.streamUrl || ""}`;
}

type Entry = { key: string; controller: AbortController; expires: number; media?: MediaToPlay; preload?: EpisodePreload };

/**
 * Prepares what the Play button on a title page will play: it picks the same
 * stream that playback would pick, then warms the opening bytes of that stream.
 * One title at a time. Play takes the prepared media; leaving the page or
 * warming another title cancels the work and releases the bytes.
 */
export function createTitlePlaybackWarmup(dependencies: {
    prepare(_media: MediaToPlay, _signal: AbortSignal): Promise<MediaToPlay>;
    warm(_media: MediaToPlay, _signal: AbortSignal): Promise<EpisodePreload | void>;
    now?(): number;
}) {
    const now = dependencies.now || Date.now;
    let entry: Entry | undefined;
    /** Stops the warmup, or only the one for this target when it is given. */
    const cancel = (target?: MediaToPlay) => {
        if (target && entry?.key !== titleWarmupKey(target)) return;
        const current = entry;
        entry = undefined;
        current?.controller.abort();
        current?.preload?.dispose();
    };
    return {
        warm(target: MediaToPlay) {
            const key = titleWarmupKey(target);
            if (entry?.key === key && entry.expires > now()) return;
            cancel();
            const current: Entry = { key, controller: new AbortController(), expires: now() + TITLE_WARMUP_TTL };
            entry = current;
            const { signal } = current.controller;
            void (async () => {
                const media = await dependencies.prepare(target, signal);
                if (entry !== current || signal.aborted || !media.streamUrl) return;
                current.media = media;
                const preload = await dependencies.warm(media, signal);
                if (entry !== current || signal.aborted) preload?.dispose();
                else current.preload = preload || undefined;
            })().catch(() => {
                // Play still resolves the stream itself. A failed warm only
                // stops a retry of the same title until it expires.
                if (entry === current) current.media = undefined;
            });
        },
        /** The prepared media for this target, once. Undefined while it is still preparing. */
        take(target: MediaToPlay): MediaToPlay | undefined {
            const current = entry;
            if (!current?.media || current.key !== titleWarmupKey(target) || current.expires <= now()) return undefined;
            entry = undefined;
            // A claim adopts the warmed bytes, so it must precede the copy. It
            // also detaches them from the signal, which stops any unfinished warm.
            current.preload?.claim();
            current.controller.abort();
            // The speculative stream list belonged to this warmup's signal.
            return { ...current.media, streamRequest: undefined, resumePositionTicks: target.resumePositionTicks };
        },
        cancel,
    };
}
