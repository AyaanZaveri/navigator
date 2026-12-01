import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { detailStreamTarget } from '../lib/stream-selection.ts';
import { episodeRailReturnOffset, waitForDetailTransition } from '../lib/detail-navigation.ts';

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
  assert.doesNotMatch(detail, /router\.push\(|setRequestedEpisode|streamSelector\.current/);
  assert.match(detail, /detailStreamTarget\('series', id, undefined, entry\)/);
  assert.match(detail, /onShuffle=\{shuffleEpisode\}/);
  assert.match(detail, /onPressEpisode=\{openEpisodeStreams\}/);
  assert.match(detail, /setStreamRequest\(previous => \(\{ target, sequence: \(previous\?\.sequence \?\? 0\) \+ 1 \}\)\)/);
  assert.match(detail, /<StreamSelector key=\{streamRequest.sequence\} target=\{streamRequest.target\}/);
  assert.match(detail, /episodeLabel=\{requestLabel\}/);
  assert.match(stream, /const \[open, setOpen\] = useState\(true\)/);
  assert.match(detail, /setSelectedEpisode\(\{ season: entry.season, number: entry.number \}\);\s*setRailFocus\(undefined\);\s*openStreams\(target\)/);
  assert.match(detail, /const playEpisode = episodeForSeason\(episodes, season, selectedEpisode\)/);
  assert.match(detail, /setChosenSeason\(next\);\s*setSelectedEpisode\(undefined\);\s*setRailFocus\(undefined\)/);
  assert.match(rail, /episodeFocusIndex\(episodes, focusEpisode\)/);
  assert.match(rail, /initialScrollIndex=\{focusIndex > 0 \? focusIndex : undefined\}/);
  assert.match(rail, /scrollToIndex\(\{ index: focusIndex, animated: false, viewOffset: railGutter \}\)/);
  assert.match(rail, /visibleIds.current.has\(focusId\)/);
});


test('returning to a show reveals the episode rail below the toolbar only when needed', () => {
  const layout = { railTop: 950, railHeight: 300, scrollOffset: 0, viewportHeight: 800, contentHeight: 1500, toolbarHeight: 72, bottomInset: 24 };
  assert.equal(episodeRailReturnOffset(layout), 700); // Clamped to the bottom of the content.
  assert.equal(episodeRailReturnOffset({ ...layout, contentHeight: 2000 }), 870);
  assert.equal(episodeRailReturnOffset({ ...layout, scrollOffset: 700 }), null);
  assert.equal(episodeRailReturnOffset({ ...layout, scrollOffset: 1000, contentHeight: 2000 }), 870);
  assert.equal(episodeRailReturnOffset({ ...layout, railHeight: 1000, contentHeight: 2500 }), 870);
  assert.equal(episodeRailReturnOffset({ ...layout, viewportHeight: 0 }), null);
  assert.equal(episodeRailReturnOffset({ ...layout, railHeight: 0 }), null);
});

test('stream cancellation and the restored player return to the requested episode, not the filter pane', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  const stream = readFileSync(new URL('../components/details/stream-selector.tsx', import.meta.url), 'utf8');
  assert.match(stream, /if \(playback\) onSelect\(playback\);\s*else if \(!closingScreen.current\) onDismiss\(target\)/);
  assert.match(detail, /onDismiss=\{revealEpisodeOnReturn\}/);
  assert.match(detail, /const closePlayback = useCallback\(\(\) => \{\s*revealEpisodeOnReturn\(playback\?\.target\);\s*setPlayback\(undefined\)/);
  assert.match(detail, /onClose=\{closePlayback\}/);
  assert.match(detail, /!returnEpisode \|\| !focused \|\| playback/);
  assert.match(detail, /onPrepareReturn=\{revealEpisodeOnReturn\}/);
  assert.match(stream, /onPrepareReturn\(target\);\s*setScreenClosing\(true\)/);
  assert.match(detail, /episodeFocusIndex\(episodes, returnEpisode\) < 0/);
  assert.match(detail, /setRailFocus\(returnEpisode\)/);
  assert.match(detail, /detailScrollRef.current\?\.scrollTo\(\{ y: offset, animated: false \}\)/);
});

test('only network credits appear below cast and omit unavailable metadata', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  const networks = readFileSync(new URL('../components/details/network-credits.tsx', import.meta.url), 'utf8');
  const cast = detail.indexOf('>Cast</Text>');
  const section = detail.indexOf('<NetworkCredits networks={item.networks}');
  assert.ok(cast >= 0 && cast < section);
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
  assert.match(detail, /alwaysBounceVertical=\{!!heroArt\}/);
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
  assert.match(shell, /logoState = useTitleLogoState/);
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
  assert.match(detail, /artworkReady && <Animated.View entering=\{Platform.OS === 'web' \? undefined : FadeIn.duration\(120\).reduceMotion\(ReduceMotion.System\)/);
});
