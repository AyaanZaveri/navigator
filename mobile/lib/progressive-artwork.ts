// A static radius ramp. Slides use the same two masks before, during and
// after a gesture so our crossfade is between finished artwork composites.
const BLUR_LAYERS = [
  { radius: 4, start: 0.42, end: 0.68 },
  { radius: 12, start: 0.58, end: 0.82 },
  { radius: 24, start: 0.72, end: 0.96 },
] as const;
const COMPACT_LAYERS = [BLUR_LAYERS[0], BLUR_LAYERS[2]] as const;

export type ArtworkQuality = 'full' | 'carousel' | 'episode';
export type EpisodeBlurPlacement = 'standard' | 'lower';

function lowerArtworkEnd(imageEnd: number) {
  return Math.max(0.12, Math.min(1, Number.isFinite(imageEnd) ? imageEnd : 1));
}

export function artworkBlurLayers(quality: ArtworkQuality, platform: string, contentStart = 0.48, imageEnd = contentStart + 0.18, placement: EpisodeBlurPlacement = 'standard') {
  if (quality === 'episode') {
    if (placement === 'lower') {
      const end = lowerArtworkEnd(imageEnd);
      return [
        { radius: 6, start: end * 0.70, end: end * 0.86 },
        { radius: 22, start: end * 0.78, end },
      ];
    }
    const start = Math.max(0.12, Math.min(0.70, contentStart));
    const end = Math.max(start + 0.04, Math.min(0.98, imageEnd));
    // Match Apple TV's gradual onset: keep the upper still crisp down to the
    // eyebrow line, apply a gentle blur over the title, and expand smoothly
    // into the edge-clamped lower extension without an early fog shelf.
    const weakStart = Math.max(0.01, Math.min(end * 0.72, start - 0.06));
    const weakEnd = Math.min(end - 0.02, weakStart + (end - weakStart) * 0.76);
    const strongStart = Math.max(weakStart + 0.04, Math.min(end * 0.83, start + 0.01));
    return [
      { radius: 5, start: weakStart, end: weakEnd },
      { radius: 16, start: strongStart, end },
    ];
  }
  return quality === 'carousel' || platform === 'android' ? COMPACT_LAYERS : BLUR_LAYERS;
}

/** Keep the native mask surface only where it can contribute pixels. The
 * image inside it still occupies the original full artwork frame. */
export function croppedArtworkMask(start: number, end: number) {
  const height = 1 - start;
  return { top: start, imageTop: -start / height, imageHeight: 1 / height, rampEnd: (end - start) / height };
}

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

/** A sampled smoothstep ramp avoids the obvious edge of a linear mask. */
const SOFT_STOPS = [0.2, 0.5, 0.8] as const;
const smoothstep = (t: number) => t * t * (3 - 2 * t);

/** Blend the un-toned edge-clamped blur into the 16:9 still right before the
 * frame ends, without covering the upper sharp artwork. */
export function episodeArtworkDiffusionMask(imageEnd: number, placement: EpisodeBlurPlacement = 'standard') {
  const end = lowerArtworkEnd(imageEnd);
  return { start: end * (placement === 'lower' ? 0.88 : 0.85), end };
}

export function episodeBlurMask(start: number, end: number) {
  const locations = SOFT_STOPS.map(t => start + (end - start) * t);
  return {
    colors: ['transparent', 'transparent', ...SOFT_STOPS.map(t => `rgba(0,0,0,${smoothstep(t).toFixed(3)})`), '#000', '#000'] as [string, string, ...string[]],
    locations: [0, start, ...locations, end, 1] as [number, number, ...number[]],
  };
}

/** Unified frosted dark glass veil applied over both the blurred still and any
 * edge-clamped extension. Follows Apple TV's measured glass curve: transparent
 * over the upper still, lifting darks and softening highlights smoothly below. */
export function episodeArtworkFade(contentStart: number, brightness?: readonly (readonly number[])[] | null, imageEnd = 1, placement: EpisodeBlurPlacement = 'standard') {
  if (placement === 'lower') {
    const end = lowerArtworkEnd(imageEnd);
    const fadeStart = end * 0.66;
    const mid1 = end * 0.77;
    const mid2 = end * 0.89;
    const cap = Math.min(0.99, end);
    const tint = (opacity: number) => `rgba(48,48,52,${opacity.toFixed(3)})`;
    return {
      colors: ['transparent', 'transparent', tint(0.16), tint(0.38), tint(0.54), tint(0.56)] as [string, string, ...string[]],
      locations: [0, fadeStart, mid1, mid2, cap, 1] as [number, number, ...number[]],
    };
  }
  const end = Math.max(0.16, Math.min(0.98, Number.isFinite(imageEnd) ? imageEnd : 0.60));
  const start = Math.max(0.12, Math.min(0.70, contentStart));
  const stillStart = Math.min(1, start / Math.max(0.12, end));
  const peakAlpha = episodeScrimOpacity(brightness, stillStart);
  const [r, g, b] = episodeGlassColor(brightness, stillStart);
  const tint = (scale: number) => `rgba(${r},${g},${b},${(peakAlpha * scale).toFixed(3)})`;
  // Anchor the glass ramp cleanly to the copy onset and 16:9 frame edge,
  // expanding continuously down to the bottom edge.
  const fadeStart = Math.max(0.01, Math.min(end * 0.72, start - 0.06));
  const p1 = fadeStart + (end - fadeStart) * 0.39;
  const p2 = fadeStart + (end - fadeStart) * 0.72;
  const p3 = end;
  const p4 = end + (1 - end) * 0.19;
  const p5 = end + (1 - end) * 0.46;
  const p6 = Math.min(0.99, end + (1 - end) * 0.90);
  return {
    colors: [
      'transparent',
      'transparent',
      tint(0.29),
      tint(0.50),
      tint(0.66),
      tint(0.81),
      tint(0.94),
      tint(1),
      tint(1),
    ] as [string, string, ...string[]],
    locations: [0, fadeStart, p1, p2, p3, p4, p5, p6, 1] as [number, number, ...number[]],
  };
}

const LIGHT_FADE_ALPHA = [0.12, 0.12, 0.29, 0.62, 0.86, 1, 1] as const;
const HERO_FADE_STOPS = [0, 0.30, 0.44, 0.59, 0.84, 0.98, 1] as const;
const DETAIL_FADE_STOPS = [0, 0.34, 0.49, 0.67, 0.90, 0.98, 1] as const;

/** A gentle overall wash, then sufficient contrast behind the black wordmark. */
export function lightArtworkFade(carousel: boolean) {
  return {
    colors: ['rgba(255,255,255,0.12)', 'rgba(255,255,255,0.12)', 'rgba(255,255,255,0.29)', 'rgba(255,255,255,0.62)', 'rgba(255,255,255,0.86)', '#ffffff', '#ffffff'] as const,
    locations: carousel ? HERO_FADE_STOPS : DETAIL_FADE_STOPS,
  };
}

export function lightArtworkAlpha(position: number, carousel: boolean): number {
  'worklet';
  const stops = carousel ? HERO_FADE_STOPS : DETAIL_FADE_STOPS;
  for (let index = 1; index < stops.length; index++) {
    if (position <= stops[index]) {
      const t = Math.max(0, (position - stops[index - 1]) / (stops[index] - stops[index - 1]));
      return LIGHT_FADE_ALPHA[index - 1] + (LIGHT_FADE_ALPHA[index] - LIGHT_FADE_ALPHA[index - 1]) * t;
    }
  }
  return 1;
}

/** True only when the final unique native image layer has finished displaying. */
export function createArtworkLoadTracker(parts: number) {
  const settled = new Set<number>();
  return (part: number) => {
    if (part < 0 || part >= parts || settled.has(part)) return false;
    settled.add(part);
    return settled.size === parts;
  };
}

/** Reveal only once, when every base plane and any required material settle. */
export function createArtworkRevealSequence(parts: number, waitForMaterial = false) {
  const settle = createArtworkLoadTracker(parts);
  let baseReady = false;
  let materialReady = !waitForMaterial;
  let revealed = false;
  const finish = () => {
    if (!baseReady || !materialReady || revealed) return false;
    revealed = true;
    return true;
  };
  return {
    get baseReady() { return baseReady; },
    settle(part: number) {
      if (!settle(part)) return false;
      baseReady = true;
      return finish();
    },
    materialSettled() {
      if (materialReady) return false;
      materialReady = true;
      return finish();
    },
  };
}

// Give the sampled colors time to catch up once the base planes are decoded.
// A missing or stalled sample must not leave a card blank indefinitely.
export const EPISODE_MATERIAL_WAIT_MS = 2000;

type EpisodeMaterialInput = {
  pending: boolean;
  uri?: string;
  brightness?: readonly (readonly number[])[] | null;
};
type EpisodeMaterialState =
  | { status: 'pending' }
  | { status: 'loading' | 'ready'; uri: string; brightness?: EpisodeMaterialInput['brightness'] }
  | { status: 'fallback' };
type EpisodeMaterialAction =
  | ({ type: 'sample' } & EpisodeMaterialInput)
  | { type: 'displayed'; uri: string }
  | { type: 'unavailable' };

export function selectEpisodeArtworkMaterial({ pending, uri, brightness }: EpisodeMaterialInput): EpisodeMaterialState {
  if (uri) return { status: 'loading', uri, brightness };
  return pending ? { status: 'pending' } : { status: 'fallback' };
}

/** Once selected, keep the result for this mounted source. Late samples must
 * never replace the visible fallback or restart the artwork reveal. */
export function reduceEpisodeArtworkMaterial(state: EpisodeMaterialState, action: EpisodeMaterialAction): EpisodeMaterialState {
  if (state.status === 'ready' || state.status === 'fallback') return state;
  if (action.type === 'unavailable') return { status: 'fallback' };
  if (action.type === 'sample' && state.status === 'pending') {
    return action.pending && !action.uri ? state : selectEpisodeArtworkMaterial(action);
  }
  if (action.type === 'displayed' && state.status === 'loading' && action.uri === state.uri) {
    return { ...state, status: 'ready' };
  }
  return state;
}
