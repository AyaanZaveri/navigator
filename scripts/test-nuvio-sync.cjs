const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

const plain = value => JSON.parse(JSON.stringify(value));

async function main() {
    const calls = [];
    let tables = {};
    const fetch = async (url, options = {}) => {
        const parsed = new URL(url);
        assert.equal(options.headers.apikey, 'sb_publishable_1Clq8rlTVACkdcZuqr6_AD__xUUC_EN');
        assert.equal(options.headers.Authorization, 'Bearer access-token');
        assert.equal(options.cache, 'no-store');
        const body = options.body ? JSON.parse(options.body) : undefined;
        calls.push({ path: parsed.pathname, query: Object.fromEntries(parsed.searchParams), body });
        const table = parsed.pathname.replace('/rest/v1/', '');
        if (table in tables) return new Response(JSON.stringify(tables[table]), { status: 200 });
        return new Response(null, { status: 204 });
    };
    const addonInstall = { loadAddonForInstall: async url => {
        if (url.includes('broken')) throw new Error('offline');
        return { transportUrl: url, manifest: { id: url, name: `Name ${url}` }, flags: {} };
    } };
    const backendModule = load('lib/server/sync/nuvio/backend.ts', { '@/lib/addon-install': addonInstall }, { fetch, Response, URL, URLSearchParams, console: { error() {} } });
    const session = { accessToken: 'access-token', refreshToken: 'r', expiresAt: Date.now() + 1e9, user: { id: 'user-1', email: 'a@example.invalid' }, profileId: 2, issuedAt: 1 };
    const backend = backendModule.nuvioBackend(session);
    assert.equal(backend.key, 'nuvio:user-1:2');

    // Rows become Stremio-shaped records.
    tables = {
        watch_progress: [
            { content_id: 'tt1', content_type: 'series', video_id: 'tt1:1:2', season: 1, episode: 2, position: 1000, duration: 10000, last_watched: 2000 },
            { content_id: 'tt1', content_type: 'series', video_id: 'tt1:1:1', season: 1, episode: 1, position: 500, duration: 10000, last_watched: 1000 },
            { content_id: 'tt2', content_type: 'movie', video_id: 'tt2', season: null, episode: null, position: 9500, duration: 10000, last_watched: 3000 },
        ],
        watched_items: [
            { content_id: 'tt1', content_type: 'series', title: 'E1', season: 1, episode: 1, watched_at: 1500 },
            { content_id: 'tt2', content_type: 'movie', title: 'Film', season: null, episode: null, watched_at: 3000 },
        ],
        library_items: [{ content_id: 'tt1', content_type: 'series', name: 'Show', poster: 'https://img/p.jpg', poster_shape: 'POSTER', added_at: 100 }],
    };
    const records = plain(await backend.readLibrary(['tt1', 'tt2']));
    const show = records.find(item => item._id === 'tt1');
    assert.equal(show.state.video_id, 'tt1:1:2', 'The newest episode is the resume target');
    assert.equal(show.state.timeOffset, 1000);
    assert.deepEqual(show.state.watchedVideoIds, ['tt1:1:1']);
    assert.equal(show.removed, false, 'Saved titles are in the library');
    assert.equal(show.name, 'Show');
    const film = records.find(item => item._id === 'tt2');
    assert.equal(film.state.timeOffset, 0, 'Finished progress does not show in Continue Watching');
    assert.equal(film.state.flaggedWatched, 1);
    assert.equal(film.removed, true);
    assert.ok(calls.every(call => call.query.profile_id === 'eq.2'), 'Reads are scoped to the active profile');
    assert.match(calls[0].query.content_id, /^in\.\("tt1","tt2"\)$/);

    // Writes: progress upsert, explicit episode removal, and no implicit deletes.
    calls.length = 0;
    await backend.writeLibrary([{
        _id: 'tt1', type: 'series', name: 'Show', removed: false, temp: false, _mtime: new Date(5000).toISOString(),
        state: { timeOffset: 4000, duration: 10000, video_id: 'tt1:1:3', lastWatched: new Date(5000).toISOString(), watchedVideoIds: ['tt1:1:2'] },
        navigatorChange: { unwatchedVideoIds: ['tt1:1:1'] },
    }, {
        _id: 'tt2', type: 'movie', name: 'Film', _mtime: new Date(6000).toISOString(),
        state: { timeOffset: 0, flaggedWatched: 0, timesWatched: 0, lastWatched: new Date(6000).toISOString() },
    }]);
    const rpc = name => calls.filter(call => call.path === `/rest/v1/rpc/${name}`).map(call => call.body);
    assert.deepEqual(rpc('sync_push_watch_progress')[0].p_entries, [{ content_id: 'tt1', content_type: 'series', video_id: 'tt1:1:3', season: 1, episode: 3, position: 4000, duration: 10000, last_watched: 5000 }]);
    assert.deepEqual(rpc('sync_push_watched_items')[0].p_items.map(item => [item.season, item.episode]), [[1, 2]]);
    assert.deepEqual(rpc('sync_delete_watched_items')[0].p_keys, [{ content_id: 'tt1', season: 1, episode: 1 }],
        'Only the episode the user unmarked is removed. The movie keeps its watched row.');
    assert.deepEqual(rpc('sync_delete_watch_progress')[0].p_keys, ['tt2'], 'A cleared movie offset removes its resume row');
    assert.equal(rpc('sync_push_library_items').length, 0, 'An already saved title is not pushed again');
    assert.ok(calls.filter(call => call.body?.p_profile_id !== undefined).every(call => call.body.p_profile_id === 2));

    // Clearing Continue Watching removes every resume row for the title.
    calls.length = 0;
    await backend.writeLibrary([{ _id: 'tt1', type: 'series', name: 'Show', state: { timeOffset: 0, video_id: 'tt1:1:2' }, navigatorChange: { clearProgress: true } }]);
    assert.deepEqual(rpc('sync_delete_watch_progress')[0].p_keys.sort(), ['tt1_s1e1', 'tt1_s1e2']);

    // Add-on pushes keep disabled and unloadable add-ons.
    tables = { 'rpc/sync_pull_profiles': [{ profile_index: 1 }, { profile_index: 2, uses_primary_addons: false }], addons: [
        { url: 'https://a/manifest.json', name: 'A', enabled: true, sort_order: 0 },
        { url: 'https://broken/manifest.json', name: 'Broken', enabled: true, sort_order: 1 },
        { url: 'https://off/manifest.json', name: 'Off', enabled: false, sort_order: 2 },
        { url: 'https://b/manifest.json', name: 'B', enabled: true, sort_order: 3 },
    ] };
    const addons = await backend.readAddons();
    assert.deepEqual([...addons.map(addon => addon.transportUrl)], ['https://a/manifest.json', 'https://b/manifest.json']);
    calls.length = 0;
    await backend.writeAddons([addons[1], { transportUrl: 'https://c/manifest.json', manifest: { id: 'c', name: 'C' } }]);
    const pushed = rpc('sync_push_addons')[0];
    assert.deepEqual(pushed.p_addons.map(addon => [addon.url, addon.enabled, addon.sort_order]), [
        ['https://b/manifest.json', true, 0], ['https://c/manifest.json', true, 1],
        ['https://broken/manifest.json', true, 2], ['https://off/manifest.json', false, 3],
    ]);

    assert.equal(backendModule.episodeOf('tmdb:5', 'tmdb:5:2:7').episode, 7);
    assert.equal(backendModule.episodeOf('tt1', '__nuvio_episode__:3:4').season, 3);
    assert.equal(backendModule.episodeOf('tt1', 'tt2:1:1'), null);
    console.log('PASS: Nuvio rows to library records, profile scoping, explicit removals, resume clearing and add-on list preservation');
}

main().catch(error => { console.error(error); process.exit(1); });
