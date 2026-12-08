import assert from 'node:assert/strict';
import { test } from 'node:test';
import { HERO_EDGE_MOMENTUM_STIFFNESS, HERO_EDGE_RELEASE_STIFFNESS, heroEdgeContentTranslation, heroEdgeDragStretch, heroEdgeMomentumStretch, heroEdgeReleaseVelocity, heroEdgeZoomScale, heroLayout, heroMetadataParts, homeEdgeDragStretch, homeEdgeMomentumStretch, homeEdgePanShouldYield } from '../lib/hero-presentation.ts';

test('hero metadata is one concise discovery summary, not a detail fact list', () => {
  assert.deepEqual(heroMetadataParts({ id: 'tt1', type: 'movie', name: 'Film', genres: ['Action', 'Drama', 'Adventure'], contentRating: 'PG-13', year: 2025, runtime: '156 min', imdbRating: '7.6' }), ['Movie', 'Action', 'Drama', 'PG-13']);
  assert.deepEqual(heroMetadataParts({ id: 'tt2', type: 'series', name: 'Series', genres: ['Drama', 'Drama', 'Sci-Fi'] }), ['TV show', 'Drama', 'Sci-Fi']);
  assert.deepEqual(heroMetadataParts({ id: 'tt3', type: 'movie', name: 'Film', genres: [' ', 'Comedy'], contentRating: ' ' }), ['Movie', 'Comedy']);
  assert.deepEqual(heroMetadataParts({ id: 'tt4', type: 'series', name: 'Series' }), ['TV show']);
});

test('compact phones and narrow tablet split views keep the centered hero', () => {
  const phone = heroLayout(402, 874, 0, 0);
  assert.equal(phone.roomy, false);
  assert.equal(phone.leadingPadding, 16);
  assert.equal(phone.trailingPadding, 16);
  assert.equal(heroLayout(744, 1133, 0, 0).roomy, false);
  assert.equal(heroLayout(800, 800, 32, 24).roomy, false);
});

test('a phone in landscape uses the wide hero, like the catalog rails', () => {
  // A Pro iPhone in landscape: 874 pt wide with 62 pt side insets.
  assert.equal(heroLayout(874, 402, 62, 62).roomy, true);
  assert.equal(heroLayout(874, 402, 0, 0).roomy, true);
  // A narrower landscape window stays centered.
  assert.equal(heroLayout(812, 375, 50, 50).roomy, false);
});

test('roomy tablet hero reserves a leading copy column and a wide artwork area', () => {
  const portrait = heroLayout(834, 1194, 0, 0);
  assert.equal(portrait.roomy, true);
  assert.equal(portrait.leadingPadding, 32);
  assert.equal(portrait.copyWidth, 417);
  const landscape = heroLayout(1194, 834, 10, 10);
  assert.equal(landscape.roomy, true);
  assert.equal(landscape.leadingPadding, 42);
  assert.equal(landscape.trailingPadding, 42);
  assert.equal(landscape.copyWidth, 460);
  assert.ok(landscape.copyWidth < 1194 / 2);
});

test('wide Home artwork fills more of the iPad screen without hiding the catalog', () => {
  const portrait = heroLayout(1032, 1376, 0, 0);
  const landscape = heroLayout(1376, 1032, 0, 0);
  assert.ok(portrait.height >= 650 && portrait.height <= 1376 * 0.52);
  assert.ok(landscape.height >= 680 && landscape.height <= 1032 * 0.70);
  const shortWindow = heroLayout(1024, 500, 0, 0);
  assert.ok(shortWindow.height <= 500 * 0.72);
  // Keep the established centered phone composition exactly as before.
  assert.equal(heroLayout(402, 874, 0, 0).height, 402 * 1.34);
});

test('hero keeps the View and visible carousel gaps balanced, and grows the logo on tablets', () => {
  const phone = heroLayout(360, 780, 0, 0);
  const tablet = heroLayout(1024, 768, 0, 0);
  // The carousel's visible pill starts 6 points below its touch area.
  for (const layout of [phone, tablet]) {
    assert.equal(layout.actionGap, layout.controlsGap + 6);
    assert.ok(layout.wordmarkWidth <= layout.copyWidth);
    assert.ok(layout.bottomGap >= 16);
  }
  assert.ok(tablet.wordmarkHeight > phone.wordmarkHeight);
  assert.ok(tablet.identityGap > phone.identityGap);
});

test('the artwork remains unzoomed while scrolling normally and stretches only at the top edge', () => {
  for (const height of [288, 480, 704]) {
    for (const y of [0, 80, 600]) {
      assert.equal(heroEdgeZoomScale(y, 0, height, false), 1);
      assert.equal(heroEdgeZoomScale(y, 0, height, true), 1);
    }
    assert.equal(heroEdgeZoomScale(-40, 0, height, false), 1 + 40 / height);
    assert.equal(heroEdgeZoomScale(0, 40, height, true), 1 + 40 / height);
    // Start the gesture in the catalog, not on the hero.
    assert.equal(heroEdgeDragStretch(500, 600, 100, height), 0);
    assert.equal(heroEdgeDragStretch(600, 600, 0, height), 0);
    const excess = heroEdgeDragStretch(680, 600, 0, height);
    assert.ok(excess > 0 && excess < 80);
    assert.equal(excess, heroEdgeDragStretch(80, 0, 0, height));
    assert.ok(Math.abs(heroEdgeDragStretch(0, 0, 0, height, excess) - excess) < 1e-9);
  }
});

test('a fast scroll from the catalog hitting the origin triggers a restrained momentum bounce', () => {
  const height = 480;
  assert.equal(heroEdgeMomentumStretch(90, 20, 3, height), 0);
  assert.equal(heroEdgeMomentumStretch(20, 0, 0.15, height), 0);
  assert.equal(heroEdgeMomentumStretch(0, 0, 3, height), 0);
  const peak = heroEdgeMomentumStretch(20, 0, 2.5, height);
  assert.equal(peak, 45);
  assert.ok(heroEdgeZoomScale(0, peak, height, true) > 1);
  assert.ok(heroEdgeMomentumStretch(20, 0, 100, height) <= height * 0.105);
  assert.equal(heroEdgeZoomScale(60, peak, height, true), 1);
});

test('the entire page moves down and the bottom-anchored backdrop exactly fills the gap on both platforms', () => {
  const height = 480;
  for (const [nativeOffset, stretch, android] of [[0, 48, true], [-48, 0, false], [20, 48, true]]) {
    const translation = heroEdgeContentTranslation(stretch, android);
    const visiblePageOffset = translation - nativeOffset;
    const zoom = heroEdgeZoomScale(nativeOffset, stretch, height, android);
    // Title, metadata, CTA and catalog share the same downward displacement.
    assert.ok(visiblePageOffset > 0);
    // Scaling about the bottom moves the top upward to exactly the viewport edge,
    // and leaves the bottom aligned with the shifted page.
    assert.ok(Math.abs(visiblePageOffset - (zoom - 1) * height) < 1e-8);
    assert.ok(Math.abs(zoom * height - (height + visiblePageOffset)) < 1e-8);
  }
  assert.equal(heroEdgeContentTranslation(0, true), 0);
  assert.equal(heroEdgeContentTranslation(48, false), 0, 'Native iOS bounce must not be translated twice');
});

test('rubber-banding has gradual resistance and carries bounded release velocity into a softer spring', () => {
  const height = 480;
  const first = heroEdgeDragStretch(100, 0, 0, height);
  const second = heroEdgeDragStretch(200, 0, 0, height);
  const third = heroEdgeDragStretch(300, 0, 0, height);
  assert.ok(first > 35 && first < 60);
  assert.ok(second > 60 && second - first < first);
  assert.ok(third > second && third - second < second - first);
  assert.ok(heroEdgeDragStretch(100000, 0, 0, height) < 160);
  assert.equal(heroEdgeReleaseVelocity(0, first), 0);
  assert.ok(Math.abs(heroEdgeReleaseVelocity(1000, first) - 280) < 1e-9);
  assert.equal(heroEdgeReleaseVelocity(10000, first), 500);
  assert.equal(heroEdgeReleaseVelocity(-10000, first), -Math.sqrt(HERO_EDGE_RELEASE_STIFFNESS) * first);
  assert.ok(HERO_EDGE_MOMENTUM_STIFFNESS < HERO_EDGE_RELEASE_STIFFNESS);
});

test('bottom-edge dragging has a short resistant travel and shifts the page without zooming the hero', () => {
  const height = 480;
  const max = 1500;
  const top = homeEdgeDragStretch(120, 0, 0, max, height, 0);
  const bottom = homeEdgeDragStretch(-120, max, max, max, height, 0);
  assert.ok(top > 0);
  assert.ok(bottom < 0 && -bottom < top / 2);
  const longer = homeEdgeDragStretch(-240, max, max, max, height, 0);
  assert.ok(longer < bottom && bottom - longer < -bottom);
  assert.ok(homeEdgeDragStretch(-100000, max, max, max, height, 0) > -40);
  assert.equal(heroEdgeContentTranslation(bottom, true), bottom);
  assert.equal(heroEdgeZoomScale(max, bottom, height, true), 1);
  assert.equal(homeEdgeDragStretch(-120, 1300, 1420, max, height, 0), 0);
  assert.equal(homeEdgeDragStretch(-320, 1300, max, max, height, 0), bottom);
  assert.ok(Math.abs(homeEdgeDragStretch(0, max, max, max, height, bottom) - bottom) < 1e-9);
  assert.equal(heroEdgeReleaseVelocity(-1000, bottom), 0);
  assert.equal(heroEdgeReleaseVelocity(-10000, bottom), 0);
  assert.equal(heroEdgeReleaseVelocity(10000, bottom), Math.sqrt(HERO_EDGE_RELEASE_STIFFNESS) * Math.abs(bottom));
});

test('a fast fling stretches only the top, never launches a bottom bounce', () => {
  const height = 480;
  const max = 1500;
  assert.equal(homeEdgeMomentumStretch(1470, 1490, 2, height), 0);
  assert.equal(homeEdgeMomentumStretch(1470, max, 0.15, height), 0);
  assert.equal(homeEdgeMomentumStretch(1470, max, 2.5, height), 0);
  assert.equal(homeEdgeMomentumStretch(1470, max, 100, height), 0);
  assert.equal(homeEdgeMomentumStretch(30, 0, -2.5, height), 45);
  assert.equal(homeEdgeMomentumStretch(max, max, 2.5, height), 0);
});


test('ordinary Android vertical scrolls do not activate the elastic edge handler', () => {
  assert.equal(homeEdgePanShouldYield(400, 1000, 0, 0), true);
  assert.equal(homeEdgePanShouldYield(0, 1000, -10, 0), true);
  assert.equal(homeEdgePanShouldYield(1000, 1000, 10, 0), true);
  assert.equal(homeEdgePanShouldYield(0, 1000, 10, 0), false);
  assert.equal(homeEdgePanShouldYield(1000, 1000, -10, 0), false);
  assert.equal(homeEdgePanShouldYield(400, 1000, 10, 8), false);
  assert.equal(homeEdgePanShouldYield(0, 0, -10, 0), false);
});
