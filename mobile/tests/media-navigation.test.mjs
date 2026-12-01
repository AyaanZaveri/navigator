import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const source = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8');

test('media cards use the native zoom source on iOS 18+ and omit it under Reduce Motion', () => {
  const zoom = source('components/media/media-zoom-source.tsx');
  assert.match(zoom, /const reduceMotion = useReducedMotion\(\)/);
  assert.match(zoom, /Platform\.OS === 'ios' && Number\.parseInt\(String\(Platform\.Version\), 10\) >= 18/);
  assert.match(zoom, /return supportsZoom && !reduceMotion/);
  assert.match(zoom, /if \(!enabled\) return children;/);
  assert.match(zoom, /<Link\.AppleZoom>\s*<View collapsable=\{false\} style=\{StyleSheet\.flatten\(\[styles.source, \{ borderRadius: radius \}\]\)\}>\s*\{children\}\s*<\/View>\s*<\/Link\.AppleZoom>/);
  assert.match(zoom, /source: \{ overflow: 'visible' \}/);
  for (const card of ['components/media/media-card.tsx', 'components/home/continue-watching.tsx']) {
    const sourceCard = source(card);
    assert.match(sourceCard, /<Link[^>]*push asChild>/);
    assert.match(sourceCard, /<MediaZoomSource enabled=\{zoomEnabled\} radius=\{styles\.(?:card|poster)\.borderRadius\}>\s*<View collapsable=\{false\}/);
    assert.match(sourceCard, /useCardPressMotion\([^\n]+, !zoomEnabled\)/);
    assert.match(sourceCard, /<Animated.View style=\{zoomEnabled \? undefined : motion.style\}>/);
    assert.doesNotMatch(sourceCard, /router\.push\(/);
  }
});

test('artwork masks stay inside stable zoom hosts and full-width Home rails allow overflow on iOS', () => {
  const resumeCard = source('components/home/continue-watching.tsx');
  const mediaCard = source('components/media/media-card.tsx');
  const rail = source('components/media/horizontal-rail.tsx');
  const motion = source('lib/use-card-press-motion.ts');
  assert.match(resumeCard, /<MediaZoomSource enabled=\{zoomEnabled\} radius=\{styles.card.borderRadius\}>\s*<View collapsable=\{false\} style=\{StyleSheet\.flatten\(\[styles\.card, \{ minHeight: backdropHeight \}\]\)\}/);
  assert.match(resumeCard, /card: \{ borderRadius: 12, overflow: 'hidden'/);
  assert.match(mediaCard, /poster: \{ aspectRatio: 2 \/ 3, borderRadius: 10, overflow: 'hidden'/);
  assert.match(rail, /Platform.OS === 'ios' && \(kind === 'resume' \|\| kind === 'catalog'\) && styles.zoomRail/);
  assert.match(rail, /zoomRail: \{ overflow: 'visible' \}/);
  assert.match(motion, /RELEASE_SPRING = \{ duration: 300, dampingRatio: 1,/);
});

test('card callbacks prepare cached title data without also pushing a route', () => {
  const home = source('app/(tabs)/index.tsx');
  const search = source('app/(tabs)/search.tsx');
  const prepareTitle = home.slice(home.indexOf('const prepareTitle = useCallback('), home.indexOf('const open = useCallback('));
  const prepareResume = home.slice(home.indexOf('const openResume = useCallback('), home.indexOf('const resumeRail ='));
  const prepareSearch = search.slice(search.indexOf('const open = useCallback('), search.indexOf('const renderItem ='));
  for (const callback of [prepareTitle, prepareResume, prepareSearch]) {
    assert.match(callback, /rememberTitleSummary\(/);
    assert.doesNotMatch(callback, /router\.(push|navigate)\(/);
  }
  assert.match(home, /<MediaSection[^>]*onOpen=\{prepareTitle\}/);
  assert.match(home, /<ContinueWatching[^>]*onOpen=\{openResume\}/);
  assert.match(search, /<MediaCard[^>]*onOpen=\{open\}/);
  const resumeCard = source('components/home/continue-watching.tsx');
  assert.match(resumeCard, /pathname: '\/series\/\[id\]\/\[season\]\/\[episode\]'[^\n]*resume: String\(item\.position\)/);
});
