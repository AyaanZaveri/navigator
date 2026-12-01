/** iOS 26+ has a system interior content-pop recognizer. Earlier versions
 * emulate full-screen pop using react-native-screens' own animation, which
 * competes with UIKit's source-anchored zoom. Keep that recognizer disabled.
 *
 * Once the incoming transition finishes, allow native interior Back within
 * the leading 38% of the window. RNS measures 'end' in leading coordinates
 * (including RTL), not as a distance inward from the trailing edge.
 */
export function titleNativeGestureOptions(version: number | string, width: number, ready: boolean) {
  const interior = Number.parseInt(String(version), 10) >= 26 && ready && width > 0;
  return {
    fullScreenGestureEnabled: interior,
    gestureResponseDistance: interior ? { end: Math.round(width * .38) } : undefined,
  };
}
