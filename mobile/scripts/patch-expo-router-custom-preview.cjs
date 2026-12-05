const { createHash } = require('node:crypto');
const { readFileSync, writeFileSync } = require('node:fs');
const { dirname, join } = require('node:path');

// A Link.Preview with custom children shows that content in UIKit's context
// menu preview. Expo Router still preloads the destination route on every
// press and hold, and on iPhone it expects that preloaded screen when the
// preview is tapped. Navigator's card previews are static. Do not preload a
// title page for them, and open the title after the menu closes, as Expo
// Router already does on iPad. `unstable_onPreviewCommit` lets the card
// prepare the same state as a tap before the route opens.
const version = '56.2.22';
const originalHash = 'e37cd143a80fdbdc783f1a5f7613b71245109c5ba4ee8c5c67fb5f9e989a03a3';
const hash = source => createHash('sha256').update(source).digest('hex');
const edits = [
  ['function LinkWithPreview({ children, ...rest }) {',
    'function LinkWithPreview({ children, unstable_onPreviewCommit: onPreviewCommit, ...rest }) {'],
  ['    const hasPreview = !!previewElement;\n',
    '    const hasPreview = !!previewElement;\n    const customPreview = !!previewElement?.props.children;\n'],
  ['                prefetch(rest.href);\n',
    '                if (!customPreview)\n                    prefetch(rest.href);\n'],
  ['                if (!isPreviewTapped.current || isPad) {\n',
    '                if (!isPreviewTapped.current || isPad || customPreview) {\n'],
  ['            if (hasPreview && isPreviewTapped.current && isPad) {\n                router.navigate(',
    '            if (hasPreview && isPreviewTapped.current && (isPad || customPreview)) {\n                onPreviewCommit?.();\n                router.navigate('],
  ['            isPreviewTapped.current = true;\n            if (!isPad) {\n',
    '            isPreviewTapped.current = true;\n            if (!isPad && !customPreview) {\n'],
];

function patchSource(source) {
  if (hash(source) !== originalHash) throw new Error('Unexpected Expo Router link preview source; review the custom preview patch before upgrading.');
  for (const [before, after] of edits) {
    if (source.split(before).length !== 2) throw new Error('Unexpected Expo Router link preview anchor: ' + before);
    source = source.replace(before, after);
  }
  return source;
}
function unpatch(source) {
  return edits.toReversed().reduce((text, [before, after]) => text.replace(after, before), source);
}
function patch(root) {
  if (JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).version !== version) throw new Error('Expo Router custom preview patch requires ' + version);
  const file = join(root, 'build/link/LinkWithPreview.js');
  const installed = readFileSync(file, 'utf8');
  const source = installed.includes('const customPreview = !!previewElement?.props.children;') ? installed : patchSource(installed);
  if (hash(unpatch(source)) !== originalHash) throw new Error('Unexpected patched Expo Router link preview source');
  if (source !== installed) writeFileSync(file, source);
}
if (require.main === module) patch(dirname(require.resolve('expo-router/package.json')));
module.exports = { patch, patchSource, unpatch, edits, originalHash, version, hash };
