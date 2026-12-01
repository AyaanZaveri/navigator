import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { streamScreenIdentity } from '../lib/stream-screen.ts';

const series = {
  id: 'tt123', type: 'series', name: 'Series', logo: 'series-logo', description: 'Series synopsis',
  contentRating: 'TV-14', imdbRating: '8.2',
  episodes: [
    { id: 'tt123:1:1', season: 1, number: 1, name: 'First', description: 'First synopsis' },
    { id: 'tt123:2:1', season: 2, number: 1, name: 'Second season', description: 'Second synopsis' },
  ],
};

test('tablet title context uses the requested episode and the same title facts as the detail page', () => {
  const enrichedEpisode = { ...series.episodes[1], runtime: '48 min', released: '2026-10-15' };
  const identity = streamScreenIdentity(series, { id: series.id, type: 'series', season: 2, episode: 1 }, [series.episodes[0], enrichedEpisode], 91);
  assert.equal(identity.titleLogo, series.logo);
  assert.equal(identity.movieLogo, undefined);
  assert.equal(identity.description, 'Second synopsis');
  assert.deepEqual(identity.metadata, { item: series, episode: enrichedEpisode, isEpisode: true, rottenTomatoes: 91 });
});

test('an episode outside the visible season still gets its synopsis and metadata, or the title synopsis if missing', () => {
  const target = { id: series.id, type: 'series', season: 2, episode: 1 };
  const identity = streamScreenIdentity(series, target, [series.episodes[0]]);
  assert.equal(identity.description, 'Second synopsis');
  assert.equal(identity.metadata.episode, series.episodes[1]);
  const missing = streamScreenIdentity(series, { ...target, episode: 3 }, [series.episodes[0]]);
  assert.equal(missing.description, series.description);
  assert.equal(missing.metadata.episode, undefined);
  assert.equal(missing.metadata.isEpisode, true);
});

test('movie context shares its wordmark and title metadata and omits unavailable assets or description', () => {
  const movie = { id: 'tt234', type: 'movie', name: 'Movie', logo: 'movie-logo', description: 'Movie synopsis', runtime: '112 min' };
  const target = { id: movie.id, type: 'movie' };
  const identity = streamScreenIdentity(movie, target, [], 0);
  assert.equal(identity.titleLogo, movie.logo);
  assert.equal(identity.movieLogo, movie.logo);
  assert.equal(identity.description, movie.description);
  assert.deepEqual(identity.metadata, { item: movie, isEpisode: false, rottenTomatoes: 0 });
  const unavailable = streamScreenIdentity({ id: movie.id, type: 'movie', name: 'Movie' }, target, []);
  assert.equal(unavailable.titleLogo, undefined);
  assert.equal(unavailable.description, undefined);
  assert.equal(unavailable.metadata.rottenTomatoes, undefined);
});

test('the detail screen reuses the shared badge row and passes the critic score to the selector', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  const badges = readFileSync(new URL('../components/details/title-metadata-badges.tsx', import.meta.url), 'utf8');
  assert.match(detail, /streamScreenIdentity\(item, streamRequest\?\.target, episodes, rottenTomatoes\)/);
  assert.match(detail, /<TitleMetadataBadges item=\{item\} rottenTomatoes=\{rottenTomatoes\}/);
  assert.match(badges, /<MediaRatingBadge/);
  assert.match(badges, /<RottenTomatoesRatingBadge/);
  assert.match(badges, /<ContentRatingBadge/);
  assert.match(badges, /isEpisode \? formatReleaseDate\(episode\?\.released\)/);
  assert.match(badges, /isEpisode \? episode\?\.runtime : item\.runtime/);
  assert.match(badges, /<MediaRatingBadge item=\{episode\}/);
  assert.match(badges, /normalizeRating\(episode.rating\)/);
  assert.doesNotMatch(detail, /episode-detail-name|currentEpisode/);
  const streams = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  assert.match(streams, /!tabletColumns && !movie && <View[\s\S]*?<TitleMetadataBadges \{\.\.\.identity.metadata\}/);
  assert.match(streams, /<Synopsis description=\{identity.description\}/);
});
