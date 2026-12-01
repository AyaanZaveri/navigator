"use client";

import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { ArtworkImage } from "@/components/artwork-image";
import { episodeGlassGeometry, episodeGlassPosition } from "@/lib/episode-glass";
import { requestEpisodeGlass, type EpisodeGlassImage } from "@/lib/episode-glass-client";
import styles from "./season-episodes.module.css";

// A retained derivative can appear immediately with a freshly displayed
// still. Anything late must dissolve, even when its pixels came from cache.
// Store weak identities so this history never keeps an evicted bitmap alive.
const displayedGlass = new WeakSet<EpisodeGlassImage>();
const SIMULTANEOUS_DISPLAY_MS = 34;

type GlassPresentation = { key: string; reveal: "fade" | "instant" };

function episodeMask(imageEnd: number) {
    const start = episodeGlassPosition(0.40, imageEnd);
    const end = episodeGlassPosition(0.44, imageEnd);
    // Match Expo's smoothstep mask at the three interior samples.
    const stops = [
        ["transparent", 0],
        ["rgb(0 0 0 / 10.4%)", 0.2],
        ["rgb(0 0 0 / 50%)", 0.5],
        ["rgb(0 0 0 / 89.6%)", 0.8],
        ["#000", 1],
    ] as const;
    return `linear-gradient(to bottom, ${stops.map(([color, fraction]) =>
        `${color} ${(start + (end - start) * fraction) * 100}%`).join(", ")})`;
}

/** The sharp 16:9 still and the calibrated, edge-extended glass are separate
 * planes. A worker makes one static image, not a live backdrop filter. */
export function EpisodeGlassArtwork({ source, imageSrc, alt, onUnavailable }: {
    source: string;
    imageSrc: string;
    alt: string;
    onUnavailable: (source?: string) => void;
}) {
    const layer = useRef<HTMLDivElement>(null);
    const canvas = useRef<HTMLCanvasElement>(null);
    const drawnBitmap = useRef<{ key: string; glass: EpisodeGlassImage; canvas: HTMLCanvasElement } | undefined>(undefined);
    const [imageEnd, setImageEnd] = useState(0);
    const [visible, setVisible] = useState(false);
    const [reduceTransparency, setReduceTransparency] = useState(false);
    const [ready, setReady] = useState<{ uri: string; displayedAt: number }>();
    const [result, setResult] = useState<{ key: string; glass: EpisodeGlassImage }>();
    const [drawn, setDrawn] = useState<GlassPresentation>();
    const key = JSON.stringify([source, imageSrc, imageEnd]);
    const stillIdentity = useMemo(() => ({}), [imageSrc]);
    const committedFrame = useRef({ source, imageSrc, key, stillIdentity });
    const sharpReady = ready?.uri === imageSrc;
    const glass = sharpReady && result?.key === key ? result.glass : undefined;
    const presentation = !reduceTransparency && sharpReady && drawn?.key === key ? drawn : undefined;

    useLayoutEffect(() => {
        const previous = committedFrame.current;
        committedFrame.current = { source, imageSrc, key, stillIdentity };
        if (previous.key === key) return;
        // The keyed canvas starts with no pixels. Invalidate its presentation
        // even if a resize or source switch returns to a previously drawn key.
        drawnBitmap.current = undefined;
        setDrawn(undefined);
        if (previous.imageSrc !== imageSrc) setReady(undefined);
        if (previous.source !== source || previous.imageSrc !== imageSrc) setResult(undefined);
    }, [source, imageSrc, key, stillIdentity]);

    const onStillReady = useCallback(() => {
        if (!layer.current || committedFrame.current.stillIdentity !== stillIdentity) return;
        setReady(previous => previous?.uri === imageSrc ? previous : { uri: imageSrc, displayedAt: Date.now() });
    }, [imageSrc, stillIdentity]);
    const onStillUnavailable = useCallback(() => {
        // A cached image error can fire from its ref before the parent's
        // layout effect commits the new identity. Check after that commit.
        queueMicrotask(() => {
            if (!layer.current || committedFrame.current.stillIdentity !== stillIdentity) return;
            setReady(previous => previous?.uri === imageSrc ? undefined : previous);
            onUnavailable(imageSrc);
        });
    }, [imageSrc, onUnavailable, stillIdentity]);

    useLayoutEffect(() => {
        const element = layer.current;
        if (!element) return;
        const measure = () => {
            const { clientWidth: width, clientHeight: height } = element;
            if (width && height) setImageEnd(episodeGlassGeometry(Math.round(width * 9 / 16), height));
        };
        measure();
        if (typeof ResizeObserver === "undefined") return;
        const observer = new ResizeObserver(measure);
        observer.observe(element);
        return () => observer.disconnect();
    }, []);

    useEffect(() => {
        const element = layer.current;
        if (!element) return;
        if (typeof IntersectionObserver === "undefined") {
            let mounted = true;
            queueMicrotask(() => { if (mounted) setVisible(true); });
            return () => { mounted = false; };
        }
        const observer = new IntersectionObserver(entries => setVisible(entries.some(entry => entry.isIntersecting)), { rootMargin: "160px" });
        observer.observe(element);
        return () => observer.disconnect();
    }, []);

    useEffect(() => {
        const preference = window.matchMedia("(prefers-reduced-transparency: reduce)");
        const sync = () => setReduceTransparency(preference.matches);
        sync();
        preference.addEventListener?.("change", sync);
        return () => preference.removeEventListener?.("change", sync);
    }, []);

    useEffect(() => {
        if (!visible || !sharpReady || !imageEnd || glass || reduceTransparency) return;
        // CSS also hides the canvas immediately, including changes before the
        // preference subscription commits.
        if (window.matchMedia("(prefers-reduced-transparency: reduce)").matches) return;
        let current = true;
        const request = requestEpisodeGlass(source, imageEnd);
        void request.result.then(value => {
            if (current && value) setResult({ key, glass: value });
        });
        return () => { current = false; request.release(); };
    }, [visible, sharpReady, source, imageEnd, key, glass, reduceTransparency]);

    useLayoutEffect(() => {
        const target = canvas.current;
        if (!glass || !target || !ready || reduceTransparency) return;
        // Resize / source keys must agree before a canvas can become visible.
        // Replayed effects and metadata-only updates must not restart a fade.
        const previous = drawnBitmap.current;
        if (previous?.key === key && previous.glass === glass && previous.canvas === target) return;
        try {
            target.width = glass.width; target.height = glass.height;
            const context = target.getContext("2d");
            if (!context) return;
            context.putImageData(new ImageData(new Uint8ClampedArray(glass.data), glass.width, glass.height), 0, 0);
        } catch {
            return; // The sharp still and dark feather remain available.
        }
        const elapsed = Date.now() - ready.displayedAt;
        const instant = displayedGlass.has(glass) && elapsed >= 0 && elapsed <= SIMULTANEOUS_DISPLAY_MS;
        displayedGlass.add(glass);
        drawnBitmap.current = { key, glass, canvas: target };
        // Commit the presentation only after the external canvas has pixels,
        // synchronously before paint so an empty canvas cannot flash.
        // eslint-disable-next-line react-hooks/set-state-in-effect
        setDrawn({ key, reveal: instant ? "instant" : "fade" });
    }, [glass, key, ready, reduceTransparency]);

    const mask = episodeMask(imageEnd);
    return (
        <div ref={layer} className={styles.episodeMaterial}
            data-glass-ready={presentation ? true : undefined}
            data-glass-reveal={presentation?.reveal} aria-hidden="true">
            <div data-episode-artwork="" className={styles.episodeArtwork}>
                <ArtworkImage key={imageSrc} src={imageSrc} loading="lazy" alt={alt}
                    width={320} height={180} draggable={false} waitForDecode reveal="late"
                    className={styles.episodeStill + " absolute inset-0 block w-full h-full object-cover"}
                    onReady={onStillReady} onUnavailable={onStillUnavailable} />
            </div>
            <canvas key={key} ref={canvas} className={styles.episodeGlassCanvas} aria-hidden="true"
                style={{ maskImage: mask, WebkitMaskImage: mask }} />
        </div>
    );
}
