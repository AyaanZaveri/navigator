"use client";

import { useCallback, useSyncExternalStore, type ComponentProps, type CSSProperties, type RefObject } from "react";
import { SubtitleText } from "@/components/subtitle-text";
import { PlayerSkipSegments } from "@/components/player-skip-segments";
import type { WebGpuVideo } from "@/lib/media/webgpu-video";
import type { MpvElementHandle } from "@/lib/desktop/mpv-element";
import { subtitleTime } from "@/lib/media/subtitle-timing";
import type { SecondarySubtitlePlacement } from "@/lib/subtitle-appearance";

const emptySnapshot = () => null;
type SubtitleCue = { text: string; positionTop: boolean } | string;

export interface SecondarySubtitleLayer {
    lookup: (_time: number) => SubtitleCue | null;
    placement: SecondarySubtitlePlacement;
    size: ComponentProps<typeof SubtitleText>["size"];
    /** Percent, 30 to 100. */
    opacity: number;
}

function cueContent(cue: SubtitleCue) {
    return typeof cue === "string" ? cue : <span dangerouslySetInnerHTML={{ __html: cue.text }} />;
}

export function PlayerSubtitleLayer({ mediaRef, lookup, delay, native, enabled, position, secondary, ...appearance }: {
    mediaRef: RefObject<HTMLVideoElement | null>;
    lookup: (_time: number) => { text: string; positionTop: boolean } | null;
    delay: number; native: boolean; enabled: boolean; position: number;
    secondary?: SecondarySubtitleLayer | null;
} & Pick<ComponentProps<typeof SubtitleText>, "size" | "outline" | "weight" | "color">) {
    const subscribe = useCallback((notify: () => void) => {
        const node = mediaRef.current;
        const events = ["timeupdate", "seeking", "seeked", "loadedmetadata", "subtitlechange", "emptied"];
        events.forEach(event => node?.addEventListener(event, notify));
        return () => events.forEach(event => node?.removeEventListener(event, notify));
    }, [mediaRef]);
    const secondaryLookup = secondary?.lookup;
    // The second track follows the same delay as the main one.
    const secondarySnapshot = useCallback(() => {
        const node = mediaRef.current;
        if (!node || !enabled || !secondaryLookup) return null;
        return secondaryLookup(subtitleTime(node.currentTime, delay));
    }, [mediaRef, secondaryLookup, delay, enabled]);
    const secondaryCue = useSyncExternalStore(subscribe, secondarySnapshot, emptySnapshot);
    const snapshot = useCallback(() => {
        const node = mediaRef.current;
        if (!node || !enabled) return null;
        return lookup(subtitleTime(node.currentTime, delay))
            ?? (node as WebGpuVideo).webgpu?.subtitle(subtitleTime(node.currentTime, delay))
            ?? (native ? (node as unknown as MpvElementHandle).controller?.subtitleText || null : null);
    }, [mediaRef, lookup, delay, native, enabled]);
    const cue = useSyncExternalStore(subscribe, snapshot, emptySnapshot);
    const mainTop = Boolean(cue && typeof cue !== "string" && cue.positionTop);
    const placed = "pointer-events-none fixed left-1/2 transform -translate-x-1/2 z-10 w-max max-w-[90vw]";
    const main = cue ? <SubtitleText {...appearance} data-player-subtitle=""
        style={mainTop ? { top: "15%" } : { bottom: `${position}%` }}
        className={placed}>
        {cueContent(cue)}
    </SubtitleText> : null;
    if (!secondary || !secondaryCue) return main;
    const second = (style?: CSSProperties, className?: string) => <SubtitleText {...appearance} size={secondary.size}
        data-player-subtitle-secondary="" style={{ ...style, opacity: secondary.opacity / 100 }} className={className}>
        {cueContent(secondaryCue)}
    </SubtitleText>;
    // stacked above the main line, it sits where the main line would sit when that one is quiet
    if (secondary.placement === "above" && !mainTop) return <div data-player-subtitle-stack=""
        style={{ bottom: `${position}%` }} className={`${placed} flex flex-col items-center`}>
        {second()}
        {cue && <SubtitleText {...appearance} data-player-subtitle="">{cueContent(cue)}</SubtitleText>}
    </div>;
    // a main cue authored for the top keeps that spot, so the second line moves to the bottom
    return <>{second(mainTop ? { bottom: `${position}%` } : { top: "8%" }, placed)}{main}</>;
}

export function ClockedSkipSegments(props: Omit<ComponentProps<typeof PlayerSkipSegments>, "currentTime">) {
    const { mediaRef, enabled = true } = props;
    const subscribe = useCallback((notify: () => void) => {
        const node = mediaRef.current;
        if (!node || !enabled) return () => {};
        const events = ["loadeddata", "playing", "timeupdate", "seeking", "seeked", "emptied"];
        events.forEach(event => node.addEventListener(event, notify));
        return () => events.forEach(event => node.removeEventListener(event, notify));
    }, [mediaRef, enabled]);
    const snapshot = useCallback(() => {
        const node = mediaRef.current;
        // The shared clock resets between streams. Only the current decoder
        // can tell us whether its initial position is inside a skip segment.
        if (!enabled || !node || node.readyState < 2 || node.seeking) return null;
        const time = node.currentTime;
        return Number.isFinite(time) && time >= 0 ? time : null;
    }, [mediaRef, enabled]);
    const currentTime = useSyncExternalStore(subscribe, snapshot, emptySnapshot);
    return <PlayerSkipSegments {...props} currentTime={currentTime} />;
}

const emptyEndTime = () => "";
export function PlayerEndTime({ duration, mediaRef }: { duration: number; mediaRef: RefObject<HTMLVideoElement | null> }) {
    const endTimestamp = useCallback(() => {
        const time = mediaRef.current?.currentTime;
        if (!Number.isFinite(duration) || !(duration > 0) || time === undefined || !Number.isFinite(time) || time < 0) return null;
        return Date.now() + Math.max(0, duration - time) * 1000;
    }, [duration, mediaRef]);
    const subscribe = useCallback((notify: () => void) => {
        const node = mediaRef.current;
        const events = ["timeupdate", "seeked", "loadedmetadata", "pause", "play", "playing", "ended"];
        let timer: ReturnType<typeof setTimeout> | undefined;
        const schedule = () => {
            if (timer !== undefined) clearTimeout(timer);
            timer = undefined;
            // Playback sends regular time updates. Only a paused player needs
            // a timer, aligned to the next minute of the estimated end time.
            if (!node?.paused) return;
            const end = endTimestamp();
            if (end !== null) timer = setTimeout(refresh, Math.ceil(60_000 - end % 60_000));
        };
        const refresh = () => {
            schedule();
            notify();
        };
        events.forEach(event => node?.addEventListener(event, refresh));
        schedule();
        // Background tabs throttle timers. Refresh and realign on return.
        const visible = () => { if (document.visibilityState === "visible") refresh(); };
        document.addEventListener("visibilitychange", visible);
        return () => {
            events.forEach(event => node?.removeEventListener(event, refresh));
            clearTimeout(timer);
            document.removeEventListener("visibilitychange", visible);
        };
    }, [endTimestamp, mediaRef]);
    const snapshot = useCallback(() => {
        const end = endTimestamp();
        if (end === null) return "";
        return new Date(end).toLocaleTimeString([], { hour: "numeric", minute: "2-digit", hour12: true });
    }, [endTimestamp]);
    const text = useSyncExternalStore(subscribe, snapshot, emptyEndTime);
    if (!text) return null;
    return <div data-player-end-time="" className="translate-y-1.5 text-sm text-white/70 ml-4 whitespace-nowrap">
        Ends at {text}
    </div>;
}
