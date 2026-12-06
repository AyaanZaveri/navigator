const { createHash } = require('node:crypto');
const { readFileSync, writeFileSync } = require('node:fs');
const { dirname, join } = require('node:path');

// RNS 4.26.2's legacy stack never registers a zoom screen's content scroll
// view, which UIKit's iOS 26 zoom uses to coordinate its own dismissal
// swipes with scrolling. Register it with public API. Navigator adds no
// gesture recognizer or drag animation: UIKit owns every title dismissal.
const version = '4.26.2';
const originalHash = '58d30df9e72b5fea6eb264b6f166fd98e2704d0afd6ec51469f34b1cd2dc97e4';
const marker = 'navigatorRegisterContentScrollView';
const hash = source => createHash('sha256').update(source).digest('hex');

function sourceEdits() {
  const methods = readFileSync(join(__dirname, '../native/title-gesture/ios-zoom-scroll-view.inc'), 'utf8');
  return [
    ['  [self addGestureRecognizer:panRecognizer];\n}\n\n- (void)handleSwipe:', `  [self addGestureRecognizer:panRecognizer];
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
  [self navigatorRegisterContentScrollView:viewController];
#endif
  [self emitOnFinishTransitioningEvent];`],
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
const patchedHash = '9b63c357795fd13980146ee27b33e37bd5186489aa374c7e957d90b97d924159';
if (require.main === module) patch(dirname(require.resolve('react-native-screens/package.json')));
module.exports = { patch, patchSource, sourceEdits, originalHash, patchedHash, version, hash };
