const { createHash } = require('node:crypto');
const { readFileSync, writeFileSync } = require('node:fs');
const { dirname, join } = require('node:path');

// UIKit asks a full-screen modal for its own supported orientations and turns
// the window as part of presenting and dismissing it. RNS 4.26.2 makes every
// screen under a modal report the modal's orientations instead
// (software-mansion/react-native-screens#1775). So the portrait title page
// under the landscape player says it supports landscape, UIKit keeps the
// window in landscape when the player closes, and RNS then turns it with a
// separate geometry request: the title page shows first and rotates after.
//
// 1. Under a full-screen modal, a screen reports its own orientation.
// 2. The follow-up geometry request reads the topmost full-screen modal that
//    is not being dismissed, so a playing landscape modal keeps landscape.
const version = '4.26.2';
const hash = source => createHash('sha256').update(source).digest('hex');

const files = {
  'ios/RNSScreen.mm': {
    marker: 'navigatorModalOwnsOrientation',
    originalHash: '7685f8732386a62dc82c8ab21fb37211ce4f51299af9e9ea6dea1a2d1c279207',
    patchedHash: 'bc39309c96c3c3dc8c21a3753e37a0971f7505379e801cca90b3d3128923122d',
    edits: [[`  UIViewController *lastViewController = [[self childViewControllers] lastObject];
  if ([self.presentedViewController isKindOfClass:[RNSScreen class]]) {
    lastViewController = self.presentedViewController;`, `  UIViewController *lastViewController = [[self childViewControllers] lastObject];
  // Navigator: UIKit asks a full-screen modal for its own orientations, so a
  // screen under it keeps reporting its own. UIKit then turns the window as
  // part of presenting and dismissing the modal, as in a native app.
  BOOL navigatorModalOwnsOrientation = trait == RNSWindowTraitOrientation &&
      self.presentedViewController.modalPresentationStyle == UIModalPresentationFullScreen;
  if ([self.presentedViewController isKindOfClass:[RNSScreen class]] && !navigatorModalOwnsOrientation) {
    lastViewController = self.presentedViewController;`]],
  },
  'ios/RNSScreenWindowTraits.mm': {
    marker: 'orientationOwner',
    originalHash: '88851d147cd771c3b611eaa763d3924816cfd1030149606f3448b51512f8cee2',
    patchedHash: '4cc76d5f60508bccf6b3f58143ad094f41418d27af4c8493e137b7e56cab5f65',
    edits: [[`    UIInterfaceOrientationMask orientationMask = [RCTKeyWindow().rootViewController supportedInterfaceOrientations];`,
      `    // Navigator: a full-screen modal owns the orientation while it is shown
    // (navigatorModalOwnsOrientation in RNSScreen.mm).
    UIViewController *orientationOwner = RCTKeyWindow().rootViewController;
    while (orientationOwner.presentedViewController != nil &&
           orientationOwner.presentedViewController.modalPresentationStyle == UIModalPresentationFullScreen &&
           !orientationOwner.presentedViewController.isBeingDismissed) {
      orientationOwner = orientationOwner.presentedViewController;
    }
    UIInterfaceOrientationMask orientationMask = [orientationOwner supportedInterfaceOrientations];`]],
  },
};

function patchSource(name, source) {
  const file = files[name];
  if (hash(source) !== file.originalHash) throw new Error(`Unexpected ${name}; review the full-screen modal orientation patch before upgrading.`);
  for (const [before, after] of file.edits) {
    if (source.split(before).length !== 2) throw new Error(`Unexpected ${name} patch anchor: ${before.slice(0, 80)}`);
    source = source.replace(before, after);
  }
  return source;
}

function unpatchSource(name, source) {
  return files[name].edits.toReversed().reduce((text, [before, after]) => text.replace(after, before), source);
}

function patch(root) {
  if (JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).version !== version) {
    throw new Error('RNScreens full-screen modal orientation patch requires version ' + version);
  }
  for (const [name, file] of Object.entries(files)) {
    const path = join(root, name);
    const source = readFileSync(path, 'utf8');
    if (source.includes(file.marker)) {
      if (hash(source) !== file.patchedHash) throw new Error(`Unexpected previously patched ${name}`);
      continue;
    }
    const patched = patchSource(name, source);
    if (hash(patched) !== file.patchedHash) throw new Error(`${name} patched hash mismatch`);
    writeFileSync(path, patched);
  }
}

if (require.main === module) patch(dirname(require.resolve('react-native-screens/package.json')));
module.exports = { patch, patchSource, unpatchSource, files, version, hash };
