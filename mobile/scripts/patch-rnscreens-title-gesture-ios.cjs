const { createHash } = require('node:crypto');
const { readFileSync, writeFileSync } = require('node:fs');
const { dirname, join } = require('node:path');

// RNS 4.26.2's ordinary iOS 26 content-pop can trigger a noninteractive
// UIKit zoom. Reuse RNS's own retained interactive stack transition for
// explicitly opted-in title routes, without private UIKit APIs. Also register
// each zoom screen's content scroll view, which RNS's legacy stack omits.
const version = '4.26.2';
const originalHash = '58d30df9e72b5fea6eb264b6f166fd98e2704d0afd6ec51469f34b1cd2dc97e4';
const marker = 'RNSNavigatorInteriorPan';
const hash = source => createHash('sha256').update(source).digest('hex');

function sourceEdits() {
  const methods = readFileSync(join(__dirname, '../native/title-gesture/ios-interior-pan.inc'), 'utf8');
  return [
    ['#import "RNSScreenStack.h"', '#import "RNSScreenStack.h"\n#include <math.h>'],
    ['@implementation RNSPanGestureRecognizer\n@end\n#endif', `@implementation RNSPanGestureRecognizer
@end

@interface RNSNavigatorInteriorPan : UIPanGestureRecognizer
@property (nonatomic) CGPoint navigatorStartPoint;
@property (nonatomic, weak) UIScrollView *navigatorScrollView;
@end
@implementation RNSNavigatorInteriorPan
@end
#endif`],
    ['  BOOL _updateScheduled;\n}', `  BOOL _updateScheduled;
#if !TARGET_OS_TV && !TARGET_OS_VISION
  UIView *_navigatorDragView;
  UIViewController *_navigatorDragController;
  id _navigatorOriginalTransition;
  UIViewPropertyAnimator *_navigatorReleaseAnimator;
  CGAffineTransform _navigatorOriginalTransform;
  CGFloat _navigatorOriginalRadius;
  BOOL _navigatorOriginalMasks;
  BOOL _navigatorDragFinishing;
  CGPoint _navigatorDragOffset;
#endif
}`],
    ['#else\n\n  if ([gestureRecognizer isKindOfClass:[RNSPanGestureRecognizer class]]) {', `#else
  if ([gestureRecognizer isKindOfClass:[RNSNavigatorInteriorPan class]]) {
    return [self navigatorInteriorPanShouldBegin:(RNSNavigatorInteriorPan *)gestureRecognizer];
  }

  if ([gestureRecognizer isKindOfClass:[RNSPanGestureRecognizer class]]) {`],
    ['  [self addGestureRecognizer:panRecognizer];\n}\n\n- (void)handleSwipe:', `  [self addGestureRecognizer:panRecognizer];

  if (@available(iOS 26.0, *)) {
    RNSNavigatorInteriorPan *interior = [[RNSNavigatorInteriorPan alloc]
        initWithTarget:self action:@selector(navigatorHandleInteriorPan:)];
    interior.delegate = self;
    interior.maximumNumberOfTouches = 1;
    [self addGestureRecognizer:interior];
  }
}

${methods}
- (void)handleSwipe:`],
    ['                                          withConfig:screenView.findHeaderConfig];\n}', `                                          withConfig:screenView.findHeaderConfig];
#if !TARGET_OS_TV && !TARGET_OS_VISION
  [self navigatorRegisterContentScrollView:viewController];
#endif
}`],
    ['                    animated:(BOOL)animated\n{\n  [self emitOnFinishTransitioningEvent];', `                    animated:(BOOL)animated
{
#if !TARGET_OS_TV && !TARGET_OS_VISION
  [self navigatorRestoreDragView];
  [self navigatorRegisterContentScrollView:viewController];
#endif
  [self emitOnFinishTransitioningEvent];`],
    ['shouldReceivePressOrTouchEvent:(NSObject *)event\n{\n  RNSScreenView *topScreen', `shouldReceivePressOrTouchEvent:(NSObject *)event
{
  if ([gestureRecognizer isKindOfClass:[RNSNavigatorInteriorPan class]]) {
    return [self navigatorShouldReceiveInteriorPan:(RNSNavigatorInteriorPan *)gestureRecognizer event:event];
  }
  RNSScreenView *topScreen`],
    ['shouldRequireFailureOfGestureRecognizer:(UIGestureRecognizer *)otherGestureRecognizer\n{\n  if (@available(iOS 26, *)) {', `shouldRequireFailureOfGestureRecognizer:(UIGestureRecognizer *)otherGestureRecognizer
{
  if ([gestureRecognizer isKindOfClass:[RNSNavigatorInteriorPan class]]) {
    return [otherGestureRecognizer isKindOfClass:[UIScreenEdgePanGestureRecognizer class]] ||
        ([self isScrollViewPanGestureRecognizer:otherGestureRecognizer] &&
         [self scrollViewHasHorizontalPart:(UIScrollView *)otherGestureRecognizer.view]);
  }
  if (@available(iOS 26, *)) {`],
    ['shouldBeRequiredToFailByGestureRecognizer:(UIGestureRecognizer *)otherGestureRecognizer\n{\n  BOOL isEdgeSwipeGestureRecognizer', `shouldBeRequiredToFailByGestureRecognizer:(UIGestureRecognizer *)otherGestureRecognizer
{
  if ([gestureRecognizer isKindOfClass:[RNSNavigatorInteriorPan class]] &&
      [self isScrollViewPanGestureRecognizer:otherGestureRecognizer]) {
    return ![self scrollViewHasHorizontalPart:(UIScrollView *)otherGestureRecognizer.view];
  }
  BOOL isEdgeSwipeGestureRecognizer`],
  ];
}

function patchSource(source) {
  if (hash(source) !== originalHash) throw new Error('Unexpected RNSScreenStack.mm; review the iOS title gesture patch before upgrading.');
  for (const [before, after] of sourceEdits()) {
    if (source.split(before).length !== 2) throw new Error('Unexpected RNSScreenStack.mm patch anchor: ' + before.slice(0, 80));
    source = source.replace(before, after);
  }
  return source;
}

function patch(root) {
  if (JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).version !== version) {
    throw new Error('RNSScreens title gesture patch requires version ' + version);
  }
  const file = join(root, 'ios/RNSScreenStack.mm');
  const source = readFileSync(file, 'utf8');
  if (source.includes(marker)) {
    if (hash(source) !== patchedHash) throw new Error('Unexpected previously patched RNSScreenStack.mm');
    return;
  }
  const patched = patchSource(source);
  if (hash(patched) !== patchedHash) throw new Error('RNSScreenStack.mm patched hash mismatch');
  writeFileSync(file, patched);
}
const patchedHash = 'ce1f9b98202b51357ebaaad2cc6e193baa97e9164b7e3c02020f252d57c62eff';
if (require.main === module) patch(dirname(require.resolve('react-native-screens/package.json')));
module.exports = { patch, patchSource, sourceEdits, originalHash, patchedHash, version, hash };
