"use client";

import { useLayoutEffect, useRef } from "react";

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

type Offset = (free: number, ratio: number) => number;

/** Read the sibling image's computed `object-position`, so the raster uses
 * the same crop as the sharp image at every breakpoint. */
function objectPosition(image: HTMLImageElement, profile: Profile): { key: string; x: Offset; y: Offset } {
    const fallback = [.5, profile === "hero" ? .24 : .5];
    const value = image.ownerDocument?.defaultView?.getComputedStyle?.(image).objectPosition ?? "";
    const tokens = value.trim().split(/\s+/);
    const axis = (token: string | undefined, preset: number): Offset => {
        const number = Number.parseFloat(token ?? "");
        if (token?.endsWith("%") && Number.isFinite(number)) return free => free * number / 100;
        if (token?.endsWith("px") && Number.isFinite(number)) return (_free, ratio) => number * ratio;
        return free => free * preset;
    };
    const valid = tokens.length === 2;
    return { key: value, x: axis(valid ? tokens[0] : undefined, fallback[0]), y: axis(valid ? tokens[1] : undefined, fallback[1]) };
}

function paintGlass(canvas: HTMLCanvasElement, image: HTMLImageElement, profile: Profile) {
    const parent = canvas.parentElement;
    if (!parent || !image.complete || !image.naturalWidth || !parent.clientWidth || !parent.clientHeight) return false;
    const width = Math.min(profile === "hero" ? 640 : 480, parent.clientWidth);
    const ratio = width / parent.clientWidth;
    const height = Math.max(1, Math.round(parent.clientHeight * ratio));
    // With a `w` srcset, naturalWidth is density-corrected, but a drawImage
    // source rectangle can use bitmap pixels (WebKit). Use the natural size
    // only for its aspect ratio and draw the whole image into a destination
    // rectangle, so no source coordinates are involved.
    const scale = Math.max(width / image.naturalWidth, height / image.naturalHeight);
    const drawWidth = image.naturalWidth * scale, drawHeight = image.naturalHeight * scale;
    const position = objectPosition(image, profile);
    const dx = position.x(width - drawWidth, ratio);
    const dy = position.y(height - drawHeight, ratio);
    // Resume glass is a small static raster. Prefer a software backing so
    // WebKit does not need to promote an accelerated canvas on card press.
    // Keep the original decode and downsampling path, with no readback.
    const target = canvas.getContext("2d", profile === "resume" ? { willReadFrequently: true } : undefined);
    const base = canvas.ownerDocument.createElement("canvas");
    const composite = canvas.ownerDocument.createElement("canvas");
    const scratch = canvas.ownerDocument.createElement("canvas");
    const levels = [canvas.ownerDocument.createElement("canvas"), canvas.ownerDocument.createElement("canvas")];
    const baseContext = base.getContext("2d"), output = composite.getContext("2d");
    const layer = scratch.getContext("2d");
    const samplers = levels.map(level => level.getContext("2d"));
    if (!target || target.isContextLost?.() || !baseContext || !output || !layer || !samplers[0] || !samplers[1]) return false;
    base.width = composite.width = scratch.width = width;
    base.height = composite.height = scratch.height = height;
    baseContext.imageSmoothingQuality = "high";
    baseContext.drawImage(image, dx, dy, drawWidth, drawHeight);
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
    // Publish only after the whole raster is ready. A failed responsive
    // image upgrade must not clear the previously painted glass.
    canvas.width = width;
    canvas.height = height;
    target.drawImage(composite, 0, 0);
    return !target.isContextLost?.();
}

/** Draw once from the existing decoded sibling, never a live filter/mask
 * or a duplicate network image. The bitmap stays in the retained card. */
export function RasterArtworkGlass({ source, profile, className }: {
    source: string;
    profile: Profile;
    className?: string;
}) {
    const ref = useRef<HTMLCanvasElement>(null);
    useLayoutEffect(() => {
        const canvas = ref.current;
        const parent = canvas?.parentElement;
        const image = parent?.querySelector<HTMLImageElement>(":scope > img");
        if (!canvas || !parent || !image) return;
        let disposed = false;
        let painted = "";
        let contextLost = false;
        const preference = window.matchMedia("(prefers-reduced-transparency: reduce)");
        const draw = () => {
            if (disposed || contextLost || preference.matches) return;
            const key = JSON.stringify([image.currentSrc || image.src, parent.clientWidth, parent.clientHeight,
                objectPosition(image, profile).key]);
            if (key === painted) return;
            try {
                if (paintGlass(canvas, image, profile)) {
                    canvas.dataset.glassPainted = "true";
                    painted = key;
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
            painted = "";
            delete canvas.dataset.glassPainted;
        };
        const restored = () => {
            contextLost = false;
            // The source and dimensions may be unchanged even though WebKit
            // cleared the backing store. Bypass the retained-paint key.
            painted = "";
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
            resize?.disconnect();
            image.removeEventListener("load", loaded);
            canvas.removeEventListener("contextlost", lost);
            canvas.removeEventListener("contextrestored", restored);
            preference.removeEventListener?.("change", draw);
        };
    }, [source, profile]);
    return <canvas key={profile} ref={ref} className={className} data-artwork-glass={profile} aria-hidden="true" />;
}
