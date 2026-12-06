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
    assert.match(sourceCard, /<CardLink href=\{\w+\} actions=\{actions\} onPreviewCommit=\{\(\) => \{ zoomLayer\.activate\(\); onOpen\(item\); \}\}/);
    assert.match(sourceCard, /<MediaZoomSource enabled=\{zoomEnabled\} radius=\{styles\.(?:card|poster)\.borderRadius\}>\s*\{(?:poster|face)\([^)]*false\)\}/);
    assert.match(sourceCard, /const (?:poster|face) = \([^)]*\) => <View collapsable=\{false\}/);
    assert.match(sourceCard, /useCardPressMotion\([^\n]+, !zoomEnabled, hasMenu \? \{ scale: 0\.9\d+, duration: CARD_MENU_HOLD \} : undefined\)/);
    assert.match(sourceCard, /<View ref=\{card\} collapsable=\{false\} onLayout=\{previewLayout.onLayout\}><Animated.View style=\{zoomEnabled \? undefined : motion.style\}>/);
    // A tap commits the native zoom Link. Only an explicit menu action pushes a route.
    assert.doesNotMatch(sourceCard.match(/onPress=\{[^\n]*/)[0], /router\.push\(/);
  }
});

test('artwork masks stay inside stable zoom hosts and full-width Home rails allow overflow on iOS', () => {
  const resumeCard = source('components/home/continue-watching.tsx');
  const mediaCard = source('components/media/media-card.tsx');
  const rail = source('components/media/horizontal-rail.tsx');
  const motion = source('lib/use-card-press-motion.ts');
  assert.match(resumeCard, /<MediaZoomSource enabled=\{zoomEnabled\} radius=\{styles.card.borderRadius\}>\s*\{face\(layers, false\)\}/);
  assert.match(resumeCard, /const face = \([^)]*\) => <View collapsable=\{false\} style=\{StyleSheet\.flatten\(\[styles\.card, \{ minHeight: backdropHeight \}\]\)\}/);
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
  assert.match(resumeCard, /pathname: '\/series\/\[id\]'[^\n]*resume: String\(item\.position\)/);
});

test('native zoom aligns to the stable detail viewport, not the scrolling hero', () => {
  const route = source('components/details/media-detail-route.tsx');
  assert.match(route, /<Link\.AppleZoomTarget><View collapsable=\{false\} testID="title-detail-arrival"/);
  assert.match(route, /<\/View><\/Link\.AppleZoomTarget>/);
  const detail = source('components/details/media-detail-screen.tsx');
  assert.doesNotMatch(detail, /<Link\.AppleZoomTarget>/);
});

test('the active zoom card, real list cell and every Home ancestor outrank the hero', () => {
  const layer = source('components/media/media-zoom-layer.tsx');
  const home = source('app/(tabs)/index.tsx');
  const hero = source('components/home/home-hero.tsx');
  const rail = source('components/media/horizontal-rail.tsx');
  const search = source('app/(tabs)/search.tsx');
  const heroZ = Number(hero.match(/zIndex: Platform\.OS === 'ios' \? \(zoomLayer.raised \? \d+ : (\d+)/)?.[1]);
  const zoomZ = Number(layer.match(/raised: \{ zIndex: (\d+) \}/)?.[1]);
  assert.ok(zoomZ > heroZ);
  assert.match(layer, /active\?\.cell === id/);
  // Raise only on a committed press so scroll gestures never reorder native views.
  assert.match(layer, /const activate = useCallback\(\(\) => \{ if \(enabled\) select\(\{ sections, cell, card \}\); \}/);
  assert.doesNotMatch(layer, /prepare|releasePress/);
  assert.match(layer, /active\?\.sections.includes\(id\)/);
  assert.match(layer, /\.\.\.ancestors, id/);
  assert.match(layer, /style=\{\[style, raised && styles.raised\]\}/);
  assert.match(home, /<MediaZoomSection[^>]*><ContinueWatching/);
  assert.match(home, /<MediaZoomSection className="pb-2"[\s\S]*?<MediaSection/);
  assert.match(source('components/media/media-section.tsx'), /<MediaZoomSection className="gap-3"/);
  assert.match(rail, /CellRendererComponent=\{Platform.OS === 'ios'.*MediaZoomCell/);
  assert.match(search, /CellRendererComponent=\{Platform.OS === 'ios' \? MediaZoomCell/);
  for (const file of ['components/media/media-card.tsx', 'components/home/continue-watching.tsx']) {
    const card = source(file);
    // A press-in raise reorders native ancestors on iOS and stops a rail fling.
    assert.match(card, /useCardMenuPress\(\{ anchor: card, scale: motion\.scale, onPressIn: motion\.onPressIn, onPressOut: motion\.onPressOut,/);
    assert.match(card, /\{\.\.\.menuPress\}/);
    assert.doesNotMatch(card, /zoomLayer\.(?:prepare|releasePress)/);
    assert.match(card, /onPress=\{\(\) => \{ zoomLayer.activate\(\);/);
    // iOS menu cards rely on the cell raise; see cardTriggerZIndex.
    assert.match(card, /zIndex: cardTriggerZIndex\(zoomLayer\.raised, Platform\.OS, actions\.length\)/);
  }
});

test('featured title View links share the native interactive zoom with catalog and resume cards', () => {
  const hero = source('components/home/home-hero.tsx');
  const home = source('app/(tabs)/index.tsx');
  assert.match(hero, /const zoomEnabled = useMediaZoomEnabled\(\)/);
  assert.match(hero, /function HeroZoomTrigger[\s\S]*?return <Link\.AppleZoom>\{children\(onPress\)\}<\/Link\.AppleZoom>/);
  assert.match(hero, /const renderHero = \(onPress[^\n]*\) => \(\s*<View collapsable=\{false\} testID="home-hero"/);
  assert.match(hero, /if \(!zoomEnabled\) return renderHero\(\(\) => \{ offerTitleArtworkHandoff\(mediaKey\(entry\), activeArtwork\); onOpen\(entry\); \}\)/);
  assert.match(hero, /return <Link href=\{\{ pathname: entry.type === 'movie' \? '\/movie\/\[id\]' : '\/series\/\[id\]', params: \{ id: entry.id \} \}\} push asChild/);
  assert.match(hero, /onPress=\{\(\) => \{ offerTitleArtworkHandoff\(mediaKey\(entry\), activeArtwork\); zoomLayer.activate\(\); onPrepare\(entry\); \}\}/);
  assert.match(hero, /<HeroZoomTrigger>\{renderHero\}<\/HeroZoomTrigger>/);
  assert.match(hero, /<GlassButton testID="hero-primary"[\s\S]*?onPress=\{onPress\}/);
  assert.match(home, /<HomeHero[^>]*onPrepare=\{prepareTitle\}/);
});
