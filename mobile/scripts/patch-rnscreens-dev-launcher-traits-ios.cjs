const { createHash } = require('node:crypto');
const { readFileSync, writeFileSync } = require('node:fs');
const { dirname, join } = require('node:path');

// In debug builds, Expo's development launcher inserts DevLauncherViewController
// between the window root view controller and RNSNavigationController. RNS 4.26.2
// reads window traits from the root's last child only, so the player's
// landscape lock, hidden status bar and hidden home indicator have no effect
// in the development client. Expo documents this gap in
// ExpoDevLauncherReactDelegateHandler.swift and works around it only in
// expo-screen-orientation. Release builds have no launcher container.
//
// From the window root only, look through one container that is not a screen.
// The root is the view controller with no parent and no presenter. Its view
// can be out of the window while a full-screen modal covers it.
const version = '4.26.2';
const originalHash = '9f29a89644700df682894ccac44ce756a3242af36ede6380c979e49e0317f4e0';
const marker = 'navigatorWindowTraitsChildViewController';
const hash = source => createHash('sha256').update(source).digest('hex');

function sourceEdits() {
  return [
    [`- (id<RNSOrientationProviding>)findChildRNSOrientationProvidingViewController
{
  UIViewController *lastViewController = [[self childViewControllers] lastObject];
  if ([lastViewController respondsToSelector:@selector(evaluateOrientation)]) {
    return static_cast<id<RNSOrientationProviding>>(lastViewController);
  }
  return nil;
}

- (UIViewController *)findChildRNSScreensViewController
{
  UIViewController *lastViewController = [[self childViewControllers] lastObject];
  if ([lastViewController conformsToProtocol:@protocol(RNSViewControllerDelegate)]) {
    return lastViewController;
  }
  return nil;
}
`, `// Navigator: Expo's development launcher inserts DevLauncherViewController
// between the window root and RNSNavigationController in debug builds. Look
// through that one container from the window root only, so orientation,
// status bar and home indicator options still reach the screens.
- (UIViewController *)navigatorWindowTraitsChildViewController:(BOOL (^)(UIViewController *))matches
{
  UIViewController *lastViewController = [[self childViewControllers] lastObject];
  if (lastViewController == nil || matches(lastViewController)) {
    return lastViewController;
  }
  // A full-screen modal takes the root's view out of the window, so do not
  // ask the view. The window root has no parent and no presenter.
  if (self.parentViewController != nil || self.presentingViewController != nil) {
    return nil;
  }
  UIViewController *nestedViewController = [[lastViewController childViewControllers] lastObject];
  return nestedViewController != nil && matches(nestedViewController) ? nestedViewController : nil;
}

- (id<RNSOrientationProviding>)findChildRNSOrientationProvidingViewController
{
  UIViewController *lastViewController = [self navigatorWindowTraitsChildViewController:^BOOL(UIViewController *child) {
    return [child respondsToSelector:@selector(evaluateOrientation)];
  }];
  return static_cast<id<RNSOrientationProviding>>(lastViewController);
}

- (UIViewController *)findChildRNSScreensViewController
{
  return [self navigatorWindowTraitsChildViewController:^BOOL(UIViewController *child) {
    return [child conformsToProtocol:@protocol(RNSViewControllerDelegate)];
  }];
}
`],
  ];
}

function patchSource(source) {
  if (hash(source) !== originalHash) throw new Error('Unexpected UIViewController+RNScreens.mm; review the development launcher traits patch before upgrading.');
  for (const [before, after] of sourceEdits()) {
    if (source.split(before).length !== 2) throw new Error('Unexpected UIViewController+RNScreens.mm patch anchor: ' + before.slice(0, 80));
    source = source.replace(before, after);
  }
  return source;
}

function patch(root) {
  if (JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).version !== version) {
    throw new Error('RNScreens development launcher traits patch requires version ' + version);
  }
  const file = join(root, 'ios/UIViewController+RNScreens.mm');
  const source = readFileSync(file, 'utf8');
  if (source.includes(marker)) {
    if (hash(source) !== patchedHash) throw new Error('Unexpected previously patched UIViewController+RNScreens.mm');
    return;
  }
  const patched = patchSource(source);
  if (hash(patched) !== patchedHash) throw new Error('UIViewController+RNScreens.mm patched hash mismatch');
  writeFileSync(file, patched);
}
const patchedHash = '18ec90d2320147e4f08e5e801ce850a637424b6a89aee6b6a76caa808ead0101';
if (require.main === module) patch(dirname(require.resolve('react-native-screens/package.json')));
module.exports = { patch, patchSource, sourceEdits, originalHash, patchedHash, marker, version, hash };
