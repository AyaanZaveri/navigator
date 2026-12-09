import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { createPrefetchScheduler } from '../lib/title-cache-core.ts';
import { episodeArtworkUrls, episodeCardLayout, episodeFocusIndex, episodeForSeason, episodeMetadataParts, mergeEpisodeFacts } from '../lib/episode-card.ts';

test('resume focuses the exact episode even with specials, missing numbers or late metadata', () => {
  const episodes = [{ id: 'a', season: 4, number: 2, name: 'First' }, { id: 'b', season: 4, number: 18, name: 'The Wow Factor' }];
  const selected = { season: 4, number: 18 };
  assert.equal(episodeFocusIndex([], selected), -1);
  assert.equal(episodeFocusIndex(episodes, selected), 1);
  assert.equal(episodeFocusIndex(episodes, { season: 5, number: 18 }), -1);
  assert.equal(episodeFocusIndex(episodes, { season: 4, number: 1 }), -1);
  assert.equal(episodeFocusIndex(episodes), -1);
  assert.deepEqual(episodeForSeason([], 4, selected), selected);
  assert.deepEqual(episodeForSeason(episodes, 4, selected), selected);
  assert.deepEqual(episodeForSeason(episodes, 4, { season: 3, number: 18 }), episodes[0]);
  assert.equal(episodeForSeason(episodes, 5, selected), undefined);
});

test('selected-season prefetch includes every trusted still, deduplicates and warms the shared fallback', () => {
  const fallback = 'https://images.metahub.space/background/medium/tt1/img';
  const episodes = Array.from({ length: 50 }, (_, index) => ({
    id: `tt1:1:${index + 1}`, season: 1, number: index + 1, name: 'Episode',
    thumbnail: `https://episodes.metahub.space/tt1/1/${index + 1}/w780.jpg`,
  }));
  const expected = [...episodes.map(episode => episode.thumbnail.replace('/w780.jpg', '/w1280.jpg')), fallback];
  assert.deepEqual(episodeArtworkUrls(episodes, fallback), expected);
  assert.deepEqual(episodeArtworkUrls([...episodes, episodes[0], { ...episodes[0], thumbnail: 'https://untrusted.example/img.jpg' }], fallback), expected);
  assert.deepEqual(episodeArtworkUrls([{ ...episodes[0], thumbnail: undefined }], fallback), [fallback]);
  assert.deepEqual(episodeArtworkUrls([], fallback), []);
  assert.deepEqual(episodeArtworkUrls([{ ...episodes[0], thumbnail: 'https://untrusted.example/img.jpg' }]), []);
});

test('season prefetch drains the complete queue without scrolling and limits in-flight work', async () => {
  const urls = Array.from({ length: 37 }, (_, index) => `https://episodes.metahub.space/tt1/1/${index + 1}/w780.jpg`);
  const started = [];
  let active = 0, peak = 0;
  let finish;
  const finished = new Promise(resolve => { finish = resolve; });
  const queue = createPrefetchScheduler(uri => uri, async uri => {
    started.push(uri);
    peak = Math.max(peak, ++active);
    await new Promise(resolve => setImmediate(resolve));
    active--;
    if (started.length === urls.length && active === 0) finish();
  }, 6);
  const cancel = queue(urls);
  await finished;
  cancel();
  assert.deepEqual(started, urls);
  assert.equal(peak, 6);
});

test('detail starts all-season artwork warming independently of virtualized episode cards', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  const prefetch = readFileSync(new URL('../lib/episode-artwork-prefetch.ts', import.meta.url), 'utf8');
  const card = readFileSync(new URL('../components/details/episode-card.tsx', import.meta.url), 'utf8');
  const artwork = readFileSync(new URL('../components/effects/progressive-artwork.tsx', import.meta.url), 'utf8');
  assert.match(detail, /useEpisodeArtworkPrefetch\(episodes, item\?\.background, glassActive && secondaryReady\)/);
  assert.match(prefetch, /episodeArtworkUrls\(episodes, fallback\)/);
  assert.match(prefetch, /warmArtworkSource\(uri\)/);
  assert.doesNotMatch(prefetch, /episodeArtworkSampleQueryOptions|decodeEpisodeGlass/);
  assert.match(card, /useQuery\(\{ \.\.\.episodeArtworkSampleQueryOptions\(source, imageEnd\), enabled: !!source && source === displayedSource && artworkActive && \(!nativeArtworkAvailable\(\) \|\| nativeFallbackSource === source\) \}\)/);
  assert.match(card, /episodeGlassUri=\{sample\?\.glassUri\}/);
  assert.match(card, /episodeMaterialPending=\{samplePending && artworkActive\}/);
  assert.match(artwork, /reveal.set\(onReady \|\| revealImmediately \|\| \(!fadeArrival && skipReveal.current\) \|\| renderEngine === 'current' \? 1 : withTiming\(1, timing\)\)/);
});

test('episode cards show a next-card preview and scale the copy area with system text size', () => {
  for (const width of [320, 390, 430, 720, 1024, 1333]) {
    const layout = episodeCardLayout(width, 1);
    const expanded = episodeCardLayout(width, 2);
    assert.ok(layout.width + 32 <= width);
    assert.ok(layout.width <= 272);
    assert.equal(layout.imageHeight, Math.round(layout.width * 9 / 16));
    assert.ok(layout.imageHeight > layout.artworkHeight);
    assert.ok(layout.artworkHeight > 0);
    assert.equal(expanded.width, layout.width);
    assert.equal(expanded.artworkHeight, layout.artworkHeight);
    assert.ok(expanded.copyHeight > layout.copyHeight);
    assert.equal(layout.titleLines, 1);
    assert.equal(expanded.titleLines, 2);
  }
});

test('large tablets fit more compact episode cards while preserving the still framing', () => {
  const layout = episodeCardLayout(1366, 1);
  assert.equal(layout.width, 272);
  assert.ok(layout.artworkHeight + layout.copyHeight <= 264);
  assert.ok((1366 - 64) / (layout.width + 12) > 4.5);
});

test('the episode rail opens playback without a selected or focused card', () => {
  const card = readFileSync(new URL('../components/details/episode-card.tsx', import.meta.url), 'utf8');
  const rail = readFileSync(new URL('../components/details/episode-rail.tsx', import.meta.url), 'utf8');
  assert.match(rail, /<EpisodeCard episode=\{episode\}/);
  assert.match(rail, /onPress=\{onPressEpisode\}/);
  assert.match(card, /<ProgressiveArtwork[^>]+quality="episode"/);
  assert.match(card, /episode\.description[^}]*&&/);
  assert.match(card, /EPISODE \{episode.number\}/);
  assert.match(card, /episodeImageHeight=\{layout.imageHeight\}/);
  assert.match(card, /episodeMetadataParts\(episode\)/);
  assert.match(card, /<MetadataLine parts=\{facts\}/);
  assert.match(card, /onPress\(episode\)/);
  // The permanent artwork outline is decorative, not a selection indicator.
  assert.doesNotMatch(card.replace(/^  outline:.*$/m, ''), /accessibilityState=|onFocus=|onBlur=|borderColor|shadowColor|elevation/);
});


test('episode facts distinguish sourced IMDb ratings from other episode scores and omit missing details', () => {
  const base = { id: 'tt1:1:1', season: 1, number: 1, name: 'Pilot' };
  assert.deepEqual(episodeMetadataParts(base), []);
  assert.deepEqual(episodeMetadataParts({ ...base, runtime: '45 min', rating: '7.7', ratingSource: 'Cinemeta' }),
    ['45 min', { text: '7.7', icon: 'star', accessibilityLabel: 'Cinemeta rating 7.7 out of 10' }]);
  const updated = mergeEpisodeFacts([{ ...base, imdbRating: '8.9', rating: '7.7' }], { 1: { runtime: '48 min', rating: '8.6' } });
  assert.deepEqual(episodeMetadataParts(updated[0]), ['48 min', { text: '8.9', icon: 'imdb', accessibilityLabel: 'IMDb 8.9 out of 10' }]);
  assert.deepEqual(episodeMetadataParts(mergeEpisodeFacts([base], { 1: { rating: '8.6' } })[0]),
    [{ text: '8.6', icon: 'star', accessibilityLabel: 'TMDB rating 8.6 out of 10' }]);
});


test('episode cards retain their rail geometry and add the shared held-scale lift', () => {
  const card = readFileSync(new URL('../components/details/episode-card.tsx', import.meta.url), 'utf8');
  const stream = readFileSync(new URL('../components/details/stream-card.tsx', import.meta.url), 'utf8');
  const motion = readFileSync(new URL('../lib/use-card-press-motion.ts', import.meta.url), 'utf8');
  assert.match(card, /useCardPressMotion\(episode.id, 0.985, true, hasMenu \? \{ scale: 0.96, duration: CARD_MENU_HOLD \} : undefined\)/);
  assert.match(stream, /useCardPressMotion\(stream, 0.985,/);
  assert.match(card, /anchor: card, scale: motion.scale, onPressIn: motion.onPressIn, onPressOut: motion.onPressOut,/);
  assert.match(card, /\{\.\.\.menuPress\}/);
  assert.match(card, /<Animated.View style=\{\[styles.card, motion.style\]\} onLayout=/);
  assert.match(card, /style=\{\{ width: layout.width \}\}/);
  assert.match(motion, /if \(reducedMotion\) scale\.set\(1\);\s+else if \(!hold\) scale\.set\(withSpring\(pressedScale, PRESS_SPRING\)\);/);
});

test('episode long press lifts the exact card and plays its episode without navigating to a duplicate title', () => {
  const card = readFileSync(new URL('../components/details/episode-card.tsx', import.meta.url), 'utf8');
  const rail = readFileSync(new URL('../components/details/episode-rail.tsx', import.meta.url), 'utf8');
  const nativeMenu = readFileSync(new URL('../components/details/episode-context-menu.tsx', import.meta.url), 'utf8');
  assert.match(card, /id: 'play', label: 'Play', subtitle: episodeCode\(episode\), run: \(\) => onPress\(episode\)/);
  assert.match(card, /<View ref=\{card\} collapsable=\{false\}>\s*<Animated.View/);
  assert.match(card, /preview: <View style=\{\[styles.card, \{ width: layout.width \}\]\}>\{face\(true\)\}/);
  assert.match(card, /revealImmediately=\{preview\} retainOnBlur=\{preview\}/);
  assert.match(card, /\{face\(false\)\}/);
  assert.doesNotMatch(card, /bottomPadding:/);
  assert.match(card, /<EpisodeContextMenu onPlay=\{action.run\} width=\{layout.width\}>/);
  assert.match(nativeMenu, /Platform.OS === 'ios' && requireOptionalNativeModule\('ExpoUI'\)/);
  assert.match(nativeMenu, /<ContextMenu.Trigger><RNHostView matchContents><View style=\{styles.trigger\}>\{children\}<\/View><\/RNHostView><\/ContextMenu.Trigger>/);
  assert.match(nativeMenu, /<Button label="Play" systemImage="play.fill" onPress=\{onPlay\}/);
  assert.doesNotMatch(nativeMenu, /<Link|router\.push/);
  assert.match(rail, /const cardMenuOpen = useCardMenuOpen\(\)/);
  assert.match(rail, /scrollEnabled=\{!cardMenuOpen\}/);
});

test('iOS episode lift has clear space around the native snapshot without changing rail spacing', () => {
  const nativeMenu = readFileSync(new URL('../components/details/episode-context-menu.tsx', import.meta.url), 'utf8');
  const rail = readFileSync(new URL('../components/details/episode-rail.tsx', import.meta.url), 'utf8');
  assert.match(nativeMenu, /host: \{ margin: -CARD_MENU_PREVIEW_INSET, overflow: 'visible' \}/);
  assert.match(nativeMenu, /trigger: \{ padding: CARD_MENU_PREVIEW_INSET \}/);
  // JS owns the width. A SwiftUI width report lost under a full-screen modal
  // collapsed every cell, so the host matches only its content height.
  assert.match(nativeMenu, /<Host matchContents=\{\{ vertical: true \}\}[^>]+style=\{\[styles.host, \{ width: width \+ 2 \* CARD_MENU_PREVIEW_INSET \}\]\}/);
  assert.match(rail, /Platform.OS === 'ios' && styles.previewRail/);
  assert.match(rail, /previewRail: \{ overflow: 'visible' \}/);
});

test('episode cards have a subtle noninteractive inset outline that does not affect layout', () => {
  const card = readFileSync(new URL('../components/details/episode-card.tsx', import.meta.url), 'utf8');
  assert.match(card, /<View pointerEvents="none" accessible=\{false\} style=\{styles.outline\} \/>/);
  assert.match(card, /outline: \{ \.\.\.StyleSheet.absoluteFill, borderRadius: 12, borderWidth: 1, borderColor: '#ffffff1f' \}/);
  assert.ok(card.indexOf('style={styles.outline}') > card.indexOf('<MetadataLine parts={facts}'));
});

test('episode typography retains a white title and quieter secondary text', () => {
  const card = readFileSync(new URL('../components/details/episode-card.tsx', import.meta.url), 'utf8');
  assert.match(card, /className="font-nav-medium" style=\{styles.eyebrow\}/);
  assert.match(card, /className="font-nav-medium" style=\{styles.title\}/);
  assert.match(card, /title: \{ color: '#ffffff'/);
  assert.match(card, /description: \{ color: '#dedede'/);
  assert.match(card, /eyebrow: \{ color: '#e5e5e5'/);
  assert.match(card, /<MetadataLine parts=\{facts\} fontSize=\{13\} color="#dedede"/);
});
