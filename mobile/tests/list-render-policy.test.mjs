import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { railReadAheadIndices, railRenderPolicy, resultRenderPolicy } from '../lib/list-render-policy.ts';
import { skipCachedArtworkReveal } from '../lib/artwork-reveal.ts';

test('finite seasons retain every episode, but large seasons and catalog rails remain bounded', () => {
  assert.equal(railRenderPolicy('episode', 23, 400, 280).initialNumToRender, 23);
  assert.equal(railRenderPolicy('episode', 32, 400, 280).initialNumToRender, 32);
  assert.equal(railRenderPolicy('episode', 200, 400, 280).initialNumToRender, 4);
  assert.equal(railRenderPolicy('catalog', 100, 400, 140).initialNumToRender, 5);
  assert.equal(railRenderPolicy('catalog', 100, 400, 140).windowSize, 3);
  assert.equal(railRenderPolicy('catalog', 100, 400, 140, 'android', true).windowSize, 7);
  assert.equal(railRenderPolicy('catalog', 100, 400, 140, 'android', true).updateCellsBatchingPeriod, 16);
  assert.equal(railRenderPolicy('cast', 200, 400, 110).windowSize, 7);
  assert.equal(railRenderPolicy('resume', 3, 400, 280).initialNumToRender, 3);
  assert.equal(railRenderPolicy('resume', 24, 400, 280).initialNumToRender, 24);
  assert.equal(railRenderPolicy('resume', 24, 400, 280).removeClippedSubviews, true);
  assert.equal(railRenderPolicy('network', 5, 400, 128).initialNumToRender, 5);
  assert.equal(railRenderPolicy('episode', 23, 400, 280).removeClippedSubviews, true);
  assert.equal(railRenderPolicy('episode', 23, 400, 280, 'ios').removeClippedSubviews, false);
  assert.equal(railRenderPolicy('catalog', 100, 400, 140).removeClippedSubviews, true);
  assert.ok(resultRenderPolicy(8).windowSize > 5);
  assert.deepEqual(railReadAheadIndices(20, 3, 5), [6, 2, 7, 1, 8, 9, 10, 11]);
  assert.deepEqual(railReadAheadIndices(3, 5, 9), [1, 0]);
  assert.deepEqual(railReadAheadIndices(0, 0, 0), []);
});

test('all data-driven catalog, detail and search lists share the rendering policy', () => {
  const sources = [
    ['../components/details/episode-rail.tsx', "railRenderPolicy('episode'"],
    ['../components/media/media-section.tsx', '<HorizontalRail kind="catalog"'],
    ['../components/home/continue-watching.tsx', '<HorizontalRail kind="resume"'],
    ['../components/details/media-detail-screen.tsx', "railRenderPolicy('cast'"],
    ['../components/details/network-credits.tsx', "railRenderPolicy('network'"],
    ['../app/(tabs)/search.tsx', 'resultRenderPolicy(columns * 3)'],
    ['../components/details/stream-results-screen.tsx', 'resultRenderPolicy(8)'],
  ];
  for (const [path, policy] of sources) assert.ok(readFileSync(new URL(path, import.meta.url), 'utf8').includes(policy), path);
  const rail = readFileSync(new URL('../components/media/horizontal-rail.tsx', import.meta.url), 'utf8');
  assert.match(rail, /<FlatList horizontal/);
  assert.match(rail, /railRenderPolicy\(kind, data.length, viewport, stride, Platform.OS, active\)/);
  assert.match(rail, /onScrollBeginDrag=\{beginDrag\}/);
  assert.match(rail, /ItemSeparatorComponent=\{Separator\}/);
  assert.match(rail, /offset: leadingInset \+ stride \* index/);
});

test('cold artwork reveals once, while memory or disk cache hits never replay the fade', () => {
  assert.equal(skipCachedArtworkReveal('test:cold-source', false), false);
  assert.equal(skipCachedArtworkReveal('test:cold-source', false), true);
  assert.equal(skipCachedArtworkReveal('test:cached-source', true), true);
  const card = readFileSync(new URL('../components/details/episode-card.tsx', import.meta.url), 'utf8');
  const composite = readFileSync(new URL('../components/effects/progressive-artwork.tsx', import.meta.url), 'utf8');
  assert.match(card, /quality="episode" reveal="new"/);
  assert.match(composite, /skipCachedArtworkReveal\(uri, baseCacheHit.current\)/);
  assert.match(composite, /skipCachedArtworkReveal\(`composite:\$\{key\}`, query.data.cacheHit\)/);
});
