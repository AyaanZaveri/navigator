"use client";

import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { ArtworkImage } from "@/components/artwork-image";
import { episodeGlassGeometry, episodeGlassPosition } from "@/lib/episode-glass";
import { peekEpisodeGlass, requestEpisodeGlass, type EpisodeGlassImage } from "@/lib/episode-glass-client";
import styles from "./season-episodes.module.css";

// Reveal the sharp still and calibrated glass together whenever the derivative
// finishes with or shortly after decode, avoiding a flat gray pending frame.
// Store weak identities so display history never retains an evicted bitmap.
const displayedGlass = new WeakSet<EpisodeGlassImage>();
const SIMULTANEOUS_DISPLAY_MS = 34;
const GLASS_REVEAL_WAIT_MS = 220;

type RevealMode = "fade" | "instant";
type GlassPresentation = { key: string; reveal: RevealMode };
type MaterialRelease = { uri: string; at: number; reveal: RevealMode };

function maskEpisodeGlass(glass: EpisodeGlassImage, imageEnd: number) {
    const start = episodeGlassPosition(.40, imageEnd);
    const end = episodeGlassPosition(.44, imageEnd);
    const stops = [[0, 0], [.2, .104], [.5, .5], [.8, .896], [1, 1]];
    const data = new Uint8ClampedArray(glass.data);
    for (let y = 0; y < glass.height; y++) {
        const fraction = Math.max(0, Math.min(1, ((y + .5) / glass.height - start) / (end - start)));
        let i = 1;
        while (i < stops.length - 1 && fraction > stops[i][0]) i++;
        const [a, alpha] = stops[i - 1], [b, next] = stops[i];
        const opacity = alpha + (next - alpha) * (fraction - a) / (b - a);
        for (let x = 0; x < glass.width; x++) {
            const offset = (y * glass.width + x) * 4 + 3;
            data[offset] = Math.round(data[offset] * opacity);
        }
    }
    return data;
}

/** The sharp 16:9 still and the calibrated, edge-extended glass are separate
 * planes. A worker makes one static image, not a live backdrop filter. */
export function EpisodeGlassArtwork({ source, imageSrc, alt, onUnavailable, priority = 100 }: {
    source: string;
    imageSrc: string;
    alt: string;
    onUnavailable: (_source?: string) => void;
    priority?: number;
}) {
    const layer = useRef<HTMLDivElement>(null);
    const canvas = useRef<HTMLCanvasElement>(null);
    const drawnBitmap = useRef<{ key: string; glass: EpisodeGlassImage; canvas: HTMLCanvasElement } | undefined>(undefined);
    const lostCanvas = useRef<HTMLCanvasElement | null>(null);
    const restoredCanvas = useRef<HTMLCanvasElement | null>(null);
    const [restoreRevision, setRestoreRevision] = useState(0);
    const activeRequest = useRef<{ key: string; setPriority?: (_priority: number) => void } | undefined>(undefined);
    const releasedRef = useRef<MaterialRelease | undefined>(undefined);
    const priorityRef = useRef(priority);
    const [imageEnd, setImageEnd] = useState(0);
    const [reduceTransparency, setReduceTransparency] = useState(false);
    const [ready, setReady] = useState<{ uri: string; decodedAt: number }>();
    const [released, setReleased] = useState<MaterialRelease>();
    const [result, setResult] = useState<{ key: string; glass: EpisodeGlassImage | null }>();
    const [drawn, setDrawn] = useState<GlassPresentation>();
    const [canvasFailedKey, setCanvasFailedKey] = useState<string>();
    const key = JSON.stringify([source, imageSrc, imageEnd]);
    const stillIdentity = useMemo(() => ({}), [imageSrc]);
    const committedFrame = useRef({ source, imageSrc, key, stillIdentity });
    const sharpReady = ready?.uri === imageSrc;
    const cachedGlass = !reduceTransparency && imageEnd ? peekEpisodeGlass?.(source, imageEnd) : undefined;
    const preparedGlass = cachedGlass ?? (result?.key === key ? result.glass ?? undefined : undefined);
    const glassUnavailable = (result?.key === key && result.glass === null) || canvasFailedKey === key;
    const glass = sharpReady ? preparedGlass : undefined;
    const materialRelease = sharpReady && released?.uri === imageSrc ? released : undefined;
    const presentation = !reduceTransparency && sharpReady && drawn?.key === key ? drawn : undefined;

    useLayoutEffect(() => {
        priorityRef.current = priority;
        if (activeRequest.current?.key === key) activeRequest.current.setPriority?.(priority);
    }, [key, priority]);

    useLayoutEffect(() => {
        const previous = committedFrame.current;
        committedFrame.current = { source, imageSrc, key, stillIdentity };
        if (previous.key === key) return;
        // The keyed canvas starts with no pixels. Invalidate its presentation
        // even if a resize or source switch returns to a previously drawn key.
        drawnBitmap.current = undefined;
        setDrawn(undefined);
        setCanvasFailedKey(undefined);
        if (previous.imageSrc !== imageSrc) {
            releasedRef.current = undefined;
            setReady(undefined);
            setReleased(undefined);
        }
        if (previous.source !== source || previous.imageSrc !== imageSrc || previous.key !== key) {
            setResult(undefined);
        }
    }, [source, imageSrc, key, stillIdentity]);

    const onStillReady = useCallback(() => {
        if (!layer.current || committedFrame.current.stillIdentity !== stillIdentity) return;
        setReady(previous => previous?.uri === imageSrc ? previous : { uri: imageSrc, decodedAt: Date.now() });
    }, [imageSrc, stillIdentity]);
    const onStillUnavailable = useCallback(() => {
        // A cached image error can fire from its ref before the parent's
        // layout effect commits the new identity. Check after that commit.
        queueMicrotask(() => {
            if (!layer.current || committedFrame.current.stillIdentity !== stillIdentity) return;
            releasedRef.current = undefined;
            setReady(previous => previous?.uri === imageSrc ? undefined : previous);
            setReleased(previous => previous?.uri === imageSrc ? undefined : previous);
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
        const preference = window.matchMedia("(prefers-reduced-transparency: reduce)");
        const sync = () => setReduceTransparency(preference.matches);
        sync();
        preference.addEventListener?.("change", sync);
        return () => preference.removeEventListener?.("change", sync);
    }, []);

    useEffect(() => {
        // Queue derivatives for all mounted cards, including those outside the
        // rail viewport, ordered by priority from the active/leading card outward.
        if (!imageEnd || preparedGlass || reduceTransparency) return;
        // CSS also hides the canvas immediately, including changes before the
        // preference subscription commits.
        if (window.matchMedia("(prefers-reduced-transparency: reduce)").matches) return;
        let current = true;
        const request = requestEpisodeGlass(source, imageEnd, priorityRef.current);
        activeRequest.current = { key, setPriority: request.setPriority };
        void request.result.then(value => {
            if (current) setResult({ key, glass: value ?? null });
        });
        return () => {
            current = false;
            if (activeRequest.current?.key === key) activeRequest.current = undefined;
            request.release();
        };
    }, [source, imageEnd, key, preparedGlass, reduceTransparency]);

    useLayoutEffect(() => {
        const target = canvas.current;
        if (!target) return;
        const lost = () => {
            if (canvas.current !== target) return;
            lostCanvas.current = target;
            drawnBitmap.current = undefined;
            setDrawn(undefined);
            setCanvasFailedKey(key);
        };
        const restored = () => {
            if (canvas.current !== target) return;
            lostCanvas.current = null;
            restoredCanvas.current = target;
            drawnBitmap.current = undefined;
            setCanvasFailedKey(undefined);
            setRestoreRevision(previous => previous + 1);
        };
        target.addEventListener("contextlost", lost);
        target.addEventListener("contextrestored", restored);
        return () => {
            target.removeEventListener("contextlost", lost);
            target.removeEventListener("contextrestored", restored);
            if (lostCanvas.current === target) lostCanvas.current = null;
            if (restoredCanvas.current === target) restoredCanvas.current = null;
        };
    }, [key]);

    useLayoutEffect(() => {
        const target = canvas.current;
        if (!glass || !target || !ready || reduceTransparency || lostCanvas.current === target) return;
        // Resize / source keys must agree before a canvas can become visible.
        // Replayed effects and metadata-only updates must not restart a fade.
        const previous = drawnBitmap.current;
        if (previous?.key === key && previous.glass === glass && previous.canvas === target) return;
        try {
            target.width = glass.width; target.height = glass.height;
            const context = target.getContext("2d");
            if (!context || context.isContextLost?.()) {
                // eslint-disable-next-line react-hooks/set-state-in-effect
                setCanvasFailedKey(key);
                return;
            }
            context.putImageData(new ImageData(maskEpisodeGlass(glass, imageEnd), glass.width, glass.height), 0, 0);
            if (context.isContextLost?.()) {
                setCanvasFailedKey(key);
                return;
            }
        } catch {
            setCanvasFailedKey(key);
            return; // The sharp still and dark feather remain available.
        }
        const restoring = restoredCanvas.current === target;
        restoredCanvas.current = null;
        const now = Date.now();
        const wasDisplayed = displayedGlass.has(glass);
        displayedGlass.add(glass);
        drawnBitmap.current = { key, glass, canvas: target };
        if (releasedRef.current?.uri !== imageSrc) {
            // Sharp still and calibrated glass arrive together before paint:
            // reveal them as one finished composite without a flat gray stage.
            const elapsed = now - ready.decodedAt;
            const syncRemount = wasDisplayed && elapsed >= 0 && elapsed <= SIMULTANEOUS_DISPLAY_MS;
            const nextRelease: MaterialRelease = { uri: imageSrc, at: now, reveal: syncRemount ? "instant" : "fade" };
            releasedRef.current = nextRelease;
            // Commit both states synchronously before paint so an empty canvas cannot flash.
            setReleased(nextRelease);
            setDrawn({ key, reveal: "instant" });
            return;
        }
        const elapsed = now - releasedRef.current.at;
        const instant = restoring || (wasDisplayed && elapsed >= 0 && elapsed <= SIMULTANEOUS_DISPLAY_MS);
        setDrawn({ key, reveal: instant ? "instant" : "fade" });
    }, [glass, imageSrc, key, ready, reduceTransparency, imageEnd, restoreRevision]);

    useLayoutEffect(() => {
        if (!sharpReady || releasedRef.current?.uri === imageSrc) return;
        const reduced = reduceTransparency || window.matchMedia("(prefers-reduced-transparency: reduce)").matches;
        if (!reduced && !glassUnavailable && imageEnd) return;
        const nextRelease: MaterialRelease = { uri: imageSrc, at: Date.now(), reveal: "fade" };
        releasedRef.current = nextRelease;
        // eslint-disable-next-line react-hooks/set-state-in-effect
        setReleased(nextRelease);
    }, [sharpReady, imageSrc, reduceTransparency, glassUnavailable, imageEnd]);

    useEffect(() => {
        if (!sharpReady || releasedRef.current?.uri === imageSrc) return;
        if (reduceTransparency || glassUnavailable || !imageEnd || preparedGlass) return;
        const timer = setTimeout(() => {
            if (committedFrame.current.stillIdentity !== stillIdentity || releasedRef.current?.uri === imageSrc) return;
            const nextRelease: MaterialRelease = { uri: imageSrc, at: Date.now(), reveal: "fade" };
            releasedRef.current = nextRelease;
            setReleased(nextRelease);
        }, GLASS_REVEAL_WAIT_MS);
        return () => clearTimeout(timer);
    }, [sharpReady, imageSrc, reduceTransparency, glassUnavailable, imageEnd, preparedGlass, stillIdentity]);

    return (
        <div ref={layer} className={styles.episodeMaterial}
            data-material-pending={!materialRelease ? "" : undefined}
            data-material-reveal={materialRelease?.reveal}
            data-glass-ready={presentation ? true : undefined}
            data-glass-reveal={presentation?.reveal} aria-hidden="true">
            <div data-episode-artwork="" className={styles.episodeArtwork}>
                <ArtworkImage key={imageSrc} src={imageSrc} loading="eager" fetchPriority={priority <= 1 ? "high" : "auto"} alt={alt}
                    width={320} height={180} draggable={false} waitForDecode reveal="late"
                    className={styles.episodeStill + " absolute inset-0 block w-full h-full object-cover"}
                    onReady={onStillReady} onUnavailable={onStillUnavailable} />
            </div>
            <canvas key={key} ref={canvas} className={styles.episodeGlassCanvas} aria-hidden="true" />
        </div>
    );
}
