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

test('the shared image stays hidden until native display and reveals just once', () => {
  const image = read('../components/media/revealing-image.tsx');
  assert.match(image, /useSharedValue\(reveal === false \|\| \(reveal === 'new' && alreadyDisplayed\) \? 1 : 0\)/);
  assert.match(image, /rememberDisplayedArtwork.has\(source\)/);
  assert.match(image, /event.cacheType === 'memory' \|\| event.cacheType === 'disk'/);
  assert.match(image, /if \(reveal === 'new' && cacheHit.current\) opacity.set\(1\)/);
  assert.match(image, /transition=\{0\}[\s\S]*?onDisplay=\{\(\) => \{/);
  assert.match(image, /if \(displayed.current\) return;\s+displayed.current = true;/);
  assert.match(image, /withTiming\(1, ARTWORK_REVEAL_TIMING\)/);
  assert.match(image, /reduceMotion: ReduceMotion.System/);
  assert.match(image, /reveal === 'new' && unseen && !cacheHit.current/);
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
  assert.match(composite, /const timing = quality === 'episode' \? EPISODE_ARTWORK_REVEAL_TIMING : ARTWORK_REVEAL_TIMING/);
  assert.match(composite, /reveal.set\(onReady \|\| revealImmediately \|\| skipReveal.current \|\| renderEngine === 'current' \? 1 : withTiming\(1, timing\)\)/);
  assert.match(composite, /needsOffscreenAlphaCompositing=\{quality !== 'carousel' && !revealImmediately\}/);
  assert.match(read('../components/home/home-hero.tsx'), /reveal.set\(current \? withTiming\(1, ARTWORK_REVEAL_TIMING\) : 1\)/);
  assert.match(read('../app/(tabs)/search.tsx'), /revealArtwork="new"/);
});

test('episode sharp artwork reveals without waiting for the separately resolved glass', () => {
  const composite = read('../components/effects/progressive-artwork.tsx');
  assert.match(composite, /createArtworkRevealSequence\(layers.length \+ 1\)/);
  assert.doesNotMatch(composite, /createArtworkRevealSequence\(layers.length \+ 1, episodeGlass\)/);
  assert.match(composite, /if \(baseSucceeded.current\) onDisplayed\?\.\(\)/);
  const material = composite.slice(composite.indexOf('function EpisodeArtworkMaterial'), composite.indexOf('export function ArtworkMask'));
  assert.match(material, /episodeArtworkFade\(contentStart, brightness, imageEnd\)/);
  assert.match(material, /glassOpacity.set\(immediate \|\| cached \? 1 : withTiming\(1, \{ \.\.\.ARTWORK_REVEAL_TIMING, duration: 180 \}\)\)/);
  assert.doesNotMatch(material, /contentFit="cover"|blurRadius=|setTimeout|baseReady/);
  assert.ok(EPISODE_ARTWORK_REVEAL_MS > ARTWORK_REVEAL_MS);
  assert.equal(EPISODE_ARTWORK_REVEAL_CURVE[1], 0, 'gradual onset');
  assert.equal(EPISODE_ARTWORK_REVEAL_CURVE[3], 1, 'gradual settle');
});
