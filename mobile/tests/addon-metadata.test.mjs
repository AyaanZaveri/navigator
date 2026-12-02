import assert from 'node:assert/strict';
import { test } from 'node:test';
import { canonicalAddonPreview, resolveAddonCatalogs } from '../lib/addon-metadata.ts';
import { artworkUrl } from '../lib/home-catalog.ts';
import { displayArtworkUrl } from '../lib/artwork-quality.ts';
import { searchTitleType, interleaveSearchResults } from '../lib/home-api.ts';
import { searchPhase } from '../lib/search-presentation.ts';
import { getMetadataSettingsSnapshot, metadataPreferencesFromStored } from '../lib/metadata-settings.ts';

const poster = 'https://bingecat.com/ui/artwork-cache/poster/tt123/badge.jpg';
const canonicalPoster = 'https://images.metahub.space/poster/small/tt123/img';
const item = { id: 'tt123', type: 'movie', name: 'Add-on title', poster };
const sections = [{ key: 'addon', sectionName: 'Catalog', mediaItems: [item, item] }];

test('add-on artwork requires an explicit preference, retaining immutable route identities', async t => {
  assert.equal(artworkUrl(poster), poster);
  assert.equal(displayArtworkUrl(poster, 'poster'), poster);
  assert.equal(artworkUrl('https://bingecat.com/ui/artwork-cache/../secret.jpg'), undefined);
  assert.equal(artworkUrl(poster + '?token=private'), undefined);
  const fetch = t.mock.method(globalThis, 'fetch', async url => {
    assert.equal(url, 'https://v3-cinemeta.strem.io/meta/movie/tt123.json');
    return Response.json({ meta: { ...item, name: 'Cinemeta title', poster: canonicalPoster, description: 'Canonical synopsis' } });
  });
  const [row] = await resolveAddonCatalogs(sections, false);
  assert.equal(row.mediaItems[0].poster, canonicalPoster);
  assert.equal(row.mediaItems[0].name, 'Cinemeta title');
  assert.equal(row.mediaItems[0].description, 'Canonical synopsis');
  assert.equal(row.mediaItems[0].id, item.id);
  assert.equal(fetch.mock.callCount(), 1, 'Only one lookup per identity');
  const [preferred] = await resolveAddonCatalogs(sections, true);
  assert.equal(preferred.mediaItems[0].poster, poster);
  assert.equal(preferred.mediaItems[0].name, item.name);
  assert.equal(preferred.mediaItems[0].addonMetadata, true);
  assert.equal(fetch.mock.callCount(), 1, 'Prefer add-on does not fetch canonical previews');
});

test('selected TMDB overrides add-on artwork and public fallback survives provider failure', async t => {
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    assert.match(url, /^https:\/\/api.themoviedb.org\/3\/find\/tt123\?/);
    assert.equal(options.headers.Authorization, 'Bearer test-token');
    return Response.json({ movie_results: [{ id: 123, title: 'TMDB title', poster_path: '/canonical.jpg', release_date: '2019-01-01' }] });
  });
  const [row] = await resolveAddonCatalogs(sections, false, 'test-token');
  assert.equal(row.mediaItems[0].poster, 'https://image.tmdb.org/t/p/w500/canonical.jpg');
  assert.equal(row.mediaItems[0].name, 'TMDB title');
  assert.equal(row.mediaItems[0].id, item.id);
  assert.equal(row.mediaItems[0].year, 2019);
  assert.equal(canonicalAddonPreview(item).poster, canonicalPoster);
});

test('Cinemeta movie and series search can resolve independently', async t => {
  let finishSeries;
  t.mock.method(globalThis, 'fetch', async url => {
    if (url.includes('/series/')) return new Promise(resolve => { finishSeries = resolve; });
    return Response.json({ metas: [{ ...item, poster: canonicalPoster }] });
  });
  const movie = searchTitleType('movie', 'Title');
  const series = searchTitleType('series', 'Title');
  const first = await movie;
  assert.equal(first[0].id, item.id);
  assert.equal(searchPhase('Title', 'Title', true, false, 1, 1), 'results');
  assert.equal(searchPhase('Title', 'Title', true, false, 1, 0), 'loading');
  finishSeries(Response.json({ metas: [{ id: 'tt456', type: 'series', name: 'Series' }] }));
  assert.deepEqual(interleaveSearchResults(first, await series).map(item => item.id), ['tt123', 'tt456']);
});

test('TMDB search publishes resolved titles without waiting for later IMDb mappings', async t => {
  let finishFirst;
  t.mock.method(globalThis, 'fetch', async url => {
    if (url.includes('/search/movie?')) return Response.json({ results: [
      { id: 1, title: 'First' }, { id: 2, title: 'Second' },
    ] });
    if (url.endsWith('/movie/1/external_ids')) return new Promise(resolve => { finishFirst = resolve; });
    return Response.json({ id: 2, imdb_id: 'tt456' });
  });
  let firstArrival;
  const arrived = new Promise(resolve => { firstArrival = resolve; });
  const pending = searchTitleType('movie', 'Title', undefined, 'test-token', firstArrival);
  assert.deepEqual((await arrived).map(item => item.id), ['tt456']);
  finishFirst(Response.json({ id: 1, imdb_id: 'tt123' }));
  assert.deepEqual((await pending).map(item => item.id), ['tt123', 'tt456']);
});


test('new and legacy metadata settings do not opt into add-on metadata', () => {
  assert.equal(getMetadataSettingsSnapshot().preferAddonMetadata, false);
  assert.equal(metadataPreferencesFromStored(null).preferAddonMetadata, false);
  assert.equal(metadataPreferencesFromStored({ provider: 'tmdb', tmdbToken: 'token' }).preferAddonMetadata, false);
  assert.equal(metadataPreferencesFromStored({ preferAddonMetadata: 'true' }).preferAddonMetadata, false);
  assert.equal(metadataPreferencesFromStored({ preferAddonMetadata: true }).preferAddonMetadata, true);
});
