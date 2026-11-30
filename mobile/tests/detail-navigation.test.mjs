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
  assert.match(detail, /item && streamRequest && <StreamSelector/);
});


test('direct episode playback uses the tapped episode instead of the default Play destination', () => {
  const first = { id: 'tt123:1:1', season: 1, number: 1, name: 'First' };
  const second = { id: 'tt123:1:2', season: 1, number: 2, name: 'Second' };
  const direct = { season: 2, number: 5 };
  assert.deepEqual(detailStreamTarget('series', 'tt123', undefined, first), { id: 'tt123', type: 'series', season: 1, episode: 1 });
  assert.deepEqual(detailStreamTarget('series', 'tt123', undefined, second), { id: 'tt123', type: 'series', season: 1, episode: 2 });
  assert.deepEqual(detailStreamTarget('series', 'tt123', direct, first), { id: 'tt123', type: 'series', season: 2, episode: 5 });
});

test('episode taps and Shuffle open a fresh stream request without changing the route or rail position', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  const rail = readFileSync(new URL('../components/details/episode-rail.tsx', import.meta.url), 'utf8');
  const stream = readFileSync(new URL('../components/details/stream-selector.tsx', import.meta.url), 'utf8');
  assert.doesNotMatch(detail, /router\.push\(|setRequestedEpisode|streamSelector\.current/);
  assert.match(detail, /detailStreamTarget\('series', id, undefined, entry\)/);
  assert.match(detail, /onShuffle=\{openEpisodeStreams\}/);
  assert.match(detail, /onPressEpisode=\{openEpisodeStreams\}/);
  assert.match(detail, /setStreamRequest\(previous => \(\{ target, sequence: \(previous\?\.sequence \?\? 0\) \+ 1 \}\)\)/);
  assert.match(detail, /<StreamSelector key=\{streamRequest.sequence\} target=\{streamRequest.target\}/);
  assert.match(detail, /episodeLabel=\{requestLabel\}/);
  assert.match(stream, /const \[open, setOpen\] = useState\(true\)/);
  assert.doesNotMatch(rail, /scrollToIndex|selectedIndex/);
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
  assert.match(detail, /Gesture\.Simultaneous\(Gesture\.Native\(\), edgeGesture\)/);
  assert.match(detail, /heroEdgeContentTranslation\(edgeStretch\.get\(\), android && edgeActive && !reducedMotion\)/);
  assert.match(detail, /heroEdgeZoomScale\(scrollY\.get\(\), edgeStretch\.get\(\), measuredArtworkHeight\.get\(\), android\)/);
  assert.match(detail, /blurActive=\{focused && !streamScreenVisible && !playback && !header.visibility.surfaceOpaque\}/);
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
