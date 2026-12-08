import assert from 'node:assert/strict';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join, relative } from 'node:path';
import test from 'node:test';
import { SAFE_AREA_SETTLE_MS, safeAreaUpdate } from '../lib/safe-area-pairing.ts';

const root = new URL('..', import.meta.url).pathname;
const source = file => readFileSync(join(root, file), 'utf8');
function sources(dir) {
  return readdirSync(join(root, dir)).flatMap(name => {
    const path = join(dir, name);
    return statSync(join(root, path)).isDirectory() ? sources(path) : /\.tsx?$/.test(name) ? [path] : [];
  });
}

test('a rotation presents the new frame only with its own insets', () => {
  const portrait = { frame: { width: 402, height: 874 }, insets: { top: 62, right: 0, bottom: 34, left: 0 } };
  const landscape = { frame: { width: 874, height: 402 }, insets: { top: 0, right: 62, bottom: 20, left: 62 } };
  assert.equal(safeAreaUpdate(landscape, { frame: portrait.frame, insets: landscape.insets }), 'wait');
  assert.equal(safeAreaUpdate(landscape, portrait), 'apply');
  assert.equal(safeAreaUpdate(portrait, { ...portrait }), 'keep');
  assert.ok(SAFE_AREA_SETTLE_MS > 0 && SAFE_AREA_SETTLE_MS <= 300);
});

test('screens lay out from one shared viewport, not from the early window size', () => {
  const layout = source('app/_layout.tsx');
  assert.match(layout, /<GestureHandlerRootView style=\{\{ flex: 1 \}\}>\s*<ViewportProvider>/);
  const viewport = source('lib/viewport.tsx');
  // A matching pair applies in the same render that receives it.
  assert.match(viewport, /if \(update === 'apply'\) setPresented\(next\);/);
  assert.match(viewport, /const frame = useSafeAreaFrame\(\);\n  const insets = useSafeAreaInsets\(\);/);
  // The player keeps its own paired safe area. The artwork benchmark is a tool.
  const allowed = /^(components\/playback\/|components\/artwork-benchmark\/)/;
  const offenders = [...sources('app'), ...sources('components')]
    .filter(file => !allowed.test(file) && /useWindowDimensions\(\)/.test(source(file)))
    .map(file => relative(root, join(root, file)));
  assert.deepEqual(offenders, []);
});

test('resized native artwork keeps the last ready composite until the new one is revealed', () => {
  const artwork = source('components/effects/progressive-artwork.tsx');
  assert.match(artwork, /const previous = ready && ready\.key !== key \? ready : undefined;/);
  // One keyed list keeps the displayed composite's instance when it moves under the new one.
  assert.match(artwork, /\{\[\s*previous && <NativeArtworkComposite key=\{previous\.key\}[\s\S]*?spec && key && <NativeArtworkComposite key=\{key\} props=\{currentProps\}[\s\S]*?\]\.filter\(Boolean\)\}/);
  assert.match(artwork, /retire\.current = setTimeout\(\(\) => setReady\(last => last\?\.key === key \? last : \{ key, spec \}\), EPISODE_ARTWORK_REVEAL_MS\);/);
});
