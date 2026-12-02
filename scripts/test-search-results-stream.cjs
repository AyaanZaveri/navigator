const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');
const globals = { Request, Response, URL, ReadableStream, TextEncoder, TextDecoder, AbortController, AbortSignal, Error };
const movie = { type: 'movie', id: 'tmdb:12', tmdbId: 12, name: 'Movie', year: 2020 };
const alias = { type: 'movie', id: 'tt1111111', imdbId: 'tt1111111', tmdbId: 12, name: 'Different name', year: 2021 };
const show = { type: 'series', id: 'tmdb:13', name: 'Show', year: 2020 };
const addonOnly = { type: 'movie', id: 'tt2222222', name: 'Add-on only', year: 2022 };
const page = (results, totalResults = results.length) => ({ results, totalPages: results.length ? 2 : 0, totalResults, provider: 'TMDB' });
const pending = new Map();
let addonPublish, addonFinish, addonSignal;
const { GET } = load('app/api/search/results/stream/route.ts', {
    '@/lib/discovery': { searchDiscovery: (_query, signal, type, number) => {
        assert.equal(number, 1);
        return new Promise((resolve, reject) => {
            pending.set(type || 'all', { resolve, reject, signal });
            signal.addEventListener('abort', () => reject(signal.reason), { once: true });
        });
    } },
    '@/lib/addon-search': { searchAddonCatalogs: (_query, signal, _kind, publish) => {
        addonPublish = publish; addonSignal = signal;
        return new Promise(resolve => {
            addonFinish = () => resolve([]);
            signal.addEventListener('abort', addonFinish, { once: true });
        });
    } },
}, globals);
const { createSearchResultsStore } = load('lib/search-results.ts', {}, globals);
async function run() {
    for (const q of ['', 'x'.repeat(301)]) {
        assert.equal((await GET(new Request(`https://app/api/search/results/stream?q=${q}`))).status, 400);
    }
    assert.equal(pending.size, 0);
    const response = await GET(new Request('https://app/api/search/results/stream?q=Example'));
    assert.equal(response.status, 200);
    assert.equal(response.headers.get('content-type'), 'application/x-ndjson; charset=utf-8');
    assert.equal(pending.size, 4, 'All provider filters start concurrently');
    const reader = response.body.getReader();
    const read = async () => {
        const { value, done } = await reader.read();
        return done ? null : JSON.parse(new TextDecoder().decode(value));
    };
    const requests = [];
    const store = createSearchResultsStore(undefined, async (filter, number, signal) => {
        requests.push({ filter, number, signal });
        return page([show], 1);
    });
    store.activate('all');
    assert.ok(store.getSnapshot().all.initialPending);
    pending.get('all').resolve(page([movie], 10));
    let event = await read();
    assert.equal(event.kind, 'provider'); assert.equal(event.filter, 'all');
    store.receiveInitial(event);
    assert.equal(store.getSnapshot().all.results[0].id, movie.id, 'Display the provider before slower filters and add-ons finish');
    assert.ok(store.getSnapshot().movie.initialPending);
    await store.loadMore('all'); assert.equal(requests.length, 0, 'Do not paginate while first-page sources are still arriving');

    addonPublish([alias, addonOnly]);
    event = await read(); assert.equal(event.kind, 'addon'); store.receiveInitial(event);
    assert.deepEqual(Array.from(store.getSnapshot().all.results, item => item.id), [movie.id, addonOnly.id], 'Keep the provider ID and rank for aliases, then add new titles');
    assert.equal(store.getSnapshot().all.totalResults, 11);
    assert.deepEqual(Array.from(store.getSnapshot().movie.results, item => item.id), [alias.id, addonOnly.id], 'Add-ons also publish to their type filter');
    const firstCard = store.getSnapshot().all.results[0];

    addonPublish([movie, { ...addonOnly, name: 'Duplicate' }, show]);
    store.receiveInitial(await read());
    assert.deepEqual(Array.from(store.getSnapshot().all.results, item => item.id), [movie.id, addonOnly.id, show.id], 'Multiple add-on batches deduplicate while adding results without displacing the provider');
    assert.equal(store.getSnapshot().all.results[0], firstCard);

    pending.get('movie').resolve(page([movie], 8));
    store.receiveInitial(await read());
    assert.equal(store.getSnapshot().movie.totalResults, 9, 'Movie filter receives its own provider count and only its add-on titles');
    pending.get('person').resolve(page([])); store.receiveInitial(await read());
    pending.get('series').reject(Error('Cannot load TV shows'));
    store.receiveInitial(await read());
    addonFinish(); assert.equal(await read(), null); store.finishInitial();
    assert.equal(store.getSnapshot().all.initialPending, false);
    assert.equal(store.getSnapshot().series.error, 'Cannot load TV shows');
    assert.equal(store.getSnapshot().series.results[0].id, show.id, 'A failing provider must not erase another source’s successful titles');
    store.activate('series');
    await store.loadMore('series', true);
    assert.equal(requests[0].number, 1, 'Retry the actual failed initial page, not page two');
    assert.equal(store.getSnapshot().series.error, null);
    assert.equal(store.getSnapshot().series.nextPage, 2);
    store.activate('all');
    await store.loadMore('all'); assert.equal(requests[1].number, 2);
    assert.equal(store.getSnapshot().all.results[0], firstCard, 'Pagination preserves mounted cards');
    store.stop();

    // The user reported that the 2018 series briefly appeared before late
    // movie results displaced it. The grid must use the same policy as suggestions.
    const rookie = { type: 'series', id: 'tmdb:79744', name: 'The Rookie', year: 2018, poster: '/provider.jpg' };
    const lateFilms = Array.from({ length: 7 }, (_, index) => ({ type: 'movie', id: `tt${10000 + index}`, name: `Rookie movie ${index}`, year: 2020 }));
    const preferred = { type: 'series', id: 'tt7587890', tmdbId: 79744, name: 'The Rookie', year: 2018, poster: '/addon.jpg', preferAddonMetadata: true };
    const ranked = createSearchResultsStore(undefined, async () => page([show]));
    ranked.activate('all');
    ranked.receiveInitial({ kind: 'provider', filter: 'all', page: page([rookie, movie]), provider: 'TMDB' });
    for (const film of lateFilms) {
        ranked.receiveInitial({ kind: 'addon', items: [film] });
        assert.equal(ranked.getSnapshot().all.results[0], rookie, 'Late movies never outrank the provider’s top TV match');
    }
    ranked.receiveInitial({ kind: 'addon', items: [preferred] });
    assert.equal(ranked.getSnapshot().all.results[0].id, rookie.id, 'Artwork opt-in must not change identity or rank');
    assert.equal(ranked.getSnapshot().all.results[0].poster, preferred.poster, 'Opt-in still selects add-on artwork');
    ranked.finishInitial();
    const firstPageIds = Array.from(ranked.getSnapshot().all.results, item => item.id);
    await ranked.loadMore('all');
    assert.deepEqual(Array.from(ranked.getSnapshot().all.results, item => item.id), [...firstPageIds, show.id], 'Pagination appends after the first ranked page and supplemental results');
    ranked.stop();

    const early = createSearchResultsStore(undefined, async () => page([]));
    const provisional = { ...rookie, poster: '/old-addon.jpg' };
    early.receiveInitial({ kind: 'addon', items: [provisional, ...lateFilms] });
    assert.equal(early.getSnapshot().all.results[0], provisional, 'Add-ons can still appear while discovery is pending');
    early.receiveInitial({ kind: 'provider', filter: 'all', page: page([rookie, movie]), provider: 'TMDB' });
    assert.equal(early.getSnapshot().all.results[0], rookie, 'Provider artwork supersedes provisional data by default');
    assert.equal(early.getSnapshot().all.results[1], movie, 'Arrival order cannot determine final rank');

    const next = await GET(new Request('https://app/api/search/results/stream?q=New'));
    await next.body.cancel();
    assert.ok([...pending.values()].every(request => request.signal.aborted), 'Cancelling the stream cancels every provider request');
    assert.equal(addonSignal.aborted, true);

    const pendingCatalogs = new Map(), partial = [];
    const discovery = load('lib/discovery.ts', {
        'server-only': {}, react: { cache: fn => fn },
        '@/lib/server/metadata-provider': { getMetadataProvider: async () => 'cinemeta' },
        '@/lib/tmdb-credentials': { getTMDBToken: async () => undefined },
        '@/lib/tmdb-discovery': {},
        '@/lib/cinemeta': { cinemetaCatalog: type => new Promise((resolve, reject) => pendingCatalogs.set(type, { resolve, reject })) },
    }, globals);
    const cinemeta = discovery.searchDiscovery('Example', new AbortController().signal, undefined, 1, update => partial.push(update));
    await new Promise(resolve => setImmediate(resolve));
    pendingCatalogs.get('series').resolve([show]);
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(partial[0].results[0].id, show.id, 'Cinemeta TV results are independent of its movie catalog');
    pendingCatalogs.get('movie').resolve([movie]);
    const combined = await cinemeta;
    assert.deepEqual(Array.from(combined.results, item => item.id), [movie.id, show.id], 'Cinemeta preserves balanced final ranking');
    const failedCatalog = discovery.searchDiscovery('Example', new AbortController().signal, undefined, 1, () => {});
    await new Promise(resolve => setImmediate(resolve));
    pendingCatalogs.get('movie').reject(Error('Unavailable'));
    pendingCatalogs.get('series').resolve([show]);
    assert.equal((await failedCatalog).results.length, 1, 'One Cinemeta catalog failure must not erase another’s results');

    console.log('PASS: first-page NDJSON streams provider filters and add-ons independently, handles ID aliases, failure, retry, pagination and cancellation.');
}
run().catch(error => { console.error(error); process.exitCode = 1; });
