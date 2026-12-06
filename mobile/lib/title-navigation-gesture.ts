/** Opt settled zoom titles into Navigator's upper-leading interior pan. */
export function titleNativeGestureOptions(version: number | string, ready: boolean, width: number) {
  return {
    fullScreenGestureEnabled: false,
    gestureResponseDistance: Number.parseInt(String(version), 10) >= 26 && ready
      ? { end: Math.round(width * 0.55) }
      : undefined,
  };
}
