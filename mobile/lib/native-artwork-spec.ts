import { episodeGlassPosition, EPISODE_GLASS_LAYERS } from './episode-glass';
import { artworkBlurLayers, croppedArtworkMask, type ArtworkQuality, type EpisodeBlurPlacement } from './progressive-artwork';

export type NativeArtworkLayer = { sigma: number; start: number; end: number; saturation: number };
export type NativeArtworkSpec = {
  width: number; height: number; imageEnd: number; positionX: number; positionY: number;
  layers: NativeArtworkLayer[]; sequential: boolean; softMask: boolean; episodeTint: boolean;
};
type Position = string | { top?: string | number; left?: string | number; bottom?: string | number; right?: string | number };

function positionFraction(value: string | number | undefined, fallback = 0.5) {
  if (typeof value !== 'string' || !value.endsWith('%')) return fallback;
  const number = Number.parseFloat(value) / 100;
  return Number.isFinite(number) ? Math.max(0, Math.min(1, number)) : fallback;
}

/** Match Expo Image cover alignment in normalized, top-origin coordinates.
 * Artwork surfaces only use center and percentage-based positions. */
export function artworkCoverPosition(position: Position = 'center') {
  if (typeof position === 'string') return {
    positionX: position.includes('left') ? 0 : position.includes('right') ? 1 : 0.5,
    positionY: position.includes('top') ? 0 : position.includes('bottom') ? 1 : 0.5,
  };
  return {
    positionX: position.right !== undefined ? 1 - positionFraction(position.right) : positionFraction(position.left),
    positionY: position.bottom !== undefined ? 1 - positionFraction(position.bottom) : positionFraction(position.top),
  };
}

export function nativeArtworkSpec(input: {
  width: number; height: number; quality: ArtworkQuality; platform: string;
  placement?: EpisodeBlurPlacement; imageEnd?: number; contentPosition?: Position;
}): NativeArtworkSpec {
  const { quality, platform, placement = 'standard' } = input;
  const episodeTint = quality === 'episode' && placement === 'standard';
  const imageEnd = episodeTint ? Math.max(0.12, Math.min(0.98, input.imageEnd ?? 0.60)) : 1;
  let width: number, height: number;
  if (episodeTint) {
    // Identical output dimensions to the approved JavaScript raster.
    width = Math.min(226, Math.max(64, Math.floor(512 * imageEnd * 16 / 9)));
    const stillHeight = Math.round(width * 9 / 16);
    height = Math.max(stillHeight + 1, Math.round(stillHeight / imageEnd));
  } else {
    // Preserve the original sharp image separately. Only the lower blur
    // derivative needs these bounded pixels, including for large tablet heroes.
    const cap = quality === 'episode' ? 384 : 640;
    const scale = Math.min(1, cap / Math.max(1, input.width), 720 / Math.max(1, input.height));
    width = Math.max(1, Math.round(input.width * scale));
    height = Math.max(1, Math.round(input.height * scale));
  }
  const seam = episodeTint ? Math.round(width * 9 / 16) / height : 1;
  const layers = episodeTint
    ? EPISODE_GLASS_LAYERS.map(layer => ({ sigma: layer.sigma * width / 226,
      start: episodeGlassPosition(layer.start, seam), end: episodeGlassPosition(layer.end, seam), saturation: layer.saturation }))
    : artworkBlurLayers(quality, platform, undefined, 1, placement).map(layer => ({
      sigma: layer.radius * (platform === 'ios' ? 0.5 : 1) * width / Math.max(1, input.width),
      start: layer.start, end: layer.end, saturation: 1,
    }));
  // The module's input is local only. Include no user/session data in its spec.
  return { width, height, imageEnd: seam, ...artworkCoverPosition(input.contentPosition),
    layers, sequential: episodeTint, softMask: quality === 'episode' && !episodeTint, episodeTint };
}

export function nativeArtworkOverlay(spec: NativeArtworkSpec) {
  if (spec.episodeTint) return { start: episodeGlassPosition(0.40, spec.imageEnd), end: episodeGlassPosition(0.44, spec.imageEnd) };
  const first = spec.layers[0]?.start ?? 0;
  return { start: Math.max(0, first - 0.04), end: first };
}

/** The native derivative is opaque and already contains the full progressive
 * blur ramp. On Android carousel and resume cards, use a simple clipped
 * lower plane. A hardware-cached MaskedView can lose its mask on handoff
 * from a hidden preview and only recover when the window resumes. */
export function nativeArtworkLowerFrame(spec: NativeArtworkSpec, quality: ArtworkQuality, platform: string, placement: EpisodeBlurPlacement = 'standard') {
  if (platform !== 'android' || (quality !== 'carousel' && !(quality === 'episode' && placement === 'lower'))) return undefined;
  return croppedArtworkMask(nativeArtworkOverlay(spec).end, 1);
}

/** Stable versioned cache key. Two independent 32-bit hashes plus the length
 * keep the on-disk name bounded and avoid accidental source/profile collisions. */
export function nativeArtworkCacheKey(uri: string, spec: NativeArtworkSpec) {
  const value = 'native-art-v1:' + uri + ':' + JSON.stringify(spec);
  let a = 2166136261, b = 0x9e3779b9;
  for (let i = 0; i < value.length; i++) {
    a = Math.imul(a ^ value.charCodeAt(i), 16777619);
    b = Math.imul(b ^ value.charCodeAt(i), 2246822519);
  }
  return `art-v1-${(a >>> 0).toString(16)}-${(b >>> 0).toString(16)}-${value.length}`;
}
