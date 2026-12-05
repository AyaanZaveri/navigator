import assert from 'node:assert/strict';
import { test } from 'node:test';
import { QueryClient } from '@tanstack/react-query';
import { createAccountHomeCache, HOME_CACHE_ACCOUNT_KEY, HOME_CACHE_MAX_AGE, HOME_CACHE_PUBLIC_KEY, persistPublicHome, restorePublicHome, titleArtworkKey, titleArtworkSummary } from '../lib/home-startup-cache-core.ts';

function storage() {
  const values = new Map();
  return {
    getItem: async key => values.get(key) ?? null,
    setItem: async (key, value) => { values.set(key, value); },
    removeItem: async key => { values.delete(key); },
  };
}

test('Home snapshot restores public metadata before refresh, never native refs or account data', async () => {
  const store = storage();
  const client = new QueryClient();
  const now = Date.now();
  const title = { id: 'tt123', type: 'movie', name: 'Cached title', background: 'https://images.metahub.space/background/medium/tt123/img' };
  const featuredKey = ['home-tmdb-hero', 3];
  const sectionKey = ['home-tmdb', 3, 'trending-movies'];
  const titleKey = ['title', 'movie', 'tt123', 3];
  client.setQueryData(featuredKey, [title], { updatedAt: now });
  client.setQueryData(sectionKey, { key: 'trending', sectionName: 'Trending', mediaItems: [title] });
  client.setQueryData(titleKey, title);
  client.setQueryData(['home-tmdb-hero', 2], [{ ...title, name: 'Old settings' }]);
  client.setQueryData(['title-logo', 'url'], { nativeImage: true });
  client.setQueryData(['home-continue-watching'], [{ name: 'Private account' }]);
  client.setQueryData(['stream-results'], { source: 'private' });
  client.setQueryData(['home-discovery', 'old'], { sections: [], featured: [] }, { updatedAt: now - HOME_CACHE_MAX_AGE - 1 });
  const persistence = persistPublicHome(client, store, () => 3);
  await persistence.flush();
  persistence.dispose();
  const raw = await store.getItem(HOME_CACHE_PUBLIC_KEY);
  assert.doesNotMatch(raw, /Private account|nativeImage|private|Old settings/);
  const restored = new QueryClient();
  await restorePublicHome(restored, store, 3, now + 1);
  assert.deepEqual(restored.getQueryData(featuredKey), [title]);
  assert.deepEqual(restored.getQueryData(titleKey), title);
  assert.equal(restored.getQueryState(featuredKey).dataUpdatedAt, now);
  assert.equal(restored.getQueryState(featuredKey).isInvalidated, false);
  assert.equal(restored.getQueryData(['home-tmdb-hero', 2]), undefined);
  await assert.rejects(restored.fetchQuery({ queryKey: featuredKey, queryFn: async () => { throw Error('offline'); }, retry: false }));
  assert.deepEqual(restored.getQueryData(featuredKey), [title]);
  client.clear();
  restored.clear();
});

test('account snapshot cannot cross a session change or restore when signed out', async () => {
  const store = storage();
  let scope = 'first';
  const cache = createAccountHomeCache(store, async () => scope);
  await cache.store('first', 'resume', [{ name: 'Previous account' }]);
  await cache.store('first', 'addons', []);
  assert.deepEqual((await cache.read()).resume, [{ name: 'Previous account' }]);
  scope = 'second';
  assert.equal(await cache.read(), undefined);
  await cache.store('first', 'resume', [{ name: 'Late result' }]);
  assert.equal(await cache.read(), undefined);
  await cache.store('second', 'resume', [{ name: 'New account' }]);
  assert.deepEqual((await cache.read()).resume, [{ name: 'New account' }]);
  scope = null;
  await cache.clear();
  assert.equal(await cache.read(), undefined);
  assert.equal(await store.getItem(HOME_CACHE_ACCOUNT_KEY), null);
});

test('invalid or expired Home caches never block hydration', async () => {
  const store = storage();
  const client = new QueryClient();
  await store.setItem(HOME_CACHE_PUBLIC_KEY, 'not JSON');
  await restorePublicHome(client, store, 1);
  assert.equal(client.getQueryCache().getAll().length, 0);
  await store.setItem(HOME_CACHE_ACCOUNT_KEY, JSON.stringify({ scope: 'first', updatedAt: Date.now() - HOME_CACHE_MAX_AGE - 1, resume: [] }));
  const cache = createAccountHomeCache(store, async () => 'first');
  assert.equal(await cache.read(), undefined);
  client.clear();
});


test('large detail payloads cannot crowd out compact artwork for every resume title', async () => {
  const store = storage();
  const client = new QueryClient();
  const ids = Array.from({ length: 24 }, (_, index) => 'tt' + (10000 + index));
  for (const id of ids) {
    client.setQueryData(['title', 'series', id, 7], {
      id, type: 'series', name: 'Large series', textlessBackdrop: 'https://image.tmdb.org/t/p/w1280/example.jpg',
      logo: 'https://image.tmdb.org/t/p/w500/logo.png', episodes: [{ description: 'x'.repeat(120_000) }],
    });
  }
  const cache = persistPublicHome(client, store, () => 7);
  await cache.flush();
  cache.dispose();
  const restored = new QueryClient();
  await restorePublicHome(restored, store, 7);
  for (const id of ids) {
    const artwork = restored.getQueryData(titleArtworkKey('series', id, 7));
    assert.equal(artwork.textlessBackdrop, 'https://image.tmdb.org/t/p/w1280/example.jpg');
    assert.equal(artwork.logo, 'https://image.tmdb.org/t/p/w500/logo.png');
    assert.equal(artwork.episodes, undefined);
    assert.equal(restored.getQueryData(['title', 'series', id, 7]), undefined);
  }
  assert.equal(titleArtworkSummary({ id: ids[0], type: 'series', name: 'Title', logo: 'https://other.example/private' }).logo, undefined);
  client.clear(); restored.clear();
});

test('account catalog snapshots preserve metadata preference revision across resume updates', async () => {
  const store = storage();
  const cache = createAccountHomeCache(store, async () => 'account');
  await cache.store('account', 'addons', [{ key: 'addon', mediaItems: [] }], 4);
  await cache.store('account', 'resume', []);
  assert.equal((await cache.read()).addonsRevision, 4);
  await cache.store('account', 'addons', [], 5);
  assert.equal((await cache.read()).addonsRevision, 5);
});
