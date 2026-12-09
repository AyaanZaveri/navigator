import assert from 'node:assert/strict';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join, relative } from 'node:path';
import test from 'node:test';
import { PREDICTED_INSETS_MS, SAFE_AREA_SETTLE_MS, pairSafeArea, safeAreaUpdate } from '../lib/safe-area-pairing.ts';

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

const phonePortrait = { frame: { width: 402, height: 874 }, insets: { top: 62, right: 0, bottom: 34, left: 0 } };
const phoneLandscape = { frame: { width: 874, height: 402 }, insets: { top: 0, right: 62, bottom: 20, left: 62 } };
const padPortrait = { frame: { width: 834, height: 1210 }, insets: { top: 32, right: 0, bottom: 20, left: 0 } };
const padLandscape = { frame: { width: 1210, height: 834 }, insets: padPortrait.insets };

test('an iPad applies a turned frame at once, because its insets do not change', () => {
  const pairing = { presented: padPortrait };
  // Without the iPad rule, the unchanged insets look like insets that have not arrived yet.
  assert.deepEqual(pairSafeArea(pairing, padLandscape, {}, false), { pairing, wait: true });
  const result = pairSafeArea(pairing, padLandscape, {}, true);
  assert.deepEqual(result, { pairing: { presented: padLandscape }, wait: false });
  // The next render with the same input changes nothing.
  assert.equal(pairSafeArea(result.pairing, padLandscape, {}, true).pairing, result.pairing);
});

test('a phone predicts the insets of an orientation it has shown before', () => {
  const learned = { landscape: phoneLandscape.insets, portrait: phonePortrait.insets };
  const pairing = { presented: phonePortrait };
  // iOS reports the turned frame with the old insets first.
  const early = { frame: phoneLandscape.frame, insets: phonePortrait.insets };
  // With nothing learned, wait for the insets.
  assert.deepEqual(pairSafeArea(pairing, early, {}, false), { pairing, wait: true });
  const predicted = pairSafeArea(pairing, early, learned, false);
  assert.deepEqual(predicted, { pairing: { presented: phoneLandscape, stale: phonePortrait.insets }, wait: false });
  // Renders with the stale insets keep the prediction.
  assert.equal(pairSafeArea(predicted.pairing, early, learned, false).pairing, predicted.pairing);
  // The reported insets confirm it. The presented geometry keeps its identity, so nothing renders again.
  const confirmed = pairSafeArea(predicted.pairing, phoneLandscape, learned, false).pairing;
  assert.equal(confirmed.presented, predicted.pairing.presented);
  assert.equal(confirmed.stale, undefined);
  // Different reported insets replace the prediction.
  const other = { frame: phoneLandscape.frame, insets: { top: 0, right: 59, bottom: 21, left: 59 } };
  assert.deepEqual(pairSafeArea(predicted.pairing, other, learned, false).pairing, { presented: other });
  // Turning back before the insets arrive applies the reported portrait pair.
  assert.deepEqual(pairSafeArea(predicted.pairing, phonePortrait, learned, false).pairing, { presented: phonePortrait });
  assert.ok(PREDICTED_INSETS_MS >= 1000);
});

test('screens lay out from one shared viewport; only iPad, with fixed insets, takes the early window size', () => {
  const layout = source('app/_layout.tsx');
  assert.match(layout, /<GestureHandlerRootView style=\{\{ flex: 1 \}\}>\s*<ViewportProvider>/);
  const viewport = source('lib/viewport.tsx');
  // A pair applies in the same render that receives it.
  assert.match(viewport, /if \(paired !== pairing\) setPairing\(paired\);/);
  assert.match(viewport, /const FIXED_INSETS = Platform\.OS === 'ios' && Platform\.isPad;/);
  // Only reported insets teach a prediction.
  assert.match(viewport, /if \(!stale\) learned\.current\[orientationOf\(presented\.frame\)\] = presented\.insets;/);
  // A phone pairs the safe area frame with its insets. An iPad has fixed
  // insets, so it lays out from the window size as soon as the rotation starts.
  assert.match(viewport, /const frame = FIXED_INSETS \? windowSize : safeAreaFrame;\n  const insets = useSafeAreaInsets\(\);/);
  assert.match(viewport, /if \(!FIXED_INSETS\) return;\s*const subscription = Dimensions\.addEventListener\('change'/);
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

test('a resized composite renders once for the settled size and replaces the old one in one frame', () => {
  const artwork = source('components/effects/progressive-artwork.tsx');
  // Intermediate native sizes during a rotation do not start a render.
  assert.match(artwork, /const size = ready \? settled \?\? measured : measured;/);
  assert.match(artwork, /const delay = props\.showBaseWhileComposing === false \? HIDDEN_RESIZE_SETTLE_MS : RESIZE_SETTLE_MS;/);
  // The new composite does not cover the old one with its background or an early sharp image.
  assert.match(artwork, /\.\.\.replacing && \{ transparentWhileLoading: true, showBaseWhileComposing: false \}/);
});
