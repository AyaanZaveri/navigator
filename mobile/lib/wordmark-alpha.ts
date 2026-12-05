import type { WordmarkBounds } from './detail-presentation';

/** TMDB serves the same logo at small widths. Measure a 300-pixel copy so
 * the decode stays cheap on the JS thread. Other providers return undefined
 * and keep the ThumbHash estimate. */
export function wordmarkMeasurementUrl(uri?: string): string | undefined {
  const match = uri?.match(/^https:\/\/image\.tmdb\.org\/t\/p\/[a-z0-9_]+\/([A-Za-z0-9_-]+\.png)$/);
  return match ? `https://image.tmdb.org/t/p/w300/${match[1]}` : undefined;
}

type Alpha = { width: number; height: number; alpha: Uint8Array };
const MAX_PIXELS = 400 * 400;

function u32(bytes: Uint8Array, offset: number) {
  return ((bytes[offset] << 24) | (bytes[offset + 1] << 16) | (bytes[offset + 2] << 8) | bytes[offset + 3]) >>> 0;
}

function paeth(a: number, b: number, c: number) {
  const p = a + b - c;
  const pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - c);
  return pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
}

/** Read only the alpha channel of a small, 8-bit, non-interlaced PNG.
 * Return undefined for any other format; the caller then keeps its estimate. */
export function decodePngAlpha(bytes: Uint8Array): Alpha | undefined {
  const signature = [137, 80, 78, 71, 13, 10, 26, 10];
  if (bytes.length < 33 || signature.some((value, index) => bytes[index] !== value)) return undefined;
  let width = 0, height = 0, colorType = -1;
  let transparency: Uint8Array | undefined;
  const data: Uint8Array[] = [];
  for (let offset = 8; offset + 12 <= bytes.length;) {
    const length = u32(bytes, offset);
    const type = String.fromCharCode(bytes[offset + 4], bytes[offset + 5], bytes[offset + 6], bytes[offset + 7]);
    const body = bytes.subarray(offset + 8, offset + 8 + length);
    if (body.length !== length) return undefined;
    if (type === 'IHDR') {
      width = u32(body, 0);
      height = u32(body, 4);
      colorType = body[9];
      // Bit depth 8 and no interlacing only.
      if (body[8] !== 8 || body[12] !== 0) return undefined;
    } else if (type === 'tRNS') transparency = body;
    else if (type === 'IDAT') data.push(body);
    else if (type === 'IEND') break;
    offset += length + 12;
  }
  const channels = colorType === 6 ? 4 : colorType === 4 ? 2 : colorType === 3 ? 1 : 0;
  // Gray and RGB without a palette have no per-pixel alpha to measure.
  if (!channels || !width || !height || width * height > MAX_PIXELS || !data.length) return undefined;
  if (colorType === 3 && !transparency) return undefined;
  const compressed = new Uint8Array(data.reduce((total, part) => total + part.length, 0));
  let position = 0;
  for (const part of data) { compressed.set(part, position); position += part.length; }
  const stride = width * channels;
  let raw: Uint8Array;
  try {
    const { unzlibSync } = require('fflate/browser') as typeof import('fflate/browser');
    raw = unzlibSync(compressed);
  } catch {
    return undefined;
  }
  if (raw.length < (stride + 1) * height) return undefined;
  const alpha = new Uint8Array(width * height);
  let previous = new Uint8Array(stride);
  let current = new Uint8Array(stride);
  for (let y = 0; y < height; y++) {
    const row = y * (stride + 1);
    const filter = raw[row];
    for (let i = 0; i < stride; i++) {
      const value = raw[row + 1 + i];
      const left = i >= channels ? current[i - channels] : 0;
      const up = previous[i];
      const upLeft = i >= channels ? previous[i - channels] : 0;
      current[i] = filter === 0 ? value : filter === 1 ? value + left : filter === 2 ? value + up
        : filter === 3 ? value + ((left + up) >> 1) : filter === 4 ? value + paeth(left, up, upLeft) : -1;
    }
    if (filter > 4) return undefined;
    for (let x = 0; x < width; x++) {
      alpha[y * width + x] = colorType === 3 ? (transparency![current[x]] ?? 255) : current[x * channels + channels - 1];
    }
    [previous, current] = [current, previous];
  }
  return { width, height, alpha };
}

/** Normalized bounds of the visible ink. A row or column counts when a few
 * pixels are clearly visible, so faint glows and stray pixels do not. */
export function measureAlphaBounds({ width, height, alpha }: Alpha, threshold = 32): WordmarkBounds | undefined {
  const rows = new Uint32Array(height);
  const columns = new Uint32Array(width);
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      if (alpha[y * width + x] >= threshold) { rows[y]++; columns[x]++; }
    }
  }
  const range = (counts: Uint32Array, minimum: number) => {
    let start = -1, end = -1;
    counts.forEach((count, index) => { if (count >= minimum) { if (start < 0) start = index; end = index; } });
    return start < 0 ? undefined : { start, end };
  };
  const vertical = range(rows, Math.max(1, Math.round(width * 0.005)));
  const horizontal = range(columns, Math.max(1, Math.round(height * 0.01)));
  if (!vertical || !horizontal) return undefined;
  return {
    left: horizontal.start / width,
    top: vertical.start / height,
    width: (horizontal.end + 1 - horizontal.start) / width,
    height: (vertical.end + 1 - vertical.start) / height,
  };
}

/** Fetch and measure the small copy. Undefined means keep the estimate. */
export async function measureWordmarkBounds(uri?: string, timeoutMs = 5000): Promise<WordmarkBounds | undefined> {
  const url = wordmarkMeasurementUrl(uri);
  if (!url) return undefined;
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const response = await fetch(url, { signal: controller.signal });
    if (!response.ok) return undefined;
    const decoded = decodePngAlpha(new Uint8Array(await response.arrayBuffer()));
    return decoded && measureAlphaBounds(decoded);
  } catch {
    return undefined;
  } finally {
    clearTimeout(timer);
  }
}
