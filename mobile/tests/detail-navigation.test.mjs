import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { detailStreamTarget } from '../lib/stream-selection.ts';
import { waitForDetailTransition } from '../lib/detail-navigation.ts';

function transitionHarness() {
  let listener;
  let fallback;
  let reveals = 0;
  const cancel = waitForDetailTransition(
    callback => { listener = callback; return () => { listener = undefined; }; },
    callback => { fallback = callback; return () => { fallback = undefined; }; },
    () => { reveals++; },
  );
  return { cancel, end: closing => listener?.({ data: { closing } }), timeout: () => fallback?.(), reveals: () => reveals };
}

test('secondary detail content waits for the opening transition, not a closing event', () => {
  const nav = transitionHarness();
  assert.equal(nav.reveals(), 0);
  nav.end(true);
  assert.equal(nav.reveals(), 0);
  nav.end(false);
  assert.equal(nav.reveals(), 1);
  nav.timeout();
  assert.equal(nav.reveals(), 1);
});

test('missing transition events cannot leave secondary content hidden', () => {
  const nav = transitionHarness();
  nav.timeout();
  nav.end(false);
  assert.equal(nav.reveals(), 1);
});

test('leaving the detail page cancels deferred work', () => {
  const nav = transitionHarness();
  nav.cancel();
  nav.end(false);
  nav.timeout();
  assert.equal(nav.reveals(), 0);
});

test('the main detail actions are not gated on the transition, and the unopened picker stays unmounted', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  assert.match(detail, /<DetailActions[\s\S]*?onPlay=\{streamTarget \?/);
  assert.match(detail, /secondaryReady && !!item\.seasons\?\.length && <EpisodeRail/);
  assert.match(detail, /secondaryReady && !!credits\?\.length/);
  assert.match(detail, /\{artworkReady && streamRequest && <StreamSelector/);
  assert.doesNotMatch(detail, /item && streamRequest && <StreamSelector/);
});


test('direct episode playback uses the tapped episode instead of the default Play destination', () => {
  const first = { id: 'tt123:1:1', season: 1, number: 1, name: 'First' };
  const second = { id: 'tt123:1:2', season: 1, number: 2, name: 'Second' };
  const direct = { season: 2, number: 5 };
  assert.deepEqual(detailStreamTarget('series', 'tt123', undefined, first), { id: 'tt123', type: 'series', season: 1, episode: 1 });
  assert.deepEqual(detailStreamTarget('series', 'tt123', undefined, second), { id: 'tt123', type: 'series', season: 1, episode: 2 });
  assert.deepEqual(detailStreamTarget('series', 'tt123', direct, first), { id: 'tt123', type: 'series', season: 2, episode: 5 });
});

test('episode taps retain the show and rail; Shuffle focuses its chosen episode', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  const rail = readFileSync(new URL('../components/details/episode-rail.tsx', import.meta.url), 'utf8');
  const stream = readFileSync(new URL('../components/details/stream-selector.tsx', import.meta.url), 'utf8');
  // Episode taps stay on this page. Only the iOS player route is pushed.
  assert.doesNotMatch(detail, /router\.push\((?!'\/player'\))|setRequestedEpisode|streamSelector\.current/);
  assert.match(detail, /detailStreamTarget\('series', id, undefined, entry\)/);
  assert.match(detail, /onShuffle=\{shuffleEpisode\}/);
  assert.match(detail, /onPressEpisode=\{openEpisodeStreams\}/);
  assert.match(detail, /setStreamRequest\(previous => \(\{ target, sequence: \(previous\?\.sequence \?\? 0\) \+ 1 \}\)\)/);
  assert.match(detail, /<StreamSelector key=\{streamRequest.sequence\} target=\{streamRequest.target\}/);
  assert.match(detail, /episodeLabel=\{requestLabel\}/);
  assert.match(stream, /const \[open, setOpen\] = useState\(true\)/);
  assert.match(detail, /setSelectedEpisode\(\{ season: entry.season, number: entry.number \}\);\s*setRailFocus\(undefined\);\s*openStreams\(target\)/);
  assert.match(detail, /const playEpisode = episodeForSeason\(episodes, season, selectedEpisode \?\? resumeEpisode\)/);
  assert.match(detail, /setChosenSeason\(next\);\s*setSelectedEpisode\(undefined\);\s*setRailFocus\(undefined\)/);
  assert.match(rail, /episodeFocusIndex\(episodes, focusEpisode\)/);
  assert.match(rail, /initialScrollIndex=\{focusIndex > 0 \? focusIndex : undefined\}/);
  assert.match(rail, /scrollToIndex\(\{ index: focusIndex, animated: false \}\)/);
});


test('closing streams or playback preserves the title scroll position and selected episode', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  const stream = readFileSync(new URL('../components/details/stream-selector.tsx', import.meta.url), 'utf8');
  assert.doesNotMatch(detail, /returnEpisode|revealEpisodeOnReturn|detailScrollRef|episodeRailReturnOffset/);
  assert.doesNotMatch(stream, /onPrepareReturn/);
  assert.match(detail, /onClose=\{\(\) => \{ setPlayback\(undefined\); setPlayerCovering\(false\); \}\}/);
  assert.match(detail, /const playEpisode = episodeForSeason\(episodes, season, selectedEpisode \?\? resumeEpisode\)/);
  assert.match(stream, /<StreamPageTransition animateEntrance=\{animateEntrance\} closing=\{screenClosing\} onDismissed=\{dismissed\}/);
});

test('title detail routes own a card menu host and lock scrolling during the lift', () => {
  const route = readFileSync(new URL('../components/details/media-detail-route.tsx', import.meta.url), 'utf8');
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  assert.match(route, /<CardMenuHost>\s*<Detail /);
  assert.match(detail, /const cardMenuOpen = useCardMenuOpen\(\);/);
  assert.match(detail, /scrollEnabled=\{!cardMenuOpen\} onScroll=\{scrollHandler\}/);
  assert.match(detail, /const edgeActive = [^;]+!cardMenuOpen;/);
  assert.match(detail, /<FlatList horizontal scrollEnabled=\{!cardMenuOpen\}/);
});

test('related titles and collection appear below cast, with network credits when available', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  const networks = readFileSync(new URL('../components/details/network-credits.tsx', import.meta.url), 'utf8');
  const cast = detail.indexOf('>Cast</Text>');
  const section = detail.indexOf('<NetworkCredits networks={item.networks}');
  const related = detail.indexOf('<RelatedTitleSections item={item} enabled={focused} bleed={railBleed}');
  assert.ok(cast >= 0 && cast < related && related < section);
  assert.doesNotMatch(detail, /productionCompanies|CompanyCredits/);
  assert.match(networks, /if \(!networks\?\.length\) return null/);
  assert.match(networks, /<SvgXml/);
  assert.match(networks, /<FlatList horizontal/);
  assert.doesNotMatch(networks, /flexWrap/);
  assert.match(networks, /dark \? theme.card : theme.secondary/);
  assert.match(networks, /\{network.name\}<\/Text>/);
});


test('title details reuse Home edge movement with a fixed scroll-linked toolbar', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  assert.match(detail, /useHeroEdgeZoom\(scrollY, edgeActive, artworkHeight\)/);
  assert.match(detail, /useComposedEventHandler\(\[onScroll, onEdgeScroll\]\)/);
  assert.match(detail, /const \{ scrollGesture, edgeStretch, onEdgeScroll, onScrollLayout, onContentSizeChange \} = useHeroEdgeZoom/);
  assert.match(detail, /heroEdgeContentTranslation\(edgeStretch\.get\(\), android && edgeActive && !reducedMotion\)/);
  assert.match(detail, /heroEdgeZoomScale\(scrollY\.get\(\), edgeStretch\.get\(\), measuredArtworkHeight\.get\(\), android\)/);
  assert.doesNotMatch(detail, /<BackControl[^>]+blurTarget=/);
  assert.match(detail, /const artworkScale = useDerivedValue/);
  assert.match(detail, /scale: artworkScale.get\(\)/);
  const header = readFileSync(new URL('../lib/use-collapsible-header.ts', import.meta.url), 'utf8');
  assert.match(header, /const surfaceProgress = useDerivedValue/);
  assert.match(header, /const titleProgress = useDerivedValue/);
  assert.match(detail, /alwaysBounceVertical=\{heroSlot && !nativeZoomEnabled\}/);
  // Zoom screens keep the Home artwork stretch driven by the native offset.
  assert.match(detail, /const edgeActive = focused && !!heroArt/);
  assert.match(detail, /android \? <GestureDetector gesture=\{scrollGesture\}>\{detailScroll\}<\/GestureDetector> : detailScroll/);
});


test('browsing titles does not initialize the native playback component graph', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  assert.doesNotMatch(detail, /import\s+\{\s*CatalogPlayer\s*\} from/);
  assert.match(detail, /function ActiveCatalogPlayer\(props: CatalogPlayerProps\)[\s\S]*?require\('@\/components\/playback\/catalog-player'\)/);
  assert.match(detail, /playback && <ActiveCatalogPlayer/);
});

test('detail route commits a frame before initializing the full screen, and cancels on exit', async () => {
  const { afterFirstDetailFrame } = await import('../lib/detail-navigation.ts');
  let next = 0;
  const frames = new Map();
  let reveals = 0;
  const schedule = callback => { frames.set(++next, callback); return next; };
  const cancel = handle => frames.delete(handle);
  const frame = () => {
    const callbacks = [...frames.values()];
    frames.clear();
    callbacks.forEach(callback => callback());
  };
  const stop = afterFirstDetailFrame(schedule, cancel, () => reveals++);
  frame();
  assert.equal(reveals, 0);
  stop();
  frame();
  assert.equal(reveals, 0);
  afterFirstDetailFrame(schedule, cancel, () => reveals++);
  frame();
  frame();
  assert.equal(reveals, 1);
});

test('movie, series and episode routes mount a single detail tree and defer artwork, not title identity', () => {
  for (const path of ['movie/[id].tsx', 'series/[id]/index.tsx']) {
    const route = readFileSync(new URL(`../app/${path}`, import.meta.url), 'utf8');
    assert.match(route, /<MediaDetailRoute/);
    assert.doesNotMatch(route, /media-detail-screen/);
  }
  const legacy = readFileSync(new URL('../app/series/[id]/[season]/[episode].tsx', import.meta.url), 'utf8');
  assert.match(legacy, /export \{ default \} from '\.\.\/index'/);
  const seriesRoute = readFileSync(new URL('../app/series/[id]/index.tsx', import.meta.url), 'utf8');
  assert.match(seriesRoute, /parseEpisodeCoordinates\(season, episode\)/);
  assert.match(seriesRoute, /episode=\{selection\} resumePosition=/);
  const shell = readFileSync(new URL('../components/details/media-detail-route.tsx', import.meta.url), 'utf8');
  assert.match(shell, /afterFirstDetailFrame\(requestAnimationFrame, cancelAnimationFrame/);
  assert.match(shell, /onLayout=\{onLayout\}/);
  assert.match(shell, /if \(!laidOut\) \{[\s\S]*?setTimeout\(onLayout, 150\)/);
  assert.match(shell, /const \{ MediaDetailScreen: Detail \} = loadDetailScreenModule\(\)/);
  assert.doesNotMatch(shell, /<DetailArrival|<TitleWordmark|if \(ready\) \{/);
  // The experimental native stack keeps its header config last. Replacing the
  // route’s top-level native view can violate that invariant during mounting.
  assert.match(shell, /return <Link\.AppleZoomTarget><View collapsable=\{false\}[^>]*>[\s\S]*?<Detail [^>]*artworkReady=\{ready\}[^>]*\/>[\s\S]*?<\/View><\/Link\.AppleZoomTarget>/);
  assert.doesNotMatch(shell, /return <Detail(?:Arrival| \{)/);
  assert.match(shell, /getQueryData<MediaItem>\(titleSummaryKey\(props.type, props.id\)\)/);
  assert.doesNotMatch(shell, /<Text[^>]*>\{item.name\}<\/Text>/);
  assert.match(shell, /titleLogo = useTitleLogoState\(logoSources.uri, logoSources.fallback\)/);
  assert.match(shell, /unavailable: titleLogo.unavailable && metadataSettled/);
  assert.match(shell, /detailLogoSources\(item.logo, item.id, metadataSettled, query.artSources\)/);
  assert.match(shell, /const query = useTitleQuery\(props.type, props.id, cached\)/);
  assert.ok(shell.indexOf('useTitleQuery(props.type') < shell.indexOf('return <Link.AppleZoomTarget><View collapsable={false}'));
  assert.doesNotMatch(shell, /if \(ready && query|await .*query/);
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  assert.doesNotMatch(detail, /import\s+\{\s*StreamSelector\s*\} from/);
  assert.match(detail, /logoUnavailable && !logo && titleFallback/);
  assert.match(detail, /artworkReady && artworkLayers.map/);
  const home = readFileSync(new URL('../app/(tabs)/index.tsx', import.meta.url), 'utf8');
  const module = readFileSync(new URL('../lib/detail-screen-module.ts', import.meta.url), 'utf8');
  assert.match(home, /requestIdleCallback\(warmDetailScreenModule\)/);
  assert.match(module, /const detail = require/);
  assert.match(detail, /transparentWhileLoading revealArrival=\{!displayedArt\}/);
  assert.doesNotMatch(detail, /artworkReady && <TitleIdentity/);
  assert.match(detail, /artworkReady && <Animated.View entering=\{android \? FadeIn.duration\(120\).reduceMotion\(ReduceMotion.System\) : undefined/);
  assert.doesNotMatch(detail, /GlassMaterialProvider|detailGlassReady/);
});

test('title routes preserve UIKit edge zoom and defer the content swipe until arrival', () => {
  const layout = readFileSync(new URL('../app/_layout.tsx', import.meta.url), 'utf8');
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  const route = readFileSync(new URL('../components/details/media-detail-route.tsx', import.meta.url), 'utf8');
  assert.match(layout, /const titleGestureOptions = nativeZoomEnabled \? \{ fullScreenGestureEnabled: false \} : undefined/);
  for (const name of ['movie/[id]', 'series/[id]/index', 'series/[id]/[season]/[episode]']) {
    assert.ok(layout.includes('<Stack.Screen name="' + name + '" options={titleGestureOptions} />'), name);
  }
  assert.match(detail, /gestureEnabled: !streamScreenVisible && !playback && !menuHost.isOpen/);
  assert.match(detail, /titleNativeGestureOptions\(Platform.Version, nativeGestureReady\)/);
  assert.match(route, /const nativeGestureReady = useSecondaryDetailReady\(1200, Platform.OS === 'ios'/);
  assert.match(route, /nativeGestureReady=\{nativeGestureReady\}/);
  assert.doesNotMatch(detail, /usePreventZoomTransitionDismissal|TitleBackdropGrabZones/);
});

test('iOS 26 title routes hand the whole content swipe to UIKit only after arrival', async () => {
  const { titleNativeGestureOptions } = await import('../lib/title-navigation-gesture.ts');
  for (const version of ['18.7', '25.0', '26.0', '27.1']) {
    assert.deepEqual(titleNativeGestureOptions(version, false), {
      fullScreenGestureEnabled: false, gestureResponseDistance: undefined,
    });
  }
  for (const version of ['18.7', '25.4']) {
    assert.deepEqual(titleNativeGestureOptions(version, true), {
      fullScreenGestureEnabled: false, gestureResponseDistance: undefined,
    });
  }
  for (const version of ['26.0', 26, '27.1']) {
    assert.deepEqual(titleNativeGestureOptions(version, true), {
      fullScreenGestureEnabled: true, gestureResponseDistance: undefined,
    });
  }
});

test('detail rails scroll past the body column to the window edges', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  const episodes = readFileSync(new URL('../components/details/episode-rail.tsx', import.meta.url), 'utf8');
  const networks = readFileSync(new URL('../components/details/network-credits.tsx', import.meta.url), 'utf8');
  assert.match(detail, /const railBleed = useMemo\(\(\) => \(\{ left: left \+ gutter, right: right \+ gutter \}\)/);
  assert.match(detail, /<EpisodeRail[\s\S]*?bleed=\{railBleed\}/);
  assert.match(detail, /<NetworkCredits networks=\{item.networks\} bleed=\{railBleed\}/);
  assert.match(detail, /marginLeft: -railBleed.left, marginRight: -railBleed.right/);
  assert.match(detail, /paddingLeft: railBleed.left, paddingRight: railBleed.right/);
  assert.match(detail, /offset: railBleed.left \+ castLayout.itemExtent \* index/);
  for (const rail of [episodes, networks]) {
    assert.match(rail, /marginLeft: -bleed.left, marginRight: -bleed.right/);
    assert.match(rail, /paddingLeft: bleed.left, paddingRight: bleed.right/);
    assert.match(rail, /offset: bleed.left \+/);
  }
});

test('the detail body follows native layout width so rotation never shifts it off screen', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  // useWindowDimensions updates several frames after the native rotation
  // layout. A JS pixel width centered in the new window overflows it.
  assert.doesNotMatch(detail, /className="self-center" style=\{\{ width: bodyWidth/);
  assert.match(detail, /style=\{\{ paddingLeft: left \+ gutter, paddingRight: right \+ gutter \}\}>/);
  assert.match(detail, /<View style=\{\{ width: '100%', gap: roomy \? 32 : 20 \}\}>/);
  assert.match(detail, /alignSelf: 'stretch', alignItems: roomy \? 'flex-start' : 'center', justifyContent: 'flex-end', marginLeft: left, marginRight: right/);
  assert.match(detail, /roomy=\{roomy\} left=\{left \+ gutter\} right=\{right \+ gutter\}/);
});
