import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { castRailLayout, castRoleLineLimit, mergeCastCredits } from '../lib/cast-credits.ts';

test('aggregate order wins, regular credits fill missing attributes and names-only fallback is deduplicated', () => {
  const regular = [{ id: '1', name: 'Lead', role: 'Lead role', image: 'https://image.tmdb.org/t/p/w185/person.jpg' }, { id: '4', name: 'Regular only' }];
  const aggregate = [{ id: '1', name: 'Lead', role: 'Complete role' }, { id: '2', name: 'Guest' }, { id: '3', name: 'Recurring' }];
  const result = mergeCastCredits(aggregate, regular, ['Lead', 'GUEST', 'Cinemeta only']);
  assert.deepEqual(result.map(person => person.name), ['Lead', 'Guest', 'Recurring', 'Regular only', 'Cinemeta only']);
  assert.equal(result[0].role, 'Complete role');
  assert.equal(result[0].image, regular[0].image);
  assert.deepEqual(mergeCastCredits(undefined, regular), regular);
});

test('the complete cast is loaded on series details and not in the Home title prefetch path', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  const cache = readFileSync(new URL('../lib/title-cache.ts', import.meta.url), 'utf8');
  const api = readFileSync(new URL('../lib/home-api.ts', import.meta.url), 'utf8');
  assert.match(detail, /useSeriesCast\(item, secondaryReady && focused\)/);
  assert.match(detail, /mergeCastCredits\(aggregateCast, item\?\.castMembers, item\?\.cast\)/);
  assert.match(cache, /loadTMDBSeriesCast\(tmdbId!, source.tmdbToken!, signal\)/);
  assert.doesNotMatch(api, /loadTMDBSeriesCast/);
});


test('cast cards reserve a stable three-line area and expand for large text', () => {
  const standard = castRailLayout(1);
  assert.equal(standard.width, 112);
  assert.equal(standard.avatarSize, 96);
  assert.equal(standard.textGap, 2);
  assert.equal(standard.copyHeight, 59);
  assert.equal(standard.height, 163);
  assert.equal(standard.itemExtent, 128);
  const large = castRailLayout(2);
  assert.equal(large.copyHeight, 116);
  assert.ok(large.width > standard.width);
  assert.equal(large.height, 220);
  const roomy = castRailLayout(1, true);
  assert.equal(roomy.avatarSize, 112);
  assert.equal(roomy.width, 128);
  assert.equal(roomy.height, 179);
  assert.equal(roomy.itemExtent, 144);
  assert.equal(castRoleLineLimit(1), 2);
  assert.equal(castRoleLineLimit(2), 1);
  assert.equal(castRoleLineLimit(8), 1);
});
