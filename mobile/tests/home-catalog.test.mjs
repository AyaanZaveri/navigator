import assert from 'node:assert/strict';
import { test } from 'node:test';
import { artworkUrl, parseCatalog, parseEpisodes, formatReleaseDate, formatTitleRelease, selectFeatured, ratingLabel, resizeBackdrop } from '../lib/home-catalog.ts';
import { loadHome, loadTitle, searchTitles } from '../lib/home-api.ts';

const poster = 'https://images.metahub.space/poster/small/tt123/img';
const background = 'https://image.tmdb.org/t/p/w1280/sample.jpg';
const item = (id, type = 'movie', name = id) => ({ id, type, name, poster, background, releaseInfo: '2024–', imdbRating: '8.1', genres: ['Drama'] });
const json = (data, status = 200) => new Response(JSON.stringify(data), {status, headers: {'content-type': 'application/json'}});

test('catalog normalization rejects untrusted artwork and invalid titles', () => {
  const data = parseCatalog([item('tt123'), item('tt123'), {...item('tt124'), poster: 'https://example.com/private.jpg'}, item('bad'), item('tt999', 'series')], 'movie');
  assert.equal(data.length, 2);
  assert.equal(data[0].year, 2024);
  assert.equal(data[0].poster, poster);
  assert.equal(data[1].poster, undefined);
  assert.equal(ratingLabel(data[0]), '8.1');
  assert.equal(artworkUrl('http://images.metahub.space/poster/small/tt123/img'), undefined);
  assert.equal(resizeBackdrop(background), 'https://image.tmdb.org/t/p/w780/sample.jpg');
});

test('hero interleaves unique movie and series titles with backdrop artwork', () => {
  const sections = [
    { key: 'movies', sectionName: 'Movies', mediaItems: parseCatalog([item('tt1'), {...item('tt2'), background: undefined}, item('tt3')]) },
    { key: 'shows', sectionName: 'TV', mediaItems: parseCatalog([item('tt4', 'series'), item('tt5', 'series')]) },
  ];
  assert.deepEqual(selectFeatured(sections).map(value => value.id), ['tt1', 'tt4', 'tt3', 'tt5']);
  assert.deepEqual(selectFeatured(sections, 1).map(value => value.id), ['tt1']);
});

test('Home loads both live Cinemeta catalogs without a token', async (t) => {
  t.mock.method(globalThis, 'fetch', async (url) => {
    assert.ok(url.startsWith('https://cinemeta-catalogs.strem.io/top/catalog/'));
    const type = url.includes('/series/') ? 'series' : 'movie';
    return json({metas: [item(type === 'movie' ? 'tt123' : 'tt124', type)]});
  });
  const result = await loadHome();
  assert.deepEqual(result.sections.map(row => row.key), ['cinemeta-movie', 'cinemeta-series']);
});

test('Home uses the alternate Cinemeta catalog endpoint on failure', async (t) => {
  t.mock.method(globalThis, 'fetch', async (url) => {
    if (url.includes('cinemeta-catalogs')) return new Response('Unavailable', {status: 503});
    assert.ok(url.startsWith('https://v3-cinemeta.strem.io/catalog/'));
    const type = url.includes('/series/') ? 'series' : 'movie';
    return json({metas: [item(type === 'movie' ? 'tt123' : 'tt124', type)]});
  });
  assert.equal((await loadHome()).sections.length, 2);
});

test('Cinemeta featured titles use the full web top catalog, not the first twenty displayed posters', async t => {
  const today = '2026-11-28';
  const eligible = (id, type) => ({ ...item(id, type), released: '2026-11-28T12:00:00Z' });
  t.mock.method(globalThis, 'fetch', async url => {
    assert.ok(url.startsWith('https://cinemeta-catalogs.strem.io/top/catalog/'));
    const type = url.includes('/series/') ? 'series' : 'movie';
    if (type === 'series') return json({ metas: [eligible('tt4', type), { ...eligible('tt5', type), imdbRating: '0' }, eligible('tt6', type)] });
    return json({ metas: [
      ...Array.from({ length: 20 }, (_, i) => item(`tt${100 + i}`, type)), // year-only releases
      { ...eligible('tt7', type), released: '2026-11-29' },
      { ...eligible('tt8', type), released: '2026-02-30' },
      { ...eligible('tt9', type), background: undefined },
      { ...eligible('tt10', type), imdbRating: '11' },
      eligible('tt1', type), eligible('tt2', type), eligible('tt3', type), eligible('tt11', type),
    ] });
  });
  const result = await loadHome(undefined, today);
  assert.equal(result.sections[0].mediaItems.length, 20);
  assert.deepEqual(result.featured.map(item => item.id), ['tt1', 'tt4', 'tt2', 'tt6', 'tt3', 'tt11']);
  assert.equal(result.featured[0].logo, 'https://images.metahub.space/logo/medium/tt1/img');
});

test('a malformed response on both sources returns a retriable error', async (t) => {
  t.mock.method(globalThis, 'fetch', async () => json({invalid: true}));
  await assert.rejects(loadHome(), /No catalogs are available/);
});

test('Cinemeta provides seasons, episode details and age ratings in one request', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async (url) => {
    assert.equal(url, 'https://v3-cinemeta.strem.io/meta/series/tt123.json');
    return json({ meta: {
      ...item('tt123', 'series'),
      cast: ['Actor'],
      contentRating: 'TV-PG',
      videos: [
        { season: 1, episode: 1 },
        { season: 1, episode: 1 },
        { season: 1, episode: 2 },
        { season: 2, episode: 1, title: 'New season' },
        { season: -1, episode: 1 },
      ],
    } });
  });
  const title = await loadTitle('series', 'tt123');
  assert.deepEqual(title.seasons, [
    { number: 1, name: 'Season 1', episodeCount: 2 },
    { number: 2, name: 'Season 2', episodeCount: 1 },
  ]);
  assert.equal(title.episodes.find(episode => episode.id === 'tt123:2:1').name, 'New season');
  assert.deepEqual(title.cast, ['Actor']);
  assert.equal(title.contentRating, 'TV-PG');
  assert.equal(fetch.mock.callCount(), 1);
});

test('Cinemeta details require the exact requested title identity', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async (url) => {
    assert.equal(url, 'https://v3-cinemeta.strem.io/meta/movie/tt123.json');
    return json({meta: {...item('tt123'), cast: ['Actor']}});
  });
  const title = await loadTitle('movie', 'tt123');
  assert.equal(title.id, 'tt123');
  assert.equal(title.contentRating, undefined);
  await assert.rejects(loadTitle('movie', 'invalid'), /Invalid title/);
  assert.equal(fetch.mock.callCount(), 1);
});

test('search uses live Cinemeta and interleaves movie and series results', async (t) => {
  t.mock.method(globalThis, 'fetch', async (url) => {
    assert.ok(url.startsWith('https://v3-cinemeta.strem.io/catalog/'));
    assert.ok(url.includes('/top/search=Star%20Wars.json'));
    const type = url.includes('/series/') ? 'series' : 'movie';
    return json({metas: [item(type === 'movie' ? 'tt123' : 'tt124', type)]});
  });
  assert.deepEqual((await searchTitles('Star Wars')).map(value => value.id), ['tt123', 'tt124']);
});

test('cast portraits are normalized and invalid URLs are omitted', () => {
  const result = parseCatalog([{...item('tt1'), director:['Director'], castMembers:[
    {id:'1', name:'Actor', image:'https://image.tmdb.org/t/p/w185/actor.jpg'},
    {id:'2', name:'Other', image:'https://example.com/unsafe.jpg'},
    {id:'3'},
  ]}])[0];
  assert.deepEqual(result.director, ['Director']);
  assert.equal(result.castMembers.length, 2);
  assert.equal(result.castMembers[0].image, 'https://image.tmdb.org/t/p/w185/actor.jpg');
  assert.equal(result.castMembers[1].image, undefined);
});


test('legacy TMDB title IDs are rejected before making a request', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch');
  await assert.rejects(loadTitle('movie', 'tmdb:123'), /Invalid title/);
  assert.equal(fetch.mock.callCount(), 0);
  assert.deepEqual(parseCatalog([item('tmdb:123')]), []);
});

test('live series episode records preserve title, coordinates, date and artwork', () => {
  const rows = parseEpisodes([
    {season:2, episode:1, title:'Second season', thumbnail:'https://episodes.metahub.space/tt123/2/1/w780.jpg', released:'2026-02-01T09:00:00Z'},
    {season:1, number:2, name:'Episode two', overview:'Synopsis'},
    {season:1, episode:2, name:'Duplicate'}, {season:-1, episode:1}, {season:1, episode:0}
  ], 'tt123');
  assert.deepEqual(rows.map(row => row.id), ['tt123:1:2','tt123:2:1']);
  assert.equal(rows[0].description, 'Synopsis');
  assert.equal(rows[1].thumbnail, 'https://episodes.metahub.space/tt123/2/1/w780.jpg');
  assert.equal(formatReleaseDate(rows[1].released), 'Feb 1, 2026');
  assert.equal(parseCatalog([{...item('tt123','series'), year:'2023–', contentRating:{value:'TV-PG',region:'US'}}])[0].contentRating,'TV-PG');
});


test('Cinemeta episode ratings preserve their source without treating an unlabeled rating as IMDb', () => {
  const [episode] = parseEpisodes([{ season: 1, episode: 1, rating: '7.7', runtime: 42 }], 'tt123');
  assert.equal(episode.rating, '7.7');
  assert.equal(episode.ratingSource, 'Cinemeta');
  assert.equal(episode.imdbRating, undefined);
  assert.equal(episode.runtime, '42 min');
  const [imdbEpisode] = parseEpisodes([{ season: 1, episode: 2, imdbRating: 8.9, rating: '11' }], 'tt123');
  assert.equal(imdbEpisode.imdbRating, '8.9');
  assert.equal(imdbEpisode.rating, undefined);
});


test('network credits keep real names, omit duplicates and reject untrusted logos', () => {
  const [show] = parseCatalog([{ ...item('tt1', 'series'), networks: [
    'First Network', { id: 42, name: 'Second Network', logo: 'https://image.tmdb.org/t/p/w300/network.png' },
    { id: 43, name: 'Second Network' }, { id: 44, name: 'Third Network', logo: 'https://example.com/private.jpg' }, { id: 45 },
  ], productionCompanies: [{ id: 7, name: 'Studio' }] }]);
  assert.deepEqual(show.networks, [
    { id: 'name:first network', name: 'First Network', logo: undefined },
    { id: '42', name: 'Second Network', logo: 'https://image.tmdb.org/t/p/w300/network.png' },
    { id: '44', name: 'Third Network', logo: undefined },
  ]);
  assert.equal(show.productionCompanies, undefined);
  assert.equal(parseCatalog([item('tt2')])[0].productionCompanies, undefined);
});

test('title pages show the release year and keep the full date only before release', () => {
  const now = Date.parse('2026-12-05T12:00:00Z');
  assert.equal(formatTitleRelease('2005-03-26T00:00:00.000Z', undefined, now), '2005');
  assert.equal(formatTitleRelease('2026-12-24', undefined, now), 'Dec 24, 2026');
  assert.equal(formatTitleRelease('2005–', 2005, now), '2005');
  assert.equal(formatTitleRelease(undefined, undefined, now), undefined);
});
