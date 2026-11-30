import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { parseResumeItems, preferredResumeArtwork, resumeArtwork, resumeArtworkCandidates } from '../lib/continue-watching.ts';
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

test('Continue Watching prefers English branded artwork and falls back to ordinary backdrops without separate logos', () => {
  const item = parseResumeItems([series])[0];
  const detail = { ...item, brandedBackdrop: 'https://image.tmdb.org/t/p/w1280/branded.jpg',
    background: 'https://image.tmdb.org/t/p/w1280/plain.jpg', logo: 'https://image.tmdb.org/t/p/original/logo.png' };
  assert.deepEqual(resumeArtwork(item, detail), { source: detail.brandedBackdrop, branded: true });
  assert.deepEqual(resumeArtwork(item, detail, [detail.brandedBackdrop]), { source: detail.background, branded: false });
  assert.equal(resumeArtwork(item).source, item.background);
  const cached = { ...item, brandedBackdrop: detail.brandedBackdrop };
  assert.equal(resumeArtwork(cached).source, detail.brandedBackdrop);
  assert.equal(resumeArtwork(cached, { ...detail, brandedBackdrop: 'https://image.tmdb.org/t/p/w1280/new.jpg' }).source, detail.brandedBackdrop);

});

test('resume artwork upgrades only to a branded backdrop and never downgrades a displayed branded one', () => {
  const ordinary = { source: 'ordinary', branded: false };
  const other = { source: 'other ordinary', branded: false };
  const branded = { source: 'branded', branded: true };
  const newBranded = { source: 'other branded', branded: true };
  assert.equal(preferredResumeArtwork(ordinary, undefined, []), ordinary);
  assert.equal(preferredResumeArtwork(other, ordinary, []), ordinary);
  assert.equal(preferredResumeArtwork(branded, ordinary, []), branded);
  assert.equal(preferredResumeArtwork(ordinary, branded, []), branded);
  assert.equal(preferredResumeArtwork(newBranded, branded, []), branded);
  assert.equal(preferredResumeArtwork(ordinary, branded, [branded.source]), ordinary);
});

test('resume artwork uses the same candidate set for retry and rendering', () => {
  const item = parseResumeItems([series])[0];
  const detail = { ...item, brandedBackdrop: 'https://image.tmdb.org/t/p/w1280/branded.jpg',
    background: 'https://image.tmdb.org/t/p/w1280/plain.jpg' };
  const candidates = resumeArtworkCandidates(item, detail);
  assert.equal(candidates[0], detail.brandedBackdrop);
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


test('resume artwork keeps the previous image until branded replacement displays', () => {
  const source = readFileSync(new URL('../components/home/continue-watching.tsx', import.meta.url), 'utf8');
  assert.match(source, /const \[presented, setPresented\] = useState<ResumeArtwork>\(\)/);
  assert.match(source, /const current = presented\?\.source && !failed.includes\(presented.source\) \? presented.source : requested/);
  assert.match(source, /const layers = current \? \(pending \? \[current, pending\] : \[current\]\) : \[\]/);
  assert.match(source, /key=\{uri\}/);
  assert.match(source, /onBaseDisplayed=\{\(\) => \{ if \(uri === requested\) setPresented\(previous => previous\?\.source === uri \? previous : preferred\); \}\}/);
  assert.match(source, /!current && <Text[^>]+fallbackTitle/);
  assert.doesNotMatch(source, /useTitleLogo|TitleWordmark|displayedSource/);

});

test('resume card fits the full 16:9 backdrop including metadata and permits text growth', () => {
  const source = readFileSync(new URL('../components/home/continue-watching.tsx', import.meta.url), 'utf8');
  assert.match(source, /const backdropHeight = Math.round\(width \* 9 \/ 16\)/);
  assert.match(source, /style=\{StyleSheet\.flatten\(\[styles.card, \{ minHeight: backdropHeight \}\]\)\}/);
  assert.match(source, /titleArea: \{ flexGrow: 1,/);
  assert.match(source, /metadata: \{[^\n]*flexWrap: 'wrap'/);
});
