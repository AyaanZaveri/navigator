/** Native UIVisualEffectView must release its material at zero opacity.
 * Expo recommends restoring it immediately when the wrapper becomes visible. */
export function glassStyleForOpacity(opacity: number): 'regular' | 'none' {
  'worklet';
  return opacity > 0.01 ? 'regular' : 'none';
}
