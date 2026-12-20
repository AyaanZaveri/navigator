/** Reject featureless fades and title-like frames without running another
 * decoder. Ignore letterbox bars and look for detail outside the title area. */
export function isSceneFrame(data: Uint8ClampedArray, width: number, height: number) {
    const margin = Math.floor(height / 8);
    const histogram = new Uint16Array(32);
    let count = 0, dark = 0, sum = 0, squares = 0, edges = 0, outerEdges = 0;
    for (let y = margin; y < height - margin; y++) {
        let previous = 0;
        for (let x = 0; x < width; x++) {
            const offset = 4 * (y * width + x);
            const value = (data[offset] * 3 + data[offset + 1] * 6 + data[offset + 2]) / 10;
            histogram[Math.floor(value / 8)]++;
            if (value < 20) dark++;
            if (x && Math.abs(value - previous) >= 10) {
                edges++;
                if (x < width / 5 || x >= width * .8 || y < height * .3 || y >= height * .7) outerEdges++;
            }
            previous = value;
            count++;
            sum += value;
            squares += value * value;
        }
    }
    const variance = squares / count - (sum / count) ** 2;
    if (dark >= count * .98 || variance < 36 || edges < count * .015) return false;
    // Bright letters occupying a small part of a flat background.
    const flat = Math.max(...histogram) / count;
    return flat < .85 && (flat < .6 || outerEdges >= edges * .12);
}

/** Keep a chapter image independently of the decoder's rolling preview cache. */
export async function loadChapterImage(src: string, signal: AbortSignal): Promise<string | null> {
    const response = await fetch(src, { signal });
    if (!response.ok) return null;
    const blob = await response.blob();
    if (signal.aborted || !blob.size) return null;

    const url = URL.createObjectURL(blob);
    let usable = false;
    try {
        const image = new Image();
        image.src = url;
        await image.decode();
        if (signal.aborted) return null;

        const canvas = document.createElement("canvas");
        canvas.width = 64;
        canvas.height = 36;
        const context = canvas.getContext("2d");
        if (context) {
            context.drawImage(image, 0, 0, canvas.width, canvas.height);
            const { data } = context.getImageData(0, 0, canvas.width, canvas.height);
            if (!isSceneFrame(data, canvas.width, canvas.height)) return null;
        }
        usable = true;
        return url;
    } finally {
        if (!usable) URL.revokeObjectURL(url);
    }
}
