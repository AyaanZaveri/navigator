import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const source = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8');

test('media cards use the native zoom source on iOS 18+ and omit it under Reduce Motion', () => {
  const zoom = source('components/media/media-zoom-source.tsx');
  assert.match(zoom, /const reduceMotion = useReducedMotion\(\)/);
  assert.match(zoom, /Platform\.OS === 'ios' && Number\.parseInt\(String\(Platform\.Version\), 10\) >= 18/);
  assert.match(zoom, /if \(!supportsZoom \|\| reduceMotion\)\s*\{\s*return children;/);
  assert.match(zoom, /<Link\.AppleZoom>\{children\}<\/Link\.AppleZoom>/);
  for (const card of ['components/media/media-card.tsx', 'components/home/continue-watching.tsx']) {
    const sourceCard = source(card);
    assert.match(sourceCard, /<Link[^>]*push asChild>/);
    assert.match(sourceCard, /<MediaZoomSource>\s*<View collapsable=\{false\}/);
    assert.doesNotMatch(sourceCard, /router\.push\(/);
  }
});

test('Continue Watching passes a flat style object to the native zoom source', () => {
  const resumeCard = source('components/home/continue-watching.tsx');
  assert.match(resumeCard, /<MediaZoomSource>\s*<View collapsable=\{false\} style=\{StyleSheet\.flatten\(\[styles\.card, \{ minHeight: backdropHeight \}\]\)\}/);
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
