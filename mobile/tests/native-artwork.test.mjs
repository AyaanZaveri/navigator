import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { episodeGlassGeometry, episodeGlassPosition, EPISODE_GLASS_LAYERS } from '../lib/episode-glass.ts';
import { artworkCoverPosition, nativeArtworkCacheKey, nativeArtworkOverlay, nativeArtworkSpec } from '../lib/native-artwork-spec.ts';

test('native episode profile preserves the six-stage calibrated still geometry', () => {
  for (const [width, height, still] of [[272, 258, 153], [216, 232, 122], [272, 414, 153]]) {
    const imageEnd = episodeGlassGeometry(still, height);
    const spec = nativeArtworkSpec({ width, height, imageEnd, quality: 'episode', platform: 'ios' });
    assert.equal(spec.episodeTint, true);
    assert.equal(spec.sequential, true);
    assert.equal(spec.softMask, false);
    assert.equal(spec.layers.length, 6);
    assert.equal(Math.round(spec.height * spec.imageEnd), Math.round(spec.width * 9 / 16));
    for (const [i, layer] of spec.layers.entries()) {
      assert.equal(layer.start, episodeGlassPosition(EPISODE_GLASS_LAYERS[i].start, spec.imageEnd));
      assert.equal(layer.end, episodeGlassPosition(EPISODE_GLASS_LAYERS[i].end, spec.imageEnd));
      assert.equal(layer.sigma, EPISODE_GLASS_LAYERS[i].sigma * spec.width / 226);
    }
    assert.ok(nativeArtworkOverlay(spec).start < spec.layers[0].start);
  }
});

test('native profiles retain distinct hero and Continue Watching masks and bounded raster sizes', () => {
  for (const platform of ['ios', 'android']) for (const [quality, placement] of [['full', 'standard'], ['carousel', 'standard'], ['episode', 'lower']]) {
    const spec = nativeArtworkSpec({ width: 1366, height: 800, quality, placement, platform,
      contentPosition: { top: '38%', left: '50%' } });
    assert.equal(spec.imageEnd, 1);
    assert.equal(spec.episodeTint, false);
    assert.equal(spec.sequential, false);
    assert.equal(spec.positionY, 0.38);
    assert.equal(spec.positionX, 0.5);
    assert.ok(spec.width <= 640 && spec.height <= 720);
    assert.equal(spec.layers.length, quality === 'full' && platform === 'ios' ? 3 : 2);
    assert.equal(spec.softMask, placement === 'lower');
    assert.ok(spec.layers.every(layer => layer.start < layer.end));
  }
  assert.deepEqual(artworkCoverPosition('bottom'), { positionX: 0.5, positionY: 1 });
});

test('native cache key changes with artwork, profile and geometry, not only title', () => {
  const input = { width: 272, height: 258, quality: 'episode', platform: 'ios', imageEnd: 0.593 };
  const spec = nativeArtworkSpec(input);
  const key = nativeArtworkCacheKey('https://example.test/art.jpg', spec);
  assert.match(key, /^[a-z0-9-]+$/);
  assert.equal(nativeArtworkCacheKey('https://example.test/art.jpg', structuredClone(spec)), key);
  assert.notEqual(nativeArtworkCacheKey('https://example.test/other.jpg', spec), key);
  assert.notEqual(nativeArtworkCacheKey('https://example.test/art.jpg', nativeArtworkSpec({ ...input, imageEnd: 0.50 })), key);
});

test('both native modules are linked through the existing inline Expo configuration', () => {
  const ios = readFileSync(new URL('../native/artwork/NavigatorArtwork.swift', import.meta.url), 'utf8');
  const android = readFileSync(new URL('../native/artwork/NavigatorArtworkModule.kt', import.meta.url), 'utf8');
  const config = readFileSync(new URL('../app.config.js', import.meta.url), 'utf8');
  const component = readFileSync(new URL('../components/effects/progressive-artwork.tsx', import.meta.url), 'utf8');
  assert.match(config, /'native\/artwork'/);
  for (const source of [ios, android]) {
    assert.match(source, /Name\("NavigatorArtwork"\)/);
    assert.match(source, /AsyncFunction\("render"\)/);
    assert.match(source, /cacheHit/);
  }
  assert.match(component, /renderNativeArtwork\(uri, spec/);
  assert.match(component, /onNativeMetrics\?\.\(query.data\);[\s\S]*?onCompositeReady\?\.\(\)/);
  assert.match(component, /if \(explicitNative\) props.onCompositeError/);
});
