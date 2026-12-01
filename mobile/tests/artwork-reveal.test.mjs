import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { ARTWORK_REVEAL_CURVE, ARTWORK_REVEAL_MS, EPISODE_ARTWORK_REVEAL_CURVE, EPISODE_ARTWORK_REVEAL_MS, createArtworkRevealHistory } from '../lib/artwork-reveal.ts';

const read = path => readFileSync(new URL(path, import.meta.url), 'utf8');

test('native artwork reveal matches the web duration and ease-out curve', () => {
  const css = read('../../components/artwork-image.module.css');
  const foundation = read('../../components/arc/foundation.css');
  assert.ok(css.includes(`artwork-reveal ${ARTWORK_REVEAL_MS}ms var(--ease-out)`));
  const curve = foundation.match(/--ease-out: cubic-bezier\(([^)]+)\)/)[1].split(',').map(Number);
  assert.deepEqual([...ARTWORK_REVEAL_CURVE], curve);
});

test('recently displayed search artwork is not animated again and history stays bounded', () => {
  const remember = createArtworkRevealHistory(2);
  assert.equal(remember.has('poster-a'), false);
  assert.equal(remember('poster-a'), true);
  assert.equal(remember.has('poster-a'), true);
  assert.equal(remember('poster-b'), true);
  assert.equal(remember('poster-a'), false);
  assert.equal(remember('poster-c'), true);
  assert.equal(remember('poster-a'), false);
  assert.equal(remember.has('poster-b'), false);
  assert.equal(remember('poster-b'), true);
});

test('native image display never waits behind an opacity gate; only cold sources dissolve', () => {
  const image = read('../components/media/revealing-image.tsx');
  assert.match(image, /Image.getCachePathAsync\(key\)/);
  assert.match(image, /rememberDisplayedArtwork.has\(key\)/);
  assert.match(image, /event.cacheType === 'memory' \|\| event.cacheType === 'disk'/);
  assert.match(image, /const shouldFade = reveal !== false && !reduceMotion && !seen && cached === false/);
  assert.match(image, /transition=\{shouldFade \? coldTransition : 0\}/);
  assert.match(image, /if \(displayed.current\) return;\s+displayed.current = true;/);
  assert.match(image, /effect: 'cross-dissolve'/);
  assert.doesNotMatch(image, /<Animated.View|useSharedValue\(/);
  assert.match(read('../components/media/media-section.tsx'), /revealArtwork="new"/);
});

test('source changes reset the reveal while carousel compositing stays coordinated', () => {
  const poster = read('../components/media/artwork-image.tsx');
  const portrait = read('../components/details/media-detail-screen.tsx');
  const logo = read('../components/media/title-wordmark.tsx');
  const streams = read('../components/details/stream-results-screen.tsx');
  for (const component of [poster, portrait]) {
    assert.match(component, /<RevealingImage key=\{source\} source=\{source\}/);
  }
  assert.match(logo, /<RevealingImage\s+key=\{uri\}/);
  assert.match(streams, /<RevealingImage key=\{artwork\}/);
  const composite = read('../components/effects/progressive-artwork.tsx');
  assert.match(composite, /const ready = trackLoad.current.settle\(part\)/);
  assert.match(composite, /if \(ready\) revealComposite\(\)/);
  assert.match(composite, /const timing = quality === 'episode' \? EPISODE_ARTWORK_REVEAL_TIMING : fadeArrival \? DETAIL_ARRIVAL_TIMING : ARTWORK_REVEAL_TIMING/);
  assert.match(composite, /reveal.set\(onReady \|\| revealImmediately \|\| \(!fadeArrival && skipReveal.current\) \|\| renderEngine === 'current' \? 1 : withTiming\(1, timing\)\)/);
  assert.match(composite, /needsOffscreenAlphaCompositing=\{quality !== 'carousel' && !revealImmediately\}/);
  assert.match(read('../components/home/home-hero.tsx'), /reveal.set\(\(cached && !launchReveal\) \|\| reducedMotion \? 1 : withTiming\(1, ARTWORK_REVEAL_TIMING\)\)/);
  assert.match(read('../app/(tabs)/search.tsx'), /revealArtwork="new"/);
});

test('episode sharp artwork reveals without waiting for the separately resolved glass', () => {
  const composite = read('../components/effects/progressive-artwork.tsx');
  assert.match(composite, /createArtworkRevealSequence\(layers.length \+ 1\)/);
  assert.doesNotMatch(composite, /createArtworkRevealSequence\(layers.length \+ 1, episodeGlass\)/);
  assert.match(composite, /if \(baseSucceeded.current\) onDisplayed\?\.\(\)/);
  const material = composite.slice(composite.indexOf('function EpisodeArtworkMaterial'), composite.indexOf('export function ArtworkMask'));
  assert.match(material, /episodePendingScrim\(imageEnd\)/);
  assert.match(material, /glassOpacity.set\(immediate \? 1 : withTiming\(1, \{ \.\.\.DETAIL_ARRIVAL_TIMING, duration: 180 \}\)\)/);
  assert.doesNotMatch(material, /contentFit="cover"|blurRadius=|setTimeout|baseReady/);
  assert.ok(EPISODE_ARTWORK_REVEAL_MS > ARTWORK_REVEAL_MS);
  assert.equal(EPISODE_ARTWORK_REVEAL_CURVE[1], 0, 'gradual onset');
  assert.equal(EPISODE_ARTWORK_REVEAL_CURVE[3], 1, 'gradual settle');
});

test('late wordmarks fade even when their decoded image was cached', () => {
  const wordmark = read('../components/media/title-wordmark.tsx');
  assert.match(wordmark, /const fadeArrival = revealArrival && !reducedMotion/);
  assert.match(wordmark, /useSharedValue\(fadeArrival \? 0.001 : 1\)/);
  assert.match(wordmark, /if \(fadeArrival\) arrivalOpacity.set\(withTiming\(1, ARTWORK_REVEAL_TIMING\)\)/);
  assert.match(wordmark, /reveal=\{fadeArrival \? false : reveal\}/);
});
