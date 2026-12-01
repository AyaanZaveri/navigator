import assert from 'node:assert/strict';
import { test } from 'node:test';
import { QueryClient } from '@tanstack/react-query';
import { homeDiscoveryOptions, homeTMDBRowOptions } from '../lib/home-discovery-queries.ts';
import { TMDB_HOME_FEEDS } from '../lib/metadata-api.ts';
import { searchDiscoverySection, searchGridLayout, searchPhase, searchPresentation, searchToolbarLayout } from '../lib/search-presentation.ts';

const titles = [
  { id: 'tt1', name: 'First movie', type: 'movie' },
  { id: 'tt2', name: 'TV show', type: 'series' },
  { id: 'tt3', name: 'Second movie', type: 'movie' },
];

test('grid fills the available content width at phone, tablet and split-view sizes', () => {
  for (const width of [320, 375, 430, 640, 768, 834, 1024, 1366]) {
    const { gutter, columns, cardWidth, columnGap } = searchGridLayout(width);
    assert.equal(columns >= 2, true);
    assert.ok(cardWidth >= (width >= 1024 ? 144 : width >= 640 ? 136 : 100));
    assert.ok(Math.abs(2 * gutter + columns * cardWidth + (columns - 1) * columnGap - width) < 0.00001);
  }
  assert.equal(searchGridLayout(320).columns, 2);
  assert.equal(searchGridLayout(360).columns, 3);
  assert.equal(searchGridLayout(375).columns, 3);
  assert.equal(searchGridLayout(430).columns, 3);
  assert.equal(searchGridLayout(768).columns, 4);
  assert.equal(searchGridLayout(1024).columns, 6);
});

test('larger text uses fewer columns without overflowing narrow screens', () => {
  assert.equal(searchGridLayout(360, 1.2).columns, 2);
  assert.equal(searchGridLayout(320, 2).columns, 1);
  assert.equal(searchGridLayout(768, 2).columns, 3);
  const { gutter, columns, cardWidth, columnGap } = searchGridLayout(320, 2);
  assert.equal(2 * gutter + columns * cardWidth + (columns - 1) * columnGap, 320);
});

test('search controls remain stacked on phones and compact on wide iPad windows', () => {
  for (const width of [288, 343, 398, 600, 719]) {
    const layout = searchToolbarLayout(width);
    assert.equal(layout.horizontal, false);
    assert.ok(layout.fieldWidth <= width);
    assert.ok(layout.filterWidth <= width);
  }
  for (const width of [720, 786, 960, 1302]) {
    const layout = searchToolbarLayout(width);
    assert.equal(layout.horizontal, true);
    assert.equal(layout.filterWidth, 320);
    assert.ok(layout.fieldWidth <= 560);
    assert.ok(layout.fieldWidth + layout.gap + layout.filterWidth <= width);
  }
  assert.equal(searchToolbarLayout(960, 1.5).horizontal, false);
});

test('idle discovery chooses ranked trending movies and falls back to popular movies', () => {
  const movies = Array.from({ length: 15 }, (_, index) => ({ id: `tt${index + 10}`, name: `Movie ${index}`, type: 'movie' }));
  const popular = { key: 'cinemeta-movie', sectionName: 'Popular movies', mediaItems: [titles[0], titles[2]] };
  const series = { key: 'cinemeta-series', sectionName: 'Popular TV shows', mediaItems: [titles[1]] };
  const trending = { key: 'tmdb-trending-movies', sectionName: 'Trending movies', mediaItems: [movies[0], titles[1], ...movies] };
  assert.deepEqual(searchDiscoverySection(trending, [series, popular]), { ...trending, mediaItems: movies.slice(0, 12) });
  assert.deepEqual(searchDiscoverySection(undefined, [series, popular]), popular);
  assert.deepEqual(searchDiscoverySection({ ...trending, mediaItems: [] }, [popular]), popular);
  assert.equal(searchDiscoverySection(undefined, [series]), undefined);
  assert.equal(searchDiscoverySection(undefined), undefined);
});

test('Home and idle Search reuse the same fresh discovery entries', async () => {
  const client = new QueryClient();
  try {
    const catalogOptions = homeDiscoveryOptions();
    const trendingOptions = homeTMDBRowOptions(client, 3, TMDB_HOME_FEEDS[0], 'token');
    assert.deepEqual(catalogOptions.queryKey, ['home-discovery', 'featured-v1']);
    assert.deepEqual(trendingOptions.queryKey, ['home-tmdb', 3, 'trending-movies']);
    const popular = { key: 'cinemeta-movie', sectionName: 'Popular movies', mediaItems: [titles[0]] };
    const trending = { key: 'tmdb-trending-movies', sectionName: 'Trending movies', mediaItems: [titles[2]] };
    client.setQueryData(catalogOptions.queryKey, { sections: [popular], featured: [] });
    client.setQueryData(trendingOptions.queryKey, trending);
    // A fresh cache entry must never call the network.
    const unexpectedFetch = async () => { throw new Error('Unexpected catalog fetch'); };
    const cachedCatalogs = await client.fetchQuery({ ...homeDiscoveryOptions(), queryFn: unexpectedFetch });
    const cachedTrending = await client.fetchQuery({ ...homeTMDBRowOptions(client, 3, TMDB_HOME_FEEDS[0], 'token'), queryFn: unexpectedFetch });
    assert.deepEqual(searchDiscoverySection(cachedTrending, cachedCatalogs.sections), trending);
  } finally {
    client.clear();
  }
});

test('result filters preserve provider order and count returned media types', () => {
  assert.deepEqual(searchPresentation(titles, 'movie'), { counts: { all: 3, movie: 2, series: 1 }, items: [titles[0], titles[2]] });
  assert.deepEqual(searchPresentation(titles, 'series').items, [titles[1]]);
  assert.deepEqual(searchPresentation(titles, 'all').items, titles);
  assert.deepEqual(searchPresentation([], 'all'), { counts: { all: 0, movie: 0, series: 0 }, items: [] });
});

test('editing and clearing hide stale results and do not show false empty states', () => {
  assert.equal(searchPhase('', 'Star Wars', false, false, 4, 4), 'idle');
  assert.equal(searchPhase('   ', 'Star Wars', false, false, 4, 4), 'idle');
  assert.equal(searchPhase('Star Trek', 'Star Wars', false, false, 4, 4), 'loading');
  assert.equal(searchPhase('Star Trek', 'Star Trek', true, false, 0, 0), 'loading');
  assert.equal(searchPhase(' Star Trek ', 'Star Trek', false, false, 4, 4), 'results');
});

test('empty, filtered, network error and cached success states are distinct', () => {
  assert.equal(searchPhase('Star Trek', 'Star Trek', false, true, 0, 0), 'error');
  assert.equal(searchPhase('Star Trek', 'Star Trek', false, false, 0, 0), 'empty');
  assert.equal(searchPhase('Star Trek', 'Star Trek', false, false, 4, 0), 'filtered-empty');
  assert.equal(searchPhase('Star Trek', 'Star Trek', false, true, 4, 4), 'results');
});

test('exact title matches come first without changing the remaining provider order', () => {
  assert.deepEqual(searchPresentation(titles, 'all', ' tv SHOW ').items, [titles[1], titles[0], titles[2]]);
  assert.deepEqual(searchPresentation(titles, 'movie', 'tv show').items, [titles[0], titles[2]]);
  assert.deepEqual(searchPresentation(titles, 'all', 'second').items, titles);
  assert.deepEqual(searchPresentation(titles, 'all', 'Ｓｅｃｏｎｄ ｍｏｖｉｅ').items, [titles[2], titles[0], titles[1]]);
});
