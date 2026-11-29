// A static radius ramp. Slides use the same two masks before, during and
// after a gesture so our crossfade is between finished artwork composites.
const BLUR_LAYERS = [
  { radius: 4, start: 0.42, end: 0.68 },
  { radius: 12, start: 0.58, end: 0.82 },
  { radius: 24, start: 0.72, end: 0.96 },
] as const;
const COMPACT_LAYERS = [BLUR_LAYERS[0], BLUR_LAYERS[2]] as const;

export type ArtworkQuality = 'full' | 'carousel' | 'episode';

export function artworkBlurLayers(quality: ArtworkQuality, platform: string, contentStart = 0.48, imageEnd = contentStart + 0.18) {
  if (quality === 'episode') {
    const start = Math.max(0.12, Math.min(0.70, contentStart));
    const end = Math.max(start + 0.025, Math.min(0.98, imageEnd));
    return [
      { radius: 7, start: Math.max(0.01, start - 0.19), end: start + (end - start) * 0.45 },
      { radius: 34, start: Math.max(0.01, start - 0.12), end },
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

const EPISODE_FALLBACK_SCRIM = 0.67;

/** Use the sampled broad artwork colors to avoid crushing dark or mid-tone
 * stills. A conservative margin and a stronger fade on bright scenes keep
 * the copy readable. The unsampled fallback protects white artwork. */
export function episodeScrimOpacity(brightness?: readonly (readonly number[])[] | null, contentStart = 0.48): number {
  if (!brightness?.length) return EPISODE_FALLBACK_SCRIM;
  const linear = (value: number) => value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
  const srgb = (value: number) => value <= 0.0031308 ? value * 12.92 : 1.055 * Math.pow(value, 1 / 2.4) - 0.055;
  const lowerRows = brightness.slice(Math.max(0, Math.floor((contentStart - 0.12) * brightness.length)));
  const peak = Math.max(...lowerRows.map(row => srgb(0.2126 * linear(row[0]) + 0.7152 * linear(row[1]) + 0.0722 * linear(row[2]))));
  if (!Number.isFinite(peak)) return EPISODE_FALLBACK_SCRIM;
  const conservative = Math.min(1, peak + 0.08);
  const tint = 18 / 255;
  // Retain more of the actual artwork color, while keeping a conservative
  // ceiling for the softer secondary text on very bright stills.
  const target = 0.38;
  return Math.min(EPISODE_FALLBACK_SCRIM, Math.max(0.12, (conservative - target) / Math.max(0.01, conservative - tint)));
}

/** A sampled smoothstep ramp avoids the obvious edge of a linear mask. */
const SOFT_STOPS = [0.2, 0.5, 0.8] as const;
const smoothstep = (t: number) => t * t * (3 - 2 * t);

/** Blend the diffused extension into the aligned frame before the frame ends. */
export function episodeArtworkDiffusionMask(imageEnd: number) {
  const end = Math.max(0.12, Math.min(0.98, Number.isFinite(imageEnd) ? imageEnd : 0.6));
  return { start: end * 0.70, end };
}

export function episodeBlurMask(start: number, end: number) {
  const locations = SOFT_STOPS.map(t => start + (end - start) * t);
  return {
    colors: ['transparent', 'transparent', ...SOFT_STOPS.map(t => `rgba(0,0,0,${smoothstep(t).toFixed(3)})`), '#000', '#000'] as [string, string, ...string[]],
    locations: [0, start, ...locations, end, 1] as [number, number, ...number[]],
  };
}

/** Scale the conservative gradient to the sampled artwork's contrast needs. */
export function episodeArtworkScrimStrength(contentStart: number, brightness?: readonly (readonly number[])[] | null, imageEnd = 1) {
  const start = Math.max(0.12, Math.min(0.70, contentStart));
  // The brightness rows are normalized to the still, not the entire card.
  return episodeScrimOpacity(brightness, Math.min(1, start / Math.max(0.12, imageEnd))) / EPISODE_FALLBACK_SCRIM;
}

/** Retain the blurred colors at the lower edge instead of fading to black. */
export function episodeArtworkFade(contentStart: number, brightness?: readonly (readonly number[])[] | null, imageEnd = 1) {
  const start = Math.max(0.12, Math.min(0.70, contentStart));
  // Keep the actual still bright and let the blur do the early transition.
  // The neutral scrim reaches full strength before the first text line.
  const fadeStart = Math.max(0.01, start - 0.12);
  const strength = episodeArtworkScrimStrength(contentStart, brightness, imageEnd);
  const alpha = EPISODE_FALLBACK_SCRIM * strength;
  const tint = (opacity: number) => `rgba(18,18,18,${opacity.toFixed(3)})`;
  return {
    // All stops scale together, so tint strength can animate as a single
    // opacity without rebuilding the native gradient on every frame.
    colors: ['transparent', 'transparent', ...SOFT_STOPS.map(t => tint(alpha * smoothstep(t))), tint(alpha), tint((EPISODE_FALLBACK_SCRIM + 0.025) * strength)] as [string, string, ...string[]],
    locations: [0, fadeStart, ...SOFT_STOPS.map(t => fadeStart + (start - fadeStart) * t), start, 1] as [number, number, ...number[]],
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

/** Reveal the base once all its planes settle, independently of the optional
 * sampled material. A decoded material can join a still-hidden composite;
 * if the base has already started revealing, it must crossfade instead. */
export function createArtworkRevealSequence(parts: number) {
  const settle = createArtworkLoadTracker(parts);
  let baseReady = false;
  let materialReady = false;
  return {
    settle(part: number) {
      if (!settle(part)) return false;
      baseReady = true;
      return true;
    },
    materialDisplayed(): 'together' | 'fade' | 'ignore' {
      if (materialReady) return 'ignore';
      materialReady = true;
      return baseReady ? 'fade' : 'together';
    },
  };
}
