import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { inflateSync } from 'node:zlib';
import { encode } from 'jpeg-js';
import { artworkBlurLayers, croppedArtworkMask, createArtworkLoadTracker, createArtworkRevealSequence, episodeArtworkDiffusionMask, episodeArtworkFade, episodeBlurMask, episodeScrimOpacity, lightArtworkAlpha, lightArtworkFade, reduceEpisodeArtworkMaterial, selectEpisodeArtworkMaterial, EPISODE_MATERIAL_WAIT_MS } from '../lib/progressive-artwork.ts';
import { diffuseEpisodeArtwork, episodeDiffusionDataUri, episodeMaterialColor, sampleEpisodeJpeg } from '../lib/episode-artwork-diffusion.ts';
import { artworkOpacity } from '../lib/hero-carousel.ts';
import { artworkBrightness, artworkStatusBarStyle, episodeArtworkSample } from '../lib/artwork-status-bar.ts';

test('light artwork has a subtle upper wash and stronger wordmark contrast without a top band', () => {
  for (const carousel of [false, true]) {
    const { colors, locations } = lightArtworkFade(carousel);
    assert.equal(colors.length, locations.length);
    assert.equal(colors[0], 'rgba(255,255,255,0.12)');
    assert.equal(colors[1], colors[0]);
    assert.ok(locations[1] >= 0.30);
    assert.equal(colors.at(-2), '#ffffff');
    assert.equal(colors.at(-1), '#ffffff');
    assert.equal(locations.at(-2), 0.98);
    assert.equal(locations.at(-1), 1);
    assert.ok(locations.every((location, index) => index === 0 || location > locations[index - 1]));
    assert.equal(lightArtworkAlpha(0.1, carousel), 0.12);
    assert.ok(lightArtworkAlpha(carousel ? 0.59 : 0.67, carousel) >= 0.62);
    assert.equal(lightArtworkAlpha(1, carousel), 1);
  }
});

test('native icon contrast follows bright and dark artwork and returns to dark on light content', () => {
  const alphabet = '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#$%*+,-.:;=?@[]^_{|}~';
  const encode = (value, length) => Array.from({ length }, (_, index) => alphabet[Math.floor(value / 83 ** (length - index - 1)) % 83]).join('');
  const solid = rgb => artworkBrightness(encode(18, 1) + '0' + encode(rgb, 4) + encode(3429, 2).repeat(2));
  const dark = solid(0);
  const bright = solid(0xffffff);
  assert.equal(dark.length, 16);
  assert.equal(artworkBrightness('bad'), null);
  for (const carousel of [false, true]) {
    assert.equal(artworkStatusBarStyle(dark, 0, 32, 500, carousel), 'light');
    assert.equal(artworkStatusBarStyle(bright, 0, 32, 500, carousel), 'dark');
    assert.equal(artworkStatusBarStyle(dark, 500, 32, 500, carousel), 'dark');
    assert.equal(artworkStatusBarStyle(null, 0, 32, 500, carousel), 'dark');
  }
});

test('carousel keeps a compact, progressive mask stack on both platforms', () => {
  const ios = artworkBlurLayers('carousel', 'ios');
  const android = artworkBlurLayers('carousel', 'android');
  assert.equal(ios, android);
  assert.equal(ios.length, 2);
  assert.ok(ios[0].radius < ios[1].radius);
  assert.ok(ios[0].start < ios[1].start);
  assert.ok(ios[0].end < ios[1].end);
  assert.equal(artworkBlurLayers('full', 'ios').length, 3);
  assert.equal(artworkBlurLayers('full', 'android').length, 2);
  assert.equal(android, artworkBlurLayers('full', 'android'));
});

test('Android carousel masks cover only the visible lower artwork, with unchanged image alignment and fade', () => {
  const layers = artworkBlurLayers('carousel', 'android');
  let area = 0;
  for (const { start, end } of layers) {
    const geometry = croppedArtworkMask(start, end);
    const height = 1 - geometry.top;
    area += height;
    assert.equal(geometry.top, start);
    assert.ok(Math.abs(geometry.top + geometry.imageTop * height) < 1e-9);
    assert.ok(Math.abs(geometry.imageHeight * height - 1) < 1e-9);
    assert.ok(Math.abs(geometry.top + geometry.rampEnd * height - end) < 1e-9);
    for (let i = 0; i <= 100; i++) {
      const y = i / 100;
      const original = Math.max(0, Math.min(1, (y - start) / (end - start)));
      const cropped = y < geometry.top ? 0 : Math.min(1, (y - geometry.top) / height / geometry.rampEnd);
      assert.ok(Math.abs(original - cropped) < 1e-9);
    }
  }
  assert.ok(area / layers.length < 0.45, 'reduce mask bitmap area by more than 55%');
  const artwork = readFileSync(new URL('../components/effects/progressive-artwork.tsx', import.meta.url), 'utf8');
  assert.match(artwork, /cropTransparentTop=\{quality === 'carousel' && Platform.OS === 'android'\}/);
});

test('the sharp backdrop alone cannot reveal the composed artwork', () => {
  const markReady = createArtworkLoadTracker(3);
  assert.equal(markReady(0), false);
  assert.equal(markReady(0), false);
  assert.equal(markReady(2), false);
  assert.equal(markReady(3), false);
  assert.equal(markReady(1), true);
  assert.equal(markReady(1), false);
  assert.equal(markReady(2), false);
});

test('episode artwork reveals once only after both the base and material settle', () => {
  // Simulate the three native base displays, with the independently loaded
  // diffusion image arriving before, between, or after those displays.
  for (let materialAt = 0; materialAt <= 3; materialAt++) {
    const reveal = createArtworkRevealSequence(3, true);
    for (let i = 0; i <= 3; i++) {
      if (i === materialAt) {
        assert.equal(reveal.materialSettled(), i === 3);
        assert.equal(reveal.materialSettled(), false);
      }
      if (i < 3) {
        assert.equal(reveal.settle(i), i === 2 && materialAt < 3);
        assert.equal(reveal.settle(i), false);
      }
    }
  }
  // Missing/failed material must not block the initial artwork.
  const fallback = createArtworkRevealSequence(3, true);
  assert.equal(fallback.settle(2), false);
  assert.equal(fallback.settle(0), false);
  assert.equal(fallback.settle(1), false);
  assert.equal(fallback.baseReady, true);
  assert.equal(fallback.materialSettled(), true);
  assert.equal(fallback.materialSettled(), false);
  const backdrop = createArtworkRevealSequence(2);
  assert.equal(backdrop.settle(0), false);
  assert.equal(backdrop.settle(1), true);
});

test('episode material waits for native display and locks its selected result for the mounted source', () => {
  const brightness = [[0.2, 0.3, 0.4]];
  const sample = { type: 'sample', pending: false, uri: 'diffusion', brightness };
  const awaiting = selectEpisodeArtworkMaterial({ pending: true });
  assert.equal(awaiting.status, 'pending');
  const loading = reduceEpisodeArtworkMaterial(awaiting, sample);
  assert.deepEqual(loading, { status: 'loading', uri: 'diffusion', brightness });
  assert.equal(reduceEpisodeArtworkMaterial(loading, { type: 'displayed', uri: 'old-source' }), loading);
  const ready = reduceEpisodeArtworkMaterial(loading, { type: 'displayed', uri: 'diffusion' });
  assert.equal(ready.status, 'ready');
  assert.equal(reduceEpisodeArtworkMaterial(ready, { type: 'unavailable' }), ready);
  assert.equal(reduceEpisodeArtworkMaterial(ready, { ...sample, uri: 'replacement' }), ready);
  assert.ok(EPISODE_MATERIAL_WAIT_MS > 0 && EPISODE_MATERIAL_WAIT_MS <= 3000);
  for (const state of [awaiting, loading]) {
    const fallback = reduceEpisodeArtworkMaterial(state, { type: 'unavailable' });
    assert.equal(fallback.status, 'fallback');
    assert.equal(reduceEpisodeArtworkMaterial(fallback, sample), fallback);
    assert.equal(reduceEpisodeArtworkMaterial(fallback, { type: 'displayed', uri: 'diffusion' }), fallback);
  }
  assert.equal(reduceEpisodeArtworkMaterial(awaiting, { type: 'sample', pending: false }).status, 'fallback');
  assert.equal(selectEpisodeArtworkMaterial({ pending: false, uri: 'cached', brightness }).status, 'loading');
});

test('shared masks preserve the per-slide blend even during interrupted transitions', () => {
  const mix = (under, over, alpha) => under * (1 - alpha) + over * alpha;
  const slides = [[0.1, 0.35, 0.55], [0.75, 0.5, 0.25], [0.4, 0.65, 0.8]];
  for (const weights of [[1, 0, 0], [0.25, 0.25, 0.5], [0, 0.6, 0.4]]) {
    const blend = values => values.reduce((under, value, index) => mix(under, value, artworkOpacity(index, weights)), 0);
    for (const [weakMask, strongMask] of [[0, 0], [0.5, 0], [1, 0.7], [1, 1]]) {
      const compose = ([sharp, weak, strong]) => mix(mix(sharp, weak, weakMask), strong, strongMask);
      const perSlide = blend(slides.map(compose));
      const shared = compose([0, 1, 2].map(part => blend(slides.map(slide => slide[part]))));
      assert.ok(Math.abs(perSlide - shared) < 1e-9);
    }
  }
});


test('episode artwork keeps a clear upper image and a gentle blur ramp with frosted glass behind the copy', () => {
  for (const start of [0.24, 0.44, 0.58]) {
    const ios = artworkBlurLayers('episode', 'ios', start);
    assert.deepEqual(ios, artworkBlurLayers('episode', 'android', start));
    assert.equal(ios.length, 2);
    assert.ok(ios[0].radius < ios[1].radius);
    assert.ok(ios[0].start < start && ios[0].start < ios[1].start);
    assert.ok(ios[0].end < ios[1].end && ios[1].end < 1);
    const fade = episodeArtworkFade(start);
    assert.equal(fade.colors[0], 'transparent');
    assert.equal(fade.colors[1], 'transparent');
    assert.ok(fade.locations.every((location, index) => index === 0 || location > fade.locations[index - 1]));
    assert.notEqual(fade.colors.at(-1), '#000000');
    // Even pure-white artwork must meet 4.5:1 for the supporting text under
    // the fallback frosted dark glass veil.
    const [, r, g, b, alpha] = fade.colors.at(-1).match(/rgba\((\d+),(\d+),(\d+),([0-9.]+)\)/).map(Number);
    const luminance = channel => channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4;
    const bgLuminance = 0.2126 * luminance(1 - alpha + (r / 255) * alpha)
      + 0.7152 * luminance(1 - alpha + (g / 255) * alpha)
      + 0.0722 * luminance(1 - alpha + (b / 255) * alpha);
    const contrast = (luminance(222 / 255) + 0.05) / (bgLuminance + 0.05);
    assert.ok(contrast >= 4.5, `contrast ${contrast}`);
  }
});


test('episode cards use Apple charcoal frosted glass on ordinary stills and deepen on very bright stills', () => {
  const solid = value => Array.from({ length: 16 }, () => [value, value, value]);
  assert.equal(episodeScrimOpacity(solid(0.2)), 0.62);
  assert.equal(episodeScrimOpacity(solid(0.5)), 0.62);
  assert.ok(episodeScrimOpacity(solid(1)) > 0.71 && episodeScrimOpacity(solid(1)) <= 0.72);
  assert.equal(episodeScrimOpacity(null), 0.72);
  assert.equal(episodeScrimOpacity([...solid(1).slice(0, 5), ...solid(0.3).slice(5)]), 0.62);
  const [weak, strong] = artworkBlurLayers('episode', 'ios', 0.46, 0.57);
  assert.equal(strong.end, 0.57);
  assert.ok(weak.radius <= 6, 'keep the upper copy transition gentle');
  assert.ok(strong.radius > weak.radius && strong.radius <= 20);
  assert.ok(weak.end < strong.end);
});


test('episode masks and glass veil enter smoothly without an early fog shelf', () => {
  const mask = episodeBlurMask(0.42, 0.59);
  assert.equal(mask.colors[2], 'rgba(0,0,0,0.104)');
  assert.equal(mask.colors[3], 'rgba(0,0,0,0.500)');
  assert.ok(mask.locations.every((location, index) => index === 0 || location > mask.locations[index - 1]));
  const [weak, strong] = artworkBlurLayers('episode', 'ios', 0.48, 0.59);
  assert.ok(weak.start >= 0.40, 'do not blur the upper 40% of the still');
  assert.ok(strong.start > weak.start);
  const fade = episodeArtworkFade(0.48, Array.from({ length: 16 }, () => [0.3, 0.3, 0.3]), 0.59);
  assert.ok(fade.locations[1] >= 0.40);
  assert.match(fade.colors.at(-1), /^rgba\(60,60,63,0\.620\)$/);
});

test('the episode blur extends with an un-toned edge-clamped field beneath one unified glass veil', () => {
  for (const [frameHeight, cardHeight] of [[153, 259], [122, 242], [153, 414]]) {
    const end = frameHeight / cardHeight;
    const wash = episodeArtworkDiffusionMask(end);
    assert.equal(wash.start, end * 0.85);
    assert.equal(wash.end, end);
  }
  const artwork = readFileSync(new URL('../components/effects/progressive-artwork.tsx', import.meta.url), 'utf8');
  assert.equal((artwork.match(/style=\{episodeFrame\}/g) ?? []).length, 2);
  assert.match(artwork, /episodeArtworkDiffusionMask\(episodeImageEnd \?\? episodeContentStart \+ 0.18, episodeBlurPlacement\)/);
  assert.match(artwork, /<ArtworkMask start=\{wash.start\} end=\{wash.end\} soft>/);
  assert.match(artwork, /source=\{\{ uri: selected.uri \}\}/);
  assert.ok(artwork.indexOf('<ArtworkMask start={wash.start}') < artwork.indexOf('episodeArtworkFade(contentStart, selected?.brightness, imageEnd, placement)'), 'apply one unified frosted glass veil over both the blurred still and the edge-clamped extension');
  assert.doesNotMatch(artwork, /scaleY:|edgeExtension/);
  assert.match(artwork, /createArtworkRevealSequence\(layers.length \+ 1, !!wash\)/);
});

test('episode edge-clamp material preserves true source hues without desaturating or crushing darks', () => {
  const red = episodeMaterialColor([0.6, 0.05, 0.03]);
  assert.ok(red[0] > 0.75 && red[0] > red[1] * 2);
  const darkBlue = episodeMaterialColor([0.01, 0.06, 0.18]);
  assert.ok(darkBlue[2] > darkBlue[1] && darkBlue[1] > darkBlue[0]);
  for (const input of [[1, 1, 1], [0.9, 0.03, 0.01], [0.01, 0.12, 0.6], [0.9, 0.6, 0.02], [0.05, 0.05, 0.05]]) {
    const material = episodeMaterialColor(input);
    assert.ok(material.every(value => value >= 0 && value <= 1));
  }
});

function decodeDiffusion(uri) {
  const png = Buffer.from(uri.split(',')[1], 'base64');
  assert.deepEqual([...png.subarray(0, 8)], [137,80,78,71,13,10,26,10]);
  const width = png.readUInt32BE(16), height = png.readUInt32BE(20);
  const chunks = [];
  for (let offset = 8; offset < png.length;) {
    const length = png.readUInt32BE(offset);
    if (png.toString('ascii', offset + 4, offset + 8) === 'IDAT') chunks.push(png.subarray(offset + 8, offset + 8 + length));
    offset += 12 + length;
  }
  const raw = inflateSync(Buffer.concat(chunks));
  assert.equal(raw.length, height * (1 + width * 3));
  return { width, height, pixel: (x, y) => [...raw.subarray(y * (width * 3 + 1) + 1 + x * 3, y * (width * 3 + 1) + 4 + x * 3)] };
}

test('the diffusion image retains cool and warm colors on opposite sides and softens horizontally downward', () => {
  const grid = Array.from({ length: 16 }, (_, y) => Array.from({ length: 24 }, (_, x) =>
    y < 11 ? [1, 1, 1] : x < 12 ? [0.015, 0.055, 0.12] : [0.14, 0.06, 0.025]));
  const field = diffuseEpisodeArtwork(grid);
  const { width, height, pixel } = decodeDiffusion(episodeDiffusionDataUri(field));
  assert.equal(width, 32);
  assert.equal(height, 20);
  const left = pixel(0, height - 1), right = pixel(width - 1, height - 1);
  assert.ok(left[2] > left[0]);
  assert.ok(right[0] > right[2]);
  assert.ok([...left, ...right].every(value => value < 140), 'upper white scene must not contaminate the lower field');
  assert.notDeepEqual(pixel(14, 0), pixel(14, height - 1));
});

test('the cached high-resolution episode sample generates a valid local diffusion image', () => {
  const alphabet = '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#$%*+,-.:;=?@[]^_{|}~';
  const encode = (value, length) => Array.from({ length }, (_, index) => alphabet[Math.floor(value / 83 ** (length - index - 1)) % 83]).join('');
  const hash = encode(43, 1) + encode(40, 1) + encode(0x777777, 4) + encode(6 * 361 + 9 * 19 + 12, 2) + encode(3429, 2).repeat(38);
  const sample = episodeArtworkSample(hash);
  assert.equal(sample.brightness.length, 16);
  const { width, height, pixel } = decodeDiffusion(sample.diffusionUri);
  assert.ok(pixel(0, height - 1)[2] > pixel(0, height - 1)[0]);
  assert.ok(pixel(width - 1, height - 1)[0] > pixel(width - 1, height - 1)[2]);
  assert.equal(episodeArtworkSample('bad'), null);
});

test('actual lower JPEG pixels keep green in blue and brown regions instead of inventing magenta', () => {
  const width = 96, height = 54;
  const rgba = new Uint8Array(width * height * 4);
  for (let y = 0; y < height; y++) for (let x = 0; x < width; x++) {
    const color = y < height * 0.7 ? [220, 220, 220] : x < width * 0.65 ? [10, 28, 40] : [96, 78, 72];
    rgba.set([...color, 255], (y * width + x) * 4);
  }
  const jpeg = encode({ width, height, data: rgba }, 90).data;
  const sample = sampleEpisodeJpeg(jpeg);
  const field = decodeDiffusion(sample.diffusionUri);
  const left = field.pixel(2, field.height - 1), right = field.pixel(field.width - 3, field.height - 1);
  assert.ok(left[2] > left[1] && left[1] > left[0], `expected blue, got ${left}`);
  assert.ok(right[0] > right[1] && right[1] >= right[2], `expected warm brown, got ${right}`);
  assert.equal(sampleEpisodeJpeg(new Uint8Array([0, 1, 2, 3])), null);
});

test('glass veil samples the corresponding lower part of the actual still', () => {
  const rows = Array.from({ length: 16 }, (_, index) => index < 10 ? [1, 1, 1] : [0.25, 0.25, 0.25]);
  const fullHeight = episodeArtworkFade(0.46, rows, 0.98);
  const actual = episodeArtworkFade(0.46, rows, 0.57);
  assert.notEqual(fullHeight.colors.at(-1), actual.colors.at(-1));
  assert.match(actual.colors.at(-1), /^rgba\(60,60,63,0\.620\)$/);
});

test('Continue Watching uses full-bleed lower progressive glass blur without diffusion sampling', () => {
  for (const [contentStart, imageEnd] of [[0.75, 1], [0.75, 0.86], [0.55, 0.63]]) {
    const layers = artworkBlurLayers('episode', 'ios', contentStart, imageEnd, 'lower');
    assert.deepEqual(layers, artworkBlurLayers('episode', 'android', contentStart, imageEnd, 'lower'));
    assert.ok(layers[0].start >= imageEnd * 0.69);
    assert.ok(layers[1].start > layers[0].start);
    assert.equal(layers[1].end, imageEnd);
    const fade = episodeArtworkFade(contentStart, null, imageEnd, 'lower');
    assert.equal(fade.locations[1], imageEnd * 0.66);
    assert.ok(fade.locations.every((value, index) => index === 0 || value > fade.locations[index - 1]));
    assert.match(fade.colors.at(-1), /^rgba\(48,48,52,/);
  }
  const cw = readFileSync(new URL('../components/home/continue-watching.tsx', import.meta.url), 'utf8');
  assert.doesNotMatch(cw, /episodeArtworkSampleQueryOptions|episodeDiffusionUri/);
  assert.match(cw, /episodeBlurPlacement="lower"/);
});
