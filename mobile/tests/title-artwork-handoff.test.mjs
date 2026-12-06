import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { offerTitleArtworkHandoff, titleArtworkHandoff, TITLE_ARTWORK_HANDOFF_RETAIN } from '../lib/title-artwork-handoff.ts';

test('the hero hands only its latest, recent artwork to the matching title', () => {
  offerTitleArtworkHandoff('movie:tt1', 'https://example.com/hero.jpg', 1000);
  assert.equal(titleArtworkHandoff('movie:tt1', 1000), 'https://example.com/hero.jpg');
  // Reading does not consume, so a double-invoked state initializer agrees.
  assert.equal(titleArtworkHandoff('movie:tt1', 2000), 'https://example.com/hero.jpg');
  assert.equal(titleArtworkHandoff('series:tt1', 1000), undefined);
  assert.equal(titleArtworkHandoff('movie:tt1', 6001), undefined);
  offerTitleArtworkHandoff('movie:tt2', 'https://example.com/next.jpg', 1000);
  assert.equal(titleArtworkHandoff('movie:tt1', 1000), undefined);
  offerTitleArtworkHandoff('movie:tt2', undefined, 1000);
  assert.equal(titleArtworkHandoff('movie:tt2', 1000), undefined);
  // Outlast the full backdrop's 300ms reveal.
  assert.ok(TITLE_ARTWORK_HANDOFF_RETAIN > 300);
});

test('the hero offers its displayed artwork and the title page draws it from the first frame', () => {
  const hero = readFileSync(new URL('../components/home/home-hero.tsx', import.meta.url), 'utf8');
  assert.match(hero, /onPress=\{\(\) => \{ offerTitleArtworkHandoff\(mediaKey\(entry\), activeArtwork\); zoomLayer\.activate\(\); onPrepare\(entry\); \}\}/);
  assert.match(hero, /renderHero\(\(\) => \{ offerTitleArtworkHandoff\(mediaKey\(entry\), activeArtwork\); onOpen\(entry\); \}\)/);
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  assert.match(detail, /useState\(\(\) => titleArtworkHandoff\(`\$\{type\}:\$\{id\}`\)\)/);
  // Not gated by artworkReady, drawn beneath the full backdrop layers, no fade.
  assert.match(detail, /\{handoffArt && !handoffReleased && <Image source=\{handoffArt\}[^>]*transition=\{0\}[^>]*\/>\}\s*\{artworkReady && artworkLayers\.map/);
  assert.match(detail, /if \(!handoffArt \|\| !displayedArt \|\| handoffReleased\) return;/);
});
