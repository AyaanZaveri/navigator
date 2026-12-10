import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { artworkCandidates, artworkSourcesExhausted, artworkSampleSource, carouselArtworkCandidates, detailBackdropCandidates, detailLogoSources, displayArtworkUrl, episodeArtworkSampleUrl, heroArtworkCandidates, heroLogoFallback, retryExhaustedArtwork } from '../lib/artwork-quality.ts';
import { artworkUrl } from '../lib/home-catalog.ts';
import { artworkRetryDelay } from '../lib/artwork-retry.ts';

const still = 'https://episodes.metahub.space/tt2085059/1/1/w780.jpg';
const backdrop = 'https://images.metahub.space/background/medium/tt2085059/img';
const poster = 'https://images.metahub.space/poster/small/tt2085059/img';
const tmdb = 'https://image.tmdb.org/t/p/w1280/backdrop.jpg';

test('episode cards request larger stills, while full-screen surfaces request original artwork', () => {
  assert.equal(displayArtworkUrl(still, 'episode'), still.replace('w780.jpg', 'w1280.jpg'));
  assert.equal(displayArtworkUrl(still, 'full'), still.replace('w780.jpg', 'original.jpg'));
  assert.equal(artworkUrl(still.replace('w780.jpg', 'original.jpg')), still.replace('w780.jpg', 'original.jpg'));
  assert.equal(displayArtworkUrl(tmdb, 'full'), tmdb.replace('/w1280/', '/original/'));
  assert.equal(displayArtworkUrl(backdrop, 'full'), backdrop.replace('/medium/', '/original/'));
  assert.equal(displayArtworkUrl(poster, 'full'), poster.replace('/small/', '/original/'));
  assert.deepEqual(artworkCandidates([still, backdrop], 'full'), [still.replace('w780.jpg', 'original.jpg'), still.replace('w780.jpg', 'w1280.jpg'), still, backdrop.replace('/medium/', '/original/'), backdrop]);
});

test('poster rails request a resolution suitable for the physical pixel width and preserve higher-quality input', () => {
  assert.equal(displayArtworkUrl(poster, 'poster', 432), poster.replace('/small/', '/medium/'));
  assert.equal(displayArtworkUrl(poster, 'poster', 600), poster.replace('/small/', '/large/'));
  assert.equal(displayArtworkUrl(poster, 'poster', 800), poster.replace('/small/', '/original/'));
  const tmdbPoster = 'https://image.tmdb.org/t/p/w185/poster.jpg';
  assert.equal(displayArtworkUrl(tmdbPoster, 'poster', 432), tmdbPoster.replace('/w185/', '/w500/'));
  assert.equal(displayArtworkUrl(tmdbPoster, 'poster', 600), tmdbPoster.replace('/w185/', '/w780/'));
  assert.equal(displayArtworkUrl(tmdb, 'poster', 300), tmdb);
  assert.equal(displayArtworkUrl(tmdbPoster, 'portrait'), tmdbPoster.replace('/w185/', '/original/'));
});

test('Android carousel prefers bounded variants while other full artwork retains original quality', () => {
  const original = tmdb.replace('/w1280/', '/original/');
  assert.deepEqual(carouselArtworkCandidates(original, true), [tmdb, original]);
  assert.deepEqual(carouselArtworkCandidates(tmdb, true), [tmdb]);
  assert.deepEqual(carouselArtworkCandidates(tmdb, false), [original, tmdb]);
  assert.deepEqual(carouselArtworkCandidates(backdrop.replace('/medium/', '/original/'), true), [backdrop, backdrop.replace('/medium/', '/original/')]);
  assert.deepEqual(carouselArtworkCandidates('https://example.com/secret.jpg', true), []);
});

test('featured hero can recover a missing provider backdrop through the same title’s independent public art', () => {
  const item = { id: 'tt2085059', background: tmdb, poster };
  const candidates = heroArtworkCandidates(item, true);
  assert.equal(candidates[0], tmdb);
  assert.ok(candidates.includes(tmdb.replace('/w1280/', '/w780/')));
  assert.ok(candidates.includes(backdrop));
  assert.ok(candidates.indexOf(backdrop) < candidates.indexOf(poster));
  assert.equal(new Set(candidates).size, candidates.length);
  assert.equal(heroLogoFallback(item.id), 'https://images.metahub.space/logo/medium/tt2085059/img');
  assert.equal(heroLogoFallback('invalid-id'), undefined);
  assert.deepEqual(heroArtworkCandidates({ id: 'bad', background: 'https://example.com/image.jpg' }, true), []);
});

test('retrying an exhausted hero preserves other failures and never replaces a usable fallback', () => {
  const candidates = [tmdb, backdrop];
  assert.deepEqual(retryExhaustedArtwork(candidates, [tmdb, 'unrelated']), [tmdb, 'unrelated']);
  assert.deepEqual(retryExhaustedArtwork(candidates, [...candidates, 'unrelated']), ['unrelated']);
  assert.deepEqual(retryExhaustedArtwork([], ['unrelated']), ['unrelated']);
});

test('exhausted artwork retries are bounded, staggered per title, and do not retry a working source', () => {
  const candidates = [tmdb, backdrop];
  assert.equal(artworkSourcesExhausted(candidates, [tmdb]), false);
  assert.equal(artworkSourcesExhausted(candidates, candidates), true);
  assert.equal(artworkSourcesExhausted([], []), false);
  const first = artworkRetryDelay(0, 'movie:tt2085059');
  assert.equal(first, artworkRetryDelay(0, 'movie:tt2085059'));
  assert.ok(first >= 2000 && first < 3000);
  assert.ok(artworkRetryDelay(1, 'movie:tt2085059') >= 6000);
  assert.equal(artworkRetryDelay(2, 'movie:tt2085059'), undefined);
  const hook = readFileSync(new URL('../lib/use-exhausted-artwork-retry.ts', import.meta.url), 'utf8');
  assert.match(hook, /!hasUsableArtwork && artworkSourcesExhausted/);
  assert.match(hook, /const signature = exhausted \? JSON.stringify/);
  assert.match(hook, /if \(delay === undefined\) return/);
  assert.match(hook, /return \(\) => clearTimeout\(timer\)/);
  const artwork = readFileSync(new URL('../components/media/artwork-image.tsx', import.meta.url), 'utf8');
  assert.match(artwork, /useExhaustedArtworkRetry\(recyclingKey, candidates, failed, setFailed, !!source\)/);
});

test('the resolution policy never forwards untrusted URLs or duplicates fallback candidates', () => {
  assert.deepEqual(artworkCandidates(['https://example.com/secret.jpg', undefined, still, still], 'episode'), [still.replace('w780.jpg', 'w1280.jpg'), still]);
  assert.equal(displayArtworkUrl('http://image.tmdb.org/t/p/w185/a.jpg', 'full'), undefined);
  assert.equal(displayArtworkUrl('https://images.metahub.space/logo/medium/tt2085059/img', 'full'), 'https://images.metahub.space/logo/medium/tt2085059/img');
});

test('brightness samples use an isolated cache key and can read the cached original without a second download', () => {
  const remote = artworkSampleSource(still);
  const cached = artworkSampleSource(still, '/data/cache/art.jpg');
  assert.equal(remote.uri, still);
  assert.equal(cached.uri, 'file:///data/cache/art.jpg');
  assert.notEqual(remote.cacheKey, still);
  assert.equal(cached.cacheKey, remote.cacheKey);
  const query = readFileSync(new URL('../lib/artwork-brightness-query.ts', import.meta.url), 'utf8');
  assert.match(query, /Image\.getCachePathAsync\(uri\)/);
  assert.match(query, /Image\.loadAsync\(artworkSampleSource\(uri, cached\), options\)/);
  assert.doesNotMatch(query, /Image\.loadAsync\(uri, /);
});

test('episode glass requests only a bounded trusted JPEG of the same artwork', () => {
  assert.equal(episodeArtworkSampleUrl(still), still.replace('w780.jpg', 'w185.jpg'));
  assert.equal(episodeArtworkSampleUrl(tmdb), tmdb.replace('/w1280/', '/w185/'));
  assert.equal(episodeArtworkSampleUrl(still, 92), still.replace('w780.jpg', 'w92.jpg'));
  assert.equal(episodeArtworkSampleUrl(tmdb, 92), tmdb.replace('/w1280/', '/w92/'));
  assert.equal(episodeArtworkSampleUrl(tmdb, 300), tmdb.replace('/w1280/', '/w300/'));
  assert.equal(episodeArtworkSampleUrl(backdrop), undefined);
  assert.equal(episodeArtworkSampleUrl('https://example.com/secret.jpg'), undefined);
  assert.equal(episodeArtworkSampleUrl(tmdb.replace('.jpg', '.png')), undefined);
  const query = readFileSync(new URL('../lib/artwork-brightness-query.ts', import.meta.url), 'utf8');
  assert.match(query, /new Uint8Array\(await response.arrayBuffer\(\)\)/);
  assert.match(query, /decodeEpisodeGlassInIdle\(bytes, imageEnd, signal\)/);
});

test('all display surfaces and prefetch paths select artwork through the shared policy', () => {
  const read = path => readFileSync(new URL(`../${path}`, import.meta.url), 'utf8');
  assert.match(read('components/home/home-hero.tsx'), /heroArtworkCandidates\(item, android\)/);
  assert.match(read('components/details/media-detail-screen.tsx'), /detailBackdropCandidates\(item, id, metadataSettled\)/);
  assert.match(read('lib/artwork-quality.ts'), /artworkCandidates\(\[item\?\.background, canonical, item\?\.poster\], 'full'\)/);
  assert.match(read('components/details/stream-results-screen.tsx'), /artworkCandidates\(\[identity\.artwork, identity\.fallbackArtwork\], 'full'\)/);
  assert.match(read('components/details/episode-card.tsx'), /artworkCandidates\(\[episode\.thumbnail, fallback\], 'episode'\)/);
  assert.match(read('lib/episode-card.ts'), /displayArtworkUrl\(episode\.thumbnail, 'episode'\)/);
  assert.match(read('lib/title-cache.ts'), /artworkCandidates\(\[item\.background, item\.poster\], 'full'\)/);
  assert.match(read('components/media/artwork-image.tsx'), /artworkCandidates\(\[uri, \.\.\.\(alternates \?\? \[\]\)\], landscape \? 'episode' : 'poster', pixelWidth\)/);
});

test('detail pages wait for title metadata before choosing a Cinemeta logo', () => {
  const cinemeta = 'https://images.metahub.space/logo/medium/tt2085059/img';
  const provider = 'https://image.tmdb.org/t/p/original/logo.png';
  assert.deepEqual(detailLogoSources(cinemeta, 'tt2085059', false), {});
  assert.deepEqual(detailLogoSources(undefined, 'tt2085059', false), {});
  assert.deepEqual(detailLogoSources(provider, 'tt2085059', false), { uri: provider, fallback: cinemeta });
  assert.deepEqual(detailLogoSources(cinemeta, 'tt2085059', true), { uri: cinemeta, fallback: cinemeta });
});

test('detail pages wait for title metadata before choosing a Cinemeta backdrop', () => {
  assert.deepEqual(detailBackdropCandidates({ background: backdrop, poster }, 'tt2085059', false), []);
  assert.deepEqual(detailBackdropCandidates({ poster }, 'tt2085059', false), []);
  assert.deepEqual(detailBackdropCandidates(undefined, 'tt2085059', false), []);
  // A provider backdrop on the card is the one the metadata keeps.
  assert.equal(detailBackdropCandidates({ background: tmdb, poster }, 'tt2085059', false)[0], tmdb.replace('/w1280/', '/original/'));
  assert.deepEqual(detailBackdropCandidates({ background: backdrop, poster }, 'tt2085059', true),
    artworkCandidates([backdrop, backdrop, poster], 'full'));
});
