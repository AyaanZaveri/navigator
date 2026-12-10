const { createHash } = require('node:crypto');
const { existsSync, readFileSync, writeFileSync } = require('node:fs');
const { dirname, join } = require('node:path');

// Backport the native display:contents accessibility geometry fix from
// https://github.com/expo/expo/pull/54297 without changing navigation behavior.
//
// Also read the dismissal bounds when a zoom dismissal starts, not when the
// transition is set. A title sets gestureEnabled: false after its push (for
// example, while the stream page is open). Expo then sets a new transition
// with blocking bounds, but the dismissal gesture of the pushed title kept the
// old options: a stream page drag also zoomed the title out and showed the
// tab bar above it. With no bounds, the callback allows every dismissal, as
// UIKit does without one.
const version = '56.2.22';
const originalHash = '914342aef090a2cad00f1d0b43cd0b5a0606e663b541255c7bc0462f9d758171';
const hash = source => createHash('sha256').update(source).digest('hex');
const edits = [
  ['class LinkZoomTransitionSource: LinkZoomExpoView, LinkPreviewIndirectTriggerProtocol {', 'class LinkZoomTransitionSource: DisplayContentsView, LinkZoomRepositoryAccess, LinkPreviewIndirectTriggerProtocol {'],
  ['class LinkZoomTransitionAlignmentRectDetector: LinkZoomExpoView {', 'class LinkZoomTransitionAlignmentRectDetector: DisplayContentsView, LinkZoomRepositoryAccess {'],
  ['class LinkZoomTransitionEnabler: LinkZoomExpoView {', 'class LinkZoomTransitionEnabler: RouterViewWithLogger, LinkZoomRepositoryAccess {'],
  ['class LinkZoomExpoView: RouterViewWithLogger {', 'protocol LinkZoomRepositoryAccess: RouterViewWithLogger {}\n\nextension LinkZoomRepositoryAccess {'],
  [`        // Only set up interactiveDismissShouldBegin when dismissalBoundsRect is set
        // If dismissalBoundsRect is nil, don't set the callback - iOS uses default behavior
        if let rect = self.dismissalBoundsRect {
          options.interactiveDismissShouldBegin = { context in
            let location = context.location`, `        // Navigator: read the current bounds as each dismissal starts. The
        // pushed title keeps the options it was pushed with, so bounds set
        // later (gestureEnabled: false) must not be captured here.
        do {
          options.interactiveDismissShouldBegin = { [weak self] context in
            guard let rect = self?.dismissalBoundsRect else { return true }
            let location = context.location`],
];
const displaySource = () => readFileSync(join(__dirname, '../native/zoom-accessibility/display-contents-view.swift.inc'), 'utf8');
function patchSource(source) {
  if (hash(source) !== originalHash) throw new Error('Unexpected Expo Router zoom source; review the accessibility backport before upgrading.');
  for (const [before, after] of edits) {
    if (source.split(before).length !== 2) throw new Error('Unexpected Expo Router zoom source anchor: ' + before);
    source = source.replace(before, after);
  }
  return source;
}
// A copy patched by an earlier version of this script lacks the later edits.
function applyMissingEdits(source) {
  for (const [before, after] of edits) {
    if (source.includes(after)) continue;
    if (source.split(before).length !== 2) throw new Error('Unexpected patched Expo Router zoom source anchor: ' + before);
    source = source.replace(before, after);
  }
  return source;
}
function patch(root) {
  if (JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).version !== version) throw new Error('Expo Router zoom accessibility backport requires ' + version);
  const file = join(root, 'ios/LinkPreview/LinkZoomTransition.swift');
  const displayFile = join(root, 'ios/DisplayContentsView.swift');
  const installed = readFileSync(file, 'utf8');
  const display = displaySource();
  const source = installed.includes('protocol LinkZoomRepositoryAccess: RouterViewWithLogger')
    ? applyMissingEdits(installed) : patchSource(installed);
  if (hash(edits.toReversed().reduce((text, [before, after]) => text.replace(after, before), source)) !== originalHash) throw new Error('Unexpected patched Expo Router zoom source');
  if (existsSync(displayFile) && readFileSync(displayFile, 'utf8') !== display) throw new Error('Unexpected Expo Router display contents source');
  if (!existsSync(displayFile)) writeFileSync(displayFile, display);
  if (source !== installed) writeFileSync(file, source);
}
if (require.main === module) patch(dirname(require.resolve('expo-router/package.json')));
module.exports = { patch, patchSource, displaySource, edits, originalHash, version, hash };
