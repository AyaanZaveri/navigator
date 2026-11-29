export type HapticFeedback = 'none' | 'selection' | 'impact' | 'carousel' | 'rail-press' | 'rail-dot';

export function hapticAction(platform: string, feedback: HapticFeedback, enabled = true) {
  if (!enabled || feedback === 'none') return null;
  if (feedback === 'rail-press') return platform === 'ios' ? 'ios-soft-impact' : platform === 'android' ? 'android-carousel' : null;
  if (feedback === 'rail-dot') return platform === 'ios' ? 'ios-selection' : platform === 'android' ? 'android-rail-dot' : null;
  if (platform === 'android') return feedback === 'carousel' ? 'android-carousel' : feedback === 'selection' ? 'android-selection' : 'android-impact';
  if (platform === 'ios') return feedback === 'selection' || feedback === 'carousel' ? 'ios-selection' : 'ios-impact';
  return null;
}

export type AndroidPressFeedback = 'ripple' | 'scale';

export function pressScale(platform: string, reducedMotion: boolean, androidFeedback: AndroidPressFeedback = 'ripple'): number {
  if (reducedMotion) return 1;
  if (platform === 'android') return androidFeedback === 'ripple' ? 1 : 0.95;
  return 0.97;
}

/** Use a restrained native state layer that contrasts with the control surface. */
export function androidButtonRipple(platform: string, darkSurface: boolean) {
  if (platform !== 'android') return undefined;
  return { color: darkSurface ? '#ffffff1f' : '#0000001f', foreground: true, borderless: false };
}
