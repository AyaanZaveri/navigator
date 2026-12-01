import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { streamTabletColumns, streamTabletSynopsisLines } from '../lib/stream-tablet-layout.ts';

test('iPad split uses the safe width and maintains usable stream and title columns', () => {
  for (const width of [720, 744, 768, 834, 1024, 1194, 1366, 1600]) {
    const columns = streamTabletColumns(width);
    assert.ok(columns);
    const { leftWidth, rightWidth, gap, inset } = columns;
    assert.ok(leftWidth >= 236 && leftWidth <= 400);
    assert.ok(rightWidth >= 380 && rightWidth <= 760);
    assert.ok(gap >= 24 && inset >= 32);
    assert.equal(leftWidth + gap + rightWidth + 2 * inset, width);
  }
});

test('narrow iPad windows and large text use the single-column layout', () => {
  for (const width of [320, 390, 507, 639, 719]) assert.equal(streamTabletColumns(width), null);
  assert.equal(streamTabletColumns(834, 1.2), null);
  assert.ok(streamTabletColumns(1024, 1.2));
  assert.equal(streamTabletColumns(1366, 2), null);
});

test('wide iPads have more space between the title and results without shrinking capped columns', () => {
  assert.equal(streamTabletColumns(768).gap, 24);
  assert.equal(streamTabletColumns(834).gap, 40);
  assert.equal(streamTabletColumns(1024).gap, 56);
  assert.deepEqual(streamTabletColumns(1366), { leftWidth: 400, rightWidth: 760, gap: 64, inset: 71 });
  for (const width of [833, 834, 999, 1000, 1199, 1200]) {
    const { leftWidth, rightWidth, inset } = streamTabletColumns(width);
    assert.ok(leftWidth >= 236 && rightWidth >= 380 && inset >= 32);
  }
});

test('the iPad identity remains independent of the virtualized results and filters', () => {
  const screen = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  assert.match(screen, /const isPad = Platform.OS === 'ios' && Platform.isPad/);
  assert.match(screen, /isPad && height - toolbarHeight - bottom >= 280 \* Math.max\(1, fontScale\) \? streamTabletColumns\(safeWidth, fontScale\)/);
  assert.match(screen, /<View testID="stream-tablet-identity"/);
  assert.match(screen, /tabletIdentity: \{ flexShrink: 0, minHeight: 0, justifyContent: 'center'/);
  assert.match(screen, /identity.titleLogo \?\? identity.movieLogo/);
  assert.match(screen, /<TitleMetadataBadges \{\.\.\.identity.metadata\} centered/);
  assert.match(screen, /numberOfLines=\{synopsisLines\} accessibilityLabel=\{identity.description\}/);
  assert.match(screen, /enabled: !tabletColumns/);
  assert.match(screen, /\{!tabletColumns && <View style=\{\[body, \{ minHeight: artworkHeight/);
  const identity = screen.indexOf('testID="stream-tablet-identity"');
  const results = screen.indexOf("'stream-tablet-results'");
  assert.ok(identity < results);
  assert.doesNotMatch(screen.slice(identity, results), /<ScrollView|contentContainerStyle=/);
  assert.ok(results < screen.indexOf('{filterPane ? <ScrollView'));
  assert.ok(results < screen.indexOf('<AnimatedStreamList sections='));
});


test('tablet episode badges sit below the episode title, while movies retain the logo-to-badge gap', () => {
  const screen = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  const title = screen.indexOf('testID="stream-selector-title" style={styles.tabletTitle}');
  const badges = screen.indexOf('<TitleMetadataBadges {...identity.metadata} centered');
  const episode = screen.indexOf('style={styles.tabletEpisode}');
  assert.ok(title >= 0 && title < episode && episode < badges);
  assert.match(screen, /tabletTitleGroup: \{ alignItems: 'center', width: '100%', gap: detailIdentityGap\(true\) \}/);
  assert.match(screen, /tabletDetailsGroup: \{ alignItems: 'center', width: '100%', gap: 8 \}/);
  assert.match(screen, /!movie && \(episodeLabel \|\| identity\.episodeTitle\) && <View style=\{styles\.tabletEpisode\}/);
  assert.match(screen, /text-\[36px\] leading-\[42px\][^>]*>\{identity.episodeTitle\}/);
});

test('the fixed identity column fits the synopsis in the available height', () => {
  assert.equal(streamTabletSynopsisLines(500, 200, 1, true, false), 6);
  assert.equal(streamTabletSynopsisLines(500, 200, 1, false, false), 12);
  assert.equal(streamTabletSynopsisLines(500, 200, 1, false, true), 10);
  assert.equal(streamTabletSynopsisLines(400, 300, 1.5, false, false), 2);
  assert.equal(streamTabletSynopsisLines(250, 280, 1, false, false), 0);
});
