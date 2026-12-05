import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { QueryClient, QueryObserver } from '@tanstack/react-query';
import { createPrefetchScheduler, rememberTitleSummary, selectPrefetchTitles, titleQueryOptions, titleSummaryKey } from '../lib/title-cache-core.ts';

const title = (id, type = 'movie', fields = {}) => ({ id, type, name: id, ...fields });
const turn = () => new Promise(resolve => setImmediate(resolve));

test('title wordmarks retain original artwork and share their decoded cache across themes', () => {
  const cache = readFileSync(new URL('../lib/title-cache.ts', import.meta.url), 'utf8');
  assert.match(cache, /const queryKey = \[\.\.\.LOGO_KEY, uri\] as const/);
  assert.doesNotMatch(cache, /tintColor/);
  assert.match(cache, /return \{ image, uri, cachedAtLoad, thumbhash, bounds: measured \?\? estimateWordmarkBounds\(thumbhash\) \}/);
  assert.match(cache, /const measured = await settleWithin\(measurement, cachedAtLoad \? 120 : 600\)/);
  for (const path of ['../components/home/home-hero.tsx', '../components/details/media-detail-screen.tsx']) {
    const screen = readFileSync(new URL(path, import.meta.url), 'utf8');
    const wordmark = screen.match(/logo (?:\?|&&) <TitleWordmark[^\n]+/);
    assert.ok(wordmark, path);
    assert.match(wordmark[0], /light=\{light\}/, path);
  }
  const renderer = readFileSync(new URL('../components/media/title-wordmark.tsx', import.meta.url), 'utf8');
  assert.doesNotMatch(renderer, /tintColor/);
  assert.match(renderer, /fitWordmarkInSlot\(slot.width, slot.height, logo.image.width \/ logo.image.height, titleLogoBounds\(logo\)/);
  assert.match(renderer, /source=\{Platform.OS === 'ios' \? uri : logo.image\}/);
});

test('prefetch selects only a bounded number of unique valid identities in priority order', () => {
  const a = title('tt1');
  const b = title('tt1', 'series');
  const c = title('tt2');
  assert.deepEqual(selectPrefetchTitles([a, a, title('invalid'), b, title('tmdb:1'), c, title('tt3')], 3), [a, b, c]);
  assert.deepEqual(selectPrefetchTitles([a, b], 0), []);
});

test('summary writes retain known artwork but do not overwrite full title metadata', () => {
  const client = new QueryClient();
  try {
    const summary = title('tt1', 'movie', { logo: 'https://images.metahub.space/logo/medium/tt1/img' });
    const full = { ...summary, description: 'Full metadata' };
    client.setQueryData(titleQueryOptions('movie', 'tt1').queryKey, full);
    rememberTitleSummary(client, summary);
    rememberTitleSummary(client, title('tt1', 'movie', { logo: undefined, year: 2020 }));
    assert.equal(client.getQueryData(titleSummaryKey('movie', 'tt1')).logo, summary.logo);
    assert.equal(client.getQueryData(titleSummaryKey('movie', 'tt1')).year, 2020);
    assert.equal(client.getQueryData(titleQueryOptions('movie', 'tt1').queryKey).description, 'Full metadata');
  } finally { client.clear(); }
});

test('one canonical title key deduplicates prefetch with an overlapping detail load and serves fresh cache', async () => {
  const client = new QueryClient();
  const originalFetch = globalThis.fetch;
  let requests = 0;
  globalThis.fetch = async () => {
    requests++;
    await turn();
    return new Response(JSON.stringify({ meta: title('tt1') }), { headers: { 'content-type': 'application/json' } });
  };
  try {
    const options = titleQueryOptions('movie', 'tt1');
    await Promise.all([client.prefetchQuery(options), client.fetchQuery(titleQueryOptions('movie', 'tt1'))]);
    assert.equal((await client.fetchQuery(options)).id, 'tt1');
    assert.equal(requests, 1);
    assert.notDeepEqual(options.queryKey, titleQueryOptions('movie', 'tt2').queryKey);
    assert.notDeepEqual(options.queryKey, titleQueryOptions('series', 'tt1').queryKey);
  } finally {
    globalThis.fetch = originalFetch;
    client.clear();
  }
});

test('switching metadata sources refreshes details and keeps Cinemeta episode data', async t => {
  const client = new QueryClient();
  t.after(() => client.clear());
  const id = 'tt123';
  const token = 'test-read-token';
  t.mock.method(globalThis, 'fetch', async (input, options) => {
    const url = new URL(input);
    let body;
    if (url.hostname === 'v3-cinemeta.strem.io') {
      assert.equal(new Headers(options.headers).has('Authorization'), false);
      body = { meta: title(id, 'series', {
        name: 'Cinemeta title', imdbRating: '7.8', videos: [{ season: 1, episode: 2, title: 'Second episode' }],
      }) };
    } else {
      assert.equal(url.hostname, 'api.themoviedb.org');
      assert.equal(new Headers(options.headers).get('Authorization'), `Bearer ${token}`);
      body = url.pathname.startsWith('/3/find/')
        ? { tv_results: [{ id: 456 }] }
        : { id: 456, name: 'TMDB title', overview: 'TMDB description' };
    }
    return Response.json(body);
  });
  const cinemeta = titleQueryOptions('series', id);
  const tmdb = titleQueryOptions('series', id, { titleRevision: 1, tmdbToken: token });
  assert.equal((await client.fetchQuery(cinemeta)).name, 'Cinemeta title');
  const detail = await client.fetchQuery(tmdb);
  assert.equal(detail.name, 'TMDB title');
  assert.equal(detail.description, 'TMDB description');
  assert.equal(detail.imdbRating, '7.8');
  assert.equal(detail.episodes[0].id, `${id}:1:2`);
  assert.equal((await client.fetchQuery(titleQueryOptions('series', id, { titleRevision: 2 }))).name, 'Cinemeta title');
  assert.equal(JSON.stringify(tmdb.queryKey).includes(token), false);
});

test('title lookup falls back to Cinemeta when TMDB is unavailable', async t => {
  const client = new QueryClient();
  t.after(() => client.clear());
  t.mock.method(globalThis, 'fetch', async input => {
    if (new URL(input).hostname === 'api.themoviedb.org') return new Response(null, { status: 503 });
    return Response.json({ meta: title('tt123', 'movie', { name: 'Cinemeta fallback' }) });
  });
  const detail = await client.fetchQuery(titleQueryOptions('movie', 'tt123', { titleRevision: 1, tmdbToken: 'test-token' }));
  assert.equal(detail.name, 'Cinemeta fallback');
});

test('prefetch queue bounds running work, shares overlapping requests and removes obsolete pending items', async () => {
  const started = [];
  const finish = new Map();
  const schedule = createPrefetchScheduler(item => item, item => new Promise(resolve => {
    started.push(item);
    finish.set(item, resolve);
  }));
  const cancel = schedule(['a', 'b', 'c', 'd']);
  const cancelOther = schedule(['a', 'c', 'e']);
  await turn();
  assert.deepEqual(started, ['a', 'b']);
  cancel();
  finish.get('a')();
  await turn();
  assert.deepEqual(started, ['a', 'b', 'c']);
  cancelOther();
  finish.get('b')();
  finish.get('c')();
  await turn();
  assert.deepEqual(started, ['a', 'b', 'c']);
});

test('focused Home prefetches every hero with its actual carousel URL and releases queued work on exit', () => {
  const hero = readFileSync(new URL('../components/home/home-hero.tsx', import.meta.url), 'utf8');
  const cache = readFileSync(new URL('../lib/title-cache.ts', import.meta.url), 'utf8');
  assert.match(hero, /useTitlePrefetch\(focused \? items : \[\], items.length, 'carousel'\)/);
  assert.match(cache, /heroArtworkCandidates\(summary, Platform.OS === 'android'\)/);
  assert.match(cache, /warmBackdrop\(client, heroArtworkCandidates/);
  assert.match(cache, /warmLogo\(client, summary.logo, usage === 'carousel' \? heroLogoFallback\(summary.id\)/);
  assert.match(cache, /item.logo !== summary.logo \? warmLogo\(client, item.logo,/);
});

test('every hero job takes priority over pending catalog work without exceeding the queue limit', async () => {
  const started = [];
  const finish = new Map();
  const schedule = createPrefetchScheduler(item => item, item => new Promise(resolve => {
    started.push(item);
    finish.set(item, resolve);
  }), 2, item => item.startsWith('hero') ? 1 : 0);
  const cancelCatalog = schedule(['catalog-1', 'catalog-2', 'catalog-3']);
  const heroes = Array.from({ length: 6 }, (_, index) => `hero-${index + 1}`);
  const cancelHero = schedule(heroes);
  await turn();
  assert.deepEqual(started, ['catalog-1', 'catalog-2']);
  finish.get('catalog-1')();
  await turn();
  for (const hero of heroes) {
    assert.equal(started.at(-1), hero);
    finish.get(hero)();
    await turn();
  }
  assert.equal(started.at(-1), 'catalog-3');
  finish.get('catalog-2')();
  finish.get('catalog-3')();
  await turn();
  cancelHero();
  cancelCatalog();
});


test('hero logos retry native load errors, use independent fallback art, and retain the decoded URI', () => {
  const cache = readFileSync(new URL('../lib/title-cache.ts', import.meta.url), 'utf8');
  const hero = readFileSync(new URL('../components/home/home-hero.tsx', import.meta.url), 'utf8');
  const options = cache.slice(cache.indexOf('function logoQueryOptions'), cache.indexOf('function pruneInactiveLogos'));
  assert.match(options, /throw new Error\('Title logo unavailable'\)/);
  assert.match(options, /retry: 2/);
  assert.match(options, /return \{ image, uri, cachedAtLoad, thumbhash/);
  assert.match(cache, /query.isError \|\| query.data === null/);
  assert.match(cache, /const logo = query.data \?\? fallback.data/);
  assert.match(hero, /useTitleLogoState\(presentedLogo\?\.uri \?\? item.logo, heroLogoFallback\(item.id\)\)/);
  assert.match(hero, /uri=\{logo.uri \?\? item.logo\}/);
  assert.match(hero, /const logo = presentedLogo \?\? decodedLogo/);
  assert.match(hero, /if \(decodedLogo && !presentedLogo\) setPresentedLogo\(decodedLogo\)/);
  assert.match(hero, /<Wordmark key=\{mediaKey\(item\)\}/);
  assert.match(hero, /revealArrival=\{lateArrival\}/);
  assert.match(hero, /!logo && unavailable/);
  assert.doesNotMatch(hero.slice(hero.indexOf('function Wordmark'), hero.indexOf('function HeroMetadata')), /setTimeout/);
  assert.match(cache, /!logo && primaryExhausted && \(!hasAlternate \|\| fallback.isError \|\| fallback.data === null\)/);
});


test('a tapped title remains identifiable while a cold detail request is pending', async t => {
  const client = new QueryClient();
  const summary = title('tt123', 'movie', { name: 'Known movie', year: 2020 });
  rememberTitleSummary(client, summary);
  let finish;
  const response = new Promise(resolve => { finish = resolve; });
  t.mock.method(globalThis, 'fetch', () => response);
  const observer = new QueryObserver(client, {
    ...titleQueryOptions('movie', summary.id),
    placeholderData: client.getQueryData(titleSummaryKey('movie', summary.id)),
  });
  const unsubscribe = observer.subscribe(() => {});
  try {
    assert.equal(observer.getCurrentResult().isFetching, true);
    assert.equal(observer.getCurrentResult().isPlaceholderData, true);
    assert.equal(observer.getCurrentResult().data.name, 'Known movie');
    const full = client.fetchQuery(titleQueryOptions('movie', summary.id));
    finish(Response.json({ meta: { ...summary, description: 'Loaded description' } }));
    await full;
    assert.equal(observer.getCurrentResult().isPlaceholderData, false);
    assert.equal(observer.getCurrentResult().data.description, 'Loaded description');
  } finally { unsubscribe(); client.clear(); }
});
