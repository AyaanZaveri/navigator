import type { MediaItem, MetadataSource } from './home-catalog';

function validIMDbRating(value: MediaItem['imdbRating']) {
  const score = Number(value);
  return Number.isFinite(score) && score > 0 && score <= 10;
}

/** Keep real catalog data when a more detailed provider response omits a field. */
export function mergeTitleDetails(summary?: MediaItem, detail?: MediaItem): MediaItem | undefined {
  if (!summary || !detail || summary.id !== detail.id || summary.type !== detail.type) return detail ?? summary;
  return {
    ...summary,
    ...Object.fromEntries(Object.entries(detail).filter(([, value]) => value !== undefined)),
    ...(validIMDbRating(summary.imdbRating) && !validIMDbRating(detail.imdbRating) ? { imdbRating: summary.imdbRating } : undefined),
  } as MediaItem;
}

/** The source that produced a title's data. Older cached add-on items carry
 * only the add-on flag. */
export function titleSource(item: Pick<MediaItem, 'metadataSource' | 'addonMetadata'> | undefined): MetadataSource | undefined {
  return item?.metadataSource ?? (item?.addonMetadata ? 'addon' : undefined);
}

/** Merge newer data into a cached title only when one source produced both,
 * so a page never mixes one source's art or facts with another's. When the
 * sources differ, the newer data wins, unless the cached data comes from the
 * `preferred` source and the newer data does not. */
export function mergeSameSource(previous: MediaItem | undefined, next: MediaItem, preferred?: MetadataSource): MediaItem {
  if (!previous || previous.id !== next.id || previous.type !== next.type) return next;
  const before = titleSource(previous), after = titleSource(next);
  if (before === after) return mergeTitleDetails(previous, next) ?? next;
  return preferred && before === preferred ? previous : next;
}

type WordmarkPadding = { top: number; bottom: number };
const NO_PADDING: WordmarkPadding = { top: 0, bottom: 0 };

/** Decode the alpha-bearing ThumbHash header and validate its coefficient data. */
function decodeWordmarkThumbhash(thumbhash?: string) {
  if (!thumbhash || thumbhash.length > 64) return undefined;
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  const bytes: number[] = [];
  let bits = 0, value = 0;
  for (const character of thumbhash.replace(/=+$/, '')) {
    const digit = alphabet.indexOf(character);
    if (digit < 0) return undefined;
    value = (value << 6) | digit;
    bits += 6;
    if (bits >= 8) {
      bits -= 8;
      bytes.push((value >> bits) & 255);
    }
  }
  if (bytes.length < 6 || (bytes[2] & 128) === 0) return undefined;
  const landscape = (bytes[4] & 128) !== 0;
  const shortSide = Math.max(3, bytes[3] & 7);
  if (shortSide > 5) return undefined;
  const countAC = (nx: number, ny: number) => {
    let count = 0;
    for (let y = 0; y < ny; y++) {
      for (let x = y === 0 ? 1 : 0; x * ny < nx * (ny - y); x++) count++;
    }
    return count;
  };
  const alphaStart = countAC(landscape ? 5 : shortSide, landscape ? shortSide : 5) + 2 * countAC(3, 3);
  if (bytes.length < 6 + Math.ceil((alphaStart + countAC(5, 5)) / 2)) return undefined;
  return { bytes, alphaStart };
}

/**
 * The ThumbHash DC color describes the alpha-weighted average of the artwork.
 * On a bright backdrop, progressively add a dark edge for pale transparent
 * marks. Leave dark artwork, opaque tiles and unknown images unmodified.
 * No additional image sample or download is needed.
 */
export function wordmarkOutlineOpacity(thumbhash: string | undefined, light: boolean) {
  if (!light) return 0;
  const decoded = decodeWordmarkThumbhash(thumbhash);
  if (!decoded) return 0;
  const { bytes } = decoded;
  const alpha = (bytes[5] & 15) / 15;
  if (alpha === 0 || alpha >= 0.95) return 0;
  const header = bytes[0] | (bytes[1] << 8) | (bytes[2] << 16);
  const l = (header & 63) / 63;
  const p = ((header >> 6) & 63) / 31.5 - 1;
  const q = ((header >> 12) & 63) / 31.5 - 1;
  const b = l - 2 * p / 3;
  const r = (3 * l - b + q) / 2;
  const g = r - q;
  const linear = (channel: number) => {
    const value = Math.min(1, Math.max(0, channel));
    return value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
  };
  const luminance = 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b);
  // A neutral dark outline fades in only for artwork approaching the light
  // scrim's luminance. Its opacity is bounded so it never becomes a heavy stroke.
  return Math.min(0.95, Math.max(0, (luminance - 0.24) / 0.52 * 0.95));
}

/** Normalized visible alpha bounds, independent of the original image ratio. */
export type WordmarkBounds = { left: number; top: number; width: number; height: number };
const FULL_BOUNDS: WordmarkBounds = { left: 0, top: 0, width: 1, height: 1 };

function normalizedWordmarkBounds(bounds?: WordmarkBounds): WordmarkBounds {
  if (!bounds || ![bounds.left, bounds.top, bounds.width, bounds.height].every(Number.isFinite)
    || bounds.left < 0 || bounds.top < 0 || bounds.width < 0.01 || bounds.height < 0.01
    || bounds.left + bounds.width > 1 + 1e-9 || bounds.top + bounds.height > 1 + 1e-9) return FULL_BOUNDS;
  return bounds;
}

function validWordmarkAspect(aspect?: number) {
  return typeof aspect === 'number' && Number.isFinite(aspect) && aspect > 0 ? aspect : undefined;
}

/** Project the low-frequency alpha transform onto each axis. The cx=0
 * coefficients describe average row opacity; cy=0 describes column opacity.
 * Retain original pixels and cap the estimate rather than cropping artwork. */
function estimateAlphaMargins(thumbhash?: string) {
  const decoded = decodeWordmarkThumbhash(thumbhash);
  if (!decoded) return undefined;
  const { bytes, alphaStart } = decoded;
  let index = alphaStart;
  const alphaDC = (bytes[5] & 15) / 15;
  const alphaScale = (bytes[5] >> 4) / 15;
  if (alphaDC === 0 || alphaDC >= 0.95) return undefined;
  const vertical = [alphaDC];
  const horizontal = [alphaDC];
  for (let y = 0; y < 5; y++) {
    for (let x = y === 0 ? 1 : 0; x + y < 5; x++, index++) {
      const coefficient = (((bytes[6 + (index >> 1)] >> ((index & 1) * 4)) & 15) / 7.5 - 1) * alphaScale;
      if (x === 0) vertical.push(coefficient);
      if (y === 0) horizontal.push(coefficient);
    }
  }
  function axisMargins(coefficients: number[]) {
    const samples = 48;
    const profile = Array.from({ length: samples }, (_, position) => Math.max(0,
      coefficients.reduce((opacity, coefficient, frequency) => opacity + (frequency === 0 ? coefficient : 2 * coefficient * Math.cos(Math.PI * frequency * (position + 0.5) / samples)), 0),
    ));
    const peak = Math.max(...profile);
    if (peak < 0.08) return { start: 0, end: 0 };
    // Ignore faint DCT ringing, but limit compensation to protect soft edges,
    // condensed marks and artwork with unusual or uneven opacity.
    const visible = profile.map((opacity, position) => opacity >= Math.max(0.025, peak * 0.18) ? position : -1).filter(position => position >= 0);
    if (!visible.length) return { start: 0, end: 0 };
    return {
      start: Math.min(0.28, visible[0] / samples),
      end: Math.min(0.28, (samples - 1 - visible[visible.length - 1]) / samples),
    };
  }
  return { horizontal: axisMargins(horizontal), vertical: axisMargins(vertical) };
}

/** Estimate visible ink without reading pixels or making another request. */
export function estimateWordmarkBounds(thumbhash?: string): WordmarkBounds {
  const margins = estimateAlphaMargins(thumbhash);
  if (!margins) return FULL_BOUNDS;
  return {
    left: margins.horizontal.start,
    top: margins.vertical.start,
    width: 1 - margins.horizontal.start - margins.horizontal.end,
    height: 1 - margins.vertical.start - margins.vertical.end,
  };
}

/** Backwards-compatible vertical margin estimate for callers and tests. */
export function estimateWordmarkPadding(thumbhash?: string): WordmarkPadding {
  const margins = estimateAlphaMargins(thumbhash);
  return margins ? { top: margins.vertical.start, bottom: margins.vertical.end } : NO_PADDING;
}

/** Width/height of the visible logo, not its potentially padded source canvas. */
export function wordmarkOpticalAspect(aspect?: number, bounds?: WordmarkBounds): number | undefined {
  const original = validWordmarkAspect(aspect);
  if (!original) return undefined;
  const visible = normalizedWordmarkBounds(bounds);
  return validWordmarkAspect(original * (visible.width / visible.height)) ?? original;
}

/** Fit the estimated visible region in its slot, but keep the entire source
 * inside a real horizontal allowance. ThumbHash can miss thin edge details. */
export function fitWordmarkInSlot(slotWidth: number, slotHeight: number, aspect: number, bounds: WordmarkBounds, alignment = { x: 0.5, y: 0.5 }, canvasWidth?: number) {
  const widthLimit = Number.isFinite(slotWidth) && slotWidth > 0 ? slotWidth : 1;
  const heightLimit = Number.isFinite(slotHeight) && slotHeight > 0 ? slotHeight : 1;
  const original = validWordmarkAspect(aspect) ?? 1;
  const visible = normalizedWordmarkBounds(bounds);
  // The surrounding title column may offer a little more room than the
  // optical slot. Never expand the image beyond that real space.
  const horizontalLimit = typeof canvasWidth === 'number' && Number.isFinite(canvasWidth) && canvasWidth > 0 ? canvasWidth : widthLimit;
  const height = Math.min(heightLimit / visible.height, widthLimit / (original * visible.width), horizontalLimit / original);
  const width = height * original;
  const visibleWidth = width * visible.width;
  const visibleHeight = height * visible.height;
  const align = (value: number) => Number.isFinite(value) ? Math.max(0, Math.min(1, value)) : 0.5;
  const x = align(alignment.x);
  const minLeft = (widthLimit - horizontalLimit) * x;
  const maxLeft = minLeft + horizontalLimit - width;
  const opticalLeft = (widthLimit - visibleWidth) * x - width * visible.left;
  return {
    left: Math.max(minLeft, Math.min(maxLeft, opticalLeft)),
    top: (heightLimit - visibleHeight) * align(alignment.y) - height * visible.top,
    width,
    height,
  };
}

/** Wide wordmarks benefit from more horizontal room, while compact marks
 * keep the same bounded visible height as the original layout. */
export function detailWordmarkSize(availableWidth: number, roomy: boolean, aspect?: number, bounds?: WordmarkBounds) {
  const opticalAspect = wordmarkOpticalAspect(aspect, bounds);
  const wide = opticalAspect !== undefined && opticalAspect >= 3;
  const safeWidth = Number.isFinite(availableWidth) ? Math.max(1, availableWidth) : 1;
  const maxWidth = Math.min(safeWidth * (wide ? 0.92 : 0.90), roomy ? (wide ? 480 : 440) : (wide ? 400 : 340));
  const maxHeight = roomy ? (wide ? 144 : 120) : (wide ? 120 : 100);
  const height = opticalAspect ? Math.min(maxHeight, maxWidth / opticalAspect) : maxHeight;
  const width = opticalAspect ? height * opticalAspect : maxWidth;
  return { width, height };
}

export function detailIdentityGap(roomy: boolean) {
  return roomy ? 30 : 26;
}

/** Center the compact logo in the safe width, with symmetric clearance for
 * the leading 48-point Back control and its 12-point separating gap. */
export function detailCompactWordmarkLayout(safeWidth: number, gutter: number, roomy: boolean, aspect?: number, bounds?: WordmarkBounds, leadingTablet = false) {
  const inset = gutter + 60;
  const wide = (wordmarkOpticalAspect(aspect, bounds) ?? 0) >= 3;
  const maxWidth = leadingTablet ? (wide ? 280 : 200) : roomy ? (wide ? 360 : 240) : (wide ? 300 : 200);
  const width = Math.max(1, Math.min(safeWidth - 2 * inset, maxWidth));
  return { inset, width, height: leadingTablet ? (wide ? 30 : 28) : (wide ? 38 : 36) };
}

/** Give movie and series artwork more room on tall compact screens. */
export function detailArtworkHeight(width: number, height: number, roomy: boolean) {
  if (roomy) return Math.min(520, Math.max(260, Math.min(height * 0.55, width * 0.52)));
  const compactHeight = Math.min(400, Math.max(288, width * 0.96));
  if (height <= width) return compactHeight;
  return Math.max(compactHeight, Math.min(480, width * 1.16, height * 0.54));
}

/** On full tablet layouts, let the fade extend beyond the wordmark without
 * moving the title or pushing the details and actions farther down. */
export function detailArtworkOverlap(roomy: boolean, height: number) {
  return roomy && height >= 600 ? 48 : 0;
}

/** Reserve one compact value edge, without the old 82pt credit-label gutter. */
export function creditLabelWidth(hasDirector: boolean, fontScale: number) {
  return (hasDirector ? 56 : 48) * Math.max(1, fontScale);
}

/** Keep the committed backdrop mounted until a replacement has displayed.
 * A failed or still-loading metadata upgrade must not blank the hero. */
export function detailArtworkLayers(displayed?: string, requested?: string): string[] {
  return [...new Set([displayed, requested].filter((uri): uri is string => !!uri))];
}
