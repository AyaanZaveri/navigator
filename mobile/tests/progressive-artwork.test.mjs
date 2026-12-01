import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { inflateSync } from 'node:zlib';
import { test } from 'node:test';
import { encode } from 'jpeg-js';
import { artworkBlurLayers, croppedArtworkMask, createArtworkLoadTracker, createArtworkRevealSequence, episodeArtworkFade, episodePendingScrim, episodeBlurMask, episodeScrimOpacity, lightArtworkAlpha, lightArtworkFade, reduceEpisodeArtworkMaterial, selectEpisodeArtworkMaterial } from '../lib/progressive-artwork.ts';
import { decodeEpisodeGlass, decodeEpisodeGlassInIdle, episodeGlassGeometry, episodeGlassPosition, extendEpisodePixels, renderEpisodeGlass } from '../lib/episode-glass.ts';
import { artworkOpacity } from '../lib/hero-carousel.ts';
import { artworkBrightness, artworkStatusBarStyle } from '../lib/artwork-status-bar.ts';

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

test('both composite engines distinguish cold base artwork from late native cache hits', () => {
  const artwork = readFileSync(new URL('../components/effects/progressive-artwork.tsx', import.meta.url), 'utf8');
  assert.equal((artwork.match(/reveal: revealMode = 'new'/g) ?? []).length, 2);
  assert.match(artwork, /onBaseDisplayed\?\.\(cacheHit.current\)/);
  assert.match(artwork, /onBaseDisplayed\?\.\(baseCacheHit.current\)/);
  assert.match(artwork, /if \(cacheHit.current\) onBaseCacheHit\?\.\(\)/);
  assert.match(artwork, /if \(baseCacheHit.current\) onBaseCacheHit\?\.\(\)/);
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

test('episode material accepts late glass while retaining an already displayed result', () => {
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
  for (const state of [awaiting, loading]) {
    const fallback = reduceEpisodeArtworkMaterial(state, { type: 'unavailable' });
    assert.equal(fallback.status, 'fallback');
    const recovered = reduceEpisodeArtworkMaterial(fallback, sample);
    assert.equal(recovered.status, 'loading', 'a slow successful composite must replace the temporary fallback');
    assert.equal(reduceEpisodeArtworkMaterial(recovered, { type: 'displayed', uri: 'diffusion' }).status, 'ready');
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


test('episode artwork uses a precomposed glass plane and a contrast-safe native fallback', () => {
  for (const start of [0.24, 0.44, 0.58]) {
    const ios = artworkBlurLayers('episode', 'ios', start);
    assert.deepEqual(ios, artworkBlurLayers('episode', 'android', start));
    assert.equal(ios.length, 0);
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
});


test('episode masks and glass veil enter smoothly without an early fog shelf', () => {
  const mask = episodeBlurMask(0.42, 0.59);
  assert.equal(mask.colors[2], 'rgba(0,0,0,0.104)');
  assert.equal(mask.colors[3], 'rgba(0,0,0,0.500)');
  assert.ok(mask.locations.every((location, index) => index === 0 || location > mask.locations[index - 1]));
  const fade = episodeArtworkFade(0.48, Array.from({ length: 16 }, () => [0.3, 0.3, 0.3]), 0.59);
  assert.ok(fade.locations[1] >= 0.42);
  assert.match(fade.colors.at(-1), /^rgba\(60,60,63,0\.620\)$/);
});

test('episode cards use the continuous glass composite, not a sampled-color extension', () => {
  const artwork = readFileSync(new URL('../components/effects/progressive-artwork.tsx', import.meta.url), 'utf8');
  assert.match(artwork, /!episodeGlass &&/);
  assert.match(artwork, /createArtworkRevealSequence\(layers.length \+ 1\)/);
  assert.match(artwork, /<ArtworkMask start=\{episodeGlassPosition\(0.40, imageEnd\)\} end=\{episodeGlassPosition\(0.44, imageEnd\)\} soft>/);
  assert.match(artwork, /source=\{\{ uri: selected.uri \}\}/);
  assert.doesNotMatch(artwork, /episodeDiffusionUri|episodeArtworkDiffusionMask/);
  assert.match(artwork, /episodeImageEnd \?\? ''/);
});

test('the real final image row is extended intact before any blur is applied', () => {
  const source = { width: 16, height: 9, data: Uint8Array.from({ length: 16 * 9 * 3 }, (_, i) => i % 251) };
  const extended = extendEpisodePixels(source, 16, 17, 9);
  assert.deepEqual(extended.subarray(0, source.data.length), source.data);
  for (let y = 9; y < 17; y++) assert.deepEqual(extended.subarray(y * 48, (y + 1) * 48), source.data.subarray(8 * 48));
});

test('glass positions track the real 16:9 seam at phone, tablet and large-text heights', () => {
  const reference = (393 * 9 / 16) / 368;
  for (const [frameHeight, cardHeight] of [[153, 259], [122, 242], [153, 414]]) {
    const seam = episodeGlassGeometry(frameHeight, cardHeight);
    assert.equal(episodeGlassPosition(reference, seam), seam);
    assert.equal(episodeGlassPosition(1, seam), 1);
    assert.ok(episodeGlassPosition(0.44, seam) < seam);
    assert.ok(episodeGlassPosition(0.79, seam) > seam);
  }
});

function handFixture() {
  const width = 226, height = 127;
  const data = new Uint8Array(width * height * 3);
  for (let y = 0; y < height; y++) for (let x = 0; x < width; x++) {
    const hand = y >= 110 && x > 22 && x < 60;
    const color = hand ? [203, 145, 120] : x < 100 ? [18, 30, 48] : [180, 185, 190];
    data.set(color, (y * width + x) * 3);
  }
  return { width, height, data };
}

test('the calibrated blur retains scene detail and the hand near the lower still edge', () => {
  const source = handFixture();
  const glass = renderEpisodeGlass(source, 0.60);
  const pixel = (x, y) => [...glass.data.subarray((y * glass.width + x) * 4, (y * glass.width + x) * 4 + 3)];
  assert.deepEqual(pixel(20, 20), [18, 30, 48], 'upper image stays untouched');
  const hand = pixel(40, 115), besideHand = pixel(80, 115);
  assert.ok(hand[0] > besideHand[0] + 40, 'the hand shape remains distinct behind the first copy line');
  assert.ok(pixel(40, 123)[0] > pixel(80, 123)[0] + 40, 'the real lower still pixels remain visible at the seam');
  assert.ok(pixel(40, 180)[0] > pixel(80, 180)[0], 'the lower glass derives from the same extended artwork');
});

test('glass is a bounded lossless PNG cache entry and idle rendering produces the same result', async () => {
  const source = handFixture();
  const rgba = new Uint8Array(source.width * source.height * 4);
  for (let i = 0; i < source.width * source.height; i++) rgba.set([...source.data.subarray(i * 3, i * 3 + 3), 255], i * 4);
  const jpeg = encode({ width: source.width, height: source.height, data: rgba }, 90).data;
  const expected = decodeEpisodeGlass(jpeg, 0.60);
  assert.match(expected.glassUri, /^data:image\/png;base64,/);
  assert.ok(expected.glassUri.length < 200_000);
  assert.deepEqual(await decodeEpisodeGlassInIdle(jpeg, 0.60), expected);
  const controller = new AbortController();
  controller.abort();
  assert.equal(await decodeEpisodeGlassInIdle(jpeg, 0.60, controller.signal), null);
  assert.equal(decodeEpisodeGlass(new Uint8Array([0, 1, 2, 3]), 0.60), null);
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

test('episode glass encoding works without Node Buffer in the React Native JS runtime', () => {
  const source = handFixture();
  const rgba = new Uint8Array(source.width * source.height * 4);
  for (let i = 0; i < source.width * source.height; i++) rgba.set([...source.data.subarray(i * 3, i * 3 + 3), 255], i * 4);
  const jpeg = new Uint8Array(encode({ width: source.width, height: source.height, data: rgba }, 90).data);
  const buffer = globalThis.Buffer;
  let result;
  try {
    globalThis.Buffer = undefined;
    result = decodeEpisodeGlass(jpeg, 0.60);
  } finally { globalThis.Buffer = buffer; }
  assert.match(result?.glassUri, /^data:image\/png;base64,/);
  const png = Buffer.from(result.glassUri.split(',')[1], 'base64');
  assert.deepEqual([...png.subarray(0, 8)], [137, 80, 78, 71, 13, 10, 26, 10]);
  const width = png.readUInt32BE(16), height = png.readUInt32BE(20);
  assert.equal(width, 226);
  assert.equal(height, Math.round(Math.round(width * 9 / 16) / 0.60));
  let idat;
  for (let offset = 8; offset < png.length;) {
    const length = png.readUInt32BE(offset);
    if (png.toString('ascii', offset + 4, offset + 8) === 'IDAT') idat = png.subarray(offset + 8, offset + 8 + length);
    offset += length + 12;
  }
  const raw = inflateSync(idat);
  assert.equal(raw.length, (width * 3 + 1) * height);
  // PNG Sub filtering uses the preceding pixel on the same row.
  const row = 115 * (width * 3 + 1);
  assert.equal(raw[row], 1);
  let red = 0;
  for (let x = 0; x <= 40; x++) red = (red + raw[row + 1 + x * 3]) & 255;
  assert.ok(red > 90, 'the encoded hand pixels survive the native-compatible roundtrip');
});

test('Continue Watching retains its composed backdrop across tab focus changes', () => {
  const card = readFileSync(new URL('../components/home/continue-watching.tsx', import.meta.url), 'utf8');
  const artwork = readFileSync(new URL('../components/effects/progressive-artwork.tsx', import.meta.url), 'utf8');
  assert.match(card, /<ProgressiveArtwork[^>]+retainOnBlur[^>]+revealImmediately/);
  assert.match(card, /<TitleWordmark[^>]+artworkShadow/);
  assert.match(card, /episodeBlurPlacement="lower"/);
  assert.match(artwork, /if \(props.retainOnBlur \|\| props.quality === 'carousel'\) return renderArtworkEngine\(props, true\)/);
  assert.match(artwork, /function FocusAwareArtwork[\s\S]*?renderArtworkEngine\(props, useIsFocused\(\)\)/);
  assert.doesNotMatch(artwork.split('export function ProgressiveArtwork')[1], /useIsFocused\(/);
  assert.match(artwork, /const blurMounted = artworkActive \|\| props.quality === 'carousel'/);
  assert.match(artwork, /props=\{props\} focused=\{artworkActive\}/);
});


test('native Android artwork crops the transparent portion of its static soft mask', () => {
  const artwork = readFileSync(new URL('../components/effects/progressive-artwork.tsx', import.meta.url), 'utf8');
  assert.match(artwork, /cropTransparentTop=\{Platform.OS === 'android' && overlay.start > 0\}/);
  assert.match(artwork, /soft \? episodeBlurMask\(0, frame.rampEnd\)/);
});

test('immediately revealed Android resume art uses a clipped precomposed lower plane without live masking', () => {
  const artwork = readFileSync(new URL('../components/effects/progressive-artwork.tsx', import.meta.url), 'utf8');
  assert.match(artwork, /const lowerFrame = nativeArtworkLowerFrame\(spec, quality, Platform.OS, episodeBlurPlacement\)/);
  const lowerPlane = artwork.slice(artwork.indexOf('{query.data && (lowerFrame'), artwork.indexOf(': <Animated.View style={[StyleSheet.absoluteFill, overlayStyle]}><ArtworkMask'));
  assert.match(lowerPlane, /overflow: 'hidden'/);
  assert.match(lowerPlane, /lowerFrame.imageTop/);
  assert.match(lowerPlane, /lowerFrame.imageHeight/);
  assert.doesNotMatch(lowerPlane, /ArtworkMask|MaskedView/);
  assert.match(artwork, /const groupOpacity = useSharedValue\(revealImmediately \? 1 : 0\)/);
  assert.match(artwork, /transition=\{revealResumeBase && !reducedMotion \? 180 : 0\}/);
  assert.match(artwork, /const overlayOpacity = useSharedValue\(revealImmediately && !resumePlane \? 1 : 0\)/);
  assert.match(artwork, /const instantResumeBlur = resumeBlurSeen && Date.now\(\) - baseDisplayedAt.current <= 34/);
  assert.match(artwork, /const instant = resumePlane \? instantResumeBlur\s+: standardEpisode \? revealImmediately \|\| \(cached && Date.now\(\) - baseDisplayedAt.current <= 34\)/);
  assert.match(artwork, /overlayOpacity.set\(instant \? 1 : withTiming\(1,/);
});


test('a late detail backdrop fades even on a cache hit without snapping mid-reveal', () => {
  const artwork = readFileSync(new URL('../components/effects/progressive-artwork.tsx', import.meta.url), 'utf8');
  assert.equal((artwork.match(/const fadeArrival = useRef\(revealArrival\).current/g) ?? []).length, 2);
  assert.match(artwork, /baseCompositeReady.current && !fadeArrival/);
  assert.match(artwork, /!onReady && !fadeArrival\) groupOpacity.set\(1\)/);
  assert.match(artwork, /groupOpacity.set\(revealImmediately \|\| benchmark \|\| \(cached && !fadeArrival\) \? 1 : withTiming/);
});

test('pending glass feathers into the dark card surface at the real image edge', () => {
  for (const seam of [0.35, 0.60, 0.85]) {
    const { colors, locations } = episodePendingScrim(seam);
    assert.equal(colors.length, locations.length);
    assert.equal(colors[0], 'transparent');
    assert.equal(colors.at(-2), '#171717');
    assert.equal(colors.at(-1), '#171717');
    assert.equal(locations.at(-2), seam);
    assert.equal(locations.at(-1), 1);
    assert.ok(locations.every((location, index) => index === 0 || location > locations[index - 1]));
  }
});
