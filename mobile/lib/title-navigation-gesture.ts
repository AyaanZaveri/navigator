/** The ordinary iOS content-pop gesture commits a noninteractive UIKit zoom.
 * Never enable it for source-anchored titles. An explicit leading end bound
 * opts into Navigator's patched RNSScreenStack interior pan after arrival.
 * Older development clients safely retain their native edge gesture only.
 */
export function titleNativeGestureOptions(version: number | string, width: number, ready: boolean) {
  const interior = Number.parseInt(String(version), 10) >= 26 && ready && width > 0;
  return {
    fullScreenGestureEnabled: false,
    gestureResponseDistance: interior ? { end: Math.round(width * .38) } : undefined,
  };
}
