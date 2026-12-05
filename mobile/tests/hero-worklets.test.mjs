import assert from 'node:assert/strict';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { runInNewContext } from 'node:vm';
import { parseSync, transformFileSync } from '@babel/core';
import { readFileSync } from 'node:fs';
import { advanceCarouselProgress, blendCopyOffsets, blendCopyWeights, blendWeights, carouselEaseOut, carouselFrameStep, dragProgress, snapDirection, swipeSettleProgress, HERO_SWIPE_SETTLE_MS, visualDragProgress, readyDragProgress, carouselIndex, dominantSlide, magneticProgress, magneticRailPosition, railProgress, railWeights, railCopyOffsets, railDetentIndex, swipeDetentIndex } from '../lib/hero-carousel.ts';
import { heroEdgeDragStretch, heroEdgeReleaseVelocity, heroEdgeZoomScale, homeEdgeDragStretch, homeEdgeMomentumStretch } from '../lib/hero-presentation.ts';

function compiledHeroWorklets() {
  const filename = fileURLToPath(new URL('../components/home/use-hero-carousel.ts', import.meta.url));
  const { ast } = transformFileSync(filename, {
    cwd: fileURLToPath(new URL('..', import.meta.url)),
    caller: { name: 'metro', platform: 'android', isDev: true },
    ast: true,
    code: false,
  });
  return ast.program.body
    .filter(node => node.type === 'VariableDeclaration')
    .flatMap(node => node.declarations)
    .filter(node => node.init?.type === 'ObjectExpression')
    .flatMap(node => node.init.properties)
    .filter(node => node.type === 'ObjectProperty' && node.key.name === 'code' && node.value.type === 'StringLiteral')
    .map(node => node.value.value);
}

const workletCodes = compiledHeroWorklets();
const mutable = (initial) => {
  let value = initial;
  return { get: () => value, set: next => { value = next; } };
};
const serialized = predicate => {
  const source = workletCodes.find(predicate);
  assert.ok(source, 'Expected the compiled UI-runtime worklet');
  return runInNewContext(`(${source})`, { global: { Error } });
};
const transitionWorklet = () => serialized(code => code.includes('readWeights(') && code.includes('settleSide') && code.includes('HERO_SWIPE_SETTLE_MS'));
const frameWorklet = () => serialized(code => code.includes('carouselFrameStep(') && code.includes('swipeSettleProgress('));
const updateWorklet = () => serialized(code => code.includes('visualDragProgress(') && code.includes('magneticProgress('));

function compileMathWorklets(path) {
  const filename = fileURLToPath(new URL(path, import.meta.url));
  const { code } = transformFileSync(filename, {
    cwd: fileURLToPath(new URL('..', import.meta.url)),
    caller: { name: 'metro', platform: 'android', isDev: true },
  });
  const exports = {};
  runInNewContext(code, { exports, global: { Error } });
  return exports;
}

// Use Babel's actual closure values, including recursively captured helpers.
// Supplying the TypeScript imports directly would hide module-order bugs in
// worklets: the compiler captures referenced values at module initialization.
function unpackWorklet(compiled) {
  assert.ok(compiled?.__initData?.code, 'Expected a captured UI-runtime worklet');
  const closure = Object.fromEntries(Object.entries(compiled.__closure).map(([key, value]) =>
    [key, typeof value === 'function' ? unpackWorklet(value) : value]));
  return runInNewContext(`(${compiled.__initData.code})`, { global: { Error } }).bind({ __closure: closure });
}

test('serialized edge worklets keep their nested helper captures on the UI runtime', () => {
  const compiled = compileMathWorklets('../lib/hero-presentation.ts');
  const scenarios = [
    [heroEdgeDragStretch, [120, 0, 0, 480]],
    [homeEdgeDragStretch, [120, 0, 0, 1500, 480, 0]],
    [homeEdgeDragStretch, [0, 0, 0, 1500, 480, 48]],
    [homeEdgeDragStretch, [-120, 1500, 1500, 1500, 480, 0]],
    [homeEdgeDragStretch, [-120, 1300, 1420, 1500, 480, 0]],
    [homeEdgeMomentumStretch, [30, 0, -2.5, 480]],
    [heroEdgeReleaseVelocity, [-10000, 48]],
    [heroEdgeZoomScale, [0, 48, 480, true]],
  ];
  for (const [reference, args] of scenarios) {
    const worklet = unpackWorklet(compiled[reference.name]);
    assert.equal(worklet(...args), reference(...args), reference.name);
  }
});

test('serialized copy blends retain their nested reuse helpers and wrap in the requested direction', () => {
  const compiled = compileMathWorklets('../lib/hero-carousel.ts');
  for (const reference of [blendCopyWeights, blendCopyOffsets]) {
    const worklet = unpackWorklet(compiled[reference.name]);
    for (const side of [1, -1]) {
      for (const progress of [0, 0.1, 0.2, 0.35, 0.9, 1]) {
        const args = [[0.2, 0.8, 0], [-0.7 * side, 0.2 * side, 0], 0, progress, side];
        assert.deepEqual([...worklet(...args)], reference(...args));
      }
    }
  }
});

test('the hero swipe recognizer is a sibling of the View button and rail', () => {
  const source = readFileSync(new URL('../components/home/home-hero.tsx', import.meta.url), 'utf8');
  const tree = parseSync(source, { configFile: false, babelrc: false, parserOpts: { plugins: ['typescript', 'jsx'] } });
  const descendants = (node, predicate) => {
    if (!node || typeof node !== 'object') return [];
    if (Array.isArray(node)) return node.flatMap(value => descendants(value, predicate));
    return [...(predicate(node) ? [node] : []), ...Object.values(node).flatMap(value => descendants(value, predicate))];
  };
  const attribute = (node, name) => node.openingElement?.attributes.find(attr => attr.type === 'JSXAttribute' && attr.name.name === name)?.value;
  const gesture = (node, name) => node.type === 'JSXElement' && node.openingElement.name.name === 'GestureDetector' && attribute(node, 'gesture')?.expression?.name === name;
  const hasTestID = (node, id) => node.type === 'JSXElement' && attribute(node, 'testID')?.value === id;
  const [hero] = descendants(tree, node => hasTestID(node, 'home-hero'));
  assert.ok(hero);
  const [pan] = descendants(hero, node => gesture(node, 'pan'));
  assert.ok(pan && hero.children.includes(pan), 'Pan must be attached to a separate sibling surface');
  assert.equal(descendants(pan, node => hasTestID(node, 'hero-swipe-surface')).length, 1);
  assert.equal(descendants(pan, node => hasTestID(node, 'hero-primary') || gesture(node, 'railGesture')).length, 0);
  assert.equal(descendants(hero, node => hasTestID(node, 'hero-primary')).length, 1);
  assert.equal(descendants(hero, node => gesture(node, 'railGesture')).length, 1);
});

test('Home uses the whole native scroll to detect its top-edge zoom without refreshing', () => {
  const screen = readFileSync(new URL('../app/(tabs)/index.tsx', import.meta.url), 'utf8');
  const hero = readFileSync(new URL('../components/home/home-hero.tsx', import.meta.url), 'utf8');
  assert.doesNotMatch(screen, /RefreshControl|refreshControl=/);
  assert.match(screen, /const \{ scrollGesture, edgeStretch, onEdgeScroll, onScrollLayout, onContentSizeChange \} = useHeroEdgeZoom/);
  assert.match(screen, /useComposedEventHandler\(\[onScroll, onEdgeScroll\]\)/);
  assert.match(screen, /scrollY=\{scrollY\}/);
  assert.match(screen, /heroEdgeContentTranslation\(edgeStretch\.get\(\), android && focused && hasHero && !reducedMotion\)/);
  // Android retains every loaded vertical row, and each row moves with the
  // header and footer at the elastic edge. Horizontal lists remain bounded.
  const androidScroll = screen.slice(screen.indexOf('const androidScroll = ('), screen.indexOf('const scroll = ('));
  assert.match(androidScroll, /<Animated\.ScrollView testID="home-scroll"/);
  assert.doesNotMatch(androidScroll, /FlatList|ListHeaderComponent|windowSize/);
  assert.match(androidScroll, /<Animated\.View testID="home-scroll-content" style=\{contentMotion\}>\{hero\}\{resumeRail\}/);
  assert.match(androidScroll, /sections.map\([\s\S]*?<Animated\.View key=\{item.key\}[^>]*contentMotion\]\}>\s*<MediaSection/);
  assert.match(androidScroll, /removeClippedSubviews=\{false\}/);
  const section = readFileSync(new URL('../components/media/media-section.tsx', import.meta.url), 'utf8');
  assert.match(section, /<HorizontalRail kind="catalog"/);
  // iOS keeps its original native scroll and content wrapper.
  const contentStart = screen.lastIndexOf('testID="home-scroll-content"');
  const contentEnd = screen.indexOf('</Animated.View>', contentStart);
  assert.ok(contentStart >= 0 && contentEnd > contentStart);
  const content = screen.slice(contentStart, contentEnd);
  assert.match(content, /\{hero\}/);
  assert.match(content, /<MediaSection/);
  assert.match(hero, /heroEdgeZoomScale\(scrollY\.get\(\), edgeStretch\.get\(\), artworkHeight\.get\(\), android\)/);
  assert.match(hero, /transformOrigin: 'center bottom'/);
  assert.match(hero, /style=\{\[styles\.artworkStage, artworkMotion\]\}/);
  assert.match(hero, /scale: artworkScale\.get\(\)/);
  // Only the individual artwork layer may retain a hardware texture, not
  // the expanding stage, title copy, or complete scroll content.
  assert.equal((hero.match(/renderToHardwareTextureAndroid/g) ?? []).length, 1);
  const edge = readFileSync(new URL('../components/home/use-hero-edge-zoom.ts', import.meta.url), 'utf8');
  assert.match(edge, /if \(current === 0 && y > 1 && y < end - 1\) return;/);
  assert.match(edge, /if \(distance !== current\) stretch.set\(distance\)/);
});

test('Android Home retains progressive blur for full slides and uses separate mask-free rail previews', () => {
  const hero = readFileSync(new URL('../components/home/home-hero.tsx', import.meta.url), 'utf8');
  const carousel = readFileSync(new URL('../components/home/use-hero-carousel.ts', import.meta.url), 'utf8');
  assert.match(hero, /function ArtworkLayer[\s\S]*?<Animated\.View[^>]*animated[^>]*>[\s\S]*?<ProgressiveArtwork[^>]*quality="carousel"/);
  assert.match(hero, /renderToHardwareTextureAndroid=\{cacheComposite\} needsOffscreenAlphaCompositing=\{cacheComposite\}/);
  assert.match(hero, /cacheComposite=\{android && focused\}/);
  assert.match(hero, /\(!android && warmRail\) \|\| nearby\.includes\(index\)/);
  assert.match(hero, /function RailPreviewLayer[\s\S]*?<Image source=\{background\}/);
  assert.doesNotMatch(hero.split('const RailPreviewLayer')[1].split('const CopyLayer')[0], /<ProgressiveArtwork|<MaskedView/);
  assert.match(hero, /previewVisibility\.get\(\) >= 1 && !previewHandoff\.get\(\) \? 0 : 1/);
  assert.match(carousel, /if \(ANDROID\) \{[\s\S]*?scheduleOnRN\(warmPreviewArtwork\);[\s\S]*?railPreviewOpacity\.set\(withTiming\(1, \{ duration: 50, reduceMotion: ReduceMotion.System \}\)\);\s*\} else scheduleOnRN\(warmRemainingArtwork\)/);
  assert.match(hero, /extraArtwork\.includes\(index\)/);
  assert.match(carousel, /if \(!ANDROID && ready && index === committed\.get\(\)\) scheduleOnRN\(warmRemainingArtwork\)/);
  assert.match(carousel, /else if \(!busy && previous === true\) scheduleOnRN\(scheduleArtworkRelease\)/);
  assert.match(carousel, /scheduleOnRN\(warmRemainingArtwork\)/);
  assert.match(carousel, /setTimeout\(releaseRemainingArtwork, 10000\)/);
  assert.match(carousel, /ANDROID && scrollY\.get\(\) > 24/);
  assert.match(carousel, /mode: 'release', expiresAt:/);
});

test('serialized hero transition can read captured weights when swiping or tapping', () => {
  // Execute only the serialized UI-runtime function, without its surrounding React scope.
  const transition = transitionWorklet();
  const current = [0.5, 0.5, 0];
  const rail = [0, 0.25, 0.75];
  let readCount = 0;
  let blend;
  const closure = {
    readWeights: () => { readCount++; return current; },
    readCopyWeights: () => current,
    readCopyOffsets: () => [-0.5, 0.5, 0],
    dominantSlide: weights => weights.indexOf(Math.max(...weights)),
    count: 3,
    stopMotion: () => {},
    progress: { set: () => {} },
    blend: { set: value => { blend = value; } },
    motion: mutable(null),
    HERO_SWIPE_SETTLE_MS,
    reducedMotion: false,
  };
  transition.call({ __closure: closure }, 1, 'swipe', 0.5);
  assert.equal(blend.from, current);
  transition.call({ __closure: closure }, 2, 'tap');
  assert.equal(blend.from, current);
  transition.call({ __closure: closure }, 2, 'release', 0, rail, [0, -0.75, 0.25]);
  assert.equal(blend.from, rail);
  assert.deepEqual(blend.offsets, [0, -0.75, 0.25]);
  assert.equal(readCount, 2);
});

test('the serialized swipe release commits a fast flick even without an update frame', () => {
  const source = workletCodes.find(code => code.includes('snapDirection(') && code.includes('transitionTo('));
  assert.ok(source);
  const release = runInNewContext(`(${source})`, { global: { Error } });
  const transitions = [];
  const pending = [];
  let haptics = 0;
  const closure = {
    direction: -1, swipeDistance: 260, dragProgress, snapDirection,
    progress: { get: () => 0 }, readCopyOffsets: () => [0, 0, 0],
    blend: { get: () => ({ anchor: 0, backward: 2, forward: 1, from: [1, 0, 0] }) },
    readyArtwork: { get: () => [0, 1, 2] }, swipePreviewActive: mutable(false), readyPreview: mutable([]), railPreviewOpacity: mutable(0),
    committed: { get: () => 0 },
    swipeDetent: { get: () => 0 },
    pendingSelection: { set: request => pending.push(request) },
    transitionTo: (...args) => transitions.push(args),
    triggerHaptic: () => {},
    scheduleOnRN: callback => { if (callback === closure.triggerHaptic) haptics++; },
  };
  // The last update was missed and end velocity is already low. Distance
  // alone must still advance, animating from the last displayed state.
  release.call({ __closure: closure }, { translationX: -160, velocityX: 0 }, true);
  assert.equal(transitions[0][0], 1);
  assert.equal(transitions[0][1], 'swipe');
  assert.equal(transitions[0][5], 1);
  assert.equal(haptics, 1);
  closure.swipeDetent.get = () => 1;
  release.call({ __closure: closure }, { translationX: -160, velocityX: 0 }, true);
  assert.equal(transitions[1][0], 1);
  assert.equal(haptics, 1, 'Do not tick again after a midpoint haptic');
  closure.readyArtwork.get = () => [0, 2];
  release.call({ __closure: closure }, { translationX: -160, velocityX: -900 }, true);
  assert.equal(transitions[2][0], 0);
  assert.equal(pending[0].index, 1);
  assert.equal(pending[0].mode, 'swipe');
  const requested = [];
  closure.ANDROID = true;
  closure.warmRequestedArtwork = index => requested.push(index);
  closure.warmRemainingArtwork = () => assert.fail('A cold Android flick should not load every slide');
  closure.scheduleOnRN = (callback, ...args) => callback?.(...args);
  release.call({ __closure: closure }, { translationX: -160, velocityX: -900 }, true);
  assert.deepEqual(requested, [1]);
  // A cold full composition is no longer required when the image preview is
  // already ready. The swipe advances immediately, not back to its anchor.
  closure.readyPreview.set([0, 1, 2]);
  release.call({ __closure: closure }, { translationX: -160, velocityX: -900 }, true);
  assert.equal(transitions.at(-1)[0], 1);
  assert.equal(closure.swipePreviewActive.get(), true);
  assert.equal(closure.railPreviewOpacity.get(), 1);
  assert.deepEqual(requested, [1], 'Do not queue a second decode-dependent transition');
});

test('rapid rail releases commit the final touch even when the last update is missing', () => {
  const release = serialized(code => code.includes('releasePosition') && code.includes('railCopyOffsets('));
  const transitions = [];
  const commits = [];
  const requests = [];
  const closure = {
    ANDROID: true, count: 6, rtl: false, HERO_RAIL_PADDING: 6, HERO_DOT_STEP: 24,
    magneticRailPosition, railProgress, railWeights, railCopyOffsets, railDetentIndex, dominantSlide,
    railPosition: mutable(2.5), railDetent: mutable(2), committed: mutable(0), readyArtwork: mutable([0, 1, 2, 3, 4, 5]), pendingSelection: mutable(null),
    transitionTo: (...args) => transitions.push(args), finishRailPreview: index => commits.push(index), triggerHaptic: () => {},
    warmRequestedArtwork: index => requests.push(index), scheduleOnRN: (callback, ...args) => callback(...args),
  };
  release.call({ __closure: closure }, { x: 6 + 24 * 5.5 }, true);
  assert.deepEqual(commits, [5]);
  assert.deepEqual(transitions, []);
  closure.railPosition.set(2.5);
  closure.readyArtwork.set([0, 1, 2, 3]);
  release.call({ __closure: closure }, { x: 6 + 24 * 5.5 }, true);
  assert.equal(closure.pendingSelection.get().index, 5);
  assert.deepEqual(requests, [5]);
  assert.equal(closure.railPosition.get(), 5, 'Hold the selected lightweight preview while its full image loads');
  closure.ANDROID = false;
  closure.railPosition.set(2.5);
  closure.readyArtwork.set([0, 1, 2, 3, 4, 5]);
  release.call({ __closure: closure }, { x: 6 + 24 * 5.5 }, true);
  assert.equal(transitions[0][0], 5);
  assert.deepEqual([...transitions[0][3]], [0, 0, 0.5, 0.5, 0, 0]);
});

test('the Android preview fades only after committing a ready full artwork', () => {
  const finish = serialized(code => code.includes('finishTransition') && code.includes('fadePreview') && code.includes('railPosition'));
  const fade = serialized(code => code.includes('readyPreview') && code.includes('duration:120') && code.includes('railPreviewOpacity'));
  const commits = [];
  const closure = {
    railPosition: mutable(5), railPreviewOpacity: mutable(1), readyPreview: mutable([5]), previewHandoff: mutable(false),
    finishTransition: index => { assert.equal(closure.railPosition.get(), index); commits.push(index); }, reducedMotion: false,
    withTiming: (value, options) => ({ value, options }), withDelay: (delay, animation) => ({ ...animation, delay }), ReduceMotion: { System: 'system' },
    fadePreview: index => fade.call({ __closure: closure }, index),
  };
  finish.call({ __closure: closure }, 5);
  assert.deepEqual(commits, [5]);
  assert.equal(closure.railPosition.get(), -1);
  assert.equal(closure.railPreviewOpacity.get().value, 0);
  assert.equal(closure.railPreviewOpacity.get().options.duration, 120);
  assert.equal(closure.previewHandoff.get(), true);
  assert.equal(closure.railPreviewOpacity.get().delay, 34, 'Let the full texture render under an opaque preview first');
  closure.reducedMotion = true;
  finish.call({ __closure: closure }, 5);
  assert.equal(closure.railPreviewOpacity.get(), 0);
});

test('a tap during a pending Android rail release retargets the preview instead of flashing old artwork', () => {
  const choose = serialized(code => code.includes('finishRailPreview(index)') && code.includes("mode:'tap'"));
  const commits = [];
  const requests = [];
  const closure = {
    ANDROID: true, index: 3, railPosition: mutable(5), railPreviewOpacity: mutable(1),
    pendingSelection: mutable({ index: 5, mode: 'release' }), readyArtwork: mutable([0, 1]),
    committed: mutable(0), motion: mutable(null), previewTarget: mutable(-1), swipePreviewActive: mutable(false),
    finishRailPreview: index => commits.push(index), warmRequestedArtwork: index => requests.push(index),
    scheduleOnRN: (callback, ...args) => callback(...args),
  };
  choose.call({ __closure: closure });
  assert.equal(closure.railPosition.get(), 3);
  assert.equal(closure.railPreviewOpacity.get(), 1);
  assert.equal(closure.pendingSelection.get().index, 3);
  assert.deepEqual(requests, [3]);
  closure.index = 1;
  choose.call({ __closure: closure });
  assert.deepEqual(commits, [1]);
  assert.equal(closure.pendingSelection.get(), null);
  assert.equal(closure.railPreviewOpacity.get(), 1);
});

test('an Android swipe can commit its preview while the full artwork is still cold', () => {
  const finish = serialized(code => code.includes('previewTarget.set(index)') && code.includes('committed.set(index)'));
  const selection = [];
  const closure = {
    ANDROID: true, count: 3, blend: mutable(null), progress: mutable(0.5), committed: mutable(0),
    swipePreviewActive: mutable(true), previewTarget: mutable(-1), stopMotion: () => {},
    rest: index => ({ anchor: index }), setSelection: index => selection.push(index),
    scheduleOnRN: (callback, ...args) => callback(...args),
  };
  finish.call({ __closure: closure }, 1);
  assert.deepEqual(selection, [1]);
  assert.equal(closure.previewTarget.get(), 1);
  assert.equal(closure.swipePreviewActive.get(), false);
});

test('an expired Android rail destination returns to the committed full artwork', () => {
  const ready = serialized(code => code.includes('request.expiresAt') && code.includes('finishRailPreview'));
  const commits = [];
  const closure = {
    ANDROID: true, pendingSelection: mutable({ index: 5, mode: 'release', expiresAt: 1 }),
    railPosition: mutable(5), committed: mutable(2), finishRailPreview: index => commits.push(index),
    triggerHaptic: () => {}, scheduleOnRN: () => {}, transitionTo: () => assert.fail('Expired selection must not transition'),
  };
  ready.call({ __closure: closure }, 5);
  assert.deepEqual(commits, [2]);
  assert.equal(closure.pendingSelection.get(), null);
});

test('a second flick starts from the unsettled destination without snapping visible content', () => {
  const source = workletCodes.find(code => code.includes('previous.settleSide') && code.includes('readCopyOffsets('));
  assert.ok(source);
  const start = runInNewContext(`(${source})`, { global: { Error } });
  const from = [0.75, 0.25, 0];
  const offsets = [-0.25, 0.75, 0];
  let nextBlend;
  let startProgress;
  const closure = {
    pendingSelection: { set: () => {} }, readWeights: () => from, readCopyWeights: () => from, readCopyOffsets: () => offsets,
    blend: { get: () => ({ settleSide: 1, anchor: 1 }), set: value => { nextBlend = value; } },
    stopMotion: () => {}, progress: { set: value => { startProgress = value; } }, dominantSlide, carouselIndex, count: 3,
    readyDragProgress, visualDragProgress, direction: -1, swipeDistance: 260,
    readyArtwork: { get: () => [0, 1, 2] },
    swipeDetent: { set: () => {} },
    motion: mutable(null),
  };
  start.call({ __closure: closure }, { translationX: -10 });
  assert.equal(nextBlend.anchor, 1);
  assert.equal(nextBlend.forward, 2);
  assert.equal(nextBlend.from, from);
  assert.equal(nextBlend.offsets, offsets);
  assert.equal(startProgress, 0);
});

test('the serialized frame gives one haptic at the displayed midpoint and on an intentional reversal', () => {
  const update = updateWorklet();
  const frame = frameWorklet();
  let timestamp = 1000;
  let haptics = 0;
  const closure = {
    direction: -1, swipeDistance: 200, visualDragProgress, readyDragProgress, magneticProgress, swipeDetentIndex,
    carouselFrameStep, advanceCarouselProgress, swipeSettleProgress,
    blend: { get: () => ({ anchor: 0, backward: 2, forward: 1, from: [1, 0, 0] }) },
    readyArtwork: { get: () => [0, 1, 2] }, swipePreviewActive: mutable(false), readyPreview: mutable([]), railPreviewOpacity: mutable(0),
    swipeDetent: mutable(0),
    progress: mutable(0),
    motion: mutable({ kind: 'drag', target: 0 }),
    motionTimestamp: mutable(-1),
    scheduleOnRN: () => { haptics++; },
  };
  const move = translationX => {
    update.call({ __closure: closure }, { translationX });
    for (let index = 0; index < 6; index++) frame.call({ __closure: closure }, { timestamp: timestamp += 16 });
  };
  move(-98);
  assert.equal(haptics, 0);
  move(-102);
  assert.ok(closure.progress.get() > 0.51);
  assert.equal(haptics, 1);
  move(-98);
  assert.equal(haptics, 1);
  move(-89);
  assert.equal(closure.swipeDetent.get(), 0);
  assert.equal(haptics, 2);
});

test('Android applies drag samples immediately without waiting for a frame callback', () => {
  const update = updateWorklet();
  const closure = {
    ANDROID: true, direction: -1, swipeDistance: 200, visualDragProgress, readyDragProgress, magneticProgress, swipeDetentIndex,
    blend: { get: () => ({ anchor: 0, backward: 2, forward: 1, from: [1, 0, 0] }) },
    readyArtwork: mutable([0, 1, 2]), swipePreviewActive: mutable(false), readyPreview: mutable([]), railPreviewOpacity: mutable(0),
    swipeDetent: mutable(0), progress: mutable(0), motion: mutable({ kind: 'drag', target: 0 }),
    scheduleOnRN: () => {},
  };
  update.call({ __closure: closure }, { translationX: -130 });
  assert.equal(closure.progress.get(), magneticProgress(visualDragProgress(130, 200)));
  assert.equal(closure.swipeDetent.get(), 1);
  update.call({ __closure: closure }, { translationX: -20 });
  assert.equal(closure.progress.get(), 0.1);
  assert.equal(closure.swipeDetent.get(), 0);
  closure.readyArtwork.set([0, 2]);
  update.call({ __closure: closure }, { translationX: -130 });
  assert.equal(closure.progress.get(), 0, 'do not reveal an undecoded destination');
  closure.readyPreview.set([0, 1, 2]);
  update.call({ __closure: closure }, { translationX: -130 });
  assert.equal(closure.progress.get(), magneticProgress(visualDragProgress(130, 200)));
  assert.equal(closure.swipePreviewActive.get(), true);
  assert.equal(closure.railPreviewOpacity.get(), 1);
});

test('Android uses native elapsed-time timing for the release and commits only on completion', () => {
  const transition = transitionWorklet();
  const finished = [];
  let timing;
  const closure = {
    ANDROID: true, count: 3, reducedMotion: false, dominantSlide, HERO_SWIPE_SETTLE_MS, swipeSettleProgress, carouselEaseOut,
    ReduceMotion: { System: 'system' }, readWeights: () => [0.5, 0.5, 0], readCopyWeights: () => [0.5, 0.5, 0], readCopyOffsets: () => [-0.5, 0.5, 0],
    stopMotion: () => {}, finishTransition: index => finished.push(index), blend: mutable(null), progress: mutable(0), motion: mutable(null),
    withTiming: (target, config, callback) => { timing = { target, config, callback }; return target; },
  };
  transition.call({ __closure: closure }, 1, 'swipe', 0);
  assert.equal(timing.target, 1);
  assert.equal(timing.config.duration, HERO_SWIPE_SETTLE_MS);
  for (const elapsed of [16, 33, 50, 100, 200, 330]) {
    assert.equal(timing.config.easing(elapsed / timing.config.duration), swipeSettleProgress(elapsed, 0));
  }
  timing.callback(false);
  assert.deepEqual(finished, []);
  timing.callback(true);
  assert.deepEqual(finished, [1]);
  const source = readFileSync(new URL('../components/home/use-hero-carousel.ts', import.meta.url), 'utf8');
  assert.match(source, /frameCallback\.setActive\(focused && !ANDROID\)/);
});

test('a burst of gesture events and a backwards frame timestamp cannot make release jump', () => {
  const update = updateWorklet();
  const frame = frameWorklet();
  const transition = transitionWorklet();
  const motion = mutable({ kind: 'drag', target: 0 });
  const motionTimestamp = mutable(-1);
  const progress = mutable(0);
  const blend = mutable({ from: [1, 0, 0], offsets: [0, 0, 0], anchor: 0, backward: 2, forward: 1, settleSide: 0 });
  const stopMotion = () => { motion.set(null); motionTimestamp.set(-1); };
  let finished = null;
  const closure = {
    direction: -1, swipeDistance: 200, visualDragProgress, readyDragProgress, magneticProgress, swipeDetentIndex,
    carouselFrameStep, advanceCarouselProgress, swipeSettleProgress, HERO_SWIPE_SETTLE_MS,
    blend, readyArtwork: { get: () => [0, 1, 2] }, swipeDetent: mutable(0), progress, motion, motionTimestamp,
    stopMotion, count: 3, reducedMotion: false, dominantSlide,
    readWeights: () => blendWeights(blend.get().from, 1, progress.get()),
    readCopyWeights: () => blendWeights(blend.get().copyFrom ?? blend.get().from, 1, progress.get()),
    readCopyOffsets: () => blendCopyOffsets(blend.get().from, blend.get().offsets, 1, progress.get(), 1),
    finishTransition: index => { finished = index; stopMotion(); },
    scheduleOnRN: () => {},
  };
  const tick = timestamp => frame.call({ __closure: closure }, { timestamp });
  tick(1000);
  for (const translationX of [-30, -90, -200, -400, -1000]) {
    update.call({ __closure: closure }, { translationX });
    tick(1000); // gesture events flushed on the same timestamp
  }
  assert.equal(progress.get(), 0, 'No presentation step for a same-frame burst');
  tick(1016);
  assert.ok(progress.get() > 0 && progress.get() <= 0.145);
  const presented = progress.get();
  transition.call({ __closure: closure }, 1, 'swipe', 20);
  assert.equal(blend.get().from[1], presented, 'Release uses the presented state, not the gesture target');
  tick(1016);
  tick(1014); // Reanimated's actual spring could snap to 1 on this frame
  tick(1016);
  assert.equal(progress.get(), 0);
  assert.equal(finished, null);
  tick(1150); // a long frame gap must not catch up all of the animation
  assert.ok(progress.get() > 0 && progress.get() < 0.15);
  assert.equal(finished, null);
  for (let time = 1166; time < 1700 && finished === null; time += 16) {
    const before = progress.get();
    tick(time);
    assert.ok(progress.get() >= before && progress.get() - before <= 0.145);
  }
  assert.equal(finished, 1);
});

test('a short interrupted swipe settles the old incoming wordmark in its original direction', () => {
  const release = serialized(code => code.includes('snapDirection(') && code.includes('transitionTo('));
  const transitions = [];
  const closure = {
    ANDROID: true, direction: -1, swipeDistance: 260, snapDirection, dragProgress,
    blend: mutable({ anchor: 1, backward: 0, forward: 2, from: [0.5, 0.5, 0] }),
    progress: mutable(0.1), readCopyOffsets: () => [-0.55, 0.35, 0.9],
    readyArtwork: mutable([0, 1, 2]), swipePreviewActive: mutable(false), readyPreview: mutable([]), railPreviewOpacity: mutable(0),
    swipeDetent: mutable(1), pendingSelection: mutable(null), transitionTo: (...args) => transitions.push(args), scheduleOnRN: () => {},
  };
  release.call({ __closure: closure }, { translationX: -26, velocityX: 0 }, true);
  assert.equal(transitions[0][0], 1);
  assert.equal(transitions[0][5], 1, 'Do not reverse the visible wordmarks while the earlier incoming title is still on the right');
});

test('TMDB and JustWatch attribution lives in Settings About, not between catalog rails', () => {
  const home = readFileSync(new URL('../app/(tabs)/index.tsx', import.meta.url), 'utf8');
  const settings = readFileSync(new URL('../app/(tabs)/settings.tsx', import.meta.url), 'utf8');
  assert.doesNotMatch(home, /Movie and TV data by TMDB/);
  assert.match(settings, /About[\s\S]*Movie and TV data by TMDB\. Streaming availability by JustWatch \(US\)\./);
});

test('Android native scrolling keeps the release event when a drag crosses the viewport boundary', () => {
  const edge = readFileSync(new URL('../components/home/use-hero-edge-zoom.ts', import.meta.url), 'utf8');
  assert.match(edge, /Gesture\.Simultaneous\(Gesture\.Native\(\)\.shouldCancelWhenOutside\(false\), edgeGesture\)/);
  for (const path of ['../app/(tabs)/index.tsx', '../components/details/media-detail-screen.tsx', '../components/details/stream-results-screen.tsx']) {
    const screen = readFileSync(new URL(path, import.meta.url), 'utf8');
    assert.match(screen, /const \{ scrollGesture, edgeStretch, onEdgeScroll, onScrollLayout, onContentSizeChange \} = useHeroEdgeZoom/);
    if (path.endsWith('stream-results-screen.tsx')) {
      // The extra native handlers exist only inside the iOS dismissal
      // context. Android continues with useHeroEdgeZoom's native gesture.
      assert.match(screen, /dismissPan \? Gesture.Native\(\).requireExternalGestureToFail\(dismissPan\)/);
      assert.match(screen, /dismissPan \? Gesture.Simultaneous\(Gesture.Native\(\).requireExternalGestureToFail\(dismissPan\)\)/);
      assert.match(screen, /renderScrollComponent=\{renderScrollComponent\}/);
    } else assert.doesNotMatch(screen, /Gesture\.Native\(/);
  }
});


test('the selected hero displays sharp artwork immediately without relaxing the offscreen composition gate', () => {
  const hero = readFileSync(new URL('../components/home/home-hero.tsx', import.meta.url), 'utf8');
  const artwork = readFileSync(new URL('../components/effects/progressive-artwork.tsx', import.meta.url), 'utf8');
  const onBase = hero.slice(hero.indexOf('const onBaseDisplayed = useCallback'), hero.indexOf('useLayoutEffect', hero.indexOf('const onBaseDisplayed = useCallback')));
  assert.match(onBase, /if \(!background \|\| !current \|\| basePresented.current\) return;/);
  assert.match(onBase, /skipCachedArtworkReveal\(background, cacheHit\)/);
  assert.match(onBase, /reveal.set\(\(cached && !launchReveal\) \|\| reducedMotion \? 1 : withTiming\(1, ARTWORK_REVEAL_TIMING\)\)/);
  assert.doesNotMatch(onBase, /onArtworkReady/, 'Offscreen transitions still wait for the complete composition');
  assert.match(hero, /showBaseWhileComposing=\{current\}/);
  assert.match(artwork, /if \(showBaseWhileComposing\) groupOpacity.set\(1\)/);
  assert.match(artwork, /!baseReady.current \|\| !overlayReady.current/, 'native ready remains tied to the whole composite');
  assert.match(hero, /onReady=\{onRailPreviewReady\} onError=\{onPreviewError\}/);
  assert.match(hero, /attempts >= 2/);
});

test('the iOS Liquid Glass rail uses the native interactive press and stretch', () => {
  const hero = readFileSync(new URL('../components/home/home-hero.tsx', import.meta.url), 'utf8');
  const glass = hero.slice(hero.indexOf('{glassRail'), hero.indexOf('</GlassSurface>'));
  // Dots live inside the interactive effect view so UIKit moves them with it.
  assert.match(glass, /<GlassSurface isInteractive accessible=\{false\}/);
  assert.match(glass, /<SlideDot /);
  assert.doesNotMatch(glass, /railMotion/);
  // The custom scale remains only for Android and the iOS fallback material.
  assert.match(hero, /: <Animated\.View pointerEvents="none"[^>]*style=\{\[styles\.railVisuals, railMotion\]\}/);
  // Dot buttons let touches reach the glass; a rail tap chooses the dot instead.
  assert.match(hero, /pointerEvents=\{glassRail \? 'none' : 'auto'\}/);
  assert.match(hero, /onAccessibilityAction=\{glassRail \? \(\) => choose\(index\) : undefined\}/);
  assert.match(hero, /choose\(Math\.round\(railProgress\(event\.x, HERO_RAIL_PADDING, HERO_DOT_STEP, items\.length, I18nManager\.isRTL\)\)\)/);
  assert.match(hero, /glassRail \? Gesture\.Race\(railPan, railTap\) : railPan/);
});
