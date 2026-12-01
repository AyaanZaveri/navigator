// Portable pixel renderer matching the Expo episode glass calibration.
// Keep the algorithm in sync with mobile/lib/episode-glass.ts; the parity test
// compares both renderers byte for byte. No DOM or native dependencies.
const APPLE_GLASS_ALPHA = 0.62;
const BRIGHT_GLASS_ALPHA = 0.72;
const APPLE_GLASS_RGB = [60, 60, 63] as const;
const BRIGHT_GLASS_RGB = [36, 36, 40] as const;

function lowerStillPeak(brightness?: readonly (readonly number[])[] | null, contentStart = 0.48): number | null {
    if (!brightness?.length) return null;
    const linear = (value: number) => value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    const srgb = (value: number) => value <= 0.0031308 ? value * 12.92 : 1.055 * Math.pow(value, 1 / 2.4) - 0.055;
    const lowerRows = brightness.slice(Math.max(0, Math.floor((contentStart - 0.12) * brightness.length)));
    const peak = Math.max(...lowerRows.map(row => srgb(0.2126 * linear(row[0]) + 0.7152 * linear(row[1]) + 0.0722 * linear(row[2]))));
    return Number.isFinite(peak) ? peak : null;
}

/** Choose the frosted dark glass veil opacity. Ordinary and dark stills use
 * Apple's neutral charcoal glass (62% @ rgb 60,60,63) so dark shadows lift
 * cleanly instead of turning muddy. Very bright or unsampled stills deepen
 * smoothly to preserve 4.5:1 contrast for #dedede supporting text. */
export function episodeScrimOpacity(brightness?: readonly (readonly number[])[] | null, contentStart = 0.48): number {
    const peak = lowerStillPeak(brightness, contentStart);
    if (peak === null) return BRIGHT_GLASS_ALPHA;
    if (peak <= 0.78) return APPLE_GLASS_ALPHA;
    const t = Math.min(1, (peak - 0.78) / 0.22);
    return APPLE_GLASS_ALPHA + (BRIGHT_GLASS_ALPHA - APPLE_GLASS_ALPHA) * t;
}

function episodeGlassColor(brightness?: readonly (readonly number[])[] | null, contentStart = 0.48): readonly [number, number, number] {
    const peak = lowerStillPeak(brightness, contentStart);
    if (peak === null) return BRIGHT_GLASS_RGB;
    if (peak <= 0.78) return APPLE_GLASS_RGB;
    const t = Math.min(1, (peak - 0.78) / 0.22);
    return [
        Math.round(APPLE_GLASS_RGB[0] + (BRIGHT_GLASS_RGB[0] - APPLE_GLASS_RGB[0]) * t),
        Math.round(APPLE_GLASS_RGB[1] + (BRIGHT_GLASS_RGB[1] - APPLE_GLASS_RGB[1]) * t),
        Math.round(APPLE_GLASS_RGB[2] + (BRIGHT_GLASS_RGB[2] - APPLE_GLASS_RGB[2]) * t),
    ];
}

// The approved glass demo used a 226-point-wide canvas with an uncropped
// 16:9 still at its top and an edge extension below it. Keep these stops in
// that coordinate space, then map them onto the actual card geometry.
const REFERENCE_IMAGE_END = (393 * 9 / 16) / 368;
export const EPISODE_GLASS_LAYERS = [
    { sigma: 1.8, start: 0.44, end: 0.52, saturation: 1.06 },
    { sigma: 4, start: 0.49, end: 0.58, saturation: 1.08 },
    { sigma: 8, start: 0.55, end: 0.66, saturation: 1.08 },
    { sigma: 14, start: 0.62, end: 0.76, saturation: 1.08 },
    { sigma: 22, start: 0.70, end: 0.86, saturation: 1.06 },
    { sigma: 32, start: 0.79, end: 0.96, saturation: 1.05 },
] as const;

export function episodeGlassPosition(position: number, imageEnd: number) {
    return position <= REFERENCE_IMAGE_END
        ? position / REFERENCE_IMAGE_END * imageEnd
        : imageEnd + (position - REFERENCE_IMAGE_END) / (1 - REFERENCE_IMAGE_END) * (1 - imageEnd);
}

export function episodeGlassGeometry(imageHeight: number, cardHeight: number) {
    // Bound the number of cache variants, but don't round so much that the
    // native sharp image and the generated glass disagree at their shared edge.
    return Math.max(0.12, Math.min(0.98, Math.round(imageHeight / Math.max(1, cardHeight) * 1000) / 1000));
}

export type EpisodeGlassPixels = { width: number; height: number; data: Uint8Array };
const clamp = (value: number, max: number) => Math.max(0, Math.min(max, value));

/** Fit the original still exactly like the native 16:9 cover image. Extend
 * its actual final pixel row, not averaged colors, into the copy area. */
export function extendEpisodePixels(source: EpisodeGlassPixels, width: number, height: number, imageHeight: number) {
    const out = new Uint8Array(width * height * 3);
    const scale = Math.max(width / source.width, imageHeight / source.height);
    const offsetX = (source.width - width / scale) / 2;
    const offsetY = (source.height - imageHeight / scale) / 2;
    for (let y = 0; y < imageHeight; y++) {
        const sy = clamp(offsetY + (y + 0.5) / scale - 0.5, source.height - 1);
        const y0 = Math.floor(sy), y1 = Math.min(source.height - 1, y0 + 1), dy = sy - y0;
        for (let x = 0; x < width; x++) {
            const sx = clamp(offsetX + (x + 0.5) / scale - 0.5, source.width - 1);
            const x0 = Math.floor(sx), x1 = Math.min(source.width - 1, x0 + 1), dx = sx - x0;
            for (let c = 0; c < 3; c++) {
                const a = source.data[(y0 * source.width + x0) * 3 + c];
                const b = source.data[(y0 * source.width + x1) * 3 + c];
                const d = source.data[(y1 * source.width + x0) * 3 + c];
                const e = source.data[(y1 * source.width + x1) * 3 + c];
                out[(y * width + x) * 3 + c] = Math.round((a + (b - a) * dx) * (1 - dy) + (d + (e - d) * dx) * dy);
            }
        }
    }
    const last = out.subarray((imageHeight - 1) * width * 3, imageHeight * width * 3);
    for (let y = imageHeight; y < height; y++) out.set(last, y * width * 3);
    return out;
}

// Three separable box passes approximate a Gaussian at constant cost per
// pixel, even for the wide lower blur. Clamp at both canvas edges as CSS does.
function boxPass(source: Float32Array, target: Float32Array, width: number, height: number, radius: number, horizontal: boolean) {
    const length = horizontal ? width : height;
    const lines = horizontal ? height : width;
    const stride = horizontal ? 3 : width * 3;
    const lineStride = horizontal ? width * 3 : 3;
    const divisor = 2 * radius + 1;
    for (let line = 0; line < lines; line++) {
        const base = line * lineStride;
        for (let c = 0; c < 3; c++) {
            const at = base + c;
            let sum = 0;
            for (let i = -radius; i <= radius; i++) sum += source[at + clamp(i, length - 1) * stride];
            for (let i = 0; i < length; i++) {
                target[at + i * stride] = sum / divisor;
                sum += source[at + Math.min(length - 1, i + radius + 1) * stride] - source[at + Math.max(0, i - radius) * stride];
            }
        }
    }
}

function gaussian(source: Float32Array, width: number, height: number, sigma: number, a: Float32Array, b: Float32Array) {
    // Match the variance of three odd-width box kernels to the requested sigma.
    const ideal = Math.sqrt(4 * sigma * sigma + 1);
    const lower = Math.max(1, Math.floor(ideal) | 1);
    const low = lower > ideal ? lower - 2 : lower;
    const count = Math.round((12 * sigma * sigma - 3 * low * low - 12 * low - 9) / (-4 * low - 4));
    let input = source;
    for (let pass = 0; pass < 3; pass++) {
        const radius = ((pass < count ? low : low + 2) - 1) / 2;
        boxPass(input, a, width, height, radius, true);
        boxPass(a, b, width, height, radius, false);
        input = b;
    }
    return b;
}

export function* renderEpisodeGlassSteps(source: EpisodeGlassPixels, imageEnd: number) {
    // This is a lower-detail overlay only. The original native still supplies
    // the sharp upper portion. Limit CPU and encoded cache size on both OSes.
    const width = Math.min(226, Math.max(64, Math.floor(512 * imageEnd * 16 / 9)));
    const imageHeight = Math.round(width * 9 / 16);
    const height = Math.max(imageHeight + 1, Math.round(imageHeight / imageEnd));
    const seam = imageHeight / height;
    const extended = extendEpisodePixels(source, width, height, imageHeight);
    yield;
    const pixels = Float32Array.from(extended);
    const a = new Float32Array(pixels.length), b = new Float32Array(pixels.length);
    for (const layer of EPISODE_GLASS_LAYERS) {
    // Each masked filter samples the previous composite, including the still
    // and its extension. In particular, the strong lower blur never wipes
    // out the real pixels just before the 16:9 seam.
        const blurred = gaussian(pixels, width, height, layer.sigma * width / 226, a, b);
        const start = episodeGlassPosition(layer.start, seam);
        const end = episodeGlassPosition(layer.end, seam);
        for (let y = 0; y < height; y++) {
            const alpha = Math.max(0, Math.min(1, ((y + 0.5) / height - start) / (end - start)));
            if (!alpha) continue;
            for (let x = 0; x < width; x++) {
                const i = (y * width + x) * 3;
                const luma = 0.213 * blurred[i] + 0.715 * blurred[i + 1] + 0.072 * blurred[i + 2];
                for (let c = 0; c < 3; c++) {
                    const saturated = clamp(luma + (blurred[i + c] - luma) * layer.saturation, 255);
                    pixels[i + c] += (saturated - pixels[i + c]) * alpha;
                }
            }
        }
        yield;
    }
    // The one neutral glass veil is applied to this continuous blurred image,
    // after all six filter passes. The brightness sample never supplies pixels.
    const brightness = Array.from({ length: 16 }, (_, row) => {
        const y = Math.round(row * (imageHeight - 1) / 15);
        const sums = [0, 0, 0];
        for (let x = 0; x < width; x++) for (let c = 0; c < 3; c++) sums[c] += extended[(y * width + x) * 3 + c];
        return sums.map(value => value / width / 255);
    });
    const stillStart = Math.min(1, Math.max(0.12, Math.min(0.70, seam * 0.85)) / seam);
    const glassColor = [...episodeGlassColor(brightness, stillStart), Number(episodeScrimOpacity(brightness, stillStart).toFixed(3))];
    const referenceStops = [0, 0.43, 0.50, 0.56, 0.61, 0.68, 0.78, 0.96, 1];
    const referenceAlpha = [0, 0, 0.18, 0.31, 0.41, 0.50, 0.58, 0.62, 0.62];
    const locations = referenceStops.map(position => episodeGlassPosition(position, seam));
    const tint = referenceAlpha.map(alpha => alpha / 0.62 * glassColor[3]);
    const data = new Uint8Array(width * height * 4);
    for (let y = 0; y < height; y++) {
        const position = (y + 0.5) / height;
        let j = 1;
        while (j < locations.length - 1 && position > locations[j]) j++;
        const t = Math.max(0, Math.min(1, (position - locations[j - 1]) / (locations[j] - locations[j - 1])));
        const alpha = tint[j - 1] + (tint[j] - tint[j - 1]) * t;
        for (let x = 0; x < width; x++) {
            const i = y * width + x;
            for (let c = 0; c < 3; c++) data[i * 4 + c] = Math.round(pixels[i * 3 + c] * (1 - alpha) + glassColor[c] * alpha);
            data[i * 4 + 3] = 255;
        }
    }
    return { width, height, data, brightness };
}

export function renderEpisodeGlass(source: EpisodeGlassPixels, imageEnd: number) {
    const steps = renderEpisodeGlassSteps(source, imageEnd);
    let next = steps.next();
    while (!next.done) next = steps.next();
    return next.value;
}

