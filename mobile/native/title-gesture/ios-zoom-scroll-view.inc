// Navigator's interior pan uses the same retained-stack interaction as RNS
// custom screen transitions. UIKit still owns the normal source zoom and the
// hardware-edge gesture; we never drive a private UIKit recognizer.
- (RNSScreenView *)navigatorInteriorZoomScreen
{
  if (@available(iOS 26.0, *)) {
    if (UIAccessibilityIsReduceMotionEnabled()) {
      return nil;
    }
    UIViewController *top = _controller.topViewController;
    if (![top isKindOfClass:[RNSScreen class]] || top.preferredTransition == nil ||
        _controller.viewControllers.count < 2 || _controller.transitionCoordinator != nil ||
        _interactionController != nil || _navigatorDragView != nil) {
      return nil;
    }
    RNSScreenView *screen = ((RNSScreen *)top).screenView;
    // An explicit end bound opts a zoom route into the interior recognizer.
    // Keep fullScreenSwipeEnabled=false to prevent UIKit's ordinary content
    // pop from committing a noninteractive zoom.
    if (!screen.gestureEnabled || screen.preventNativeDismiss ||
        screen.isFullScreenSwipeEffectivelyEnabled ||
        [screen.gestureResponseDistance[@"end"] floatValue] <= 0) {
      return nil;
    }
    return screen;
  }
  return nil;
}

- (BOOL)navigatorShouldReceiveInteriorPan:(RNSNavigatorInteriorPan *)pan event:(NSObject *)event
{
  RNSScreenView *screen = [self navigatorInteriorZoomScreen];
  if (screen == nil || ![event isKindOfClass:[UITouch class]]) {
    return NO;
  }
  UITouch *touch = (UITouch *)event;
  CGPoint start = [touch locationInView:self];
  BOOL rtl = _controller.view.semanticContentAttribute == UISemanticContentAttributeForceRightToLeft;
  CGFloat leading = rtl ? self.bounds.size.width - start.x : start.x;
  // Reserve the true leading edge for UIKit and the lower page for scrolling.
  if (leading < 24 || leading > [screen.gestureResponseDistance[@"end"] floatValue] ||
      start.y > self.bounds.size.height * 0.42) {
    return NO;
  }

  pan.navigatorStartPoint = start;
  pan.navigatorScrollView = nil;
  // Do not steal horizontal episode, poster or cast rail scrolling.
  for (UIView *view = touch.view; view != nil && view != self; view = view.superview) {
    if ([view isKindOfClass:[UIScrollView class]]) {
      UIScrollView *scroll = (UIScrollView *)view;
      if ([self scrollViewHasHorizontalPart:scroll] || scroll.alwaysBounceHorizontal) {
        return NO;
      }
      if (pan.navigatorScrollView == nil) {
        pan.navigatorScrollView = scroll;
      }
    }
  }
  return YES;
}

- (BOOL)navigatorInteriorPanShouldBegin:(RNSNavigatorInteriorPan *)pan
{
  if ([self navigatorInteriorZoomScreen] == nil) {
    return NO;
  }
  CGPoint delta = [pan translationInView:self];
  if (hypot(delta.x, delta.y) < 1) {
    delta = [pan velocityInView:self];
  }
  BOOL rtl = _controller.view.semanticContentAttribute == UISemanticContentAttributeForceRightToLeft;
  CGFloat inward = rtl ? -delta.x : delta.x;
  BOOL horizontal = inward > 0 && fabs(delta.x) >= fabs(delta.y) * 0.9;
  UIScrollView *scroll = pan.navigatorScrollView;
  BOOL atTop = scroll == nil || scroll.contentOffset.y <= -scroll.adjustedContentInset.top + 1;
  BOOL downFromArtwork = atTop && delta.y > 0 && delta.y >= fabs(delta.x) * 0.75;
  if (horizontal || downFromArtwork) {
    [self cancelTouchesInParent];
    return YES;
  }
  return NO;
}

- (CGPoint)navigatorBoundedDrag:(CGPoint)raw size:(CGSize)size
{
  CGFloat distance = hypot(raw.x, raw.y);
  if (distance < 0.001) {
    return CGPointZero;
  }
  CGFloat ux = raw.x / distance;
  CGFloat uy = raw.y / distance;
  CGFloat limit = MIN(size.width * 0.68 / MAX(0.001, fabs(ux)),
      size.height * 0.68 / MAX(0.001, fabs(uy)));
  CGFloat soft = limit * 0.78;
  CGFloat room = MAX(1, limit - soft);
  CGFloat travel = distance <= soft ? distance : soft + room * (1 - exp(-(distance - soft) / room));
  return CGPointMake(ux * travel, uy * travel);
}

- (void)navigatorApplyDrag:(CGPoint)offset scale:(CGFloat)scale radius:(CGFloat)radius
{
  if (_navigatorDragView == nil) {
    return;
  }
  // Transform the actual outgoing UIView, not a screenshot, and never
  // animate alpha on its descendants (which include native Liquid Glass).
  CGAffineTransform transform = CGAffineTransformMake(scale, 0, 0, scale, offset.x, offset.y);
  _navigatorDragView.transform = CGAffineTransformConcat(_navigatorOriginalTransform, transform);
  _navigatorDragView.layer.cornerRadius = MAX(_navigatorOriginalRadius, radius);
  _navigatorDragView.layer.masksToBounds = YES;
}

- (void)navigatorRestoreDragView
{
  if (_navigatorDragView == nil) {
    return;
  }
  if (_navigatorReleaseAnimator.state == UIViewAnimatingStateActive) {
    [_navigatorReleaseAnimator stopAnimation:YES];
  }
  _navigatorReleaseAnimator = nil;
  _navigatorDragView.transform = _navigatorOriginalTransform;
  _navigatorDragView.layer.cornerRadius = _navigatorOriginalRadius;
  _navigatorDragView.layer.masksToBounds = _navigatorOriginalMasks;
  if (@available(iOS 26.0, *)) {
    _navigatorDragController.preferredTransition = _navigatorOriginalTransition;
  }
  _navigatorOriginalTransition = nil;
  _navigatorDragController = nil;
  _navigatorDragView = nil;
  _navigatorDragFinishing = NO;
  _navigatorDragOffset = CGPointZero;
}

- (void)navigatorTrackInteriorPan:(RNSNavigatorInteriorPan *)pan size:(CGSize)size
{
  CGFloat shortest = MAX(1, MIN(size.width, size.height));
  _navigatorDragOffset = [self navigatorBoundedDrag:[pan translationInView:self] size:size];
  CGFloat distance = hypot(_navigatorDragOffset.x, _navigatorDragOffset.y);
  CGFloat depth = MIN(1, distance / (shortest * 0.65));
  CGFloat scale = 1 - 0.23 * depth;
  // Scaling about the screen center would pull the grabbed point away
  // from the finger. Offset the transform by the scale around that point.
  CGPoint start = pan.navigatorStartPoint;
  CGPoint offset = CGPointMake(
      _navigatorDragOffset.x + (start.x - size.width / 2) * (1 - scale),
      _navigatorDragOffset.y + (start.y - size.height / 2) * (1 - scale));
  [self navigatorApplyDrag:offset scale:scale radius:26 * depth];
  [self updateScreenTransition:MIN(0.95, distance / shortest)];
}

- (void)navigatorHandleInteriorPan:(RNSNavigatorInteriorPan *)pan
{
  CGSize size = self.bounds.size;
  CGFloat shortest = MAX(1, MIN(size.width, size.height));
  switch (pan.state) {
    case UIGestureRecognizerStateBegan: {
      RNSScreenView *screen = [self navigatorInteriorZoomScreen];
      if (screen == nil) {
        return;
      }
      _navigatorDragController = _controller.topViewController;
      _navigatorDragView = _navigatorDragController.view;
      _navigatorOriginalTransform = _navigatorDragView.transform;
      _navigatorOriginalRadius = _navigatorDragView.layer.cornerRadius;
      _navigatorOriginalMasks = _navigatorDragView.layer.masksToBounds;
      _navigatorDragOffset = CGPointZero;
      // Let the RNS custom animator own only this pop. UIKit's preferred
      // zoom is restored after cancellation, preserving the next edge drag.
      if (@available(iOS 26.0, *)) {
        _navigatorOriginalTransition = _navigatorDragController.preferredTransition;
        _navigatorDragController.preferredTransition = nil;
      }
      // RNS retains the previous real screen in the transition container,
      // and reports a completed/cancelled pop to React Navigation itself.
      [self startScreenTransition];
      id<UIViewControllerTransitionCoordinator> coordinator = _controller.transitionCoordinator;
      if (_interactionController == nil || coordinator == nil) {
        [self finishScreenTransition:YES];
        [self navigatorRestoreDragView];
        return;
      }
      __weak RNSScreenStackView *weakSelf = self;
      [coordinator animateAlongsideTransition:nil completion:^(id<UIViewControllerTransitionCoordinatorContext> context) {
        [weakSelf navigatorRestoreDragView];
      }];
      [self navigatorTrackInteriorPan:pan size:size];
      break;
    }
    case UIGestureRecognizerStateChanged: {
      if (_navigatorDragView == nil || _navigatorDragFinishing) {
        return;
      }
      [self navigatorTrackInteriorPan:pan size:size];
      break;
    }
    case UIGestureRecognizerStateEnded:
    case UIGestureRecognizerStateCancelled:
    case UIGestureRecognizerStateFailed: {
      if (_navigatorDragView == nil || _navigatorDragFinishing) {
        return;
      }
      if (pan.state == UIGestureRecognizerStateEnded) {
        [self navigatorTrackInteriorPan:pan size:size];
      }
      _navigatorDragFinishing = YES;
      CGPoint held = _navigatorDragOffset;
      CGFloat distance = hypot(held.x, held.y);
      CGPoint velocity = [pan velocityInView:self];
      CGFloat projected = distance > 0 ? (held.x * velocity.x + held.y * velocity.y) / distance : 0;
      CGFloat threshold = MIN(180, MAX(86, shortest * 0.22));
      BOOL commit = pan.state == UIGestureRecognizerStateEnded &&
          (distance >= threshold || (distance >= 28 && distance + MAX(0, projected) * 0.13 >= threshold));
      CGPoint target = CGPointZero;
      if (commit) {
        CGFloat ux = held.x / MAX(1, distance);
        CGFloat uy = held.y / MAX(1, distance);
        CGFloat travel = MIN((size.width * 0.84 + 8) / MAX(0.001, fabs(ux)),
            (size.height * 0.84 + 8) / MAX(0.001, fabs(uy)));
        target = CGPointMake(ux * travel, uy * travel);
      }

      __weak RNSScreenStackView *weakSelf = self;
      // Carry some of the drag velocity into the release without overshoot.
      // Leave the outgoing view offscreen until UIKit finishes the pop.
      CGFloat remaining = MAX(1, hypot(target.x - held.x, target.y - held.y));
      CGFloat speed = commit ? MIN(4, MAX(0, projected) / remaining) : 0;
      UISpringTimingParameters *timing = [[UISpringTimingParameters alloc]
          initWithDampingRatio:1 initialVelocity:CGVectorMake(speed, speed)];
      void (^animations)(void) = ^{
        RNSScreenStackView *strongSelf = weakSelf;
        [strongSelf navigatorApplyDrag:target scale:commit ? 0.68 : 1 radius:commit ? 28 : 0];
      };
      UIViewPropertyAnimator *animator = [[UIViewPropertyAnimator alloc]
          initWithDuration:commit ? 0.32 : 0.28 timingParameters:timing];
      [animator addAnimations:animations];
      _navigatorReleaseAnimator = animator;
      __weak UIViewPropertyAnimator *weakAnimator = animator;
      [animator addCompletion:^(UIViewAnimatingPosition position) {
        RNSScreenStackView *strongSelf = weakSelf;
        if (strongSelf == nil || strongSelf->_navigatorReleaseAnimator != weakAnimator ||
            strongSelf->_navigatorDragView == nil) {
          return;
        }
        BOOL didCommit = commit && position == UIViewAnimatingPositionEnd;
        if (!didCommit) {
          [strongSelf navigatorApplyDrag:CGPointZero scale:1 radius:0];
        }
        [strongSelf finishScreenTransition:!didCommit];
      }];
      [animator startAnimation];
      break;
    }
    default:
      break;
  }
}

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
