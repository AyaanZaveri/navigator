const assert = require('node:assert/strict');
const { load, hooks } = require('./test-support/react-hooks.cjs');
const tick = () => new Promise(resolve => setImmediate(resolve));
const globals = { Error, Request, Response, URL, URLSearchParams, ReadableStream, TextEncoder, TextDecoder, AbortController, AbortSignal };
(async () => {
  let upstream, finish, fail, addonSignal, publishAddon, finishAddon;
  let holdAddons = false;
  const calls = [];
  const { GET } = load('app/api/search/suggestions/route.ts', {
    '@/lib/addon-search': { searchAddonCatalogs: async (_query, signal, _type, publish) => {
      addonSignal = signal; publishAddon = publish;
      if (!holdAddons) return [];
      return new Promise(resolve => {
        finishAddon = () => resolve([]);
        signal.addEventListener('abort', finishAddon, { once: true });
      });
    } },
    '@/lib/discovery': { searchDiscovery: (query, signal) => {
      calls.push(query); upstream = signal;
      return new Promise((resolve, reject) => { finish = resolve; fail = reject;
        signal.addEventListener('abort', () => reject(signal.reason), { once: true }); });
    } },
  }, globals);
  const read = async reader => {
    const { value, done } = await reader.read();
    return done ? null : JSON.parse(new TextDecoder().decode(value));
  };
  for (const query of ['', '   ', 'a'.repeat(301)]) {
    assert.equal((await GET(new Request(`http://app/api/search/suggestions?${new URLSearchParams({ q: query })}`))).status, 400);
  }
  assert.equal(calls.length, 0);
  for (const query of ['f1', 'it', 'x']) {
    const shortResponse = await GET(new Request(`http://app/api/search/suggestions?q=${query}`));
    assert.equal(calls.at(-1), query, 'Short titles must reach TMDB');
    finish({ provider: 'TMDB', results: [{ id: 'tmdb:911430', type: 'movie', name: query }] });
    assert.equal(shortResponse.status, 200);
    assert.equal(JSON.parse(await shortResponse.text()).sections[0].items[0].name, query);
  }
  calls.length = 0; holdAddons = true;
  const response = await GET(new Request('http://app/api/search/suggestions?q=Interstellar'));
  assert.deepEqual(calls, ['Interstellar'], 'Use one TMDB multi-search independently of installed add-ons');
  assert.equal(response.headers.get('cache-control'), 'private, no-store');
  assert.equal(response.headers.get('x-accel-buffering'), 'no');
  const reader = response.body.getReader();
  finish({ provider: 'TMDB', results: [{ id: 'tmdb:157336', type: 'movie', name: 'Interstellar' }] });
  assert.equal((await read(reader)).sections[0].items[0].id, 'tmdb:157336', 'Provider must publish before add-ons finish');
  publishAddon([{ id: 'tt0816692', type: 'movie', name: 'Interstellar' }]);
  assert.equal((await read(reader)).sections[0].items[0].id, 'tt0816692', 'Publish each add-on batch independently');
  publishAddon([{ id: 'tt1111111', type: 'series', name: 'Another result' }]);
  assert.equal((await read(reader)).sections[0].items[0].id, 'tt1111111');
  finishAddon(); assert.equal(await read(reader), null);

  const request = new AbortController();
  const cancelledResponse = await GET(new Request('http://app/api/search/suggestions?q=test', { signal: request.signal }));
  const cancelledReader = cancelledResponse.body.getReader();
  request.abort();
  assert.equal(await read(cancelledReader), null);
  assert.equal(upstream.aborted, true, 'Replaced queries cancel the TMDB request');
  assert.equal(addonSignal.aborted, true, 'Replaced queries cancel add-on requests');

  const cancelledBody = await GET(new Request('http://app/api/search/suggestions?q=test'));
  await cancelledBody.body.cancel();
  assert.equal(upstream.aborted, true, 'Disconnecting the reader cancels provider work');
  assert.equal(addonSignal.aborted, true, 'Disconnecting the reader cancels add-on work');

  const unavailable = await GET(new Request('http://app/api/search/suggestions?q=test'));
  const unavailableReader = unavailable.body.getReader();
  publishAddon([{ id: 'tt2222222', type: 'movie', name: 'Add-on result' }]);
  assert.equal((await read(unavailableReader)).sections[0].items[0].name, 'Add-on result', 'Add-ons can publish before the provider');
  fail(Error('TMDB unavailable')); finishAddon();
  assert.equal(await read(unavailableReader), null, 'A provider failure must not erase successful add-on results');

  holdAddons = false;
  const failed = await GET(new Request('http://app/api/search/suggestions?q=test'));
  fail(Error('Add a TMDB read access token in Connection settings'));
  assert.match(JSON.parse(await failed.text()).error, /TMDB read access token/);

  const encoder = new TextEncoder();
  const results = [];
  let cancelled = false;
  const sections = [{ key: 'one', items: [{ name: 'Épisode' }] }];
  const bytes = encoder.encode(JSON.stringify({ sections }) + '\n' + JSON.stringify({ sections: [{ key: 'two', items: [] }] }));
  const helper = load('lib/search-catalog-stream.ts', {}, { ...globals, fetch: async () => new Response(new ReadableStream({
    start(controller) { for (const byte of bytes) controller.enqueue(new Uint8Array([byte])); controller.close(); },
  })) });
  await helper.fetchSearchSuggestions('test', rows => results.push(...rows), new AbortController().signal);
  assert.equal(results.length, 2);
  assert.equal(results[0].items[0].name, 'Épisode', 'UTF-8 and JSON may span arbitrary network chunks');
  const broken = load('lib/search-catalog-stream.ts', {}, { ...globals, fetch: async () => new Response(new ReadableStream({
    start(controller) { controller.enqueue(encoder.encode('invalid json\n')); }, cancel() { cancelled = true; },
  })) });
  await assert.rejects(broken.fetchSearchSuggestions('test', () => {}, new AbortController().signal));
  assert.equal(cancelled, true, 'Malformed streams must release their network reader');

  let upstreamSignal;
  const actions = load('app/actions/search.ts', {
    '@/lib/server/auth': { getAuthData: async () => ({ authKey: 'fixture-only' }) },
    '@/lib/server/outbound-fetch': { outboundFetch: 'fixture-fetch' },
    react: { cache: fn => fn }, '@/lib/artwork': { publicArtworkUrl: () => '/poster' }, '@/lib/server/media-artwork': { resolveArtworkList: async items => items }, '@/lib/server/addon-metadata': { normalizeAddonTitles: async items => items },
    './auth': { getInstalledAddons: async () => [{ transportUrl: 'https://addon.test', manifest: {
      id: 'one', name: 'One', catalogs: [{ id: 'top', type: 'movie', extra: [{ name: 'search' }] }],
    } }] },
  }, { ...globals, console: { error() {} }, fetch: async (_url, init) => {
    upstreamSignal = init.signal;
    return new Promise((_, reject) => init.signal.addEventListener('abort', () => reject(init.signal.reason), { once: true }));
  } });
  const abort = new AbortController();
  const work = actions.searchCatalogSectionsForAddon('test', 'https://addon.test', abort.signal);
  await tick(); abort.abort();
  await assert.rejects(work);
  assert.equal(upstreamSignal.aborted, true);

  const h = hooks(), timers = new Map(), intentTimers = new Map(), suggestions = [], warmups = [], prefetched = [], prefetchKinds = [], metadata = [], metadataDetails = [], seerr = [];
  let allowed = true, playerVisible = false;
  let progressivePublish, progressiveFinish;
  let timerId = 0;
  let pathname = '/';
  const pushed = [], popListeners = new Set(), frames = [];
  const { SearchBar } = load('components/search-component.tsx', {
    react: h.react, 'react/jsx-runtime': h.jsx,
    '@/components/artwork-image': { ArtworkImage: 'artwork' },
    '@/components/stream-query-provider': { useMetadataWarmup: () => ({ enqueue: (title, intent) => { metadata.push([title.id, title.type, intent]); metadataDetails.push(title); } }) },
    '@/lib/route-prefetch': { routePrefetchAllowed: () => allowed, scheduleRoutePrefetch(href, warm) { const entry = { href, warm, cancelled: false }; warmups.push(entry); return () => { entry.cancelled = true; }; } },
    '@/lib/seerr-client': { warmSeerrStatus: ({ type, id }) => seerr.push(`${type}:${id}`) },
    'lucide-react': { Film: 'film', Star: 'star', Tv: 'tv' },
    'next/navigation': { useRouter: () => ({ push: href => pushed.push(href), prefetch: (href, options) => { prefetched.push(href); prefetchKinds.push(options?.kind); } }), usePathname: () => pathname, useSearchParams: () => new URLSearchParams() },
    '@/lib/search-catalog-stream': { fetchSearchSuggestions: async (query, publish, signal) => {
      suggestions.push({ query, signal });
      if (query === 'The rookie') {
        progressivePublish = publish;
        return new Promise(resolve => { progressiveFinish = resolve; });
      }
      publish([{ catalogType: 'multi', items: query === 'amazing race' ? [
        { id: 'tmdb:30957', type: 'series', name: 'The Amazing Race', communityRating: 6.9, poster: '/poster.jpg', background: '/backdrop.jpg' },
        { id: 'tmdb:45665', type: 'series', name: 'The Amazing Race Australia', communityRating: 8.3 },
        { id: 'tmdb:236182', type: 'series', name: 'Amazing Race Finland', communityRating: 10, poster: '/poster.jpg' },
        { id: 'tmdb:30957', type: 'series', name: 'Duplicate' },
        { id: 'tmdb:30957', type: 'movie', name: 'Different media type with same ID' },
        { id: 'tmdb:5', type: 'movie', name: 'Fifth' },
        { id: '6', type: 'person', name: 'Sixth' },
        { id: 'tmdb:7', type: 'series', name: 'Seventh' },
      ] : [{ id: 'tmdb:911430', type: 'movie', name: 'F1' }] }]);
    } },
    '@/components/arc/expanding-search/expanding-search': { ExpandingSearch: 'search' },
    '@/contexts/MediaPlayerContext': { useIsPlayerVisible: () => playerVisible },
  }, { AbortController, document: { addEventListener() {}, removeEventListener() {} },
    window: { addEventListener: (type, listener) => type === 'popstate' && popListeners.add(listener), removeEventListener: (_type, listener) => popListeners.delete(listener) },
    requestAnimationFrame: run => frames.push(run), cancelAnimationFrame() {},
    setTimeout(fn, delay) { assert.ok(delay === 300 || delay === 120); (delay === 120 ? intentTimers : timers).set(++timerId, fn); return timerId; },
    clearTimeout(id) { timers.delete(id); intentTimers.delete(id); },
  });
  const render = () => { const tree = h.render(SearchBar, {}); h.flush(); return tree; };
  let tree = render();
  tree.props.onValueChange(' f1 ');
  tree = render();
  assert.equal(tree.props.loading, true);
  assert.ok((tree.props.minQueryLength ?? 1) <= 2, 'The dropdown must display short-query results');
  assert.equal(suggestions.length, 0, 'Short queries retain the debounce');
  for (const [id, run] of timers) { timers.delete(id); await run(); }
  tree = render();
  assert.equal(suggestions[0].query, 'f1');
  assert.equal(tree.props.items[0].title, 'F1');
  tree.props.onValueChange('amazing race'); tree = render();
  for (const [id, run] of timers) { timers.delete(id); await run(); }
  tree = render();
  assert.deepEqual(Array.from(tree.props.items, item => item.id), [
    'series:tmdb:30957', 'series:tmdb:45665', 'series:tmdb:236182',
    'movie:tmdb:30957', 'movie:tmdb:5', 'person:6',
  ], 'Suggestions group the top six provider matches, with the strongest group first and provider rank preserved within each group');
  assert.equal(warmups.length, 0, 'Publishing six suggestions never prefetches six routes');
  tree.props.onItemIntent(tree.props.items[1]);
  assert.equal(warmups[0].href, '/series/tmdb:45665');
  tree.props.onItemIntent(tree.props.items[0]);
  assert.equal(warmups[0].cancelled, true, 'Moving selection cancels the old suggestion dwell');
  assert.equal(intentTimers.size, 1);
  assert.deepEqual(metadata, [], 'Metadata also waits for the selected result to settle');
  const flushIntent = () => { for (const [id, run] of intentTimers) { intentTimers.delete(id); run(); } };
  flushIntent();
  assert.equal(prefetched.length, 0, 'Metadata is independent of route warmup scheduling');
  assert.equal(metadataDetails[0].backdropUrl, '/backdrop.jpg');
  assert.equal(metadataDetails[0].details.poster, '/poster.jpg');
  warmups[1].warm(); assert.deepEqual(prefetched, ['/series/tmdb:30957']);
  assert.equal(prefetchKinds[0], 'full', 'A dynamic title needs the full route, not just its loading boundary');
  tree.props.onItemIntent(null); assert.equal(warmups[1].cancelled, true);
  tree.props.onItemIntent(tree.props.items[3]); flushIntent(); warmups[2].warm();
  tree.props.onItemIntent(tree.props.items[5]); warmups[3].warm();
  assert.equal(prefetched.at(-1), '/person/6');
  assert.deepEqual(metadata, [['tmdb:30957', 'series', true], ['tmdb:30957', 'movie', true]],
    'Warm the selected title and its artwork through the shared cache while person suggestions only warm their route');
  assert.deepEqual(seerr, ['series:tmdb:30957', 'movie:tmdb:30957'], 'The Seerr state is read ahead only for a settled title, never for a person');
  assert.equal(intentTimers.size, 0, 'Person results do not request media metadata');
  allowed = false;
  tree.props.onItemIntent(tree.props.items[0]); flushIntent();
  assert.equal(metadata.length, 2, 'Respect visibility and network policy at launch');
  allowed = true;
  tree.props.onItemIntent(tree.props.items[0]);
  playerVisible = true; render();
  assert.equal(intentTimers.size, 0, 'Opening playback cancels outstanding search intent');
  playerVisible = false; tree = render();
  tree.props.onItemIntent(tree.props.items[0]);
  tree.props.onValueChange('   ');
  tree = render();
  assert.equal(tree.props.loading, false);
  assert.equal(tree.props.items.length, 0);
  assert.equal(timers.size, 0, 'Blank input must not schedule a search');
  assert.equal(intentTimers.size, 0, 'Changing the query cancels pending metadata');
  assert.equal(suggestions[0].signal.aborted, true);
  tree.props.onValueChange('The rookie'); tree = render();
  const [timer, run] = Array.from(timers.entries()).at(-1);
  timers.delete(timer);
  const streamed = run();
  const rookie = { id: 'tmdb:79744', type: 'series', name: 'The Rookie', year: 2018 };
  const providerMatches = [rookie, { id: 'tmdb:201992', type: 'series', name: 'The Rookie: Feds', year: 2022 },
    { id: 'tmdb:6723', type: 'movie', name: 'The Rookie', year: 1990 },
    { id: 'tmdb:14635', type: 'movie', name: 'The Rookie', year: 2002 },
    { id: 'tmdb:7583', type: 'series', name: 'The Rookie', year: 2007 },
    { id: 'tmdb:30512', type: 'series', name: 'The Oldest Rookie', year: 1987 }];
  progressivePublish([{ key: 'tmdb', items: providerMatches }]);
  tree = render();
  assert.equal(tree.props.items[0].id, 'series:tmdb:79744', 'Render the top provider result immediately');
  assert.ok(tree.props.loading, 'Keep the loading state while more results can arrive');
  const initialIds = Array.from(tree.props.items, item => item.id);
  const lateMovies = [
    { id: 'tt0100514', tmdbId: 6723, type: 'movie', name: 'The Rookie', year: 1990 },
    { id: 'tt0265662', tmdbId: 14635, type: 'movie', name: 'The Rookie', year: 2002 },
    { id: 'tt0107985', type: 'movie', name: 'Rookie of the Year', year: 1993 },
    { id: 'tt0053224', type: 'movie', name: 'The Rookie', year: 1959 },
    { id: 'tt0031875', type: 'movie', name: 'The Rookie Cop', year: 1939 },
    { id: 'tt0000002', type: 'movie', name: 'Another Rookie', year: 2000 },
  ];
  for (const match of lateMovies) {
    progressivePublish([{ key: 'addons', items: [match] }]);
    tree = render();
    assert.deepEqual(Array.from(tree.props.items, item => item.id), initialIds,
      'Late add-on movies must not displace ranked provider suggestions or replace their IDs');
  }
  progressivePublish([{ key: 'addons', items: [{ id: 'tt7587890', tmdbId: 79744, type: 'series', name: 'The Rookie', year: 2018 }] }]);
  tree = render();
  assert.deepEqual(Array.from(tree.props.items, item => item.id), initialIds, 'An alias of the top match must not replace its provider identity');
  tree.props.onValueChange('new query'); tree = render();
  progressivePublish([{ key: 'addons', items: [{ id: 'tt0000001', type: 'movie', name: 'Stale' }] }]);
  progressiveFinish(); await streamed; tree = render();
  assert.equal(tree.props.items.length, 0, 'Old queries cannot publish late suggestions');
  assert.ok(tree.props.loading, 'Completion of an old query cannot clear a new query’s loading state');

  // Back from a title opened through a suggestion reopens the same search.
  tree.props.onValueChange('amazing race'); tree = render();
  for (const [id, run] of timers) { timers.delete(id); await run(); }
  tree = render();
  const chosen = tree.props.items[0], select = tree.props.onSelect;
  // A compact field clears its query as it closes, before onSelect runs.
  tree.props.onValueChange(''); tree = render();
  select(chosen);
  assert.deepEqual(pushed, ['/series/tmdb:30957']);
  pathname = '/series/tmdb:30957'; tree = render(); tree = render();
  assert.equal(tree.props.value, '', 'Opening the title does not restore the search on the title page');
  popListeners.forEach(listener => listener());
  pathname = '/'; render(); tree = render();
  assert.equal(tree.props.value, 'amazing race', 'Back restores the query');
  assert.equal(tree.props.items[0].id, chosen.id, 'Back restores the suggestions without searching again');
  assert.equal(tree.props.loading, false);
  assert.equal(timers.size, 0, 'Restored suggestions do not start a new request');
  let opened = 0;
  tree.props.controlRef.current = { open: () => { opened++; } };
  frames.splice(0).forEach(run => run());
  assert.equal(opened, 1, 'Back reopens the results panel');
  h.unmount();
  console.log('PASS: public TMDB suggestions, native result ordering, one-request lookup, cancellation, token errors, split UTF-8 chunks and reader cleanup.');
})().catch(error => { console.error(error); process.exitCode = 1; });
