import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { cn } from '../lib/utils.ts';
import { groupStreamResults, STREAM_GLASS_PRESS_INSET, streamGlassRailFits, streamGlassRailInset, presentStreamSnapshot, streamAddonTabs, streamEmptyState, streamHeaderProgress, streamFilterActionLayout, streamMovieWordmarkLayout, streamResultEntries, streamResultKeys, streamRetryMessage, streamScreenIdentity, streamScreenLayout } from '../lib/stream-screen.ts';

const episodes = [
  { id: 'tt123:1:1', season: 1, number: 1, name: 'First', thumbnail: 'first-still' },
  { id: 'tt123:1:2', season: 1, number: 2, name: 'Second', thumbnail: 'second-still' },
];
const item = { id: 'tt123', type: 'series', name: 'Series', poster: 'poster', episodes };

test('the requested episode supplies the header but never replaces the series artwork', () => {
  const series = { ...item, background: 'https://image.tmdb.org/t/p/w780/series.jpg' };
  assert.deepEqual(streamScreenIdentity(series, { id: 'tt123', type: 'series', season: 1, episode: 2 }, [episodes[0]]), {
    title: 'Series', type: 'series', episodeTitle: 'Second', artwork: 'https://image.tmdb.org/t/p/w1280/series.jpg', fallbackArtwork: 'poster',
    metadata: { item: series, episode: episodes[1], isEpisode: true },
  });
  assert.equal(streamScreenIdentity(item, { id: 'tt123', type: 'series', season: 1, episode: 2 }, episodes).artwork, 'poster');
  assert.equal(streamScreenIdentity({ ...item, poster: undefined }, { id: 'tt123', type: 'series', season: 1, episode: 2 }, episodes).artwork, undefined);
  assert.equal(streamScreenIdentity(item, { id: 'tt123', type: 'series', season: 2, episode: 2 }, episodes).artwork, 'poster');
  assert.equal(streamScreenIdentity(item, { id: 'tt123', type: 'movie' }, episodes).episodeTitle, undefined);
});

test('movie stream headers use a movie wordmark, while episode headings keep their own identity', () => {
  const logo = 'https://image.tmdb.org/t/p/w500/movie.png';
  const movie = { id: 'tt124', type: 'movie', name: 'Movie', logo, poster: 'poster' };
  assert.equal(streamScreenIdentity(movie, { id: movie.id, type: 'movie' }, []).movieLogo, logo);
  assert.equal(streamScreenIdentity({ ...item, logo }, { id: item.id, type: 'series', season: 1, episode: 2 }, episodes).movieLogo, undefined);
  assert.deepEqual(streamMovieWordmarkLayout(358, false, 844, 4), { width: 329.36, height: 82.34 });
  assert.deepEqual(streamMovieWordmarkLayout(760, true, 768, 1), { width: 100, height: 100 });
  assert.equal(streamMovieWordmarkLayout(358, false, 390, 2).height, 64);
  const padded = { left: 0.1, top: 0.25, width: 0.8, height: 0.5 };
  assert.deepEqual(streamMovieWordmarkLayout(358, false, 844, 2.5, padded), { width: 329.36, height: 82.34 });
  const tablet = streamMovieWordmarkLayout(260, true, 768, 2.5, padded);
  assert.ok(Math.abs(tablet.width - 239.2) < 1e-9);
  assert.ok(Math.abs(tablet.height - 59.8) < 1e-9);
});

test('the stream view respects safe-area gutters and caps tablet content width', () => {
  const phone = streamScreenLayout(390, { top: 44, left: 0, right: 0 }, true);
  assert.equal(phone.contentWidth, 358);
  assert.equal(phone.paddingLeft, 16);
  assert.ok(phone.artworkHeight > phone.toolbarHeight);
  assert.equal(phone.toolbarPaddingTop, 44);
  assert.equal(phone.toolbarPaddingBottom, 24);
  assert.equal(phone.toolbarHeight, 116);
  assert.equal(phone.backGutter, 16);
  const tablet = streamScreenLayout(1024, { top: 24, left: 20, right: 12 }, true, 844, 1, true);
  assert.equal(tablet.contentWidth, 760);
  assert.equal(tablet.gutter, 32);
  assert.equal(tablet.backGutter, 16);
  assert.equal(tablet.toolbarPaddingTop, 32);
  assert.equal(tablet.toolbarPaddingBottom, 16);
  assert.equal(tablet.paddingLeft - tablet.paddingRight, 8);
  assert.equal(tablet.paddingLeft + tablet.contentWidth + tablet.paddingRight, 1024);
  const landscape = streamScreenLayout(844, { top: 0, left: 44, right: 44 }, true, 390);
  assert.ok(landscape.artworkHeight < 200);
  assert.equal(landscape.toolbarPaddingTop, 4);
  assert.equal(landscape.toolbarPaddingBottom, 20);
  const splitView = streamScreenLayout(600, { top: 24, left: 0, right: 0 }, true, 844, 1, true);
  assert.equal(splitView.backGutter, splitView.gutter);
  assert.equal(splitView.toolbarPaddingTop, 32);
  assert.ok(streamScreenLayout(390, { top: 44, left: 0, right: 0 }, true, 844, 2).toolbarHeight > phone.toolbarHeight);
});

test('the compact header fades only as the measured large title approaches the toolbar', () => {
  const progress = offset => streamHeaderProgress(offset, 180, 70, 116);
  assert.deepEqual(progress(-30), { surface: 0, title: 0 });
  assert.deepEqual(progress(0), { surface: 0, title: 0 });
  assert.deepEqual(progress(24), { surface: 0, title: 0 });
  assert.equal(progress(64).title, 0);
  assert.ok(progress(64).surface > 0 && progress(64).surface < 1);
  assert.deepEqual(progress(99), { surface: 1, title: 0.5 });
  assert.deepEqual(progress(134), { surface: 1, title: 1 });
  assert.deepEqual(progress(850), { surface: 1, title: 1 });
  // Reversing or pausing a scroll does not restart a timer or toggle a state.
  assert.deepEqual(progress(99), { surface: 1, title: 0.5 });
  assert.deepEqual(progress(0), { surface: 0, title: 0 });
});

test('header fade remains bounded for short artwork and larger measured titles', () => {
  assert.deepEqual(streamHeaderProgress(0, 90, 120, 116), { surface: 0, title: 0 });
  assert.deepEqual(streamHeaderProgress(200, 90, 120, 116), { surface: 1, title: 1 });
  assert.deepEqual(streamHeaderProgress(0, 160, 18, 116), { surface: 0, title: 0 });
  assert.deepEqual(streamHeaderProgress(68, 160, 18, 116), { surface: 1, title: 1 });
});

test('provider groups preserve order and keys survive an earlier provider arriving', () => {
  const stream = (addonIndex, name) => ({ addonIndex, addonId: `addon-${addonIndex}`, addonName: `Provider ${addonIndex}`, name });
  const first = stream(0, 'first'), second = stream(1, 'second'), third = stream(1, 'third');
  const before = streamResultKeys([second, third]);
  const after = streamResultKeys([first, second, third]);
  assert.equal(before.get(second), after.get(second));
  assert.equal(before.get(third), after.get(third));
  assert.deepEqual(groupStreamResults([first, second, third]).map(group => group.data), [[first], [second, third]]);
  assert.deepEqual(groupStreamResults([]), []);
  const entries = streamResultEntries(groupStreamResults([first, second, third]), after);
  assert.deepEqual(entries.map(row => row.kind), ['heading', 'stream', 'heading', 'stream', 'stream']);
  assert.equal(new Set(entries.map(row => row.key)).size, entries.length);
  const filtered = streamResultEntries(groupStreamResults([third]), after);
  assert.equal(filtered[0].key, entries[2].key);
  assert.equal(filtered[1].key, entries[4].key);
  assert.deepEqual(streamResultEntries([], after), []);
});

test('initial results arrive progressively, refresh keeps existing rows until the new run resolves', () => {
  const addons = [{ id: 'addon-1', name: 'Provider' }];
  const old = { addonId: 'addon-1', addonName: 'Provider', name: 'old' };
  const next = { ...old, name: 'new' };
  const previous = { signedIn: true, streams: [old], addons, pending: 0, total: 1, complete: true };
  const pending = { signedIn: true, streams: [], addons: [], pending: 1, total: 1, complete: false };
  const partial = { ...pending, streams: [next], addons };
  assert.equal(presentStreamSnapshot(partial), partial, 'Initial provider results are shown as they arrive');
  assert.deepEqual(presentStreamSnapshot(pending, previous), { ...pending, streams: [old], addons });
  assert.deepEqual(presentStreamSnapshot(partial, previous).streams, [old], 'Do not mix add-on IDs from two runs');
  const complete = { ...partial, pending: 0, complete: true };
  assert.equal(presentStreamSnapshot(complete, previous), complete);
  const failure = { ...pending, pending: 0, complete: true, error: 'Could not load streams.' };
  assert.deepEqual(presentStreamSnapshot(failure, previous), { ...failure, streams: [old], addons });
  const signedOut = { ...failure, signedIn: false };
  assert.equal(presentStreamSnapshot(signedOut, previous), signedOut, 'Never show cached account results after sign-out');
  const empty = { ...failure, error: undefined };
  assert.equal(presentStreamSnapshot(empty, previous), empty, 'A successful empty refresh clears stale results');
});

test('stream loading uses the resolved card frame, layout and badges without fake interactive rows', () => {
  const card = readFileSync(new URL('../components/details/stream-card.tsx', import.meta.url), 'utf8');
  const screen = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  const selector = readFileSync(new URL('../components/details/stream-selector.tsx', import.meta.url), 'utf8');
  const skeleton = card.slice(card.indexOf('export const StreamCardSkeleton'), card.indexOf('const styles = StyleSheet.create'));
  assert.match(skeleton, /pointerEvents="none" accessible=\{false\} accessibilityElementsHidden importantForAccessibility="no-hide-descendants"/);
  assert.match(skeleton, /<StreamCardFrame>/);
  assert.match(skeleton, /<StreamCardLayout/);
  assert.match(skeleton, /<StreamCardBadge/);
  assert.doesNotMatch(skeleton, /Pressable|onSelect|accessibilityLabel=|withTiming|withRepeat/);
  assert.match(card, /<StreamCardFrame stream=\{stream\} action=\{action\}/);
  assert.match(card, /const notice = !action/);
  assert.match(screen, /emptyState.kind === 'loading'/);
  assert.match(screen, /\[body, styles.streamRow\]\}><StreamCardSkeleton/);
  assert.match(screen, /\[body, styles.streamRow\]\}><StreamCard stream=\{stream\}/);
  assert.match(screen, /const StreamResultRow = memo\(function StreamResultRow/);
  assert.match(screen, /renderItem=\{renderStream\}/);
  assert.match(selector, /const select = useCallback/);
  assert.match(screen, /loading=\{!snapshot.complete\} accessibilityLabel=\{snapshot.complete \? 'Refresh streams' : 'Finding streams'\}/);
  assert.doesNotMatch(screen, /streamRetryMessage\(snapshot.error\)|streamError/, 'Do not show partial provider errors alongside available streams');
  assert.doesNotMatch(screen, /Sign out|Retry add-ons|onSignOut|ListFooterComponent/);
  assert.doesNotMatch(selector, /onSignOut|authPending|authError|\.signOut\(/);
  assert.match(selector, /presentStreamSnapshot\(result, refreshBaseline.current\)/);
  const settings = readFileSync(new URL('../app/(tabs)/settings.tsx', import.meta.url), 'utf8');
  const account = readFileSync(new URL('../components/settings/account-settings.tsx', import.meta.url), 'utf8');
  assert.match(settings, /<AccountSettings\s*\/>/);
  assert.match(account, /testID="settings-sign-out"/);
});

test('stream results distinguish initial loading, pending filters, failures and resolved empty states', () => {
  const empty = { streams: [], addons: [], signedIn: true, complete: false, pending: 1, total: 1 };
  assert.deepEqual(streamEmptyState(empty, false), { kind: 'loading' });
  assert.equal(streamEmptyState({ ...empty, streams: [{}] }, true).kind, 'pending');
  assert.equal(streamEmptyState({ ...empty, complete: true }, true).kind, 'filtered');
  assert.equal(streamEmptyState({ ...empty, complete: true }, false).title, 'No streams found');
  assert.equal(streamEmptyState({ ...empty, complete: true, total: 0 }, false).title, 'No stream add-ons connected');
  const failure = streamEmptyState({ ...empty, complete: true, error: 'Could not load your add-ons. Try again.' }, false);
  assert.deepEqual(failure, { kind: 'error', title: 'Could not load streams', detail: 'Could not load your add-ons. Use Refresh to try again.' });
  assert.equal(streamRetryMessage(undefined), undefined);
  // A Jellyfin library without the title says so, not that add-ons found nothing.
  const jellyfin = streamEmptyState({ ...empty, complete: true, addons: [{ id: 'jellyfin', name: 'Home' }] }, false);
  assert.deepEqual(jellyfin, { kind: 'empty', title: 'Not in your Jellyfin library', detail: 'Add this title to your Jellyfin server, then refresh.' });
});


test('add-on pills omit providers with no content and retain provider order and counts', () => {
  const addons = [
    { id: 'local', name: 'Local Files' },
    { id: 'a', name: 'A', logo: 'logo-a' },
    { id: 'b', name: 'B' },
  ];
  const stream = (addonId, name) => ({ addonId, addonIndex: addons.findIndex(row => row.id === addonId), addonName: addonId, name });
  const streams = [stream('b', 'Provider notice'), stream('a', 'First'), stream('a', 'Second')];
  assert.deepEqual(streamAddonTabs({ addons, streams }), [
    { id: 'a', name: 'A', logo: 'logo-a', count: 2 },
    { id: 'b', name: 'B', count: 1 },
  ]);
  assert.deepEqual(streamAddonTabs({ addons, streams: [] }), []);
});


test('filter actions have a stable secondary width and stack for smaller or scaled layouts', () => {
  assert.deepEqual(streamFilterActionLayout(358, 1), { inline: true, clearWidth: 88 });
  assert.equal(streamFilterActionLayout(288, 1).inline, false);
  assert.equal(streamFilterActionLayout(358, 1.2).inline, false);
  assert.equal(streamFilterActionLayout(420, 1.2).inline, true);
  assert.equal(streamFilterActionLayout(760, 2).inline, false);
});

test('the filter pane renders available facets and removes stale selections after refresh or provider changes', () => {
  const screen = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  const logo = readFileSync(new URL('../components/details/stream-format-logo.tsx', import.meta.url), 'utf8');
  assert.match(screen, /getAvailableStreamFilterGroups\(snapshot.streams, addon\)/);
  assert.match(screen, /availableFilterGroups.map\(group =>/);
  assert.match(screen, /retainAvailableStreamFilters\(previous, availableFilterGroups\)/);
  assert.match(screen, /onPress=\{\(\) => changeAddon\(row.id\)\}/);
  assert.match(logo, /imax: \{ source: require\('\.\.\/\.\.\/assets\/images\/stream-formats\/imax.png'\)/);
  assert.ok(readFileSync(new URL('../assets/images/stream-formats/imax.png', import.meta.url)).length > 0);
});

test('add-on names have stronger weight while counts stay regular', () => {
  const screen = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  assert.match(screen, /className="text-sm font-nav-semibold"[^>]*>\{row.name\}/);
  assert.match(screen, /className="shrink text-base font-nav-bold">\{section.title\}/);
  assert.match(screen, /className="text-sm font-nav"[^>]*>\{row.count\}/);
});

test('stream rubber-banding moves the virtualized list content without moving its native scroll view or toolbar', () => {
  const screen = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  assert.match(screen, /const ElasticStreamScroll = forwardRef<ScrollView,/);
  assert.match(screen, /<ScrollView \{\.\.\.props\} ref=\{ref\} \/>/);
  assert.match(screen, /android \? <AnimatedFlashStreamList data=\{entries\}/);
  assert.match(screen, /renderEntry = useCallback\(.*<Animated\.View style=\{contentMotion\}/);
  assert.match(screen, /getItemType=\{item => item.kind\}/);
  assert.match(screen, /maxItemsInRecyclePool=\{12\}/);
  // Both platforms stretch the phone artwork; iOS follows the native bounce.
  assert.match(screen, /const edgeActive = focused && !isPad && hasArtwork && !filterPane/);
  assert.match(screen, /useComposedEventHandler\(\[onScroll, onEdgeScroll\]\)/);
  assert.match(screen, /const \{ scrollGesture, edgeStretch, onEdgeScroll, onScrollLayout, onContentSizeChange \} = useHeroEdgeZoom/);
  assert.match(screen, /<AnimatedStreamList sections=\{sections\}/);
  assert.match(screen, /renderScrollComponent=\{renderScrollComponent\}/);
  assert.match(screen, /onScroll=\{scrollHandler\} onLayout=\{onScrollLayout\} onContentSizeChange=\{onContentSizeChange\}/);
  assert.match(screen, /overScrollMode=\{hasArtwork \? 'never' : 'auto'\} alwaysBounceVertical=\{!isPad && hasArtwork\}/);
  assert.match(screen, /heroEdgeZoomScale\(scrollY\.get\(\), edgeStretch\.get\(\), measuredArtworkHeight\.get\(\), android\)/);
  assert.match(screen, /transformOrigin: 'center bottom'/);
  assert.ok(screen.lastIndexOf('{toolbar}') > screen.lastIndexOf('ListFooterComponent='));
});


test('stream results reuse native glass on supported Apple devices with shared availability and solid fallbacks', () => {
  const screen = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  const card = readFileSync(new URL('../components/details/stream-card.tsx', import.meta.url), 'utf8');
  const button = readFileSync(new URL('../components/ui/glass-button.tsx', import.meta.url), 'utf8');
  const glass = readFileSync(new URL('../components/effects/glass-surface.tsx', import.meta.url), 'utf8');
  const chips = readFileSync(new URL('../components/details/stream-filter-chip.tsx', import.meta.url), 'utf8');
  const actions = readFileSync(new URL('../components/details/stream-filter-actions.tsx', import.meta.url), 'utf8');
  const root = readFileSync(new URL('../app/_layout.tsx', import.meta.url), 'utf8');
  assert.match(root, /initializeLiquidGlassPreference\(\)/);
  assert.doesNotMatch(screen, /<GlassAvailabilityProvider>/);
  assert.ok(screen.includes('<BackControl testID="stream-selector-close"'));
  for (const id of ['stream-refresh', 'stream-quality-filter']) {
    assert.ok(screen.includes(`<GlassButton testID="${id}"`));
  }
  assert.match(screen, /<GlassButton key=\{row.id \?\? 'all'\}/);
  assert.match(screen, /glass=\{Platform.OS === 'ios'\}/);
  assert.match(card, /const glass = Platform.OS === 'ios'/);
  assert.match(card, /<GlassSurface isInteractive=\{!notice\}/);
  assert.match(card, /fallbackStyle=\{\{ backgroundColor: cardColor, borderWidth: 0 \}\}/);
  assert.match(card, /fallbackStyle=\{\{ backgroundColor: badgeColor, borderWidth: 0 \}\}/);
  assert.match(chips, /tintColor=\{selected \? theme.foreground : undefined\}/);
  assert.match(actions, /<GlassButton testID="stream-clear-filters"/);
  assert.match(button, /if \(Platform.OS !== 'ios'\) return <Button/);
  assert.match(button, /wrapContent=\{content => <GlassSurface/);
  assert.match(glass, /inherited === undefined \? glassPreference.subscribe : noSubscription/);
  assert.match(glass, /Platform.OS === 'ios' && isGlassEffectAPIAvailable\(\) && isLiquidGlassAvailable\(\)/);
});


test('iPad streams use one fixed full-window artwork layer behind results and filters', () => {
  const screen = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  assert.match(screen, /const isPad = Platform.OS === 'ios' && Platform.isPad/);
  assert.match(screen, /const fullBackdrop = isPad && hasArtwork/);
  const fixed = screen.indexOf('testID="stream-ipad-backdrop"');
  const scrolling = screen.indexOf('{filterPane ? <ScrollView');
  assert.ok(fixed >= 0 && fixed < scrolling, 'Artwork remains behind both panes');
  assert.match(screen, /hasArtwork && !fullBackdrop && <Animated.View/);
  assert.match(screen, /<View testID="stream-ipad-backdrop" pointerEvents="none" accessible=\{false\}/);
  assert.doesNotMatch(screen.slice(fixed, screen.indexOf('<StatusBar', fixed)), /artworkMotion|onArtworkLayout/);
  assert.match(screen, /source=\{artwork\} style=\{StyleSheet.absoluteFill\} contentFit="cover"/);
  assert.match(screen, /const contrastBack = hasArtwork && !fullBackdrop/);
});


test('interactive native glass owns press feedback while solid controls retain their established motion', () => {
  const button = readFileSync(new URL('../components/ui/button.tsx', import.meta.url), 'utf8');
  const glass = readFileSync(new URL('../components/ui/glass-button.tsx', import.meta.url), 'utf8');
  const back = readFileSync(new URL('../components/details/back-control.tsx', import.meta.url), 'utf8');
  const card = readFileSync(new URL('../components/details/stream-card.tsx', import.meta.url), 'utf8');
  const chip = readFileSync(new URL('../components/details/stream-filter-chip.tsx', import.meta.url), 'utf8');
  assert.match(button, /nativePressFeedback = false/);
  assert.match(button, /nativePressFeedback \? styles.nativePressHost : motion/);
  assert.equal((button.match(/if \(!nativeRipple && !nativePressFeedback\) pressed.set/g) ?? []).length, 2);
  assert.match(glass, /const nativeGlass = useLiquidGlassSurfaceAvailable\(\)/);
  assert.equal((glass.match(/nativePressFeedback=\{nativeGlass\}/g) ?? []).length, 2);
  assert.match(glass, /wrapContent=\{content => <GlassSurface pointerEvents=\{nativeGlass \? "auto" : "none"\}/);
  assert.match(glass, /fallbackStyle=\{\{ backgroundColor: glassTintColor \?\? theme.secondary, borderWidth: 0 \}\}>\{content\}<\/GlassSurface>/);
  assert.match(button, /wrapContent \? wrapContent\(content\) : content/);
  assert.match(glass, /compactIcon: \{ width: 40, height: 40 \}/);
  assert.match(glass, /compactPill: \{ paddingHorizontal: 12, paddingVertical: 8, gap: 6 \}/);
  assert.match(back, /<GlassButton testID=\{testID\} size="icon-compact"/);
  assert.match(card, /useCardPressMotion\(stream, 0.985, !nativeGlass\)/);
  assert.match(card, /if \(notice \|\| nativeGlass\) return card/);
  assert.match(chip, /transform: nativeGlass \? undefined : \[\{ scale:/);
  assert.match(chip, /slotWidth.set\(withTiming\(selected \? checkSlotWidth : 0/);
});

test('detail and stream Back buttons use compact left chevrons with full touch targets', () => {
  const back = readFileSync(new URL('../components/details/back-control.tsx', import.meta.url), 'utf8');
  const detailScreen = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  const screen = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  const button = readFileSync(new URL('../components/ui/button.tsx', import.meta.url), 'utf8');
  for (const [source, id] of [[detailScreen, 'title-detail-back'], [screen, 'stream-selector-close']]) {
    assert.ok(source.includes(`import { BackControl } from './back-control'`));
    assert.ok(source.includes(`<BackControl testID="${id}"`), 'Both screens render the same control');
    assert.doesNotMatch(source, /<Icon as=\{ChevronLeft\}/, 'Screens do not own a separate Back glyph');
  }
  assert.equal((back.match(/testID=\{testID\} size="icon-compact"/g) ?? []).length, 2, 'Both platforms use the smaller circle');
  assert.equal((back.match(/<Icon as=\{ChevronLeft\} size=\{21\}/g) ?? []).length, 2, 'Both platforms use the same chevron size');
  assert.match(button, /'icon-compact': 'size-10'/);
  assert.match(button, /hitSlop=\{props.hitSlop \?\? \(compact \? 4 : undefined\)\}/);
  assert.match(button, /compactTarget: \{ minHeight: 48, minWidth: 48/);
  assert.match(detailScreen, /artworkToolbarMetrics\(top, fontScale, gutter, isPad\)/);
  assert.match(detailScreen, /left: left \+ toolbar.backGutter/);
  assert.match(screen, /marginStart: backGutter - gutter, marginEnd: gutter - backGutter/);
});

test('Android Back uses borderless native blur on details and static tint on stream results', () => {
  const back = readFileSync(new URL('../components/details/back-control.tsx', import.meta.url), 'utf8');
  const screen = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  assert.doesNotMatch(back, /AndroidBackOutline/, 'Back button stays borderless globally');
  assert.match(back, /style=\{\{ borderWidth: 0 \}\}/);
  assert.doesNotMatch(back, /<BlurView|blurTarget|blurActive/, 'Android Back never captures a live scroll surface');
  assert.doesNotMatch(screen, /BlurTargetView|blurTarget=/, 'Stream results do not sample the entire list for a live Back blur');
  assert.match(screen, /onBack=\{back\} collapsed=\{!contrastBack\} collapsedSurfaceStyle=\{hasArtwork && !filterPane \? surfaceStyle : undefined\}/);
  assert.match(back, /\(collapsed \|\| collapsedSurfaceStyle\) && <Animated.View/, 'Solid fill is available even without a scroll fade');
});

test('native glass can expand beyond its resting bounds without unclipping the scrolling viewport or filter reveal', () => {
  const screen = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  const glass = readFileSync(new URL('../components/effects/glass-surface.tsx', import.meta.url), 'utf8');
  const card = readFileSync(new URL('../components/details/stream-card.tsx', import.meta.url), 'utf8');
  const actions = readFileSync(new URL('../components/details/stream-filter-actions.tsx', import.meta.url), 'utf8');
  assert.match(glass, /style=\{\[styles.surface, style, styles.nativeSurface\]\}/);
  assert.match(glass, /nativeSurface: \{ overflow: 'visible' \}/);
  assert.match(card, /styles.card, \(!nativeGlass \|\| notice\) && styles.clippedCard/);
  assert.match(card, /clippedCard: \{ overflow: 'hidden' \}/);
  // The iPad results pane keeps the glass press inset on its leading side and
  // runs to the window's trailing edge, so overflow is not cut in the margin.
  assert.match(screen, /width: tabletColumns.rightWidth \+ glassPressInset \+ trailingMargin/);
  assert.match(screen, /marginStart: -glassPressInset, marginEnd: -trailingMargin/);
  assert.match(screen, /trailingMargin = tabletColumns \? \(rtl \? left : right\) \+ tabletColumns.inset : 0/);
  assert.match(screen, /railLeading = tabletColumns \? glassPressInset :/);
  assert.match(screen, /railTrailing = tabletColumns \? trailingMargin :/);
  assert.match(screen, /\{ marginStart: -leadingBleed, marginEnd: -trailingBleed \}, ios && \{ marginVertical: -glassRailVerticalInset \}/);
  assert.match(screen, /fits && styles.unclippedRail/);
  assert.match(screen, /unclippedRail: \{ overflow: 'visible' \}/);
  assert.match(screen, /\{ paddingStart: Math.max\(0, leadingBleed - 4\), paddingEnd: trailingBleed \}, ios && \{ paddingVertical: glassRailVerticalInset \}/);
  assert.match(screen, /streamGlassRailFits\(viewportWidth, contentWidth\)/);
  assert.match(actions, /overflow: nativeGlass && extent.get\(\) >= 1 \? 'visible' : 'hidden'/);
});

test('compact glass owns its padding and the actions are separated from provider controls', () => {
  const glass = readFileSync(new URL('../components/ui/glass-button.tsx', import.meta.url), 'utf8');
  const button = readFileSync(new URL('../components/ui/button.tsx', import.meta.url), 'utf8');
  const screen = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  assert.match(glass, /className=\{cn\(materialClassName, 'p-0'\)\}/);
  assert.match(button, /compact: 'min-h-10 px-3 py-2 gap-1\.5'/);
  assert.equal(cn('min-h-10 px-3 py-2 gap-1.5', cn('rounded-full min-w-12', 'p-0')), 'min-h-10 gap-1.5 rounded-full min-w-12 p-0');
  const [, railGap] = screen.match(/pillRail: \{ gap: (\d+), alignItems: 'center' \}/);
  const [, selectedGap, iconGap, selectedMargin, iconMargin] = screen.match(/gap: filters.length \? (\d+) : (\d+), marginEnd: filters.length \? (-?\d+) : (-?\d+)/);
  const iconInset = (48 - 40) / 2;
  assert.equal(Number(iconGap) + iconInset * 2, 8, 'Refresh to Filters, no active filters');
  assert.equal(Number(selectedGap) + iconInset, 8, 'Refresh to Filters, active filters');
  assert.equal(Number(railGap) + Number(iconMargin) + iconInset, 12, 'Filters icon to All');
  assert.equal(Number(railGap) + Number(selectedMargin), 12, 'Filters pill to All');
  assert.equal(Number(railGap), 8, 'All to provider pills');
});

test('stream cards align file size in the wrapping quality header before the stars and filename', () => {
  const card = readFileSync(new URL('../components/details/stream-card.tsx', import.meta.url), 'utf8');
  const header = card.indexOf('<View style={styles.headerRow}>');
  const size = card.indexOf('{fileSize}</Text>');
  const stars = card.indexOf('style={styles.stars}');
  const filename = card.indexOf('{filename}</Text>');
  assert.ok(header >= 0 && header < size && size < stars && stars < filename);
  assert.equal((card.match(/\{fileSize\}<\/Text>/g) ?? []).length, 1);
  assert.match(card, /headerRow: \{ flexDirection: 'row', flexWrap: 'wrap'/);
  assert.match(card, /fileSize: \{ marginStart: 'auto', flexShrink: 1, fontVariant: \['tabular-nums'\]/);
});

test('glass rail expansion fits the real gutters and only unclamps non-scrolling content', () => {
  assert.equal(STREAM_GLASS_PRESS_INSET, 24);
  assert.equal(streamGlassRailInset(16, 16), 16);
  assert.equal(streamGlassRailInset(24, 32), 24);
  assert.equal(streamGlassRailInset(32, 12), 12);
  assert.equal(streamGlassRailFits(0, 0), false);
  assert.equal(streamGlassRailFits(400, 0), false);
  assert.equal(streamGlassRailFits(400, 380), true);
  assert.equal(streamGlassRailFits(400, 400.25), true);
  assert.equal(streamGlassRailFits(400, 401), false);
  assert.equal(streamGlassRailFits(400, 800), false);
});
