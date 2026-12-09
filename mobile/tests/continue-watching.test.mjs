import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { parseResumeItems, preferredResumeArtwork, titleResume, resumeArtwork, resumeArtworkCandidates, resumeCardLayout } from '../lib/continue-watching.ts';
import { episodeCardLayout } from '../lib/episode-card.ts';
import { createStreamClient } from '../lib/stream-api.ts';

const movie = { _id: 'tt123', type: 'movie', name: 'Movie', state: { timeOffset: 60000, duration: 120000 } };
const series = { _id: 'tt456', type: 'series', name: 'Series', removed: true, temp: true, state: { video_id: 'tt456:2:3', timeOffset: 30000, duration: 180000 } };

test('resume rows preserve exact episode, milliseconds and trusted artwork', () => {
  const [a, b] = parseResumeItems([movie, series]);
  assert.equal(a.position, 60);
  assert.equal(a.duration, 120);
  assert.equal(a.caption, undefined);
  assert.deepEqual(b.target, { type: 'series', id: 'tt456', season: 2, episode: 3 });
  assert.equal(b.caption, 'S2 • E3');
  assert.match(b.background, /background\/medium\/tt456/);
});

test('latest cleared record wins; invalid targets and removed titles are excluded', () => {
  assert.deepEqual(parseResumeItems([
    { ...movie, _mtime: '2025-01-01' },
    { ...movie, _mtime: '2026-01-01', state: { timeOffset: 0 } },
    { ...series, temp: false },
    { ...series, _id: 'tt789' },
  ]), []);
});

test('library request uses the current session and does not fetch for guests', async () => {
  let key = null;
  let calls = 0;
  const client = createStreamClient({ read: async () => key, write: async () => {}, clear: async () => {} }, async (url, init) => {
    calls++;
    assert.equal(url, 'https://api.strem.io/api/datastoreGet');
    assert.deepEqual(JSON.parse(init.body), { authKey: 'test', collection: 'libraryItem', ids: [], all: true });
    return { ok: true, status: 200, json: async () => ({ result: [movie] }) };
  });
  assert.deepEqual(await client.loadContinueWatching(), []);
  assert.equal(calls, 0);
  key = 'test';
  assert.equal((await client.loadContinueWatching())[0].position, 60);
  assert.equal(calls, 1);
});

test('progress writes preserve library membership and existing history, and clear completed offsets', async () => {
  const saved = [];
  const existing = { ...movie, removed: false, temp: false, state: { ...movie.state, watched: 'history', timesWatched: 3 } };
  const client = createStreamClient({ read: async () => 'test', write: async () => {}, clear: async () => {} }, async (url, init) => {
    const body = JSON.parse(init.body);
    if (url.endsWith('datastoreGet')) return { ok: true, status: 200, json: async () => ({ result: [existing] }) };
    saved.push(body.changes[0]);
    return { ok: true, status: 200, json: async () => ({ result: true }) };
  });
  const item = parseResumeItems([movie])[0];
  await client.saveResumePosition(item, item.target, 70, 120, false);
  await client.saveResumePosition(item, item.target, 120, 120, true);
  assert.equal(saved[0].state.timeOffset, 70000);
  assert.equal(saved[0].state.watched, 'history');
  assert.equal(saved[0].state.timesWatched, 3);
  assert.equal(saved[0].removed, false);
  assert.equal(saved[1].state.timeOffset, 0);
});

test('removing a card clears only its resume position and ignores a different episode', async () => {
  const saved = [];
  let stored = { ...series, removed: false, temp: false, state: { ...series.state, timesWatched: 2 } };
  const client = createStreamClient({ read: async () => 'test', write: async () => {}, clear: async () => {} }, async (url, init) => {
    const body = JSON.parse(init.body);
    if (url.endsWith('datastoreGet')) return { ok: true, status: 200, json: async () => ({ result: [stored] }) };
    saved.push(body.changes[0]);
    return { ok: true, status: 200, json: async () => ({ result: true }) };
  });
  const item = parseResumeItems([series])[0];
  assert.equal(await client.clearResumePosition(item), true);
  assert.equal(saved.length, 1);
  assert.equal(saved[0].state.timeOffset, 0);
  assert.equal(saved[0].state.timesWatched, 2);
  assert.equal(saved[0].state.video_id, series.state.video_id);
  assert.equal(saved[0].removed, false);
  assert.deepEqual(parseResumeItems([saved[0]]), []);
  stored = { ...stored, state: { ...stored.state, video_id: 'tt456:9:9' } };
  assert.equal(await client.clearResumePosition(item), false);
  assert.equal(saved.length, 1);
});

test('Continue Watching prefers textless artwork and falls back to ordinary backdrops', () => {
  const item = parseResumeItems([series])[0];
  const detail = { ...item, textlessBackdrop: 'https://image.tmdb.org/t/p/w1280/textless.jpg',
    background: 'https://image.tmdb.org/t/p/w1280/plain.jpg', logo: 'https://image.tmdb.org/t/p/original/logo.png' };
  assert.deepEqual(resumeArtwork(item, detail), { source: detail.textlessBackdrop, textless: true });
  assert.deepEqual(resumeArtwork(item, detail, [detail.textlessBackdrop]), { source: detail.background, textless: false });
  assert.equal(resumeArtwork(item).source, item.background);
  const cached = { ...item, textlessBackdrop: detail.textlessBackdrop };
  assert.equal(resumeArtwork(cached).source, detail.textlessBackdrop);
  assert.equal(resumeArtwork(cached, { ...detail, textlessBackdrop: 'https://image.tmdb.org/t/p/w1280/new.jpg' }).source, detail.textlessBackdrop);

});

test('resume artwork upgrades only to a textless backdrop and never downgrades a displayed textless one', () => {
  const ordinary = { source: 'ordinary', textless: false };
  const other = { source: 'other ordinary', textless: false };
  const textless = { source: 'textless', textless: true };
  const newTextless = { source: 'other textless', textless: true };
  assert.equal(preferredResumeArtwork(ordinary, undefined, []), ordinary);
  assert.equal(preferredResumeArtwork(other, ordinary, []), ordinary);
  assert.equal(preferredResumeArtwork(textless, ordinary, []), textless);
  assert.equal(preferredResumeArtwork(ordinary, textless, []), textless);
  assert.equal(preferredResumeArtwork(newTextless, textless, []), textless);
  assert.equal(preferredResumeArtwork(ordinary, textless, [textless.source]), ordinary);
});

test('resume artwork uses the same candidate set for retry and rendering', () => {
  const item = parseResumeItems([series])[0];
  const detail = { ...item, textlessBackdrop: 'https://image.tmdb.org/t/p/w1280/textless.jpg',
    background: 'https://image.tmdb.org/t/p/w1280/plain.jpg' };
  const candidates = resumeArtworkCandidates(item, detail);
  assert.equal(candidates[0], detail.textlessBackdrop);
  assert.ok(candidates.includes(item.background));
  assert.equal(new Set(candidates).size, candidates.length);
  assert.equal(resumeArtwork(item, detail, candidates).source, undefined);
  assert.equal(resumeArtwork(item, detail, candidates.slice(0, 1)).source, candidates[1]);
  const source = readFileSync(new URL('../components/home/continue-watching.tsx', import.meta.url), 'utf8');
  assert.match(source, /useExhaustedArtworkRetry\(item.type \+ ':' \+ item.id, candidates, failed, setFailed, !!current\)/);
});

test('fresh Continue Watching data survives focus changes and refreshes when progress invalidates it', async () => {
  const { QueryClient, QueryObserver } = await import('@tanstack/react-query');
  const { CONTINUE_WATCHING_STALE_MS, continueWatchingKey } = await import('../lib/continue-watching.ts');
  const client = new QueryClient();
  const items = parseResumeItems([movie]);
  let requests = 0;
  const options = { queryKey: continueWatchingKey, queryFn: async () => { requests++; return structuredClone(items); }, staleTime: CONTINUE_WATCHING_STALE_MS };
  await client.fetchQuery(options);
  const observer = new QueryObserver(client, { ...options, enabled: true });
  const unsubscribe = observer.subscribe(() => {});
  try {
    const original = observer.getCurrentResult().data;
    observer.setOptions({ ...options, enabled: false });
    observer.setOptions({ ...options, enabled: true });
    assert.equal(requests, 1);
    assert.equal(observer.getCurrentResult().data, original);
    observer.setOptions({ ...options, enabled: false });
    await client.invalidateQueries({ queryKey: continueWatchingKey });
    observer.setOptions({ ...options, enabled: true });
    await observer.refetch({ cancelRefetch: false });
    assert.equal(requests, 2);
    assert.equal(observer.getCurrentResult().data, original, 'unchanged resume rows retain their object identities');
  } finally { unsubscribe(); client.clear(); }
});


test('resume artwork keeps the previous image until textless replacement displays', () => {
  const source = readFileSync(new URL('../components/home/continue-watching.tsx', import.meta.url), 'utf8');
  assert.match(source, /const \[presented, setPresented\] = useState<ResumeArtwork>\(\)/);
  assert.match(source, /const current = presented\?\.source && !failed.includes\(presented.source\) \? presented.source : requested/);
  assert.match(source, /const layers = current \? \(pending \? \[current, pending\] : \[current\]\) : \[\]/);
  assert.match(source, /key=\{uri\}/);
  assert.match(source, /onBaseDisplayed=\{preview \? undefined : \(\) => \{ if \(uri === requested\) setPresented\(previous => previous\?\.source === uri \? previous : preferred\); \}\}/);
  assert.doesNotMatch(source, /displayedSource/);
});

test('resume card draws the title logo over the backdrop like the web card', () => {
  const source = readFileSync(new URL('../components/home/continue-watching.tsx', import.meta.url), 'utf8');
  assert.match(source, /useTitleLogoState\(detail\?\.logo \?\? item\.logo, heroLogoFallback\(item\.id\)\)/);
  assert.match(source, /const wordmarkSlot = \{ width: Math\.round\(width \* 0\.78\), height: Math\.round\(width \* 0\.2025\) \}/);
  assert.match(source, /logo \? <View style=\{WORDMARK_SHADOW\}><TitleWordmark logo=\{logo\}/);
  // Show the plain title only when no logo exists, or before any artwork loads.
  assert.match(source, /\(logoUnavailable \|\| !current\) && <Text[^>]+fallbackTitle/);
  assert.match(source, /titleOverlay: \{ \.\.\.StyleSheet\.absoluteFill, justifyContent: 'center', alignItems: 'center'/);

});

test('resume wordmarks use the shared late-arrival fade without replaying previews', () => {
  const source = readFileSync(new URL('../components/home/continue-watching.tsx', import.meta.url), 'utf8');
  assert.match(source, /const initialLogoUri = useRef\(logo\?\.uri\).current;/);
  assert.match(source, /const lateLogo = !initialLogoUri \|\| logo\?\.uri !== initialLogoUri;/);
  assert.match(source, /<TitleWordmark logo=\{logo\} key=\{logo.uri\}[^>]*reveal=\{preview \? false : 'new'\} revealArrival=\{!preview && lateLogo\}/);
});

test('resume card fits the full 16:9 backdrop including metadata and permits text growth', () => {
  const source = readFileSync(new URL('../components/home/continue-watching.tsx', import.meta.url), 'utf8');
  assert.match(source, /const backdropHeight = Math.round\(width \* 9 \/ 16\)/);
  assert.match(source, /style=\{StyleSheet\.flatten\(\[styles.card, \{ minHeight: backdropHeight \}\]\)\}/);
  assert.match(source, /titleArea: \{ flexGrow: 1 \}/);
  assert.match(source, /metadata: \{[^\n]*flexWrap: 'wrap'/);
});

test('wide iPad resume artwork is larger and leaves a preview of the next card', () => {
  for (const available of [720, 744, 768, 820, 834, 1024, 1133, 1180, 1194, 1366]) {
    const layout = resumeCardLayout(available, 1, true);
    assert.ok(layout.width > episodeCardLayout(available, 1).width);
    assert.ok(layout.width <= 360);
    assert.ok(2 * layout.width + layout.gap <= available - 2 * layout.gutter);
    const visible = available - layout.gutter;
    const fullCards = Math.floor((visible + layout.gap) / (layout.width + layout.gap));
    const peek = visible - fullCards * (layout.width + layout.gap);
    assert.ok(peek > 0 && peek < layout.width, `next card visible at ${available}`);
    assert.deepEqual(resumeCardLayout(available, 2, true), layout);
  }
  assert.equal(resumeCardLayout(820, 1, true).width, 321);
  assert.equal(resumeCardLayout(1194, 1, true).width, 360);
});

test('narrow iPad windows, phones and Android retain their previous resume widths', () => {
  for (const available of [320, 375, 430, 600, 719, 720, 834, 1366]) {
    const previous = episodeCardLayout(available, 1).width;
    assert.equal(resumeCardLayout(available, 1, false).width, previous);
    if (available < 720) assert.equal(resumeCardLayout(available, 1, true).width, previous);
  }
  const source = readFileSync(new URL('../components/home/continue-watching.tsx', import.meta.url), 'utf8');
  assert.match(source, /const isPad = Platform\.OS === 'ios' && Platform\.isPad/);
  assert.match(source, /resumeCardLayout\(available, fontScale, isPad\)/);
  assert.match(source, /itemWidth=\{cardWidth\} gap=\{gap\}/);
});

test('a title reads its own saved progress for the Resume button', () => {
  const rows = parseResumeItems([movie, series]);
  assert.deepEqual(titleResume(rows, 'movie', 'tt123'), { target: { id: 'tt123', type: 'movie' }, position: 60 });
  assert.deepEqual(titleResume(rows, 'series', 'tt456'), { target: { id: 'tt456', type: 'series', season: 2, episode: 3 }, position: 30 });
  assert.equal(titleResume(rows, 'series', 'tt123'), undefined, 'a movie row never resumes a show with the same id');
  assert.equal(titleResume(rows, 'movie', 'tt999'), undefined);
  assert.equal(titleResume(undefined, 'movie', 'tt123'), undefined);
  // A next-episode marker and specials are not progress to resume.
  const marker = parseResumeItems([{ ...series, state: { ...series.state, timeOffset: 500 } }]);
  assert.equal(titleResume(marker, 'series', 'tt456'), undefined);
  const special = parseResumeItems([{ ...series, state: { ...series.state, video_id: 'tt456:0:3' } }]);
  assert.equal(titleResume(special, 'series', 'tt456'), undefined);
});
