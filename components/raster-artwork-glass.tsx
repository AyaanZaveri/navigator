"use client";

import { useLayoutEffect, useRef } from "react";
import { artworkSampleUrl, publicArtworkUrl } from "@/lib/artwork";

type Profile = "resume" | "hero";
type Stop = readonly [number, number];

const smoothRamp = (start: number, end: number): Stop[] => [
    [start, 0], [start + (end - start) * .2, .104],
    [(start + end) / 2, .5], [start + (end - start) * .8, .896], [end, 1],
];

const profiles = {
    resume: [{ radius: 3, stops: smoothRamp(.70, .86) }, { radius: 11, stops: smoothRamp(.78, 1) }],
    hero: Array.from({ length: 4 }, (_, i) => {
        // Preserve the existing four bottom-blur bands in full-image coordinates.
        const start = .62 + .38 * (i + 1) / 6;
        const step = .38 / 6;
        return { radius: (i + 1) * 2.8, stops: [
            [start, 0], [start + step, 1], [start + 2 * step, 1],
            [start + 3 * step, 0],
        ] as Stop[] };
    }),
};

function renderGlass(document: Document, image: HTMLImageElement, profile: Profile, parentWidth: number, parentHeight: number) {
    if (!image.complete || !image.naturalWidth || !parentWidth || !parentHeight) return null;
    const width = Math.min(profile === "hero" ? 640 : 480, parentWidth);
    const ratio = width / parentWidth;
    const height = Math.max(1, Math.round(parentHeight * ratio));
    const scale = Math.max(width / image.naturalWidth, height / image.naturalHeight);
    const sourceWidth = width / scale, sourceHeight = height / scale;
    const sx = (image.naturalWidth - sourceWidth) / 2;
    const sy = (image.naturalHeight - sourceHeight) * (profile === "hero" ? .24 : .5);
    const base = document.createElement("canvas");
    const composite = document.createElement("canvas");
    const scratch = document.createElement("canvas");
    const levels = [document.createElement("canvas"), document.createElement("canvas")];
    const baseContext = base.getContext("2d"), output = composite.getContext("2d");
    const layer = scratch.getContext("2d");
    const samplers = levels.map(level => level.getContext("2d"));
    if (!baseContext || !output || !layer || !samplers[0] || !samplers[1]) return null;
    base.width = composite.width = scratch.width = width;
    base.height = composite.height = scratch.height = height;
    baseContext.imageSmoothingQuality = "high";
    baseContext.drawImage(image, sx, sy, sourceWidth, sourceHeight, 0, 0, width, height);
    for (const { radius, stops } of profiles[profile]) {
        // Interpolate through a series of small steps. A single large
        // downsample in WebKit aliases high-frequency artwork into color
        // bands instead of averaging it. No pixel readback or second fetch
        // is needed, including for cross-origin images.
        const divisor = Math.max(1, radius * ratio * 2.2);
        const goalWidth = Math.max(2, Math.round(width / divisor));
        const goalHeight = Math.max(2, Math.round(height / divisor));
        let small = base, index = 0;
        while (small.width > goalWidth || small.height > goalHeight) {
            const next = levels[index];
            next.width = Math.max(goalWidth, Math.ceil(small.width / 2));
            next.height = Math.max(goalHeight, Math.ceil(small.height / 2));
            const sampler = samplers[index]!;
            sampler.imageSmoothingEnabled = true;
            sampler.imageSmoothingQuality = "high";
            sampler.drawImage(small, 0, 0, next.width, next.height);
            small = next;
            index = 1 - index;
        }
        layer.clearRect(0, 0, width, height);
        layer.globalCompositeOperation = "source-over";
        layer.imageSmoothingEnabled = true;
        layer.imageSmoothingQuality = "high";
        layer.drawImage(small, 0, 0, width, height);
        const gradient = layer.createLinearGradient(0, 0, 0, height);
        for (let i = 0; i < stops.length; i++) {
            const [position, opacity] = stops[i];
            if (position > 1) {
                const [previous, alpha] = stops[i - 1];
                const endpoint = alpha + (opacity - alpha) * (1 - previous) / (position - previous);
                gradient.addColorStop(1, `rgba(0,0,0,${endpoint})`);
                break;
            }
            gradient.addColorStop(position, `rgba(0,0,0,${opacity})`);
        }
        layer.globalCompositeOperation = "destination-in";
        layer.fillStyle = gradient;
        layer.fillRect(0, 0, width, height);
        output.drawImage(scratch, 0, 0);
    }
    return composite;
}

function encodeGlass(canvas: HTMLCanvasElement): Promise<Blob | null> {
    return new Promise(resolve => {
        try { canvas.toBlob(resolve, "image/png"); }
        catch { resolve(null); } // Normal cross-origin security policy.
    });
}

function loadGlassImage(document: Document, url: string, signal: AbortSignal, cors = false): Promise<HTMLImageElement | null> {
    return new Promise(resolve => {
        if (signal.aborted) { resolve(null); return; }
        const image = document.createElement("img");
        if (cors) image.crossOrigin = "anonymous";
        image.decoding = "async";
        const finish = (ok: boolean) => {
            clearTimeout(timeout);
            signal.removeEventListener("abort", abort);
            image.onload = image.onerror = null;
            if (!ok) image.removeAttribute("src");
            resolve(ok && image.naturalWidth ? image : null);
        };
        const abort = () => finish(false);
        const timeout = setTimeout(abort, 8000);
        signal.addEventListener("abort", abort, { once: true });
        image.onload = () => finish(true);
        image.onerror = abort;
        image.src = url;
    });
}

/** Prefer a normal decoded image for the settled glass. A CORS-restricted
 * artwork source can still use the retained canvas without losing blur. */
async function staticGlassBlob(composite: HTMLCanvasElement, source: string, width: number, height: number, signal: AbortSignal) {
    const direct = await encodeGlass(composite);
    if (direct || signal.aborted) return direct;
    const safe = publicArtworkUrl(source);
    if (!safe) return null;
    // Same public artwork sampling path as episode cards; never proxy
    // private or non-provider URLs. Keep the original crop and blur profile.
    for (const url of new Set([safe, artworkSampleUrl(safe)])) {
        const image = await loadGlassImage(composite.ownerDocument, url, signal, true);
        if (signal.aborted) return null;
        if (!image) continue;
        const raster = renderGlass(composite.ownerDocument, image, "resume", width, height);
        if (raster) {
            const blob = await encodeGlass(raster);
            if (blob) return blob;
        }
    }
    return null;
}

/** Draw from the decoded sibling, never a live filter or mask. Resume cards
 * promote the settled glass to a static image; hero artwork keeps its raster. */
export function RasterArtworkGlass({ source, profile, className }: {
    source: string;
    profile: Profile;
    className?: string;
}) {
    const ref = useRef<HTMLCanvasElement>(null);
    const surfaceRef = useRef<HTMLSpanElement>(null);
    useLayoutEffect(() => {
        const canvas = ref.current;
        const surface = profile === "resume" ? surfaceRef.current : canvas;
        const parent = surface?.parentElement;
        const image = parent?.querySelector<HTMLImageElement>(":scope > img");
        if (!canvas || !surface || !parent || !image) return;
        let disposed = false;
        let painted = "";
        let contextLost = false;
        let pending: AbortController | undefined;
        let objectUrl: string | undefined;
        const preference = window.matchMedia("(prefers-reduced-transparency: reduce)");
        const clearStatic = () => {
            if (objectUrl) URL.revokeObjectURL(objectUrl);
            objectUrl = undefined;
            if (profile === "resume") {
                surface.style.removeProperty("background-image");
                delete surface.dataset.glassStatic;
            }
        };
        const publishStatic = async (composite: HTMLCanvasElement, source: string, width: number, height: number, key: string, attempt: AbortController) => {
            const { signal } = attempt;
            let url: string | undefined;
            const discard = () => {
                if (url) URL.revokeObjectURL(url);
                url = undefined;
            };
            signal.addEventListener("abort", discard, { once: true });
            try {
                const blob = await staticGlassBlob(composite, source, width, height, signal);
                if (!blob || disposed || signal.aborted) return;
                url = URL.createObjectURL(blob);
                const decoded = await loadGlassImage(canvas.ownerDocument, url, signal);
                if (!decoded || disposed || signal.aborted) return;
                if (decoded.decode) await decoded.decode();
                if (disposed || signal.aborted || source !== (image.currentSrc || image.src)
                    || width !== parent.clientWidth || height !== parent.clientHeight) return;
                // Publish only after the replacement image is ready. No live
                // canvas backing remains in the visible press surface.
                clearStatic();
                surface.style.backgroundImage = `url("${url}")`;
                objectUrl = url;
                url = undefined;
                surface.dataset.glassStatic = "true";
                surface.dataset.glassPainted = "true";
                painted = key;
                canvas.width = canvas.height = 1;
            } catch {
                // The already painted canvas remains usable.
            } finally {
                signal.removeEventListener("abort", discard);
                discard();
            }
        };
        const draw = () => {
            if (disposed || preference.matches || contextLost) return;
            const source = image.currentSrc || image.src;
            const width = parent.clientWidth, height = parent.clientHeight;
            const key = JSON.stringify([source, width, height]);
            if (key === painted) return;
            try {
                const composite = renderGlass(canvas.ownerDocument, image, profile, width, height);
                const target = canvas.getContext("2d", profile === "resume" ? { willReadFrequently: true } : undefined);
                if (!composite || !target || target.isContextLost?.()) return;
                canvas.width = composite.width;
                canvas.height = composite.height;
                target.drawImage(composite, 0, 0);
                if (target.isContextLost?.()) return;
                pending?.abort();
                clearStatic();
                surface.dataset.glassPainted = "true";
                painted = key;
                if (profile === "resume") {
                    pending = new AbortController();
                    void publishStatic(composite, source, width, height, key, pending);
                }
            } catch {
                // The sharp image and neutral gradient remain readable.
            }
        };
        const loaded = () => {
            if (image.decode) void image.decode().then(draw, draw);
            else draw();
        };
        const lost = () => {
            contextLost = true;
            if (surface.dataset.glassStatic === "true") return;
            // Do not cancel static encoding; it can still restore the glass.
            painted = "";
            delete surface.dataset.glassPainted;
        };
        const restored = () => {
            contextLost = false;
            if (surface.dataset.glassStatic !== "true") painted = "";
            draw();
        };
        canvas.addEventListener("contextlost", lost);
        canvas.addEventListener("contextrestored", restored);
        draw();
        image.addEventListener("load", loaded);
        preference.addEventListener?.("change", draw);
        const resize = typeof ResizeObserver === "undefined" ? null : new ResizeObserver(draw);
        resize?.observe(parent);
        return () => {
            disposed = true;
            pending?.abort();
            clearStatic();
            delete surface.dataset.glassPainted;
            resize?.disconnect();
            image.removeEventListener("load", loaded);
            canvas.removeEventListener("contextlost", lost);
            canvas.removeEventListener("contextrestored", restored);
            preference.removeEventListener?.("change", draw);
        };
    }, [source, profile]);
    if (profile === "resume") {
        return <span ref={surfaceRef} className={className} data-artwork-glass={profile} aria-hidden="true">
            <canvas ref={ref} />
        </span>;
    }
    return <canvas ref={ref} className={className} data-artwork-glass={profile} aria-hidden="true" />;
}
