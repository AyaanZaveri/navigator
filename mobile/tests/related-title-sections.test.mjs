import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { loadTMDBMovieCollection, loadTMDBRecommendations } from '../lib/metadata-api.ts';
import { loadRelatedTitles } from '../lib/home-api.ts';

const json = (data, status = 200) => new Response(JSON.stringify(data), {
  status, headers: { 'content-type': 'application/json' },
});
const title = (id, extra = {}) => ({ id, title: `Movie ${id}`, name: `Show ${id}`, poster_path: '/poster.jpg', backdrop_path: '/still.jpg', ...extra });
const source = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8');

test('TMDB recommendations preserve ranks and contain only valid IMDb title routes', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async (url, init) => {
    const request = new URL(url);
    assert.equal(request.origin, 'https://api.themoviedb.org');
    assert.equal(init.headers.Authorization, 'Bearer read-token');
    assert.equal(request.searchParams.has('token'), false);
    if (request.pathname === '/3/tv/10/recommendations') {
      return json({ results: [title(10), title(21), title(21), title(22, { adult: true }), title(23), title(24), title(25), title(-1)] });
    }
    const id = Number(/\/tv\/(\d+)\/external_ids/.exec(request.pathname)?.[1]);
    // A provider response for another title and a missing IMDb ID cannot open routes.
    if (id === 23) return json({ id: 999, imdb_id: 'tt23' });
    if (id === 24) return json({ id, imdb_id: null });
    if (id === 25) return json({ id, imdb_id: 'tt25' });
    assert.equal(id, 21);
    return json({ id, imdb_id: 'tt21' });
  });
  const related = await loadTMDBRecommendations({ id: 'tt10', type: 'series', tmdbId: 10 }, 'read-token');
  assert.deepEqual(related.map(item => [item.type, item.id, item.tmdbId]), [['series', 'tt21', 21], ['series', 'tt25', 25]]);
  assert.equal(fetch.mock.callCount(), 5);
});

test('Cinemeta fallback excludes the current title and remains the default recommendation source', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async (url, init) => {
    const request = new URL(url);
    if (request.origin === 'https://api.themoviedb.org') return json({}, 503);
    assert.equal(request.origin, 'https://cinemeta-catalogs.strem.io');
    assert.equal(init.headers.Authorization, undefined);
    return json({ metas: ['tt1', 'tt2', 'tt3', 'tt4'].map(id => ({ id, type: 'movie', name: id })) });
  });
  const item = { id: 'tt1', type: 'movie', tmdbId: 1 };
  assert.deepEqual((await loadRelatedTitles(item, undefined, undefined, 2)).map(item => item.id), ['tt2', 'tt3']);
  assert.equal(fetch.mock.callCount(), 1);
  assert.deepEqual((await loadRelatedTitles(item, undefined, 'read-token', 2)).map(item => item.id), ['tt2', 'tt3']);
  assert.equal(fetch.mock.callCount(), 3);
});

test('movie collections omit the current movie, keep release order, and rank title-bearing English artwork', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async (url, init) => {
    const request = new URL(url);
    assert.equal(init.headers.Authorization, 'Bearer read-token');
    if (request.pathname === '/3/find/tt1') {
      assert.equal(request.searchParams.get('external_source'), 'imdb_id');
      return json({ movie_results: [title(1)] });
    }
    if (request.pathname === '/3/movie/1') return json({ id: 1, belongs_to_collection: { id: 9 } });
    if (request.pathname === '/3/collection/9') return json({ id: 9, name: 'The Collection', parts: [
      title(3, { release_date: '2022-01-01' }),
      title(2, { release_date: '2018-01-01' }),
      title(1, { release_date: '2020-01-01' }),
      title(5, { adult: true }), title(3),
    ] });
    if (request.pathname === '/3/movie/2/images') return json({ backdrops: [
      { file_path: '/textless.jpg', iso_639_1: null, vote_average: 10 },
      { file_path: '/lower.jpg', iso_639_1: 'en', vote_average: 5 },
      { file_path: '/english.jpg', iso_639_1: 'en', vote_average: 8, vote_count: 20, width: 1920 },
      { file_path: '/small.jpg', iso_639_1: 'en', vote_average: 8, vote_count: 20, width: 780 },
    ] });
    if (request.pathname === '/3/movie/3/images') return json({}, 503);
    const id = Number(/\/movie\/(\d+)\/external_ids/.exec(request.pathname)?.[1]);
    assert.ok(id === 2 || id === 3, request.pathname);
    return json({ id, imdb_id: `tt${id}` });
  });
  const collection = await loadTMDBMovieCollection({ type: 'movie', id: 'tt1' }, 'read-token');
  assert.equal(collection.name, 'The Collection');
  assert.deepEqual(collection.parts.map(part => [part.item.id, part.backdrop]), [
    ['tt2', 'https://image.tmdb.org/t/p/w780/english.jpg'], ['tt3', undefined],
  ]);
  assert.equal(collection.parts[1].item.background, 'https://image.tmdb.org/t/p/w1280/still.jpg');
  assert.equal(fetch.mock.callCount(), 7);
});

test('series and movies outside a collection have no collection rail', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async () => json({ id: 1, belongs_to_collection: null }));
  assert.equal(await loadTMDBMovieCollection({ type: 'series', id: 'tt1' }, 'read-token'), null);
  assert.equal(fetch.mock.callCount(), 0);
  assert.equal(await loadTMDBMovieCollection({ type: 'movie', id: 'tt1', tmdbId: 1 }, 'read-token'), null);
  assert.equal(fetch.mock.callCount(), 1);
});

test('related rails defer provider work, cache navigation summaries and reuse the long-press card', () => {
  const sections = source('components/details/related-title-sections.tsx');
  const card = source('components/media/media-card.tsx');
  const artwork = source('components/media/artwork-image.tsx');
  assert.match(sections, /settings.provider === 'tmdb' \? settings.tmdbToken : undefined/);
  assert.match(sections, /enabled && settings.status !== 'loading'/);
  assert.match(sections, /enabled: ready && item.type === 'movie' && !!collectionToken/);
  assert.match(sections, /queryKey: \['title-recommendations', item.type, item.id, settings.titleRevision\]/);
  assert.match(sections, /const collectionToken = settings.tmdbToken/);
  assert.match(sections, /queryKey: \['movie-collection', item.id, settings.tmdbRevision\]/);
  const settings = source('lib/metadata-settings.ts');
  assert.match(settings, /tmdbRevision: persisted\?.tmdbRevision \?\? settings.tmdbRevision \+ Number\(tmdbToken !== settings.tmdbToken\)/);
  assert.match(settings, /tmdbRevision: settings.tmdbRevision \+ Number\(tmdbToken !== settings.tmdbToken\)/);
  assert.match(sections, /rememberTitleSummary\(queryClient, title\)/);
  assert.match(sections, /<MediaCard item=\{card.item\}[^>]+landscape=\{landscape\}/);
  assert.match(sections, /name="More like this"/);
  assert.match(sections, /name=\{collection.data!.name\} cards=\{parts\} landscape/);
  assert.match(card, /useCardMenuPress\(/);
  assert.match(card, /<CardLink href=\{href\} actions=\{actions\}/);
  assert.match(card, /landscape: \{ aspectRatio: 16 \/ 9/);
  assert.match(card, /const artworkStyle = landscape \? styles.landscape : styles.poster/);
  assert.match(artwork, /contentFit=\{landscape && !primary.includes\(source\) \? 'contain' : 'cover'\}/);
});
