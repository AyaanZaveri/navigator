import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { ratingLabel } from '../lib/home-catalog.ts';
import { creditLabelWidth, detailArtworkHeight, detailArtworkOverlap, detailCompactWordmarkLayout, detailIdentityGap, detailWordmarkSize, estimateWordmarkBounds, estimateWordmarkPadding, fitWordmarkInSlot, mergeTitleDetails, wordmarkOpticalAspect, wordmarkOutlineOpacity } from '../lib/detail-presentation.ts';

test('detail metadata preserves real summary fields omitted by the provider, but prefers fresher detail values', () => {
  const summary = { id: 'tt1', name: 'Title', type: 'movie', year: 2025, imdbRating: '7.5', released: '2025-06-27' };
  const detail = { id: 'tt1', name: 'Title', type: 'movie', imdbRating: '7.8', year: undefined, released: undefined, runtime: '110 min' };
  assert.deepEqual(mergeTitleDetails(summary, detail), { ...summary, imdbRating: '7.8', runtime: '110 min' });
  assert.equal(mergeTitleDetails(summary, { ...detail, id: 'tt2' }).id, 'tt2');
  assert.equal(mergeTitleDetails(undefined, detail), detail);
  assert.equal(mergeTitleDetails(summary), summary);
  assert.equal(mergeTitleDetails(summary, { ...detail, imdbRating: 'N/A' }).imdbRating, '7.5');
  assert.equal(ratingLabel(mergeTitleDetails(summary, { ...detail, imdbRating: '' })), '7.5');
  assert.equal(ratingLabel({ id: 'tt1', type: 'movie', name: 'Unknown score' }), undefined);
});

test('wordmarks fit the phone and tablet width, keep a bounded height, and never stretch the artwork', () => {
  const narrow = detailWordmarkSize(288, false, 6);
  assert.ok(narrow.width < 288);
  assert.ok(Math.abs(narrow.height - narrow.width / 6) < 1e-9);
  assert.equal(detailWordmarkSize(380, false, 800 / 310).height, 100);
  assert.equal(detailWordmarkSize(1000, true, 1).height, 120);
  assert.equal(detailWordmarkSize(1000, true, Infinity).width, 440);
  assert.equal(detailWordmarkSize(1000, true, 0.5).width, 60);
  const wide = detailWordmarkSize(450, false, 6);
  assert.equal(wide.width, 400);
  assert.equal(detailWordmarkSize(1000, true, 6).width, 480);
  assert.equal(detailIdentityGap(false), 26);
  assert.equal(detailIdentityGap(true), 30);
});

test('compact detail wordmarks are centered with symmetric clearance for Back', () => {
  const compact = detailCompactWordmarkLayout(320, 16, false);
  assert.deepEqual(compact, { inset: 76, width: 168, height: 36 });
  assert.equal(2 * compact.inset + compact.width, 320);
  assert.deepEqual(detailCompactWordmarkLayout(390, 16, false), { inset: 76, width: 200, height: 36 });
  assert.deepEqual(detailCompactWordmarkLayout(1000, 32, true), { inset: 92, width: 240, height: 36 });
  assert.deepEqual(detailCompactWordmarkLayout(390, 16, false, 6), { inset: 76, width: 238, height: 38 });
  assert.deepEqual(detailCompactWordmarkLayout(1000, 32, true, 6), { inset: 92, width: 360, height: 38 });
  const padded = { left: 0.08, top: 0.25, width: 0.84, height: 0.5 };
  assert.deepEqual(detailCompactWordmarkLayout(390, 16, false, 2.5, padded), { inset: 76, width: 238, height: 38 });
});

test('movie and series artwork grows on tall phones without crowding shorter screens', () => {
  assert.equal(detailArtworkHeight(449, 1000, false, false), 480);
  assert.ok(Math.abs(detailArtworkHeight(390, 844, false, false) - 452.4) < 1e-9);
  assert.equal(detailArtworkHeight(360, 640, false, false), 345.6);
  assert.equal(detailArtworkHeight(320, 568, false, false), 307.2);
  assert.equal(detailArtworkHeight(449, 1000, false, true), 400);
  assert.equal(detailArtworkHeight(700, 400, false, false), 400);
  assert.equal(detailArtworkHeight(1024, 768, true, false), 768 * 0.55);
});

test('the spacious tablet backdrop fades farther below the logo without changing content layout', () => {
  assert.equal(detailArtworkOverlap(true, 1024), 48);
  assert.equal(detailArtworkOverlap(true, 768), 48);
  assert.equal(detailArtworkOverlap(true, 400), 0);
  assert.equal(detailArtworkOverlap(false, 844), 0);
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  assert.match(detail, /const artworkHeight = artHeight \+ artworkOverlap - 4/);
  assert.match(detail, /minHeight: heroArt \? artHeight : top \+ 112/);
  assert.match(detail, /bottom: 4 - artworkOverlap, overflow: 'hidden'/);
  assert.match(detail, /bottom: -artworkOverlap, height: 5, backgroundColor: theme.background/);
});

test('alpha-profile measurements compensate padded wide logos on both axes', () => {
  // Alpha-only ThumbHash fixtures generated from actual 100px samples of the
  // Guarding Stars, F1, and Pluribus assets. Color coefficients do not matter.
  const guardingHash = 'AACAAoAViIiIiIiIiIiIiFdosKljiIc=';
  const f1Hash = 'AACAAoAliIiIiIiIiIiIiBdIb3RWOIc=';
  const pluribusHash = 'AACAAoAjiIiIiIiIiIiIiHeIiIiAeJc=';
  const guarding = estimateWordmarkPadding(guardingHash);
  const f1 = estimateWordmarkPadding(f1Hash);
  const pluribus = estimateWordmarkPadding(pluribusHash);
  assert.equal(guarding.bottom, 0);
  assert.equal(f1.bottom, 0);
  assert.ok(pluribus.bottom > 0.18 && pluribus.bottom < 0.28);
  const denseBounds = estimateWordmarkBounds(f1Hash);
  assert.ok(denseBounds.left > 0 && denseBounds.width < 1);
  const sparseBounds = estimateWordmarkBounds(pluribusHash);
  assert.ok(sparseBounds.top > 0 && sparseBounds.height < 1);
  const aspect = 800 / 310;
  const dense = detailWordmarkSize(380, false, aspect, denseBounds);
  const sparse = detailWordmarkSize(380, false, aspect, sparseBounds);
  assert.ok(wordmarkOpticalAspect(aspect, sparseBounds) > 3);
  assert.ok(sparse.width > dense.width);
  assert.ok(sparse.width >= 380 * 0.9 && sparse.width <= 380 * 0.92 + 1e-9);
  assert.ok(sparse.height <= 120);
  const frame = fitWordmarkInSlot(sparse.width, sparse.height, aspect, sparseBounds, { x: 0.5, y: 1 }, 380 * 0.96);
  assert.ok(Math.abs(frame.width / frame.height - aspect) < 1e-9);
  // Actual Pluribus lower margin is 84/310. The original source image can
  // extend outside its visible slot, preserving the optical gap below the ink.
  const opticalGap = detailIdentityGap(false) + sparse.height - (frame.top + (1 - 84 / 310) * frame.height);
  assert.ok(opticalGap >= 24 && opticalGap < 36);
});

test('low-frequency alpha bounds conservatively estimate horizontal and vertical padding', () => {
  // Synthetic 100x100 alpha rectangles. These fixtures encode a thin centered
  // mark in a padded canvas, a tall mark with wide side margins, and an offset mark.
  const thin = estimateWordmarkBounds('AACAA4A0iIiIiIiIiIiIiFhoiIiAebg=');
  const tall = estimateWordmarkBounds('AACAA4BYiIiIiIiIiIiIiAhoiIiHiHg=');
  const offset = estimateWordmarkBounds('AACAA4AmiIiIiIiIiIiIiARYb4WSWog=');
  assert.ok(thin.top > 0.2 && thin.height > 0.36 && thin.height < 0.55);
  assert.ok(wordmarkOpticalAspect(800 / 310, thin) > 4.5);
  assert.ok(tall.left > 0.1 && tall.width < 0.8 && tall.height === 1);
  assert.ok(wordmarkOpticalAspect(1, tall) < 0.8);
  assert.ok(offset.left > (1 - offset.left - offset.width));
  for (const bounds of [thin, tall, offset]) {
    assert.ok(bounds.left >= 0 && bounds.top >= 0);
    assert.ok(bounds.left + bounds.width <= 1 + 1e-9);
    assert.ok(bounds.top + bounds.height <= 1 + 1e-9);
  }
});

test('optical fit keeps original source pixels and aligns the visible region in the slot', () => {
  const bounds = { left: 0.2, top: 0.25, width: 0.7, height: 0.5 };
  const aspect = 3;
  for (const alignment of [{ x: 0.5, y: 0.5 }, { x: 0, y: 1 }, { x: 1, y: 0 }]) {
    const frame = fitWordmarkInSlot(240, 40, aspect, bounds, alignment);
    const width = frame.width * bounds.width;
    const height = frame.height * bounds.height;
    const left = frame.left + frame.width * bounds.left;
    const top = frame.top + frame.height * bounds.top;
    assert.ok(Math.abs(frame.width / frame.height - aspect) < 1e-9);
    assert.ok(width <= 240 + 1e-9 && height <= 40 + 1e-9);
    const preferred = (240 - width) * alignment.x - frame.width * bounds.left;
    assert.ok(Math.abs(left - (Math.max(0, Math.min(240 - frame.width, preferred)) + frame.width * bounds.left)) < 1e-9);
    assert.ok(frame.left >= -1e-9 && frame.left + frame.width <= 240 + 1e-9);
    assert.ok(Math.abs(top - (40 - height) * alignment.y) < 1e-9);
  }
  const fit = fitWordmarkInSlot(180, 40, 6, { left: 0.1, top: 0.1, width: 0.8, height: 0.8 });
  assert.ok(fit.left >= 0 && fit.width <= 180);
});

test('light-mode wordmark outline follows brightness without recoloring the art', () => {
  // ThumbHashes from a synthetic 16x8 transparent mark in each color.
  const white = 'PwiCA4A1OF+IiGQAAAAAAChXiIeAi4g=';
  const silver = 'MwiCA4A1iF97eHUAAAAAAChXiIeAi4g=';
  const gold = 'pnyCA4A1eHl4d4+If3xgOChXiIeAi4g=';
  const dark = 'CAiCA4A1WWl3eHAAAAAAAChXiIeAi4g=';
  const red = 'EQqDA4A1mHt/iHr/aPyPxihXiIeAi4g=';
  const opaque = 'PwgCBIBoaw6IiIh2iHcAAAAAAA==';
  const transparent = 'AAiCA4AAAAAAAAAAAAAAAAAAAAAAAAA=';
  assert.equal(wordmarkOutlineOpacity(white, true), 0.95);
  assert.ok(wordmarkOutlineOpacity(silver, true) > wordmarkOutlineOpacity(gold, true));
  assert.ok(wordmarkOutlineOpacity(gold, true) > 0);
  for (const hash of [dark, red, opaque, transparent, undefined, '!invalid', white.slice(0, 8)]) {
    assert.equal(wordmarkOutlineOpacity(hash, true), 0);
  }
  for (const hash of [white, silver, gold, dark, red, opaque]) {
    assert.equal(wordmarkOutlineOpacity(hash, false), 0);
  }
});

test('missing or malformed alpha samples and bounds use the original canvas', () => {
  const full = { left: 0, top: 0, width: 1, height: 1 };
  for (const hash of [undefined, '', '!invalid', 'AACAAoAj', 'AAAAAAA=', 'A'.repeat(65), 'PwgCBIBoaw6IiIh2iHcAAAAAAA==']) {
    assert.deepEqual(estimateWordmarkPadding(hash), { top: 0, bottom: 0 });
    assert.deepEqual(estimateWordmarkBounds(hash), full);
  }
  for (const bounds of [{ ...full, width: 0 }, { ...full, width: Infinity }, { ...full, left: 0.8 }, { ...full, top: -0.1 }, { ...full, width: 1e-300 }]) {
    assert.equal(wordmarkOpticalAspect(6, bounds), 6);
    assert.deepEqual(fitWordmarkInSlot(180, 30, 6, bounds), { left: 0, top: 0, width: 180, height: 30 });
  }
  for (const aspect of [undefined, 0, -1, NaN, Infinity]) assert.equal(wordmarkOpticalAspect(aspect, full), undefined);
});

test('credit rows share a compact label width that scales with text size', () => {
  assert.equal(creditLabelWidth(false, 1), 48);
  assert.equal(creditLabelWidth(true, 1), 56);
  assert.equal(creditLabelWidth(false, 2), 96);
});

test('native IMDb badge uses the exact vector shape and colors as the web artwork', () => {
  const badge = readFileSync(new URL('../components/details/media-rating-badge.tsx', import.meta.url), 'utf8');
  const wordmark = readFileSync(new URL('../components/ui/imdb-wordmark.tsx', import.meta.url), 'utf8');
  for (const theme of ['black', 'gold']) {
    const asset = readFileSync(new URL(`../../public/logo/imdb-${theme}.svg`, import.meta.url), 'utf8');
    const vector = asset.match(/id="IMDb_Logo" class="st1" d="([^"]+)"/)?.[1];
    const color = asset.match(/\.st1\s*\{\s*fill:\s*(#[\da-f]+);/)?.[1];
    assert.ok(vector && wordmark.includes(vector));
    assert.ok(color && badge.includes(color));
  }
});


test('a falsely detected transparent margin cannot push logo artwork outside the real horizontal allowance', () => {
  const estimated = { left: 0.04, top: 0.2, width: 0.68, height: 0.6 };
  // Simulate small right-hand lettering or a decorative arrow that a low-frequency
  // alpha profile missed. The complete image, including that edge, must fit.
  for (const width of [288, 358, 415, 760]) {
    for (const aspect of [0.6, 1, 2.5, 3.5, 7]) {
      const slot = detailWordmarkSize(width, width >= 720, aspect, estimated);
      const allowance = width * 0.96;
      for (const x of [0, 0.5, 1]) {
        const frame = fitWordmarkInSlot(slot.width, slot.height, aspect, estimated, { x, y: 1 }, allowance);
        const minLeft = (slot.width - allowance) * x;
        assert.ok(frame.left >= minLeft - 1e-8);
        assert.ok(frame.left + frame.width <= minLeft + allowance + 1e-8);
        assert.ok(Math.abs(frame.width / frame.height - aspect) < 1e-8);
        assert.ok(frame.width * estimated.width <= slot.width + 1e-8);
      }
    }
  }
});


test('wide iPad detail titles align beside Back while compact windows retain the centered logo', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  assert.match(detail, /const isPad = Platform.OS === 'ios' && Platform.isPad/);
  assert.match(detail, /const leadingCompact = isPad && roomy/);
  assert.match(detail, /alignItems: leadingCompact \? 'flex-start' : 'center'/);
  assert.match(detail, /alignment=\{\{ x: leadingCompact \? I18nManager.isRTL \? 1 : 0 : 0.5, y: 0.5 \}\}/);
  assert.match(detail, /textAlign: leadingCompact \? I18nManager.isRTL \? 'right' : 'left' : 'center'/);
});


test('wide iPad leading compact logos use smaller bounds without changing centered headers', () => {
  assert.deepEqual(detailCompactWordmarkLayout(1000, 32, true, 2, undefined, true), { inset: 92, width: 200, height: 28 });
  assert.deepEqual(detailCompactWordmarkLayout(1000, 32, true, 6, undefined, true), { inset: 92, width: 280, height: 30 });
  assert.deepEqual(detailCompactWordmarkLayout(390, 16, false, 6), { inset: 76, width: 238, height: 38 });
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  assert.match(detail, /detailCompactWordmarkLayout\(availableWidth, gutter, roomy, logo && logo.image.width \/ logo.image.height, titleLogoBounds\(logo\), leadingCompact\)/);
});

test('detail keeps the old backdrop mounted while the requested replacement loads', async () => {
  const { detailArtworkLayers } = await import('../lib/detail-presentation.ts');
  assert.deepEqual(detailArtworkLayers(undefined, 'initial'), ['initial']);
  assert.deepEqual(detailArtworkLayers('initial', 'replacement'), ['initial', 'replacement']);
  assert.deepEqual(detailArtworkLayers('initial', undefined), ['initial']);
  assert.deepEqual(detailArtworkLayers('replacement', 'replacement'), ['replacement']);
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  assert.match(detail, /detailArtworkLayers\(displayedArt, art\)/);
  assert.match(detail, /transparentWhileLoading/);
  assert.match(detail, /onDisplayed=\{\(\) => \{ if \(uri === art\) setDisplayedArtwork\(\{ identity: artworkIdentity, uri \}\); \}\}/);
  assert.match(detail, /showFallback && !logoVisible && titleFallback/);
});
