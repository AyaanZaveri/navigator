import type { MediaItem } from './home-catalog';

/** Keep the carousel about discovery. Detailed facts belong on the title page. */
export function heroMetadataParts(item: MediaItem): string[] {
  const genres = [...new Set((item.genres ?? []).map(genre => genre.trim()).filter(Boolean))].slice(0, 2);
  return [item.type === 'series' ? 'TV show' : 'Movie', ...genres, item.contentRating?.trim()]
    .filter((part): part is string => Boolean(part));
}

// Declare captured worklet helpers before their callers. Babel turns these
// declarations into initialized closures rather than hoisted functions.
function resistedEdgeDrag(translation: number, startScroll: number, initialStretch: number, limit: number, gain: number): number {
  'worklet';
  const start = Math.max(0, Math.min(initialStretch, limit * 0.99));
  const input = Math.max(0, (translation - Math.max(0, startScroll)) * gain + start / (1 - start / limit));
  return input / (1 + input / limit);
}

/** Only the unconsumed part of a return-to-top drag stretches Android artwork. */
export function heroEdgeDragStretch(translation: number, startScroll: number, scrollY: number, artworkHeight: number, initialStretch = 0): number {
  'worklet';
  if (scrollY > 1) return 0;
  // Allow a longer elastic travel with gradual resistance instead of topping
  // out early. The initial gain is deliberately softer than a 1:1 drag.
  const limit = Math.max(1, Math.min(160, artworkHeight * 0.33));
  return resistedEdgeDrag(translation, startScroll, initialStretch, limit, 0.62);
}

export const HERO_EDGE_RELEASE_STIFFNESS = 230;
export const HERO_EDGE_MOMENTUM_STIFFNESS = 110;

/** Pass a small portion of finger velocity into the spring. Limit velocity
 * toward zero so the critically damped response cannot cross the scroll edge. */
export function heroEdgeReleaseVelocity(velocity: number, stretch: number): number {
  'worklet';
  if (velocity === 0) return 0;
  // At the bottom, absorb outward momentum instead of extending the pull
  // after release. Only velocity toward rest is carried into the spring.
  if (stretch < 0) return Math.min(Math.sqrt(HERO_EDGE_RELEASE_STIFFNESS) * -stretch, Math.max(0, velocity * 0.28));
  return Math.min(500, Math.max(-Math.sqrt(HERO_EDGE_RELEASE_STIFFNESS) * Math.abs(stretch), velocity * 0.28));
}

/** A fling hitting the native scroll origin gets a small elastic impulse. */
export function heroEdgeMomentumStretch(previousY: number, scrollY: number, speed: number, artworkHeight: number): number {
  'worklet';
  if (previousY <= 1 || scrollY > 1 || speed < 0.35) return 0;
  return Math.min(52, artworkHeight * 0.105, speed * 18);
}

/** Give the bottom a short, progressively resistant pull, not a hero bounce. */
/** Let the native scroll recognizer handle interior and inward drags without
 * also activating the custom edge pan. An outward pull at either edge still
 * owns the elastic stretch; native scroll momentum handles reaching an edge. */
export function homeEdgePanShouldYield(start: number, end: number, deltaY: number, stretch: number): boolean {
  'worklet';
  if (stretch !== 0 || end <= 1) return false;
  if (start > 1 && start < end - 1) return true;
  if (Math.abs(deltaY) < 4) return false;
  return (start <= 1 && deltaY < 0) || (start >= end - 1 && deltaY > 0);
}

export function homeEdgeDragStretch(translation: number, startScroll: number, scrollY: number, maxScroll: number, artworkHeight: number, initialStretch: number): number {
  'worklet';
  if (translation > 0 || initialStretch > 0) {
    const top = heroEdgeDragStretch(translation, startScroll, scrollY, artworkHeight, Math.max(0, initialStretch));
    if (top > 0) return top;
  }
  if (translation < 0 || initialStretch < 0) {
    if (maxScroll - scrollY > 1) return 0;
    const limit = Math.max(1, Math.min(40, artworkHeight * 0.085));
    const bottom = resistedEdgeDrag(-translation, maxScroll - startScroll, -initialStretch, limit, 0.32);
    if (bottom > 0) return -bottom;
  }
  return 0;
}

/** Only a fling toward the hero gets a momentum stretch. */
export function homeEdgeMomentumStretch(previousY: number, scrollY: number, velocity: number, artworkHeight: number): number {
  'worklet';
  if (velocity < 0) return heroEdgeMomentumStretch(previousY, scrollY, -velocity, artworkHeight);
  return 0;
}

/** Android's native scroll stops at zero, so translate the whole content as
 * one unit. iOS has already applied this displacement through native bounce. */
export function heroEdgeContentTranslation(stretch: number, android: boolean): number {
  'worklet';
  return android ? stretch : 0;
}

/** The zoom extends upward by the same amount as the content moved down. */
export function heroEdgeZoomScale(scrollY: number, androidStretch: number, artworkHeight: number, android: boolean): number {
  'worklet';
  const distance = Math.max(0, heroEdgeContentTranslation(androidStretch, android) - scrollY);
  return 1 + distance / Math.max(1, artworkHeight);
}

/** Use the available viewport rather than a device model for the tablet composition. */
export function heroLayout(width: number, height: number, leftInset: number, rightInset: number) {
  const availableWidth = Math.max(0, width - leftInset - rightInset);
  // Landscape uses the same 720 pt threshold as the catalog rails, so a phone
  // turned sideways gets the wide layout on the whole screen. A portrait
  // iPad mini (744 pt) keeps the centered hero.
  const roomy = availableWidth >= 768 || (width > height && availableWidth >= 720);
  return {
    roomy,
    height: roomy
      // Give the artwork a more cinematic aspect on wide windows while
      // retaining a preview of the next rail and adapting to portrait/split view.
      ? Math.min(740, height * 0.72, Math.max(384, Math.min(availableWidth * 0.66, height * 0.68)))
      : Math.min(704, Math.max(480, Math.min(width * 1.34, height * 0.8))),
    leadingPadding: leftInset + (roomy ? 32 : 16),
    trailingPadding: rightInset + (roomy ? 32 : 16),
    copyWidth: roomy ? Math.min(460, availableWidth * 0.50) : Math.max(0, availableWidth - 32),
    wordmarkHeight: roomy ? 136 : 112,
    wordmarkWidth: Math.max(0, Math.min((roomy ? Math.min(460, availableWidth * 0.50) : availableWidth - 32) * 0.92, roomy ? 440 : 380)),
    identityGap: roomy ? 16 : 12,
    descriptionGap: 12,
    actionGap: 18,
    controlsGap: 12,
    bottomGap: roomy ? 20 : 16,
  };
}
