const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');
const globals = { URL, URLSearchParams, Response, Date };
const addon = { id: 'fixture', name: 'Provider', transportUrl: 'https://addon.example/config/manifest.json?token=fixture' };
const signal = new AbortController().signal;
const fresh = () => load('lib/media/fetch-addon-streams.ts', {}, globals).fetchAddonStreams;
const streams = () => Response.json({ streams: [{ url: 'https://video.example/movie.mkv' }, { infoHash: 'fixture' }, { url: 123 }] });

(async () => {
    let calls = [];
    const fetchDirect = fresh();
    const result = await fetchDirect(addon, 'tt123:1:2', 'series', signal, async (url, init) => {
        calls.push(url);
        const parsed = new URL(url);
        assert.equal(parsed.pathname, '/config/stream/series/tt123%3A1%3A2.json');
        assert.equal(parsed.searchParams.get('token'), 'fixture');
        assert.equal(init.credentials, 'omit'); assert.equal(init.mode, 'cors');
        assert.equal(init.referrerPolicy, 'no-referrer'); assert.equal(init.headers, undefined);
        assert.equal(init.cache, 'default', 'Use normal provider-controlled HTTP caching');
        return streams();
    });
    assert.equal(calls.length, 1); assert.equal(result.length, 2);
    assert.equal(result[0].name, 'Provider'); assert.equal(result[1].infoHash, 'fixture');

    const mixed = await fresh()(addon, 'tt123', 'movie', signal, async () => Response.json({ streams: [
        { url: 'https://video.example/a.mkv', name: '[TB+] 1080p' },
        { url: 'https://video.example/b.mkv', name: '[TB download] 2160p' },
        { url: 'https://video.example/c.mkv', name: '⏳ 720p' },
        { url: 'https://video.example/d.mkv', name: '1080p' },
    ] }));
    assert.deepEqual(Array.from(mixed, stream => stream.url), ['https://video.example/a.mkv', 'https://video.example/d.mkv'],
        'Hide streams the add-on marks as uncached, and keep cached or unknown streams');

    for (const failure of ['network', 'timeout', 401, 403, 405]) {
        calls = [];
        await assert.rejects(fresh()(addon, 'tt123', 'movie', signal, async url => {
            calls.push(url);
            if (failure === 'network' || failure === 'timeout') throw new TypeError(failure);
            return new Response(null, { status: failure });
        }), failure === 'network' || failure === 'timeout' ? /browser could not connect/i : /rejected|Could not load streams/i);
        assert.equal(calls.length, 1, `${failure} must not cause a second provider request`);
    }
    calls = [];
    await fresh()({ id: addon.id, name: addon.name }, 'tt123', 'movie', signal, async (url, init) => {
        calls.push(url);
        assert.ok(url.startsWith('/api/streams/addon?'));
        assert.equal(init.credentials, 'same-origin');
        assert.equal(init.cache, 'no-store');
        return streams();
    });
    assert.equal(calls.length, 1, 'Legacy targets without a direct URL use the backend');
    for (const status of [404, 429, 500, 503]) {
        calls = [];
        await assert.rejects(fresh()(addon, 'tt123', 'movie', signal, async url => {
            calls.push(url); return new Response(null, { status });
        }), status === 429 ? /rate limited/ : /Could not load streams/);
        assert.equal(calls.length, 1, `${status} cannot trigger a second provider request`);
    }
    const abort = new AbortController();
    calls = [];
    await assert.rejects(fresh()(addon, 'tt123', 'movie', abort.signal, async url => {
        calls.push(url); abort.abort(); throw abort.signal.reason;
    }));
    assert.equal(calls.length, 1, 'Consumer cancellation does not fall back');
    await assert.rejects(fresh()(addon, 'tt123', 'movie', abort.signal, async () => assert.fail('Already aborted')));
    calls = [];
    await fresh()(addon, 'tt123', 'movie', signal, async url => { calls.push(url); return Response.json({ streams: [] }); });
    assert.equal(calls.length, 1, 'An empty result is successful');
    calls = [];
    await assert.rejects(fresh()(addon, 'tt123', 'movie', signal, async url => { calls.push(url); return Response.json({ invalid: [] }); }));
    assert.equal(calls.length, 1, 'Invalid provider data does not cause another request');

    // Exercise Retry-After across different titles, both direct and fallback.
    for (const backend of [false, true]) {
        let now = Date.now(), hits = 0;
        const api = load('lib/media/fetch-addon-streams.ts', {}, { ...globals, Date: class extends Date { static now() { return now; } } });
        const limited = async url => {
            hits++;
            if (backend) assert.ok(url.startsWith('/api/'));
            else assert.ok(url.startsWith('https://addon.example/'));
            return new Response(null, { status: 429, headers: { 'Retry-After': '120' } });
        };
        const target = backend ? { id: addon.id, name: addon.name } : addon;
        await assert.rejects(api.fetchAddonStreams(target, 'tt123', 'movie', signal, limited), /rate limited/);
        const before = hits;
        now += 90_000;
        await assert.rejects(api.fetchAddonStreams(target, 'tt456', 'movie', signal, limited), /rate limited/);
        assert.equal(hits, before, 'Respect the provider cooldown across titles');
        now += 31_000;
        await api.fetchAddonStreams(target, 'tt456', 'movie', signal, async () => streams());
    }

    const dependencies = {
        'next/server': { NextResponse: Response },
        '@/app/actions/auth': { getInstalledAddons: async () => [{ ...addon, manifest: { id: addon.id, name: addon.name, logo: 'https://addon.example/logo.png', resources: ['stream'] } }] },
        '@/lib/server/outbound-fetch': { outboundFetch: async () => new Response(null, { status: 429, headers: { 'Retry-After': '120' } }) },
    };
    const listing = load('app/api/streams/addons/route.ts', dependencies, globals);
    const targetsResponse = await listing.GET(new Request('https://app.example/api/streams/addons'));
    const targets = await targetsResponse.json();
    assert.equal(targets.addons[0].transportUrl, addon.transportUrl);
    assert.equal(targets.addons[0].logo, 'https://addon.example/logo.png');
    assert.match(targetsResponse.headers.get('Cache-Control'), /private.*no-store/);
    const route = load('app/api/streams/addon/route.ts', dependencies, globals);
    const limited = await route.GET(new Request('https://app.example/api/streams/addon?mediaItemId=tt123&addonId=fixture'));
    assert.equal(limited.status, 429); assert.equal(limited.headers.get('Retry-After'), '120');

    // Configured copies can share a manifest ID but return different sources.
    let installed = [
        { transportUrl: 'https://addon.example/private-config-a/manifest.json', manifest: { id: 'shared-provider', name: 'Cached provider A', resources: ['stream'] } },
        { transportUrl: 'https://addon.example/private-config-b/manifest.json', manifest: { id: 'shared-provider', name: 'TB Instant', resources: ['stream'] } },
        { transportUrl: 'https://other.example/manifest.json', manifest: { id: 'unique-provider', name: 'Other', resources: ['stream'] } },
    ];
    const called = [];
    const sharedDependencies = {
        'next/server': { NextResponse: Response },
        '@/app/actions/auth': { getInstalledAddons: async () => installed },
        '@/lib/server/outbound-fetch': { outboundFetch: async url => {
            called.push(url);
            return Response.json({ streams: [{ url: url.includes('private-config-a') ? 'https://video.example/a.mkv' : 'https://video.example/b.mkv' }] });
        } },
    };
    const sharedListing = load('app/api/streams/addons/route.ts', sharedDependencies, globals);
    const sharedRoute = load('app/api/streams/addon/route.ts', sharedDependencies, globals);
    const readTargets = async () => (await (await sharedListing.GET(new Request('https://app.example/api/streams/addons'))).json()).addons;
    const configured = await readTargets();
    assert.notEqual(configured[0].id, configured[1].id, 'Configured copies need different IDs so both can appear in the source filter');
    assert.equal(configured[2].id, 'unique-provider', 'Preserve IDs of unique providers for compatibility');
    for (const target of configured.slice(0, 2)) {
        assert.ok(!target.id.includes('private-config') && !target.id.includes('https:'), 'Do not leak configured URLs in provider IDs');
    }
    installed = [...installed].reverse();
    const reordered = await readTargets();
    assert.deepEqual(reordered.map(target => target.id), [...configured].reverse().map(target => target.id), 'IDs follow configured instances, not list order');
    const actions = load('app/actions/media.ts', { './auth': sharedDependencies['@/app/actions/auth'] }, globals);
    assert.deepEqual(Array.from(await actions.getStreamAddonTargets('movie'), target => target.id), reordered.map(target => target.id),
        'Server-side stream searches use the same configured instance identities');
    for (const target of configured.slice(0, 2)) {
        const request = new Request('https://app.example/api/streams/addon?' + new URLSearchParams({ mediaItemId: 'tt123', type: 'movie', addonId: target.id }));
        const result = await sharedRoute.GET(request);
        assert.equal(result.status, 200);
        assert.equal((await result.json()).streams[0].url, target.name === 'TB Instant' ? 'https://video.example/b.mkv' : 'https://video.example/a.mkv', 'Fallback lookups must find the matching configuration');
    }
    assert.deepEqual(called, ['https://addon.example/private-config-a/stream/movie/tt123.json', 'https://addon.example/private-config-b/stream/movie/tt123.json']);

    // The identity must not change based on supported content types. The same
    // copies can appear in different type-specific target lists.
    installed = installed.map(addon => addon.manifest.id !== 'shared-provider' ? addon : ({
        ...addon, manifest: { ...addon.manifest, resources: [{ name: 'stream', types: [addon.manifest.name === 'TB Instant' ? 'series' : 'movie'] }] },
    }));
    const movieTargets = await readTargets();
    assert.equal(movieTargets.find(target => target.name === 'Cached provider A').id, configured[0].id);
    const seriesTargets = (await (await sharedListing.GET(new Request('https://app.example/api/streams/addons?type=series'))).json()).addons;
    assert.equal(seriesTargets.find(target => target.name === 'TB Instant').id, configured[1].id);
    const lookup = (addonId, type) => new Request('https://app.example/api/streams/addon?' + new URLSearchParams({ mediaItemId: 'tt123', type, addonId }));
    assert.equal((await sharedRoute.GET(lookup(configured[1].id, 'movie'))).status, 404);
    assert.equal((await sharedRoute.GET(lookup(configured[1].id, 'series'))).status, 200);
    assert.equal(called.at(-1), 'https://addon.example/private-config-b/stream/series/tt123.json');
    installed = installed.filter(addon => addon.manifest.name !== 'Cached provider A');
    assert.equal((await sharedRoute.GET(lookup(configured[1].id, 'series'))).status, 200,
        'Previously issued instance IDs remain usable if the other copy has been removed');
    installed = installed.filter(addon => addon.manifest.id === 'unique-provider');
    const removed = await sharedRoute.GET(new Request('https://app.example/api/streams/addon?' + new URLSearchParams({ mediaItemId: 'tt123', addonId: configured[1].id })));
    assert.equal(removed.status, 404, 'An opaque ID does not bypass ownership');
    assert.equal(called.length, 4);

    // Both client entry points must preserve the rate-limit reason and honor
    // the same cooldown on a different title rather than starting another request.
    for (const shared of [false, true]) {
        let providerHits = 0;
        const browserFetch = async url => {
            if (url.startsWith('/api/streams/addons?')) return Response.json({ revision: 'fixture', addons: [addon] });
            assert.ok(url.startsWith('https://addon.example/'));
            providerHits++;
            return new Response(null, { status: 429, headers: { 'Retry-After': '120' } });
        };
        const env = { ...globals, TextEncoder, DOMException, fetch: browserFetch };
        if (shared) {
            const { createStreamQueries } = load('lib/media/stream-queries.ts', {}, env);
            const store = createStreamQueries('rate-limit-test');
            try {
                await assert.rejects(store.create('tt123', 'movie').promise, /rate limited/);
                await assert.rejects(store.create('tt456', 'movie').promise, /rate limited/);
            } finally { store.clear(); }
        } else {
            const { createPlaybackStreamRequest } = load('lib/media/fetch-playback-streams.ts', {}, env);
            await assert.rejects(createPlaybackStreamRequest('tt123', 'movie').promise, /rate limited/);
            await assert.rejects(createPlaybackStreamRequest('tt456', 'movie').promise, /rate limited/);
        }
        assert.equal(providerHits, 1, 'No provider request during the cooldown');
    }

    // Both public client entry points must use direct requests, including
    // canonical episode IDs and the shared query cache used by prefetch.
    for (const shared of [false, true]) {
        const requests = [];
        const browserFetch = async url => {
            requests.push(url);
            if (url.startsWith('/api/streams/addons?')) return Response.json({ revision: 'fixture', addons: [addon] });
            assert.ok(url.startsWith('https://addon.example/config/stream/series/tt123%3A1%3A2.json'));
            return streams();
        };
        const deps = { './fetch-playback-id': { fetchPlaybackId: async () => 'tt123' } };
        const env = { ...globals, TextEncoder, DOMException, fetch: browserFetch };
        if (shared) {
            const { createStreamQueries } = load('lib/media/stream-queries.ts', deps, env);
            const store = createStreamQueries('direct-test');
            try {
                const prefetch = store.speculate('tmdb:123:1:2', 'series');
                const page = store.create('tt123:1:2', 'series');
                const [result, pageResult] = await Promise.all([prefetch.promise, page.promise]);
                assert.equal(result[0].addonId, addon.id);
                assert.equal(pageResult[0].addonId, addon.id);
                await store.create('tt123:1:2', 'series').promise;
                assert.equal(requests.length, 2, 'Canonical aliases reuse direct results');
            } finally { store.clear(); }
        } else {
            const { createPlaybackStreamRequest } = load('lib/media/fetch-playback-streams.ts', deps, env);
            const result = await createPlaybackStreamRequest('tmdb:123:1:2', 'series').promise;
            assert.equal(result[0].addonId, addon.id);
            assert.equal(requests.length, 2);
        }
    }
    console.log('PASS: normal HTTP caching, direct add-on deduplication, legacy compatibility, fail-closed access errors, cancellation, validation and rate-limit cooldowns');
})().catch(error => { console.error(error); process.exitCode = 1; });
