import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  loadRottenTomatoesRating, loadTMDBSeasonFacts, loadTMDBSeriesCast, loadTMDBTitle, loadTMDBHomeHero, loadTMDBHomeRow, loadTMDBPoster, TMDB_HOME_FEEDS, validateMDBListKey, validateTMDBToken,
} from '../lib/metadata-api.ts';

const json = (data, status = 200) => new Response(JSON.stringify(data), {
  status, headers: { 'content-type': 'application/json' },
});

test('TMDB movie details keep the IMDb identity and use TMDB artwork, credits and certification', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async (url, init) => {
    const request = new URL(url);
    assert.equal(request.origin, 'https://api.themoviedb.org');
    assert.equal(init.headers.Authorization, 'Bearer read-token');
    assert.equal(init.redirect, 'error');
    assert.equal(init.credentials, 'omit');
    if (request.pathname === '/3/find/tt123') {
      assert.equal(request.searchParams.get('external_source'), 'imdb_id');
      return json({ movie_results: [null, { id: 4 }], tv_results: [{ id: 7 }] });
    }
    assert.equal(request.pathname, '/3/movie/4');
    assert.equal(request.searchParams.get('append_to_response'), 'credits,images,external_ids,release_dates');
    assert.equal(request.searchParams.get('include_image_language'), 'en,null');
    return json({
      id: 4,
      imdb_id: 'tt123',
      title: 'Movie name',
      overview: 'Description',
      release_date: '2025-10-10',
      runtime: 114,
      vote_average: 8,
      poster_path: '/poster.jpg',
      backdrop_path: 'https://example.com/backdrop.jpg',
      genres: [{ name: 'Drama' }],
      production_companies: [
        { id: 51, name: 'First Studio', logo_path: '/studio.png' },
        { id: 52, name: 'Second Studio', logo_path: null },
        { id: 51, name: 'Duplicate Studio', logo_path: '/duplicate.png' },
        { id: 53, name: 'Third Studio', logo_path: 'https://example.com/private.png' },
        { id: 0, name: 'Invalid Studio' },
      ],
      images: { backdrops: [
        { iso_639_1: null, file_path: '/neutral.jpg' },
        { iso_639_1: 'fr', file_path: '/french.jpg' },
        { iso_639_1: 'en', file_path: '/branded.jpg' },
      ], logos: [
        { iso_639_1: null, file_path: '/neutral.png' },
        { iso_639_1: 'en', file_path: '/english.svg' },
      ] },
      credits: {
        cast: [{ id: 50, name: 'Actor', character: 'Character', profile_path: '/actor.jpg' }],
        crew: [{ name: 'Director', job: 'Director' }, { name: 'Writer', job: 'Screenplay' }],
      },
      release_dates: { results: [
        { iso_3166_1: 'CA', release_dates: [{ certification: 'PG', type: 3 }] },
        { iso_3166_1: 'US', release_dates: [{ certification: 'R', type: 4 }, { certification: 'PG-13', type: 3 }] },
      ] },
    });
  });

  const result = await loadTMDBTitle('movie', 'tt123', 'read-token');
  assert.equal(fetch.mock.callCount(), 2);
  assert.equal(result.id, 'tt123');
  assert.equal(result.name, 'Movie name');
  assert.equal(result.description, 'Description');
  assert.equal(result.released, '2025-10-10');
  assert.equal(result.year, 2025);
  assert.equal(result.runtime, '114 min');
  assert.equal(result.contentRating, 'PG-13');
  assert.equal(result.poster, 'https://image.tmdb.org/t/p/w500/poster.jpg');
  assert.equal(result.background, undefined);
  assert.equal(result.brandedBackdrop, 'https://image.tmdb.org/t/p/w1280/branded.jpg');
  assert.equal(result.textlessBackdrop, 'https://image.tmdb.org/t/p/w1280/neutral.jpg');
  assert.equal(result.logo, 'https://image.tmdb.org/t/p/original/english.svg');
  assert.deepEqual(result.genres, ['Drama']);
  assert.equal(result.productionCompanies, undefined);
  assert.equal(result.networks, undefined);
  assert.deepEqual(result.castMembers, [{
    id: '50', name: 'Actor', role: 'Character', image: 'https://image.tmdb.org/t/p/w185/actor.jpg',
  }]);
  assert.deepEqual(result.director, ['Director']);
  assert.deepEqual(result.writer, ['Writer']);
  assert.equal(result.imdbRating, undefined);
});

test('TMDB separates a localized default backdrop from neutral backdrop candidates', async (t) => {
  t.mock.method(globalThis, 'fetch', async url => {
    const request = new URL(url);
    if (request.pathname === '/3/find/tt123') return json({ movie_results: [{ id: 4 }], tv_results: [] });
    return json({ id: 4, imdb_id: 'tt123', title: 'Movie name', backdrop_path: '/localized.jpg', images: { backdrops: [
      { iso_639_1: 'en', file_path: '/first.jpg' },
      { iso_639_1: 'en', file_path: '/localized.jpg', vote_average: 10 },
      { file_path: '/unknown.jpg', vote_average: 10 },
      { iso_639_1: null, file_path: '/lower-average.jpg', vote_average: 7, vote_count: 100, width: 3840 },
      { iso_639_1: null, file_path: '/lower-count.jpg', vote_average: 8, vote_count: 1, width: 3840 },
      { iso_639_1: null, file_path: '/narrower.jpg', vote_average: 8, vote_count: 10, width: 1280 },
      { iso_639_1: null, file_path: '/neutral.jpg', vote_average: 8, vote_count: 10, width: 1920 },
      { iso_639_1: null, file_path: '/same-score-later.jpg', vote_average: 8, vote_count: 10, width: 1920 },
      { iso_639_1: null, file_path: '/not-raster.svg', vote_average: 10 },
    ] } });
  });
  const result = await loadTMDBTitle('movie', 'tt123', 'read-token');
  assert.equal(result.background, 'https://image.tmdb.org/t/p/w1280/localized.jpg');
  assert.equal(result.brandedBackdrop, result.background);
  assert.equal(result.textlessBackdrop, 'https://image.tmdb.org/t/p/w1280/neutral.jpg');
});

test('TMDB series details require the matching title and leave Cinemeta episode data available', async (t) => {
  let imdb = 'tt456';
  const fetch = t.mock.method(globalThis, 'fetch', async (url) => {
    const request = new URL(url);
    if (request.pathname === '/3/find/tt456') return json({ tv_results: [{ id: 7 }], movie_results: [{ id: 4 }] });
    assert.equal(request.pathname, '/3/tv/7');
    assert.equal(request.searchParams.get('append_to_response'), 'credits,images,external_ids,content_ratings');
    return json({
      id: 7,
      external_ids: { imdb_id: imdb },
      name: 'Series name',
      networks: [{ id: 8, name: 'Network', logo_path: '/network.png' }],
      episode_run_time: [0, 30],
      seasons: [{ season_number: 1, episode_count: 3 }],
      content_ratings: { results: [{ iso_3166_1: 'US', rating: 'TV-PG' }] },
    });
  });

  const result = await loadTMDBTitle('series', 'tt456', 'read-token');
  assert.equal(result.id, 'tt456');
  assert.equal(result.name, 'Series name');
  assert.deepEqual(result.networks, [{ id: '8', name: 'Network', logo: 'https://image.tmdb.org/t/p/w300/network.png' }]);
  assert.equal(result.runtime, '30 min');
  assert.equal(result.contentRating, 'TV-PG');
  assert.equal(result.seasons, undefined);
  assert.equal(result.episodes, undefined);
  imdb = 'tt999';
  assert.equal(await loadTMDBTitle('series', 'tt456', 'read-token'), undefined);
  assert.equal(await loadTMDBTitle('series', 'tmdb:7', 'read-token'), undefined);
  assert.equal(fetch.mock.callCount(), 4);
});

test('MDBList accepts zero for the critics score and rejects an audience score or a mismatched title', async (t) => {
  const payload = {
    type: 'show',
    ids: { imdb: 'tt123' },
    ratings: [{ source: 'tomatoesaudience', value: 85 }, { source: 'tomatoes', value: 0 }],
  };
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    const request = new URL(url);
    assert.equal(request.origin, 'https://api.mdblist.com');
    assert.equal(request.pathname, '/imdb/show/tt123');
    assert.equal(request.searchParams.get('apikey'), 'key+&value');
    assert.equal(init.headers.Authorization, undefined);
    assert.equal(init.redirect, 'error');
    return json(payload);
  });

  assert.equal(await loadRottenTomatoesRating('series', 'tt123', 'key+&value'), 0);
  payload.ratings[1].value = 101;
  assert.equal(await loadRottenTomatoesRating('series', 'tt123', 'key+&value'), undefined);
  payload.ratings[1].value = 70;
  payload.ids.imdb = 'tt555';
  assert.equal(await loadRottenTomatoesRating('series', 'tt123', 'key+&value'), undefined);
  payload.ids.imdb = 'tt123';
  payload.ratings.pop();
  assert.equal(await loadRottenTomatoesRating('series', 'tt123', 'key+&value'), undefined);
});

test('provider validation covers rejection, recovery and sanitized network errors', async (t) => {
  let mode = 'reject';
  const fetch = t.mock.method(globalThis, 'fetch', async (url, init) => {
    assert.equal(init.redirect, 'error');
    if (mode === 'network') throw new Error(`Raw network error for ${url}`);
    if (url === 'https://api.themoviedb.org/3/authentication') {
      assert.equal(init.headers.Authorization, 'Bearer read-token');
      return mode === 'reject' ? json({ status_message: 'read-token' }, 401) : json({ success: true });
    }
    assert.equal(url, 'https://api.mdblist.com/user?apikey=private-key');
    return mode === 'reject' ? json({ success: false, error: 'private-key' }) : json({ user_name: 'Example' });
  });

  await assert.rejects(validateTMDBToken('read-token'), { message: 'TMDB did not accept this read access token.' });
  await assert.rejects(validateMDBListKey('private-key'), { message: 'MDBList did not accept this API key.' });
  mode = 'accept';
  await validateTMDBToken('  read-token  ');
  await validateMDBListKey('  private-key  ');
  mode = 'network';
  await assert.rejects(validateMDBListKey('private-key'), { message: 'Could not reach MDBList. Check your connection and try again.' });
  await assert.rejects(validateTMDBToken('Bearer read-token'), { message: 'Enter your TMDB read access token.' });
  assert.equal(fetch.mock.callCount(), 5);
});

test('cancelling TMDB stops the in-flight lookup before it fetches details', async (t) => {
  const controller = new AbortController();
  const fetch = t.mock.method(globalThis, 'fetch', (_url, { signal }) => new Promise((_resolve, reject) => {
    signal.addEventListener('abort', () => reject(new Error('fetch aborted')), { once: true });
  }));
  const result = loadTMDBTitle('movie', 'tt123', 'read-token', controller.signal);
  controller.abort();
  await assert.rejects(result, { message: 'TMDB request was cancelled.' });
  assert.equal(fetch.mock.callCount(), 1);
});


test('TMDB Home mirrors all six web feeds and resolves ordered IMDb identities for native playback', async t => {
  const requests = [];
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    const request = new URL(url);
    assert.equal(request.origin, 'https://api.themoviedb.org');
    assert.equal(init.headers.Authorization, 'Bearer read-token');
    assert.equal(init.credentials, 'omit');
    requests.push(request);
    if (request.pathname.endsWith('/external_ids')) {
      const id = Number(request.pathname.split('/').at(-2));
      return json({ id, imdb_id: id === 903 ? null : `tt${id}` });
    }
    return json({ results: [
      { id: 901, title: 'First movie', name: 'First show', poster_path: '/poster.jpg', backdrop_path: '/backdrop.jpg', release_date: '2024-01-01', first_air_date: '2024-01-01' },
      { id: 902, title: 'Second movie', name: 'Second show' },
      { id: 903, title: 'No IMDb identity', name: 'No IMDb identity' },
      { id: 904, title: 'Adult title', adult: true },
      { id: 901, title: 'Duplicate', name: 'Duplicate' },
    ] });
  });
  const sections = await Promise.all(TMDB_HOME_FEEDS.map(feed => loadTMDBHomeRow(feed, 'read-token')));
  assert.deepEqual(sections.map(row => row.sectionName), ['Trending movies', 'Trending TV shows', 'Popular on Netflix • Movies • US', 'Popular on Netflix • TV Shows • US', 'Top-rated movies', 'Top-rated TV shows']);
  assert.deepEqual(requests.filter(url => !url.pathname.endsWith('/external_ids')).map(url => url.pathname), ['/3/trending/movie/week', '/3/trending/tv/week', '/3/discover/movie', '/3/discover/tv', '/3/movie/top_rated', '/3/tv/top_rated']);
  for (const url of requests.filter(url => url.pathname.includes('/discover/'))) {
    assert.equal(url.searchParams.get('with_watch_providers'), '8');
    assert.equal(url.searchParams.get('watch_region'), 'US');
    assert.equal(url.searchParams.get('with_watch_monetization_types'), 'flatrate');
    assert.equal(url.searchParams.get('sort_by'), 'popularity.desc');
  }
  for (const section of sections) {
    assert.deepEqual(section.mediaItems.map(item => item.id), ['tt901', 'tt902']);
    assert.equal(section.mediaItems[0].poster, 'https://image.tmdb.org/t/p/w500/poster.jpg');
    assert.equal(section.mediaItems[0].year, 2024);
  }
  assert.equal(sections[1].mediaItems[0].type, 'series');
  assert.ok(!requests.some(url => url.pathname.includes('/904/')));
});

test('TMDB Home retains valid titles when a different IMDb lookup fails', async t => {
  t.mock.method(globalThis, 'fetch', async url => {
    if (url.includes('external_ids')) return url.includes('/911/') ? json({}, 503) : json({ id: 912, imdb_id: 'tt912' });
    return json({ results: [{ id: 911, title: 'Unavailable' }, { id: 912, title: 'Available' }] });
  });
  const section = await loadTMDBHomeRow(TMDB_HOME_FEEDS[0], 'read-token');
  assert.deepEqual(section.mediaItems.map(item => item.id), ['tt912']);
});

test('TMDB poster recovery uses a public image from the matching media type', async t => {
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    assert.equal(url, 'https://api.themoviedb.org/3/find/tt123?external_source=imdb_id');
    assert.equal(init.headers.Authorization, 'Bearer read-token');
    return json({ movie_results: [{ id: 1, poster_path: '/movie.jpg' }], tv_results: [{ id: 2, poster_path: '/tv.jpg' }] });
  });
  assert.equal(await loadTMDBPoster('series', 'tt123', 'read-token'), 'https://image.tmdb.org/t/p/w500/tv.jpg');
});


test('TMDB hero uses the web watch-availability catalogs and interleaves only released, eligible titles', async t => {
  const today = '2026-11-28';
  const requests = [];
  const candidate = (id, extra = {}) => ({
    id, title: `Movie ${id}`, name: `Show ${id}`, vote_count: 30, backdrop_path: '/background.jpg',
    release_date: today, first_air_date: today, ...extra,
  });
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    const request = new URL(url);
    assert.equal(init.headers.Authorization, 'Bearer read-token');
    requests.push(request);
    if (request.pathname.endsWith('/external_ids')) {
      const id = Number(request.pathname.split('/').at(-2));
      return json({ id, imdb_id: id === 108 ? null : `tt${id}` });
    }
    const movie = request.pathname === '/3/discover/movie';
    assert.ok(movie || request.pathname === '/3/discover/tv');
    assert.equal(request.searchParams.get('watch_region'), 'US');
    assert.equal(request.searchParams.get('with_watch_monetization_types'), 'flatrate|free|ads');
    assert.equal(request.searchParams.get('sort_by'), 'popularity.desc');
    assert.equal(request.searchParams.get('vote_count.gte'), '30');
    assert.equal(request.searchParams.get('include_adult'), 'false');
    assert.equal(request.searchParams.get(movie ? 'primary_release_date.lte' : 'first_air_date.lte'), today);
    assert.equal(request.searchParams.has('with_watch_providers'), false);
    return json({ results: movie ? [
      candidate(101, { release_date: '2026-11-29' }),
      candidate(102, { release_date: '2026-02-30' }),
      candidate(103, { release_date: '' }),
      candidate(104, { vote_count: 29 }),
      candidate(105, { adult: true }),
      candidate(106, { backdrop_path: null }),
      candidate(107, { backdrop_path: 'https://invalid.example/a.jpg' }),
      candidate(108), // no IMDb ID; use the next result
      candidate(109), candidate(110), candidate(111), candidate(112),
    ] : [candidate(201), candidate(202), candidate(203), candidate(204)] });
  });
  const featured = await loadTMDBHomeHero('read-token', undefined, today);
  assert.deepEqual(featured.map(item => item.id), ['tt109', 'tt201', 'tt110', 'tt202', 'tt111', 'tt203']);
  assert.deepEqual(featured.map(item => item.type), ['movie', 'series', 'movie', 'series', 'movie', 'series']);
  assert.deepEqual(requests.filter(url => url.pathname.endsWith('/external_ids')).map(url => Number(url.pathname.split('/').at(-2))).sort((a, b) => a - b), [108, 109, 110, 111, 201, 202, 203]);
});

test('TMDB hero fills six slots from the working feed if the other is unavailable', async t => {
  t.mock.method(globalThis, 'fetch', async url => {
    const request = new URL(url);
    if (request.pathname === '/3/discover/movie') return json({}, 503);
    if (request.pathname === '/3/discover/tv') return json({ results: Array.from({ length: 8 }, (_, i) => ({
      id: 300 + i, name: `Show ${i}`, vote_count: 31, backdrop_path: '/background.jpg', first_air_date: '2026-01-01',
    })) });
    const id = Number(request.pathname.split('/').at(-2));
    return json({ id, imdb_id: `tt${id}` });
  });
  const featured = await loadTMDBHomeHero('read-token', undefined, '2026-11-28');
  assert.deepEqual(featured.map(item => item.id), ['tt300', 'tt301', 'tt302', 'tt303', 'tt304', 'tt305']);
  assert.ok(featured.every(item => item.type === 'series'));
});

test('TMDB hero reports a failure if both feeds are unavailable', async t => {
  t.mock.method(globalThis, 'fetch', async () => json({}, 503));
  await assert.rejects(loadTMDBHomeHero('read-token'), /TMDB featured titles are unavailable/);
});


test('TMDB season enrichment returns episode-specific runtimes and ratings with one request', async t => {
  const fetch = t.mock.method(globalThis, 'fetch', async (url, init) => {
    assert.equal(url, 'https://api.themoviedb.org/3/tv/42/season/1?language=en-US');
    assert.equal(init.headers.Authorization, 'Bearer read-token');
    return json({ season_number: 1, episodes: [
      { season_number: 1, episode_number: 1, runtime: 48, vote_count: 10, vote_average: 8.6 },
      { season_number: 1, episode_number: 2, runtime: 0, vote_count: 0, vote_average: 9 },
      { season_number: 2, episode_number: 1, runtime: 99, vote_count: 10, vote_average: 9.9 },
    ] });
  });
  assert.deepEqual(await loadTMDBSeasonFacts(42, 1, 'read-token'), { 1: { runtime: '48 min', rating: '8.6' }, 2: { runtime: undefined, rating: undefined } });
  assert.equal(fetch.mock.callCount(), 1);
});


test('aggregate series credits return the entire ordered unique cast, including multiple roles', async t => {
  const cast = Array.from({ length: 124 }, (_, index) => ({
    id: 1000 + index, name: `Actor ${index + 1}`, profile_path: '/person.jpg',
    roles: index === 0 ? [{ character: 'First role', episode_count: 4 }, { character: 'Second role', episode_count: 1 }, { character: 'First role' }] : [{ character: `Role ${index + 1}` }],
  }));
  const fetch = t.mock.method(globalThis, 'fetch', async (url, init) => {
    assert.equal(url, 'https://api.themoviedb.org/3/tv/171802/aggregate_credits?language=en-US');
    assert.equal(init.headers.Authorization, 'Bearer read-token');
    assert.equal(init.credentials, 'omit');
    return json({ id: 171802, cast: [...cast, { ...cast[0], name: 'Duplicate' }, { id: 0, name: 'Invalid' }, { id: 9000, name: ' ' }] });
  });
  const result = await loadTMDBSeriesCast(171802, 'read-token');
  assert.equal(fetch.mock.callCount(), 1);
  assert.equal(result.length, 124);
  assert.deepEqual(result[0], { id: '1000', name: 'Actor 1', role: 'First role / Second role', image: 'https://image.tmdb.org/t/p/w185/person.jpg' });
  assert.equal(result.at(-1).name, 'Actor 124');
});

test('aggregate cast rejects mismatched series responses and preserves cancellation', async t => {
  t.mock.method(globalThis, 'fetch', async () => json({ id: 99, cast: [] }));
  await assert.rejects(loadTMDBSeriesCast(42, 'read-token'), /invalid series credits/);
  const controller = new AbortController();
  controller.abort();
  await assert.rejects(loadTMDBSeriesCast(42, 'read-token', controller.signal), /cancelled/);
});


test('TMDB catalog publishes the first resolved batch before slower results complete', async t => {
  let unblock;
  const remaining = new Promise(resolve => { unblock = resolve; });
  let published;
  const first = new Promise(resolve => { published = resolve; });
  t.mock.method(globalThis, 'fetch', async url => {
    if (url.includes('external_ids')) {
      const id = Number(url.match(/\/(\d+)\/external_ids/)[1]);
      if (id > 1004) await remaining;
      return json({ id, imdb_id: 'tt' + id });
    }
    return json({ results: Array.from({ length: 6 }, (_, i) => ({ id: 1001 + i, title: 'Movie ' + i })) });
  });
  const loading = loadTMDBHomeRow(TMDB_HOME_FEEDS[0], 'read-token', undefined, published);
  const batch = await first;
  assert.deepEqual(batch.mediaItems.map(item => item.id), ['tt1001', 'tt1002', 'tt1003', 'tt1004']);
  unblock();
  assert.equal((await loading).mediaItems.length, 6);
});
