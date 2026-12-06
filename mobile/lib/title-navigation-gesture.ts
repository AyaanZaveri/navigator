/** iOS 26 adds a content-area back swipe (UINavigationController's
 * interactiveContentPopGestureRecognizer). With a zoom preferredTransition,
 * UIKit drives that swipe as the interactive zoom back to the source card,
 * with the same rounded card, spring and source match as the edge swipe.
 * Navigator adds no drag animation of its own. Enable the swipe only after
 * the incoming transition ends: a swipe in that window commits a
 * noninteractive zoom (expo/expo#42797). Before iOS 26 RNScreens replaces a
 * full-screen swipe with its own slide, so keep UIKit's edge gesture there.
 */
export function titleNativeGestureOptions(version: number | string, ready: boolean) {
  return {
    fullScreenGestureEnabled: Number.parseInt(String(version), 10) >= 26 && ready,
    // No response-distance bound: UIKit owns the whole content area.
    gestureResponseDistance: undefined,
  };
}
