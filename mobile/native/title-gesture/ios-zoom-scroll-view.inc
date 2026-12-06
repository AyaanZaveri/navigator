// UIKit's zoom adds its own content-swipe dismissal to the zoomed screen
// (iOS 26). UIKit coordinates it with the view controller's content scroll
// view, so a pull dismisses when that scroll view is at its edge. The legacy
// RNS stack never registers one, and UIKit's first-subview search stops at
// Expo's zoom target wrappers. Register the screen's main vertical scroll
// view (public API) so the system swipe works away from the screen edge.
- (void)navigatorRegisterContentScrollView:(UIViewController *)controller
{
  if (@available(iOS 26.0, *)) {
    if (![controller isKindOfClass:[RNSScreen class]] || controller.preferredTransition == nil ||
        !controller.isViewLoaded) {
      return;
    }
    UIView *root = controller.view;
    CGRect bounds = root.bounds;
    // Choose the largest vertical scroll view covering most of the screen.
    CGFloat bestArea = bounds.size.width * bounds.size.height * 0.5;
    UIScrollView *best = nil;
    NSMutableArray<UIView *> *queue = [NSMutableArray arrayWithObject:root];
    NSUInteger visited = 0;
    while (queue.count > 0 && visited < 800) {
      UIView *view = queue.firstObject;
      [queue removeObjectAtIndex:0];
      visited++;
      if (view.hidden) {
        continue;
      }
      if ([view isKindOfClass:[UIScrollView class]]) {
        UIScrollView *scroll = (UIScrollView *)view;
        if (![self scrollViewHasHorizontalPart:scroll]) {
          CGRect visible = CGRectIntersection([scroll convertRect:scroll.bounds toView:root], bounds);
          CGFloat area = CGRectIsNull(visible) ? 0 : visible.size.width * visible.size.height;
          if (area > bestArea) {
            best = scroll;
            bestArea = area;
          }
        }
        continue; // Rails inside the page's scroll content are not candidates.
      }
      [queue addObjectsFromArray:view.subviews];
    }
    if (best != nil && [controller contentScrollViewForEdge:NSDirectionalRectEdgeTop] != best) {
      [controller setContentScrollView:best forEdge:NSDirectionalRectEdgeAll];
    }
  }
}
