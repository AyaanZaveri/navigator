const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

const env = { NODE_ENV: 'production' };
const globals = { process: { env }, Request, Response, Headers, URL, AbortController, AbortSignal, Error, Date, JSON, RegExp,
    console: { log() {}, error() {} } };
const plain = value => JSON.parse(JSON.stringify(value));
const desktop = run => {
    env.NAVIGATOR_DESKTOP = '1'; env.HOSTNAME = '127.0.0.1';
    try { return run(); } finally { delete env.NAVIGATOR_DESKTOP; delete env.HOSTNAME; }
};

// Status rules shared by the title page and the server action.
const seerr = load('lib/seerr.ts', {}, globals);
const { SEERR_MEDIA: M, SEERR_REQUEST: R } = seerr;
assert.equal(seerr.seerrState(M.AVAILABLE, [{ status: R.PENDING }]), 'available');
assert.equal(seerr.seerrState(undefined), 'requestable');
assert.equal(seerr.seerrState(M.UNKNOWN, [{ status: R.PENDING }]), 'pending', 'a fresh request wins over UNKNOWN');
assert.equal(seerr.seerrState(M.PENDING, [{ status: R.APPROVED }]), 'processing');
assert.equal(seerr.seerrState(M.PROCESSING), 'processing');
assert.equal(seerr.seerrState(M.UNKNOWN, [{ status: R.DECLINED }]), 'declined');
assert.equal(seerr.seerrState(M.UNKNOWN, [{ status: R.FAILED }]), 'failed');
assert.equal(seerr.seerrState(M.PARTIAL), 'partial');
assert.equal(seerr.seerrState(M.BLOCKLISTED), 'blocked');
assert.equal(seerr.seerrState(M.DELETED), 'requestable', 'a title removed from the server can be asked for again');
// 4K requests are a separate queue and must not mark the regular copy as requested.
assert.equal(seerr.seerrState(M.UNKNOWN, [{ status: R.PENDING, is4k: true }]), 'requestable');
// Season-level state reads only the requests that name that season.
const requests = [{ status: R.PENDING, seasons: [{ seasonNumber: 3 }] }];
assert.equal(seerr.seerrState(undefined, requests, 3), 'pending');
assert.equal(seerr.seerrState(undefined, requests, 4), 'requestable');
assert.equal(seerr.seerrState(M.PARTIAL, [], 2), 'partial', 'seerr takes no request for a season that is partly on the server');
assert.equal(seerr.seerrState(M.PARTIAL, [{ status: R.PENDING, seasons: [{ seasonNumber: 2 }] }], 2), 'pending');

// Only a download that is running reads as downloading. These lists are what Seerr 3.5.2 sent.
const queue = (status, seasonNumber = 3) => [{ status, episode: { seasonNumber } }];
assert.equal(seerr.seerrState(M.PROCESSING, [], 3, []), 'processing', 'a monitored season that has not aired');
assert.equal(seerr.seerrState(M.PROCESSING, [], 3, queue('downloading')), 'downloading');
assert.equal(seerr.seerrState(M.PROCESSING, [], 3, queue('completed')), 'downloading', 'a finished file is still on its way in');
for (const status of ['paused', 'queued', 'warning', 'failed', 'delay']) {
    assert.equal(seerr.seerrState(M.PROCESSING, [], 3, queue(status)), 'processing', `${status} is not downloading`);
}
assert.equal(seerr.seerrState(M.PROCESSING, [], 2, queue('downloading')), 'processing', 'another season is downloading');
assert.equal(seerr.seerrState(M.UNKNOWN, [], 3, queue('downloading')), 'downloading', 'the jellyfin scan reset the season mid-download');
assert.equal(seerr.seerrState(M.PROCESSING, [{ status: R.APPROVED }], undefined, [{ status: 'downloading' }]), 'downloading', 'a movie has no episode');
assert.equal(seerr.seerrState(M.AVAILABLE, [], undefined, queue('downloading')), 'available', 'a better copy of a title that can play');

// Progress, from what Seerr sent for one file at 40% with 12 minutes left.
const gb = 1024 ** 3, now = Date.parse('2026-12-22T20:48:09Z');
const file = (status, size, sizeLeft, seasonNumber = 1, minutes) => ({ status, size, sizeLeft, episode: { seasonNumber },
    estimatedCompletionTime: minutes === undefined ? undefined : new Date(now + minutes * 60_000).toISOString() });
const progress = (list, number) => { const value = seerr.seerrProgress(list, number, now); return value && plain(value); };
assert.deepEqual(progress([file('downloading', 2516582400, 1509949440, 1, 12)]), { percent: 40, minutesLeft: 12 });
assert.deepEqual(progress([file('downloading', gb, 0)]), { percent: 99 }, 'never 100 before the import');
assert.deepEqual(progress([file('downloading', gb, gb / 2, 1, 5), file('queued', gb, gb, 1, 20)]), { percent: 25, minutesLeft: 20 }, 'files that wait count too');
assert.deepEqual(progress([file('downloading', gb, gb / 2, 1), file('downloading', gb, gb, 2)], 1), { percent: 50 }, 'one season');
assert.deepEqual(progress([file('downloading', gb, gb / 2, 1, -3), file('failed', gb, gb, 1)]), { percent: 50 }, 'a past estimate and a failed file are left out');
assert.equal(progress([file('queued', gb, gb)]), undefined, 'nothing runs yet');
assert.equal(progress([{ status: 'downloading' }]), undefined, 'no size known');
assert.deepEqual([1, 60, 65, 1500, 3000].map(seerr.seerrTimeLeft), ['1m left', '1h left', '1h 5m left', '25h left', '2d left']);

// The button follows the seasons.
const season = (seasonNumber, state) => ({ seasonNumber, name: `Season ${seasonNumber}`, episodeCount: 15, state });
const display = (state, ...states) => seerr.seerrDisplayState('series', state, states.map((value, index) => season(index + 1, value)));
assert.equal(display('partial', 'available', 'available', 'processing'), 'processing', 'The Pitt: season 3 is only monitored');
assert.equal(display('partial', 'available', 'available', 'downloading'), 'downloading');
assert.equal(display('processing', 'processing', 'requestable'), 'partial', 'season 2 can still be requested after season 1');
assert.equal(display('partial', 'available', 'partial'), 'available', 'nothing left to request');
assert.equal(display('requestable', 'requestable'), 'requestable');
assert.equal(seerr.seerrDisplayState('movie', 'downloading', undefined), 'downloading');
assert.deepEqual(plain(seerr.seerrOpenSeasons([season(1, 'partial'), season(2, 'failed'), season(3, 'requestable')])).map(item => item.seasonNumber), [2, 3]);

assert.equal(seerr.seerrCanRequest(2, 'tv'), true, 'admins can request');
assert.equal(seerr.seerrCanRequest(32, 'movie'), true);
assert.equal(seerr.seerrCanRequest(262144, 'movie'), true);
assert.equal(seerr.seerrCanRequest(262144, 'tv'), false, 'movie-only permission');
assert.equal(seerr.seerrCanRequest(0, 'movie'), false);
for (const state of ['requestable', 'partial', 'declined', 'failed']) assert.equal(seerr.seerrStateRequestable(state), true, state);
for (const state of ['available', 'pending', 'processing', 'blocked']) assert.equal(seerr.seerrStateRequestable(state), false, state);

// Server addresses and transport.
const transport = load('lib/server/outbound-fetch.ts', {
    'server-only': {}, 'ipaddr.js': require('ipaddr.js'), 'undici': { Agent: class {} }, 'node:dns': { lookup() {} },
}, globals);
const calls = [];
let reply = () => new Response('{}');
const fixture = { ...globals, fetch: async (url, init) => { calls.push({ url: String(url), init }); return reply(String(url), init); } };
const api = load('lib/server/seerr/api.ts', { 'server-only': {}, '@/lib/server/outbound-fetch': {
    ...transport, outboundFetch: (url, init) => fixture.fetch(url, init),
} }, fixture);

assert.equal(api.normalizeSeerrServer('https://requests.example.com/api/v1/'), 'https://requests.example.com');
assert.equal(api.normalizeSeerrServer('https://example.com/seerr/?x=1'), 'https://example.com/seerr');
// The hosted app reaches only public servers. The desktop app may use the home network.
assert.throws(() => api.normalizeSeerrServer('192.168.1.20:5055'));
assert.equal(desktop(() => api.normalizeSeerrServer('192.168.1.20:5055')), 'http://192.168.1.20:5055');

(async () => {
    // An address that answers /status without a version is not Seerr, and no password goes to it.
    reply = () => new Response('{"ok":true}');
    await assert.rejects(api.confirmSeerrServer('https://not-seerr.example.com'), /not a Seerr server/);

    // A Jellyfin sign-in keeps only Seerr's session cookie.
    calls.length = 0;
    reply = url => url.endsWith('/auth/jellyfin')
        ? new Response('{"id":2,"displayName":"Demo","permissions":32}', { headers: { 'Set-Cookie': 'connect.sid=s%3Aabc.def; Path=/; HttpOnly' } })
        : new Response('{}', { status: 404 });
    const signIn = await api.signInToSeerr('https://requests.example.com', 'demo', 'demo');
    assert.deepEqual(plain(signIn.auth), { method: 'account', secret: 's%3Aabc.def' });
    assert.equal(calls[0].url, 'https://requests.example.com/api/v1/auth/jellyfin');
    assert.equal(calls[0].init.redirect, 'error', 'credentials never follow a redirect');

    // Wrong credentials return null. An email also tries Seerr's local accounts.
    calls.length = 0;
    reply = () => new Response('{"message":"Unauthorized"}', { status: 401 });
    assert.equal(await api.signInToSeerr('https://requests.example.com', 'demo@example.com', 'x'), null);
    assert.deepEqual(calls.map(call => new URL(call.url).pathname), ['/api/v1/auth/jellyfin', '/api/v1/auth/local']);

    // Sessions send the cookie, keys send X-Api-Key, and Seerr's error message is kept.
    calls.length = 0;
    reply = () => new Response('{"message":"Movie Quota exceeded."}', { status: 403 });
    await assert.rejects(api.seerr({ server: 'https://r.example.com', method: 'account', secret: 'sid' }, '/request', { method: 'POST', body: {} }),
        error => error.status === 403 && /Quota/.test(error.message));
    assert.equal(calls[0].init.headers.Cookie, 'connect.sid=sid');
    reply = () => new Response('{"id":1}');
    await api.seerr({ server: 'https://r.example.com', method: 'key', secret: 'k' }, '/auth/me');
    assert.equal(calls[1].init.headers['X-Api-Key'], 'k');
    assert.equal(calls[1].init.headers.Cookie, undefined);

    // Seerr rejects a "+" in a query with 400, so spaces go out as %20.
    const connected = { server: 'https://r.example.com', method: 'key', secret: 'k' };
    const titles = load('lib/server/seerr/titles.ts', { 'server-only': {}, './api': api }, fixture);
    calls.length = 0;
    reply = url => new Response(JSON.stringify(url.includes('/search') ? { results: [
        { id: 344851, mediaType: 'tv', name: 'Unrelated show' }, { id: 550, mediaType: 'movie', title: 'Fight Club' },
    ] } : {}));
    assert.equal(await titles.seerrTMDBId(connected, 'tt0137523', 'movie'), 550, 'the type picks the right match');
    assert.equal(calls[0].url, 'https://r.example.com/api/v1/search?query=imdb%3Att0137523');

    // Titles from Seerr read like TMDB's own answers.
    const metadata = load('lib/server/seerr/metadata.ts', { 'server-only': {}, './api': api,
        '@/lib/server/metadata-cache': load('lib/server/metadata-cache.ts', { 'server-only': {} }, { ...fixture, Buffer }) }, fixture);
    const { seerrRoute, toTMDB, readSeerrMetadata } = metadata;
    const asked = (path, params) => { const route = seerrRoute(path, params); return route && plain({ path: route.path, query: route.query }); };
    assert.deepEqual(asked('movie/550', { language: 'en-US', append_to_response: 'credits' }), { path: '/movie/550', query: { language: 'en-US' } }, 'seerr answers 400 to a parameter it does not know');
    assert.deepEqual(asked('find/tt0137523', { external_source: 'imdb_id' }), { path: '/search', query: { query: 'imdb:tt0137523' } });
    assert.deepEqual(asked('search/tv', { query: 'imdb:tt1 alien', include_adult: false }).query, { query: 'imdb tt1 alien', page: 1 }, 'a typed prefix is not a lookup');
    assert.equal(asked('tv/1396/season/2/episode/3').path, '/tv/1396/season/2');
    for (const path of ['movie/550/images', 'discover/movie', 'trending/movie/week', 'movie/../auth/me', 'person/1/images', 'tv/1396/season/x']) assert.equal(seerrRoute(path), null, path);
    assert.deepEqual(plain(toTMDB({ posterPath: '/a.jpg', collection: { id: 10 }, releases: { results: [] }, mediaInfo: { id: 1 },
        episodes: [{ stillPath: 'https://image.tmdb.org/t/p/original//s.jpg', episodeNumber: 1 }, { stillPath: null }] })), {
        poster_path: '/a.jpg', belongs_to_collection: { id: 10 }, release_dates: { results: [] },
        episodes: [{ still_path: '/s.jpg', episode_number: 1 }, { still_path: null }],
    });
    calls.length = 0;
    reply = () => new Response(JSON.stringify({ id: 1, episodes: [{ episodeNumber: 2, name: 'Second' }], externalIds: { imdbId: 'tt1' } }));
    assert.equal((await readSeerrMetadata(connected, 'tv/1396/season/2/episode/2')).name, 'Second', 'the season answers for one episode');
    await assert.rejects(readSeerrMetadata(connected, 'tv/1396/season/2/episode/9'), error => error.status === 404);
    assert.equal((await readSeerrMetadata(connected, 'tv/1396/external_ids')).imdb_id, 'tt1');
    await readSeerrMetadata(connected, 'tv/1396');
    assert.equal(calls.length, 2, 'one season and one title');
    await readSeerrMetadata({ ...connected, secret: 'other' }, 'tv/1396');
    assert.equal(calls.length, 3, 'another account never gets this answer');

    calls.length = 0;
    const asleep = { ...connected, server: 'https://asleep.example.com' };
    reply = () => { throw new TypeError('fetch failed'); };
    await assert.rejects(readSeerrMetadata(asleep, 'movie/550'));
    await assert.rejects(readSeerrMetadata(asleep, 'movie/551'), /did not answer/);
    assert.equal(calls.length, 1, 'a server that did not answer is left alone for a while');

    // Search leaves people out and gives each title its IMDb ID, or its TMDB ID when it has none.
    calls.length = 0;
    reply = url => new Response(JSON.stringify(url.includes('/search') ? { results: [
        { id: 1, mediaType: 'person', name: 'Someone' },
        { id: 87739, mediaType: 'tv', name: "The Queen's Gambit", firstAirDate: '2020-10-23', posterPath: '/a.jpg' },
        { id: 784047, mediaType: 'movie', title: 'Creating', releaseDate: '2021-04-26', posterPath: '//evil.test/a.jpg' },
    ] } : url.endsWith('/tv/87739') ? { externalIds: { imdbId: 'tt10048342' } } : { externalIds: { imdbId: null } }));
    const found = plain(await titles.searchSeerrTitles(connected, "queen's gambit", 20));
    assert.equal(calls[0].url, 'https://r.example.com/api/v1/search?query=queen%27s%20gambit&page=1');
    assert.deepEqual(found.map(item => [item.id, item.tmdbId, item.type, item.year, item.poster]), [
        ['tt10048342', 87739, 'series', 2020, 'https://image.tmdb.org/t/p/w500/a.jpg'], ['tmdb:784047', 784047, 'movie', 2021, undefined],
    ]);

    // Search shows the library first, then what only Seerr knows, and stands alone when Seerr is down.
    const owned = { id: 'tt0137523', type: 'movie', name: 'Fight Club', year: 1999 };
    const search = async (session, answer) => {
        const { GET } = load('app/api/search/results/stream/route.ts', {
            '@/lib/discovery': {}, '@/lib/addon-search': {},
            '@/lib/server/jellyfin/library': { jellyfinOnlySession: async () => ({}),
                jellyfinOnlySearchPage: async () => ({ results: [owned], provider: 'Cinemeta' }) },
            '@/lib/server/seerr/session': { currentSeerrSession: async () => session },
            '@/lib/server/seerr/titles': { searchSeerrTitles: answer },
        }, { ...globals, ReadableStream, TextEncoder });
        const events = (await (await GET(new Request('https://app/api/search/results/stream?q=fight'))).text()).trim().split('\n').map(line => JSON.parse(line));
        return events.filter(event => event.filter === 'all').map(event => [event.partial === true, event.page.results.map(item => item.id)]);
    };
    const other = { id: 'tt9999999', type: 'movie', name: 'Fight Night', year: 2024 };
    const copy = { id: 'tmdb:550', tmdbId: 550, type: 'movie', name: 'Fight Club', year: 1999 };
    assert.deepEqual(await search(connected, async () => [copy, other]), [[true, ['tt0137523']], [false, ['tt0137523', 'tt9999999']]]);
    assert.deepEqual(await search(connected, async () => { throw new Error('down'); }), [[true, ['tt0137523']], [false, ['tt0137523']]]);
    assert.deepEqual(await search(null, () => assert.fail('no Seerr')), [[false, ['tt0137523']]]);

    assert.equal(api.seerrUserName({ displayName: ' ', jellyfinUsername: 'mark' }), 'mark');
    console.log('seerr ok');
})().catch(error => { console.error(error); process.exit(1); });
