/** iOS 26 adds a content-area back swipe (UINavigationController's
 * interactiveContentPopGestureRecognizer). With a zoom preferredTransition,
 * UIKit drives that swipe as the interactive zoom back to the source card.
 * Enable it only after the incoming transition ends: a swipe in that window
 * commits a noninteractive zoom (expo/expo#42797). Before iOS 26 RNScreens
 * replaces a full-screen swipe with its own slide, so keep the edge gesture.
 * A full-screen swipe also turns off Navigator's patched interior pan.
 */
export function titleNativeGestureOptions(version: number | string, ready: boolean) {
  return {
    fullScreenGestureEnabled: Number.parseInt(String(version), 10) >= 26 && ready,
    // Clear any earlier interior-pan bound so the swipe covers the whole page.
    gestureResponseDistance: undefined,
  };
}
