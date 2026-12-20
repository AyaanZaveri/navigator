const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');
const addonPoster = 'https://bingecat.com/ui/artwork-cache/poster/tt123.jpg';
const canonicalPoster = 'https://image.tmdb.org/t/p/w500/canonical.jpg';
const cinePoster = 'https://images.metahub.space/poster/small/tt123/img';
const item = { id: 'tt123', name: 'Add-on title', type: 'movie', poster: addonPoster,
  description: 'Add-on description', addonTransportUrl: 'fixture', year: 2001 };
let tmdbCalls = 0, cineCalls = 0;
const service = load('lib/server/addon-metadata.ts', {
  'server-only': {},
  '@/lib/tmdb-credentials': {},
  '@/lib/tmdb-artwork': {},
  '@/lib/tmdb': { fetchTMDB: async () => {
    tmdbCalls++;
    return { movie_results: [{ id: 456, title: 'Canonical title', poster_path: '/canonical.jpg', release_date: '2002-01-01', overview: 'Canonical description', genre_ids: [878, 18, 878] }] };
  } },
  '@/lib/cinemeta': { cinemetaMetadata: async () => { cineCalls++; return { id: 'tt123', name: 'Cinemeta title', poster: cinePoster, year: 2003 }; } },
});
(async () => {
  const tmdb = await service.normalizeAddonTitle(item, { provider: 'auto', token: 'fixture', preferAddonMetadata: false });
  assert.equal(tmdb.poster, canonicalPoster);
  assert.equal(tmdb.name, 'Canonical title');
  assert.equal(tmdb.year, 2002);
  assert.equal(tmdb.tmdbId, 456);
  assert.deepEqual([...tmdb.genres], ['Sci-Fi', 'Drama'], 'TMDB titles keep short genre names for poster cards');
  assert.equal(tmdb.id, item.id, 'Keep add-on routing identity');
  assert.equal(tmdb.addonTransportUrl, item.addonTransportUrl);
  const cinemeta = await service.normalizeAddonTitle(item, { provider: 'cinemeta', token: 'fixture', preferAddonMetadata: false });
  assert.equal(cinemeta.poster, cinePoster);
  assert.equal(cinemeta.name, 'Cinemeta title');
  assert.equal(cinemeta.year, 2003);
  assert.equal(tmdbCalls, 1, 'Explicit Cinemeta does not ask TMDB');
  assert.equal(cineCalls, 1);
  const addon = await service.normalizeAddonTitle(item, { provider: 'tmdb', token: 'fixture', preferAddonMetadata: true });
  assert.equal(addon.poster, addonPoster);
  assert.equal(addon.name, item.name);
  assert.equal(tmdbCalls, 1, 'Opt-in retains supplied artwork without an extra provider request');
  const custom = { ...item, id: 'addon:unique' };
  assert.equal(await service.normalizeAddonTitle(custom, { provider: 'auto', preferAddonMetadata: false }), custom, 'Addon-only titles remain usable');
  const pending = new Map(), published = [];
  let preferAddonMetadata = false;
  const tick = () => new Promise(resolve => setImmediate(resolve));
  const search = load('lib/addon-search.ts', {
    'server-only': {},
    '@/app/actions/auth': { getInstalledAddons: async () => [{
      transportUrl: 'https://addon.test/manifest.json',
      manifest: { catalogs: ['fast', 'slow'].map(id => ({ id, type: 'movie', extra: [{ name: 'search' }] })) },
    }] },
    '@/lib/server/outbound-fetch': { outboundFetch: url => new Promise(resolve => pending.set(url.includes('/fast/') ? 'fast' : 'slow', resolve)) },
    '@/lib/server/addon-metadata': {
      readAddonMetadataPreference: async () => ({ provider: 'cinemeta', preferAddonMetadata }),
      normalizeAddonTitles: async (items, _preference, _signal, onItem) => { items.forEach(onItem); return items; },
    },
  });
  let finished = false;
  const searchWork = search.searchAddonCatalogs('title', undefined, undefined, items => published.push(...items)).then(items => { finished = true; return items; });
  await tick();
  pending.get('fast')({ ok: true, json: async () => ({ metas: [item] }) });
  await tick();
  assert.deepEqual(published.map(item => item.id), ['tt123']);
  assert.equal(finished, false, 'A fast catalog publishes before a slow catalog settles');
  pending.get('slow')({ ok: true, json: async () => ({ metas: [item, { ...item, id: 'tt124' }] }) });
  const matches = await searchWork;
  assert.deepEqual(Array.from(matches, item => item.id), ['tt123', 'tt124']);
  assert.deepEqual(published.map(item => item.id), ['tt123', 'tt124'], 'Late duplicate results are ignored');
  assert.ok(matches.every(match => !match.preferAddonMetadata), 'Default add-on search never overrides ranked canonical metadata');
  preferAddonMetadata = true;
  const optedInSearch = search.searchAddonCatalogs('title');
  await tick();
  pending.get('fast')({ ok: true, json: async () => ({ metas: [item] }) });
  pending.get('slow')({ ok: true, json: async () => ({ metas: [] }) });
  assert.equal((await optedInSearch)[0].preferAddonMetadata, true, 'Only explicit opt-in allows metadata enrichment of a ranked provider match');
  console.log('PASS: configured provider metadata is default, addon metadata is opt-in, and source IDs remain intact.');
})().catch(error => { console.error(error); process.exitCode = 1; });
