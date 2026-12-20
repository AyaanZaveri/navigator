const assert = require('node:assert/strict');
const { load, hooks } = require('./test-support/react-hooks.cjs');

const session = { server: 'https://media.test/proxy/jellyfin', token: 'private-stream-token', serverId: 'server' };
const globals = { URL, URLSearchParams, Request, Response, console: { log() {} } };
const { toStreams } = load('lib/server/jellyfin/streams.ts', { './api': {} }, globals);
const [stream] = toStreams(session, { Id: 'episode-17', MediaSources: [{ Id: 'version-2' }] });
const lookup = { id: 'tmdb:1234', type: 'series', season: 2, episode: 7, duration: 1800, streamUrl: stream.url };
const signal = new AbortController().signal;
const segment = (Type, start, end) => ({ Type, StartTicks: start * 1e7, EndTicks: end * 1e7 });
const intro = segment('Intro', 12.25, 54);
const credits = segment('Outro', 1700, 1801);
const recap = segment('Recap', -1, 12);
let items = [credits, intro, recap];
let connected = true;
const upstream = [], calls = [], translations = [];
const { POST } = load('app/api/skip-segments/jellyfin/route.ts', {
    'next/headers': { cookies: async () => ({ get: name => name === 'jellyfin' ? { value: 'sealed' } : undefined }) },
    '@/lib/server/jellyfin/session': { JELLYFIN_COOKIE: 'jellyfin', readJellyfinSession: async value => connected && value === 'sealed' ? session : null },
    '@/lib/server/jellyfin/api': { jellyfin: async (current, path, options) => {
        upstream.push({ current, path, options });
        if (items instanceof Error) throw items;
        return { Items: items, Server: 'private' };
    } },
}, globals);
const route = (body, options = {}) => POST(new Request('https://navigator.test/api/skip-segments/jellyfin', {
    method: 'POST', body: JSON.stringify(body), ...options,
}));
const resolve = async id => { translations.push(id); return 'tt1234567'; };
const local = '/api/skip-segments/jellyfin';
const fetcher = async (url, options) => {
    calls.push({ url, options });
    if (url === local) return route(null, options);
    return Response.json({
        intro: { start_ms: 50000, end_ms: 90000 },
        recap: [{ start_ms: 2000, end_ms: 15000 }, { start_ms: 0, end_ms: 12000 }],
        credits: [{ start_ms: 1660000, end_ms: null }],
    });
};
const skips = load('lib/media/skip-segments.ts', {}, { ...globals, fetch: fetcher });
const { fetchSkipSegments, DEFAULT_SKIP_TIMING_ORDER: all } = skips;
const plain = value => JSON.parse(JSON.stringify(value));
const reset = () => { calls.length = upstream.length = translations.length = 0; };
async function run() {
    const valid = { server: session.server, itemId: 'episode-17', duration: lookup.duration };
    for (const bad of [{ itemId: '../other' }, { itemId: 'a/b' }, { duration: 0 }, { duration: '1800' }]) {
        assert.equal((await route({ ...valid, ...bad })).status, 400);
    }
    for (const server of ['https://other.test', 'https://media.test/proxy']) {
        assert.equal((await route({ ...valid, server })).status, 403);
    }
    connected = false;
    assert.equal((await route(valid)).status, 403);
    connected = true;
    assert.equal(upstream.length, 0);
    const complete = await fetchSkipSegments(lookup, signal, resolve);
    assert.deepEqual(plain(complete), [
        { kind: 'recap', start: 0, end: 12, provider: 'jellyfin' },
        { kind: 'intro', start: 12.25, end: 54, provider: 'jellyfin' },
        { kind: 'credits', start: 1700, end: 1800, provider: 'jellyfin' },
    ]);
    assert.equal(upstream[0].path, '/MediaSegments/episode-17');
    assert.equal(upstream[0].current, session);
    assert.ok(upstream[0].options.signal instanceof AbortSignal);
    assert.deepEqual(calls.map(c => c.url), [local]);
    assert.equal(calls[0].options.credentials, 'same-origin');
    assert.deepEqual(JSON.parse(calls[0].options.body), valid);
    assert.equal(translations.length, 0);
    assert.match((await route(valid)).headers.get('cache-control'), /no-store/);

    reset();
    items = [intro, null, {}, { Type: 'Recap', StartTicks: 0 }, segment('Intro', 1250, 1300),
        segment('Recap', 0, 1800), segment('Outro', 4, 1200), segment('Unknown', 0, 8), segment('Recap', 20, 10)];
    const offline = await fetchSkipSegments({ ...lookup, id: 'local-item', episode: undefined }, signal, resolve);
    assert.deepEqual(plain(offline), [complete[1]], 'Server segments need no catalog ID or episode number');
    assert.equal(calls.length, 1);
    reset();
    const updates = [];
    const merged = await fetchSkipSegments(lookup, signal, resolve, fetcher, value => updates.push(value),
        all, ['skipdb', 'introdb']);
    assert.equal(calls[0].url, local);
    assert.equal(calls.length, 2);
    assert.match(calls[1].url, /^https:\/\/api\.theintrodb\.org/);
    assert.equal(calls[1].options.credentials, 'omit');
    assert.equal(JSON.stringify(calls[1]).includes('media.test'), false);
    assert.equal(JSON.stringify(calls).includes(session.token), false);
    assert.equal(translations.length, 0);
    assert.deepEqual(plain(updates[0]), [complete[1]]);
    assert.deepEqual(plain(merged).map(({ kind, end, provider }) => [kind, end, provider]),
        [['recap', 12, 'theintrodb'], ['intro', 54, 'jellyfin'], ['credits', 1800, 'theintrodb']]);
    assert.ok(updates.every(plan => plan.find(s => s.kind === 'intro').provider === 'jellyfin'));

    items = new Error('Server does not support media segments');
    for (const [provider, prefix] of [['introdb', '/api/skip-segments/introdb?'], ['skipdb', 'https://api.skipdb.tv/']]) {
        reset();
        await fetchSkipSegments(lookup, signal, resolve, fetcher, undefined, all, all.filter(item => item !== provider));
        assert.deepEqual(translations, [lookup.id]);
        assert.equal(calls.length, 2);
        assert.ok(calls[1].url.startsWith(prefix));
    }
    reset();
    for (const streamUrl of ['https://cdn.test/movie.mp4', 'https://cdn.test/Videos/123/stream', 'blob:example']) {
        await fetchSkipSegments({ ...lookup, streamUrl }, signal, resolve, fetcher, undefined, all, all);
    }
    assert.equal(calls.length + translations.length, 0);
    const controller = new AbortController();
    const aborted = await fetchSkipSegments(lookup, controller.signal, resolve, async () => {
        controller.abort();
        return Response.json(complete);
    }, () => assert.fail('Cancelled lookup published a result'));
    assert.equal(aborted.length + translations.length, 0);

    // Exercise the actual player's settings-to-fetch wiring and credits action.
    reset();
    items = [intro, segment('Outro', 1570, 1600), credits];
    const host = hooks();
    const prefs = { skipTimingOrder: all, onlineSkipTimingsEnabled: false, disabledSkipTimingProviders: [] };
    const { PlayerSkipSegments } = load('components/player-skip-segments.tsx', {
        react: host.react, 'react/jsx-runtime': host.jsx, 'lucide-react': { FastForward: 'icon' },
        '@/app/actions/skip-segments': { resolveSkipIMDbId: resolve },
        '@/lib/media/skip-segments': skips,
        '@/contexts/settings-context': { useSettings: () => ({ playbackPreferences: prefs }) },
    }, globals);
    const mediaRef = { current: new EventTarget() };
    let advanced = 0, resolved;
    const props = { lookup, mediaRef, onSeek() {}, onSkipCredits() { advanced++; }, onResolved(value) { resolved = value; } };
    const render = currentTime => {
        const tree = host.render(PlayerSkipSegments, { ...props, currentTime });
        host.flush();
        return tree.props.children.find(child => child && !child.props.disabled);
    };
    render(15);
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(resolved.length, 3);
    assert.deepEqual(calls.map(c => c.url), [local], 'Master switch keeps Jellyfin only');
    assert.equal(translations.length, 0);
    render(1580).props.onClick({ stopPropagation() {} });
    assert.equal(mediaRef.current.currentTime, 1600);
    assert.equal(advanced, 0);
    render(1720).props.onClick({ stopPropagation() {} });
    assert.equal(advanced, 1);
    host.unmount();
    console.log('PASS: authenticated Jellyfin timing lookup, provider switches, server priority, gap filling, cancellation and credits.');
}
run().catch(error => { console.error(error); process.exitCode = 1; });
