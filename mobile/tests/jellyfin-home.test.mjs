import assert from 'node:assert/strict';
import { test } from 'node:test';
import { parseJellyfinLibraryItems } from '../lib/jellyfin-api.ts';
import { jellyfinFeatured, jellyfinHomeSections, libraryDiscoverySections } from '../lib/jellyfin-home.ts';

const item = (id, type = 'movie') => ({ id, type, name: id });

test('library items use IMDb IDs and public artwork, and skip titles the app cannot open', () => {
  const items = parseJellyfinLibraryItems({ Items: [
    { Id: 'a', Type: 'Movie', Name: 'Night of the Living Dead', ProviderIds: { Imdb: 'tt0063350' }, ProductionYear: 1968, OfficialRating: 'Unrated', Genres: ['Horror', ''], Overview: ' Zombies. ' },
    { Id: 'b', Type: 'Movie', Name: 'Home video', ProviderIds: {} },
    { Id: 'c', Type: 'Series', Name: 'A show', ProviderIds: { Imdb: 'tt0903747' } },
    { Id: 'd', Type: 'Movie', Name: 'A second copy', ProviderIds: { Imdb: 'tt0063350' } },
  ] }, 'movie');
  assert.equal(items.length, 1);
  assert.deepEqual(items[0], {
    id: 'tt0063350', type: 'movie', name: 'Night of the Living Dead',
    poster: 'https://images.metahub.space/poster/small/tt0063350/img',
    background: 'https://images.metahub.space/background/medium/tt0063350/img',
    logo: 'https://images.metahub.space/logo/medium/tt0063350/img',
    description: 'Zombies.', year: 1968, releaseInfo: '1968', contentRating: 'Unrated', genres: ['Horror'],
  });
});

test('the hero alternates the newest movies and shows', () => {
  const movies = ['m1', 'm2', 'm3', 'm4'].map(id => item(id));
  const shows = ['s1'].map(id => item(id, 'series'));
  assert.deepEqual(jellyfinFeatured(movies, shows).map(entry => entry.id), ['m1', 's1', 'm2', 'm3', 'm4']);
  assert.deepEqual(jellyfinFeatured(movies, shows, 2).map(entry => entry.id), ['m1', 's1']);
  assert.deepEqual(jellyfinFeatured([], []), []);
});

test('empty library rows are left out', () => {
  assert.deepEqual(jellyfinHomeSections([], [item('s1', 'series')]).map(section => section.sectionName), ['Recently added shows']);
});

test('discovery rows keep only library titles that are not already shown', () => {
  const index = { movie: { m1: 'a', m2: 'b', m3: 'c', m4: 'd' }, series: {}, updatedAt: 0 };
  const shown = [{ key: 'recent', sectionName: 'Recently added movies', mediaItems: [item('m1')] }];
  const sections = libraryDiscoverySections([
    { key: 'trending', sectionName: 'Trending movies', mediaItems: ['m1', 'x1', 'm2', 'm3', 'x2', 'm4'].map(id => item(id)) },
    { key: 'top', sectionName: 'Top rated', mediaItems: ['m2', 'x3', 'x4'].map(id => item(id)) },
  ], index, shown);
  assert.deepEqual(sections.map(section => [section.key, section.mediaItems.map(entry => entry.id)]), [
    ['library:trending', ['m2', 'm3', 'm4']],
  ]);
});
