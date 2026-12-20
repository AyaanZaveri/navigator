"use client";

import { useGeneratedChapters, type ChapterContext } from "./use-generated-chapters";
import { useEffect, useMemo, useState, type RefObject } from "react";
import { chapterCues, readEmbeddedChapters, type ChapterMarker } from "@/lib/media/chapters";
import type { MpvElementHandle } from "@/lib/desktop/mpv-element";

export function usePlayerChapters(mediaRef: RefObject<HTMLVideoElement | null>, source: string | null, duration: number, context: ChapterContext) {
    const [result, setResult] = useState<{ source: string; markers: ChapterMarker[] } | null>(null);
    useEffect(() => {
        if (!source || duration <= 0) return;
        const node = mediaRef.current as unknown as MpvElementHandle | null;
        const controller = node?.controller;
        let active = true;
        const tracks = mediaRef.current?.textTracks;
        const browserChapters = () => Array.from(tracks ?? []).filter(t => t.kind === "chapters")
            .flatMap(t => Array.from(t.cues ?? [], cue => ({ time: cue.startTime, title: (cue as VTTCue).text })));
        let embedded: ChapterMarker[] = [];
        let probed = Boolean(window.navigatorDesktop?.capabilities?.chapters);
        const update = () => {
            const native = controller?.chapters;
            const markers = native?.length ? native : embedded.length ? embedded : browserChapters();
            if (active && (probed || markers.length)) setResult({ source, markers });
        };
        tracks?.addEventListener("addtrack", update);
        tracks?.addEventListener("change", update);
        node?.addEventListener("chapterschange", update);
        node?.addEventListener("emptied", update);
        update();
        // Native mpv already demuxes all supported containers. Browser/older
        // mobile runtimes can read simple MKV chapters without decoding video.
        const abort = new AbortController();
        const timer = setTimeout(() => abort.abort(), 10_000);
        if (!probed) {
            void readEmbeddedChapters(source, abort.signal).then(markers => {
                embedded = markers;
            }).catch(() => { /* Unsupported container or range request. */ })
                .finally(() => { probed = true; update(); });
        }
        return () => {
            tracks?.removeEventListener("addtrack", update);
            tracks?.removeEventListener("change", update);
            active = false; abort.abort(); clearTimeout(timer);
            node?.removeEventListener("chapterschange", update);
            node?.removeEventListener("emptied", update);
        };
    }, [mediaRef, source, duration]);
    const chapters = useMemo(() => chapterCues(result?.source === source ? result.markers : [], duration), [result, source, duration]);
    const generated = useGeneratedChapters(source, duration, {
        ...context, ready: context.ready && result?.source === source && !chapters.length,
    });
    return chapters.length ? chapters : generated;
}
