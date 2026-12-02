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

function paintGlass(canvas: HTMLCanvasElement, image: HTMLImageElement, profile: Profile) {
    const parent = canvas.parentElement;
    if (!parent || !image.complete || !image.naturalWidth || !parent.clientWidth || !parent.clientHeight) return false;
    const width = Math.min(profile === "hero" ? 640 : 480, parent.clientWidth);
    const ratio = width / parent.clientWidth;
    const height = Math.max(1, Math.round(parent.clientHeight * ratio));
    const scale = Math.max(width / image.naturalWidth, height / image.naturalHeight);
    const sourceWidth = width / scale, sourceHeight = height / scale;
    const sx = (image.naturalWidth - sourceWidth) / 2;
    const sy = (image.naturalHeight - sourceHeight) * (profile === "hero" ? .24 : .5);
    const output = canvas.getContext("2d");
    const scratch = canvas.ownerDocument.createElement("canvas");
    const small = canvas.ownerDocument.createElement("canvas");
    const layer = scratch.getContext("2d"), sample = small.getContext("2d");
    if (!output || !layer || !sample) return false;
    canvas.width = scratch.width = width;
    canvas.height = scratch.height = height;
    for (const { radius, stops } of profiles[profile]) {
        // Downsample and interpolate once into a static raster. This works
        // with cross-origin artwork without pixel readback or another request.
        const divisor = Math.max(1, radius * ratio * 2.2);
        small.width = Math.max(2, Math.round(width / divisor));
        small.height = Math.max(2, Math.round(height / divisor));
        sample.imageSmoothingEnabled = true;
        sample.imageSmoothingQuality = "high";
        sample.drawImage(image, sx, sy, sourceWidth, sourceHeight, 0, 0, small.width, small.height);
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
    return true;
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
        const preference = window.matchMedia("(prefers-reduced-transparency: reduce)");
        const draw = () => {
            if (disposed || preference.matches) return;
            const key = JSON.stringify([image.currentSrc || image.src, parent.clientWidth, parent.clientHeight]);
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
        draw();
        image.addEventListener("load", loaded);
        preference.addEventListener?.("change", draw);
        const resize = typeof ResizeObserver === "undefined" ? null : new ResizeObserver(draw);
        resize?.observe(parent);
        return () => {
            disposed = true;
            resize?.disconnect();
            image.removeEventListener("load", loaded);
            preference.removeEventListener?.("change", draw);
        };
    }, [source, profile]);
    return <canvas ref={ref} className={className} data-artwork-glass={profile} aria-hidden="true" />;
}
