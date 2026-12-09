const { createHash } = require('node:crypto');
const { readFileSync, writeFileSync } = require('node:fs');
const { dirname, join } = require('node:path');

// NativeLinkPreviewView adds only the Link.Trigger child as a UIKit subview.
// The preview and menu action views stay out of the view tree. Fabric still
// gives the trigger its index among all children, and it sorts siblings by
// zIndex. A card raises its zoom layer with zIndex when it opens, so the
// trigger can sit at index 1 or 2 while it is the only subview. When that card
// unmounts, React Native's debug assertion reads past the end of `subviews`
// and the app aborts with NSRangeException. Use the trigger's real subview
// index instead.
//
// Also backport https://github.com/expo/expo/pull/50736: forget the trigger
// when it unmounts, so a remounted trigger is shown and gets the menu again.
//
// Also backport the Link.Trigger part of https://github.com/expo/expo/pull/54297.
// Expo Router lays this view out with display: contents, so Fabric gives it an
// empty box, and UIKit hides the subviews of a zero-size view from
// accessibility. VoiceOver and XCTest then cannot reach any card that has a
// context menu. DisplayContentsView (added by
// patch-expo-router-zoom-accessibility-ios.cjs) takes the box of its subviews.
// The view no longer sits at the trigger's origin, so the menu preview target
// uses the trigger's own coordinates.
const version = '56.2.22';
const originalHash = '8e32377bd5c4c1ffac01c6fc294f8e91d8df5975e41f5643987e2ff487485426';
const hash = source => createHash('sha256').update(source).digest('hex');
const edits = [
  ['class NativeLinkPreviewView: RouterViewWithLogger, UIContextMenuInteractionDelegate,\n',
    'class NativeLinkPreviewView: DisplayContentsView, UIContextMenuInteractionDelegate,\n'],
  ['        container: superview, center: self.convert(triggerView.center, to: superview))\n',
    '        container: superview,\n'
      + '        center: triggerView.convert(CGPoint(x: triggerView.bounds.midX, y: triggerView.bounds.midY), to: superview))\n'],
  ['      super.mountChildComponentView(childComponentView, index: index)\n',
    '      // Navigator: the trigger is the only subview, whatever its Fabric index.\n'
      + '      super.mountChildComponentView(childComponentView, index: min(index, subviews.count))\n'],
  ['        super.unmountChildComponentView(child, index: index)\n',
    '        self.directChild = nil\n'
      + '        // Navigator: the trigger is the only subview, whatever its Fabric index.\n'
      + '        guard let actualIndex = child.superview?.subviews.firstIndex(of: child) else { return }\n'
      + '        super.unmountChildComponentView(child, index: actualIndex)\n'],
];

function patchSource(source) {
  if (hash(source) !== originalHash) throw new Error('Unexpected Expo Router link preview view source; review the trigger index patch before upgrading.');
  for (const [before, after] of edits) {
    if (source.split(before).length !== 2) throw new Error('Unexpected Expo Router link preview view anchor: ' + before);
    source = source.replace(before, after);
  }
  return source;
}
function unpatch(source) {
  return edits.toReversed().reduce((text, [before, after]) => text.replace(after, before), source);
}
function patch(root) {
  if (JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).version !== version) throw new Error('Expo Router link trigger patch requires ' + version);
  const file = join(root, 'ios/LinkPreview/LinkPreviewNativeView.swift');
  const installed = readFileSync(file, 'utf8');
  // Unpatch first, so a file with an earlier set of these edits gets the new ones.
  const source = patchSource(unpatch(installed));
  if (source !== installed) writeFileSync(file, source);
}
if (require.main === module) patch(dirname(require.resolve('expo-router/package.json')));
module.exports = { patch, patchSource, unpatch, edits, originalHash, version, hash };
