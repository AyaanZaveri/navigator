const assert = require('node:assert/strict');
const { load, hooks } = require('./test-support/react-hooks.cjs');
const pure = load('lib/library-page.ts', {}, { URLSearchParams });
const { INITIAL_LIBRARY_QUERY: initial, selectLibraryPage } = pure;
const items = Array.from({ length: 120 }, (_, i) => ({ id: `tt${i}`, type: 'movie', name: `Title ${String(i).padStart(3, '0')}`, releaseInfo: String(2000 + i), poster: `https://images.metahub.space/poster/small/tt${i}/img`, description: 'Large synopsis', genres: ['Drama', 'Crime'] }));
const tick = () => new Promise(resolve => setImmediate(resolve));
(async () => {
  assert.equal(selectLibraryPage(items, initial).items.length, 48);
  assert.equal(selectLibraryPage(items, { ...initial, search: 'Title 119' }).items[0].id, 'tt119', 'Search covers items outside the initial page');
  assert.equal(selectLibraryPage(items, { ...initial, sort: 'year', order: 'desc' }).items[0].id, 'tt119');
  const random = { ...initial, sort: 'random', seed: 123 };
  const randomized = [1, 2, 3].flatMap(page => selectLibraryPage(items, { ...random, page }).items.map(item => item.id));
  assert.equal(new Set(randomized).size, 120, 'Seeded pages form a complete permutation without repeats');
  assert.deepEqual(selectLibraryPage(items, random), selectLibraryPage(items, random));
  assert.notDeepEqual(selectLibraryPage(items, random), selectLibraryPage(items, { ...random, seed: 124 }));
  assert.equal(selectLibraryPage(items, { ...initial, page: 999 }).page, 3);
  assert.equal(pure.parseLibraryQuery(new URLSearchParams('page=-1&sort=invalid')).page, 1);

  let account = 'A', calls = 0, clock = 0, installed = true;
  const core = load('lib/server/library-page.ts', {
    'server-only': {},
    '@/app/actions/auth': { getAuthData: async () => ({ authKey: account, scopeKey: account }), getInstalledAddons: async () => installed ? [{ transportUrl: 'addon', manifest: { catalogs: [{ id: 'top' }] } }] : [] }, "@/lib/server/auth": { getAuthData: async () => ({ authKey: account, scopeKey: account }) },
    '@/app/actions/media': { fetchLibraryItems: async () => { calls++; await tick(); return { items: account === 'empty' ? [] : items, totalRecordCount: items.length }; } },
    '@/lib/library-page': pure, '@/lib/artwork': load('lib/artwork.ts'),
  }, { Date: { now: () => clock } });
  const pages = await Promise.all([core.loadLibraryPage('addon', initial), core.loadLibraryPage('addon', { ...initial, page: 2 })]);
  assert.equal(calls, 1, 'Concurrent page reads share one snapshot');
  assert.equal(pages[0].items.length, 48);
  assert.equal(pages[0].items[0].description, undefined, 'Pages contain only card metadata');
  assert.deepEqual([...pages[0].items[0].genres], ['Drama'], 'Poster cards keep the first genre');
  assert.equal(pages[0].items[0].poster, 'https://images.metahub.space/poster/small/tt0/img', 'Cards keep their poster');
  assert.equal(pages[0].items[0].background, 'https://images.metahub.space/background/medium/tt0/img', 'Cards without a backdrop use the Cinemeta one');
  assert.equal(pages[0].items[0].logo, 'https://images.metahub.space/logo/medium/tt0/img', 'Cards without a logo use the Cinemeta one');
  assert.equal(pages[0].totalLibraryCount, 120);
  await core.loadLibraryPage('addon', { ...initial, search: 'Title 119' });
  assert.equal(calls, 1, 'Paging/searching reuse the short-lived catalog read');
  account = 'B'; await core.loadLibraryPage('addon', initial);
  assert.equal(calls, 2, 'Accounts cannot share private catalog snapshots');
  clock = 31_000; await core.loadLibraryPage('addon', initial);
  assert.equal(calls, 3, 'Expired catalogs refresh');
  account = 'empty';
  const beforeEmpty = calls;
  assert.equal((await core.loadLibraryPage('addon', initial)).items.length, 0);
  await core.loadLibraryPage('addon', { ...initial, search: 'anything' });
  assert.equal(calls, beforeEmpty + 1, 'Successful empty catalogs are cached too, avoiding repeated server work');
  installed = false;
  await assert.rejects(core.loadLibraryPage('addon', initial), core.LibraryNotFound);
  assert.equal(calls, beforeEmpty + 1, 'Membership is checked even with a cached snapshot');

  let active = 0, peak = 0;
  const jobs = new Map();
  const addon = { transportUrl: 'https://addon.test', manifest: { catalogs: Array.from({ length: 6 }, (_, i) => ({ id: String(i), type: 'movie' })) } };
  const actions = load('app/actions/media.ts', {
    'server-only': {},
    '@/lib/server/metadata-cache': {}, '@/lib/server/metadata-identity': {}, '@/lib/server/catalog-cache': {}, '@/lib/server/media-artwork': { resolveArtworkList: async items => items }, '@/lib/server/addon-metadata': { normalizeAddonTitles: async items => items },
    '@/lib/server/auth': { getAuthData: async () => ({ authKey: 'fixture-only' }) },
    '@/lib/server/outbound-fetch': { outboundFetch: 'fixture-fetch' },
    '@/lib/media/playback-details': load('lib/media/playback-details.ts'),
    './auth': { getInstalledAddons: async () => [addon] }, './tv-shows': {}, '@/lib/artwork': { mediaArtwork: () => ({}), publicArtworkUrl: () => undefined }, '@/lib/tmdb-artwork': {}, '@/lib/media-description': {}, '@/lib/stremio-watched': {},
  }, { AbortController, AbortSignal, fetch: url => new Promise(resolve => {
    active++; peak = Math.max(peak, active);
    jobs.set(url, () => { active--; resolve({ ok: true, json: async () => ({ metas: [{ id: url, type: 'movie', name: url }] }) }); });
  }) });
  const all = actions.fetchLibraryItems('https://addon.test', 100);
  await tick(); assert.equal(jobs.size, 4);
  jobs.get('https://addon.test/catalog/movie/3.json')(); await tick();
  jobs.get('https://addon.test/catalog/movie/4.json')(); await tick();
  for (const id of [0, 1, 2, 5]) jobs.get(`https://addon.test/catalog/movie/${id}.json`)();
  const catalog = await all;
  assert.equal(peak, 4);
  assert.equal(jobs.size, 6, 'Each catalog is fetched once');
  assert.deepEqual(Array.from(catalog.items, item => item.id), Array.from({ length: 6 }, (_, i) => `https://addon.test/catalog/movie/${i}.json`), 'Completion order cannot reorder providers');

  const h = hooks(), timers = new Map(), requests = [], pendingClient = [];
  let hold = false;
  let timerId = 0, layout = 'posters';
  const dependencies = new Proxy({
    react: { ...require('react'), ...h.react }, 'react/jsx-runtime': h.jsx, '@/lib/library-page': pure,
    '@/lib/library-layout': { useLibraryLayout: () => [layout, next => { layout = next; }] },
    '@/components/use-action-menu-highlight': { useActionMenuHighlight: () => ({ groupProps: { 'data-sort-highlight': '' }, highlightElement: 'sort-highlight', resetHighlight() {} }) },
  }, { has: () => true, get: (object, key) => key in object ? object[key] : new Proxy({}, { get: (_, name) => name }) });
  const { LibraryMediaList } = load('components/library-media-list.tsx', dependencies, {
    URLSearchParams, AbortController, setTimeout: callback => { timers.set(++timerId, callback); return timerId; }, clearTimeout: id => timers.delete(id),
    fetch: (url, options) => {
      requests.push({ url, signal: options.signal });
      const response = { ok: true, json: async () => selectLibraryPage(items, pure.parseLibraryQuery(new URL(url, 'http://app').searchParams)) };
      return hold ? new Promise(resolve => pendingClient.push(() => resolve(response))) : Promise.resolve(response);
    },
  });
  const firstPage = selectLibraryPage(items, initial);
  const render = () => { const tree = h.render(LibraryMediaList, { initialPage: firstPage, addonUrl: 'addon' }); h.flush(); return tree; };
  const find = (node, predicate) => !node || typeof node !== 'object' ? [] : [...(predicate(node) ? [node] : []), ...[].concat(node.props?.children ?? []).flatMap(child => find(child, predicate))];
  let tree = render();
  assert.equal(timers.size, 0, 'SSR initial page cannot be fetched a second time during hydration');
  assert.equal(find(tree, node => node.type === 'MediaCard').length, 48);
  const status = node => find(node, item => item.type === 'p' && item.props.role === 'status')[0].props.children;
  assert.equal(status(tree), '48 of 120 items');
  const sortGroup = find(tree, node => node.props?.['data-sort-highlight'] === '')[0];
  assert.ok(sortGroup && [].concat(sortGroup.props.children).includes('sort-highlight'), 'The sort menu has the sliding highlight of the player menu');
  assert.equal([].concat(sortGroup.props.children).flat(Infinity).filter(node => node?.props?.['data-card-menu-item'] === '').length, 4, 'Each sort option is a highlight row');
  find(tree, node => node.type === 'Button' && node.props.children === 'Load more')[0].props.onClick();
  tree = render();
  assert.equal(status(tree), 'Loading more…');
  const runTimer = async () => { const work = [...timers.values()]; timers.clear(); await Promise.all(work.map(run => run())); };
  await tick(); await tick(); tree = render();
  assert.ok(requests[0].url.includes('page=2'));
  const cards = find(tree, node => node.type === 'MediaCard');
  assert.equal(cards.length, 96, 'The next page adds to the titles already shown');
  assert.equal(cards[0].props.item.id, 'tt0');
  assert.equal(cards[48].props.item.id, 'tt48');
  assert.equal(cards[0].props.landscape, false);
  find(tree, node => node.type === 'Button' && node.props['aria-label'] === 'Landscape')[0].props.onClick();
  tree = render();
  assert.equal(find(tree, node => node.type === 'MediaCard')[0].props.landscape, true, 'The landscape view uses backdrop cards');
  assert.equal(find(tree, node => node.type === 'MediaCard')[0].props.wordmark, true, 'Landscape cards show the title logo');
  find(tree, node => node.type === 'Button' && node.props.children === 'Load more')[0].props.onClick();
  render(); await tick(); await tick(); tree = render();
  assert.equal(find(tree, node => node.type === 'MediaCard').length, 120);
  assert.equal(status(tree), '120 items');
  assert.equal(find(tree, node => node.type === 'Button' && node.props.children === 'Load more').length, 0, 'The last page ends the list');
  find(tree, node => node.type === 'Input')[0].props.onChange({ target: { value: 'Title 119' } });
  render(); await runTimer(); tree = render();
  assert.equal(find(tree, node => node.type === 'MediaCard').length, 1);
  assert.equal(find(tree, node => node.type === 'MediaCard')[0].props.item.id, 'tt119');
  hold = true;
  find(tree, node => node.type === 'Input')[0].props.onChange({ target: { value: 'Title 118' } });
  render();
  let work = [...timers.values()]; timers.clear(); const oldRead = work[0](); await tick();
  find(tree, node => node.type === 'Input')[0].props.onChange({ target: { value: 'Title 117' } });
  render();
  assert.equal(requests.at(-1).signal.aborted, true, 'Replacing a query aborts its request');
  work = [...timers.values()]; timers.clear(); const newRead = work[0](); await tick();
  pendingClient[1](); await newRead; tree = render();
  pendingClient[0](); await oldRead; tree = render();
  assert.equal(find(tree, node => node.type === 'MediaCard')[0].props.item.id, 'tt117', 'Late old queries cannot overwrite the latest library page');
  h.unmount();
  console.log('PASS: bounded server pages, global search/sort, stable random paging, one account-scoped catalog snapshot, expiry, authorization, concurrent catalogs, no hydration refetch, and continuous client loading with a landscape view.');
})().catch(error => { console.error(error); process.exitCode = 1; });
