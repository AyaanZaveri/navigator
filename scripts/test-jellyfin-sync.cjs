const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

const globals = { URL, AbortController, AbortSignal, Error, Date, Promise, Map, Set, console: { log() {}, error() {} } };
const plain = value => JSON.parse(JSON.stringify(value));
const TICKS = 10_000;
const session = { server: 'http://192.168.1.20:8096', token: 'token', userId: 'user', userName: 'Sam', serverId: 'srv', serverName: 'Home', deviceId: 'device' };
const d = minutes => new Date(Date.UTC(2026, 11, 1, 12, minutes)).toISOString();

class JellyfinError extends Error { constructor(message, status = 0) { super(message); this.status = status; } }

/** A fake Jellyfin server with one movie and one show. Each test gets its own user, so caches don't leak. */
function fakeServer({ movie = {}, series = {}, episodes = [], nextUp = [], fail = null, legacy = false } = {}) {
    const calls = [];
    const items = new Map([['m1', { Id: 'm1', Name: 'Film', Type: 'Movie', RunTimeTicks: 6000 * 1000 * TICKS, ProviderIds: { Imdb: 'tt1' }, UserData: {}, ...movie }]]);
    items.set('s9', { Id: 's9', Name: 'Show', Type: 'Series', ProviderIds: { Imdb: 'tt9' }, UserData: {}, ...series });
    for (const episode of episodes) items.set(episode.Id, { Type: 'Episode', SeriesId: 's9', SeriesName: 'Show', RunTimeTicks: 1200 * 1000 * TICKS, UserData: {}, ...episode });
    const jellyfin = async (_session, path, request = {}) => {
        const query = request.query ?? {};
        calls.push({ method: request.method ?? 'GET', path, query, body: request.body });
        if (fail) throw fail;
        if (path === '/Items' && query.anyProviderIdEquals) return { Items: [] };
        if (path === '/Items' && query.ids) return { Items: query.ids.split(',').map(id => items.get(id)).filter(Boolean) };
        if (path === '/Items' && query.filters === 'IsFavorite') return { Items: [...items.values()].filter(item => item.Type !== 'Episode' && item.UserData.IsFavorite) };
        if (path === '/Items' && query.filters) {
            const wanted = [...items.values()].filter(item => item.Type !== 'Series' && (query.filters === 'IsPlayed' ? item.UserData.Played
                : item.UserData.PlaybackPositionTicks > 0));
            return { Items: wanted.sort((a, b) => Date.parse(b.UserData.LastPlayedDate || 0) - Date.parse(a.UserData.LastPlayedDate || 0)) };
        }
        if (path === '/Items') return { Items: [{ Id: 'm1', Type: 'Movie', ProviderIds: { Imdb: 'tt1', Tmdb: '1' } }, { Id: 's9', Type: 'Series', ProviderIds: { Tmdb: '9', Imdb: 'tt9' } }] };
        if (path === '/Shows/s9/Episodes') return { Items: [...items.values()].filter(item => item.Type === 'Episode') };
        if (path === '/Shows/NextUp') return { Items: nextUp };
        const userData = /^\/UserItems\/([^/]+)\/UserData$/.exec(path);
        if (userData) {
            if (legacy) throw new JellyfinError('Not found', 404);
            const item = items.get(decodeURIComponent(userData[1]));
            item.UserData = { ...item.UserData, ...request.body };
            return item.UserData;
        }
        if (path.startsWith('/Users/') || path === '/Sessions/Playing/Stopped') return undefined;
        throw new Error(`Unexpected ${path}`);
    };
    const api = { jellyfin, JellyfinError };
    const streams = load('lib/server/jellyfin/streams.ts', { './api': api }, globals);
    const backend = load('lib/server/sync/jellyfin/backend.ts', { '@/lib/server/jellyfin/api': api, '@/lib/server/jellyfin/streams': streams }, globals);
    return { calls, items, backend, writes: () => calls.filter(call => call.method !== 'GET') };
}
let users = 0;
const user = () => ({ ...session, userId: `user-${++users}` });
const show = [
    { Id: 'e1', ParentIndexNumber: 1, IndexNumber: 1, UserData: { Played: true, LastPlayedDate: d(1) } },
    { Id: 'e2', ParentIndexNumber: 1, IndexNumber: 2, UserData: { PlaybackPositionTicks: 600 * 1000 * TICKS, LastPlayedDate: d(2) } },
    { Id: 'e3', ParentIndexNumber: 1, IndexNumber: 3 },
    { Id: 'sp', ParentIndexNumber: 0, IndexNumber: 1 },
];

(async () => {
    // Reads: a movie in progress and a show turn into Stremio-shaped records under the title's IMDb ID.
    let server = fakeServer({ movie: { UserData: { PlaybackPositionTicks: 300 * 1000 * TICKS, LastPlayedDate: d(5) } }, episodes: show });
    let jf = server.backend.jellyfinBackend(user());
    assert.equal(jf.provider, 'jellyfin');
    let records = await jf.readLibrary(['tt1', 'tt9', 'kitsu:1', 'tt9:1:2']);
    const film = records.find(record => record._id === 'tt1');
    assert.deepEqual(plain(film.state), { lastWatched: d(5), timeOffset: 300000, duration: 6000000, video_id: 'tt1', flaggedWatched: 0, timesWatched: 0 });
    assert.equal(film.removed, true, 'Jellyfin progress never saves a title to the account library');
    const series = records.find(record => record._id === 'tt9');
    assert.equal(series.name, 'Show');
    assert.deepEqual(plain(series.state.watchedVideoIds), ['tt9:1:1']);
    assert.equal(series.state.video_id, 'tt9:1:2');
    assert.equal(series.state.timeOffset, 600000);
    assert.equal(series._mtime, d(2));
    assert.equal(records.length, 2, 'Episode and unknown catalog IDs are not titles');

    // A finished latest episode hands Continue Watching to the next one, skipping specials.
    server = fakeServer({ episodes: [show[0], { ...show[1], UserData: { Played: true, LastPlayedDate: d(2) } }, show[2], show[3]] });
    [records] = [await server.backend.jellyfinBackend(user()).readLibrary(['tt9'])];
    assert.equal(records[0].state.video_id, 'tt9:1:3');
    assert.equal(records[0].state.timeOffset, 1, 'The next episode starts at its beginning');

    // Copied history can share one date. The highest episode counts as the latest.
    const same = server.backend.seriesRecord('tt9', [{ ...show[1], UserData: { Played: true, LastPlayedDate: d(3) } }, { ...show[0], UserData: { Played: true, LastPlayedDate: d(3) } }, show[2]]);
    assert.equal(same.state.video_id, 'tt9:1:3');

    // Writes: playback of episode 3 from any stream source moves Jellyfin's resume point and marks episode 2.
    // A title in the library with nothing played is an empty record, so Navigator notices an unmark in Jellyfin.
    server = fakeServer();
    records = await server.backend.jellyfinBackend(user()).readLibrary(['tt1', 'tt9']);
    assert.deepEqual(plain(records.map(record => [record._id, record.navigatorPlaceholder, record.removed]).sort()),
        [['tt1', true, true], ['tt9', true, true]]);
    assert.deepEqual(plain(records.find(record => record._id === 'tt9').state.watchedVideoIds), []);
    server = fakeServer({ episodes: show });
    jf = server.backend.jellyfinBackend(user());
    await jf.writeLibrary([{ _id: 'tt9', type: 'series', name: 'Show', _mtime: d(10), state: {
        lastWatched: d(10), video_id: 'tt9:1:3', timeOffset: 120000, duration: 1200000, watchedVideoIds: ['tt9:1:1', 'tt9:1:2'],
    } }]);
    const writes = server.writes();
    assert.deepEqual(writes.map(call => call.path).sort(), ['/UserItems/e2/UserData', '/UserItems/e3/UserData']);
    assert.deepEqual(plain(writes.find(call => call.path.includes('e2')).body), { Played: true, PlaybackPositionTicks: 0, LastPlayedDate: d(10) }, 'A finished episode leaves the resume list');
    assert.deepEqual(plain(writes.find(call => call.path.includes('e3')).body), { PlaybackPositionTicks: 120000 * TICKS, LastPlayedDate: d(10) });
    assert.equal(writes[0].query.userId, jf.key.split(':')[2]);

    // The same state again changes nothing.
    server.calls.length = 0;
    await jf.writeLibrary([{ _id: 'tt9', type: 'series', name: 'Show', _mtime: d(10), state: {
        lastWatched: d(10), video_id: 'tt9:1:3', timeOffset: 120400, watchedVideoIds: ['tt9:1:1', 'tt9:1:2'],
    } }]);
    assert.deepEqual(server.writes(), [], 'A position within a second is not rewritten');

    // The next-episode marker writes no resume point. Unmarking and clearing are explicit.
    server = fakeServer({ episodes: show });
    jf = server.backend.jellyfinBackend(user());
    await jf.writeLibrary([{ _id: 'tt9', type: 'series', name: 'Show', state: { lastWatched: d(10), video_id: 'tt9:1:3', timeOffset: 1 }, navigatorChange: { unwatchedVideoIds: ['tt9:1:1'] } }]);
    assert.deepEqual(server.writes().map(call => [call.path, plain(call.body)]), [['/UserItems/e1/UserData', { Played: false }]]);
    server.calls.length = 0;
    await jf.writeLibrary([{ _id: 'tt9', type: 'series', name: 'Show', state: { video_id: 'tt9:1:2', timeOffset: 0 }, navigatorChange: { clearProgress: true } }]);
    assert.deepEqual(server.writes().map(call => [call.path, plain(call.body)]), [['/UserItems/e2/UserData', { PlaybackPositionTicks: 0 }]]);

    // An older Jellyfin record does not lose its resume point to a stale record without one.
    server = fakeServer({ episodes: show });
    await server.backend.jellyfinBackend(user()).writeLibrary([{ _id: 'tt9', type: 'series', name: 'Show', state: { lastWatched: d(0), video_id: 'tt9:1:2', timeOffset: 0 } }]);
    assert.deepEqual(server.writes(), []);

    // Movies: a finished movie is marked played and leaves the resume list. Unwatched unmarks it.
    server = fakeServer({ movie: { UserData: { PlaybackPositionTicks: 5000 * 1000 * TICKS, LastPlayedDate: d(5) } } });
    jf = server.backend.jellyfinBackend(user());
    await jf.writeLibrary([{ _id: 'tt1', type: 'movie', name: 'Film', state: { lastWatched: d(9), timeOffset: 0, flaggedWatched: 1 } }]);
    assert.deepEqual(server.writes().map(call => plain(call.body)), [{ Played: true, PlaybackPositionTicks: 0, LastPlayedDate: d(9) }]);
    server.calls.length = 0;
    await jf.writeLibrary([{ _id: 'tt1', type: 'movie', name: 'Film', state: { timeOffset: 0, flaggedWatched: 0 }, navigatorChange: { unwatchedMovie: true } }]);
    assert.deepEqual(server.writes().map(call => plain(call.body)), [{ Played: false }]);

    // A TMDB ID finds the same movie. A title the server doesn't have is skipped.
    server = fakeServer();
    jf = server.backend.jellyfinBackend(user());
    await jf.writeLibrary([{ _id: 'tmdb:1', type: 'movie', name: 'Film', state: { lastWatched: d(9), timeOffset: 90000 } }, { _id: 'tt404', type: 'movie', name: 'Other', state: { timeOffset: 90000 } }]);
    assert.deepEqual(server.writes().map(call => call.path), ['/UserItems/m1/UserData']);

    // Servers before 10.9 have no user data endpoint.
    server = fakeServer({ legacy: true });
    const legacyUser = user();
    jf = server.backend.jellyfinBackend(legacyUser);
    await jf.writeLibrary([{ _id: 'tt1', type: 'movie', name: 'Film', state: { lastWatched: d(9), timeOffset: 90000, flaggedWatched: 1 } }]);
    assert.deepEqual(server.writes().map(call => `${call.method} ${call.path}`), ['POST /UserItems/m1/UserData', `POST /Users/${legacyUser.userId}/PlayedItems/m1`, 'POST /Sessions/Playing/Stopped']);
    assert.equal(server.writes()[2].body.PositionTicks, 90000 * TICKS);

    // Continue Watching: recent items, with Next Up for a finished show.
    server = fakeServer({
        movie: { UserData: { PlaybackPositionTicks: 300 * 1000 * TICKS, LastPlayedDate: d(5) } },
        episodes: [show[0], { ...show[1], UserData: { Played: true, LastPlayedDate: d(6) } }, show[2]],
        nextUp: [{ Id: 'e3', SeriesId: 's9', ParentIndexNumber: 1, IndexNumber: 3 }],
    });
    records = await server.backend.jellyfinBackend(user()).readLibrary(null);
    assert.deepEqual(plain(records.map(record => [record._id, record.state.video_id, record.state.timeOffset]).sort()), [['tt1', 'tt1', 300000], ['tt9', 'tt9:1:3', 1]]);

    // Favorites are the saved library, in both directions.
    server = fakeServer({ movie: { UserData: { IsFavorite: true } }, series: { UserData: { IsFavorite: true } } });
    records = await server.backend.jellyfinBackend(user()).readLibrary(['tt1', 'tt9']);
    assert.deepEqual(plain(records.map(record => [record._id, record.removed, record.temp, record.name]).sort()),
        [['tt1', false, false, 'Film'], ['tt9', false, false, 'Show']], 'A favorite with no playback is still a saved title');
    records = await server.backend.jellyfinBackend(user()).readLibrary(null);
    assert.deepEqual(plain(records.map(record => [record._id, record.removed]).sort()), [['tt1', false], ['tt9', false]], 'Saved titles show without recent playback');
    server = fakeServer({ episodes: show });
    jf = server.backend.jellyfinBackend(user());
    await jf.writeLibrary([
        { _id: 'tt1', type: 'movie', name: 'Film', removed: false, temp: false, state: {} },
        { _id: 'tt9', type: 'series', name: 'Show', removed: false, temp: false, state: {} },
    ]);
    assert.deepEqual(plain(server.writes().map(call => [call.path, call.body]).sort()),
        [['/UserItems/m1/UserData', { IsFavorite: true }], ['/UserItems/s9/UserData', { IsFavorite: true }]]);
    server.calls.length = 0;
    await jf.writeLibrary([{ _id: 'tt1', type: 'movie', name: 'Film', removed: true, temp: true, state: {} }]);
    assert.deepEqual(server.writes(), [], 'Navigator never unsaves a title');

    // An offline server fails without its address, then is skipped for a while.
    const offline = fakeServer({ fail: Object.assign(new Error('connect ECONNREFUSED 192.168.1.20:8096'), { name: 'TypeError' }) });
    jf = offline.backend.jellyfinBackend(user());
    await assert.rejects(jf.readLibrary(['tt1']), error => error.name === 'SyncRequestError' && !error.message.includes('192.168'));
    const before = offline.calls.length;
    await assert.rejects(jf.writeLibrary([{ _id: 'tt1', type: 'movie', state: { timeOffset: 5000 } }]));
    assert.equal(offline.calls.length, before, 'No request while the server is offline');

    // The store reads and writes the accounts and Jellyfin as one library. An account must still answer.
    const account = (name, records, failing = false) => ({ provider: name, key: name, written: [],
        async readLibrary() { if (failing) throw new Error('down'); return records; },
        async writeLibrary(changes) { this.written.push(changes); } });
    const jellyfinMirror = { ...account('jellyfin', [{ _id: 'tt9', type: 'series', name: 'Show', _mtime: d(20), state: { video_id: 'tt9:1:3', timeOffset: 5000, watchedVideoIds: ['tt9:1:1'] } }]) };
    const stremio = account('stremio', [{ _id: 'tt9', type: 'series', name: 'Show', _mtime: d(10), state: { video_id: 'tt9:1:2', timeOffset: 1000, watchedVideoIds: ['tt9:1:2'] } }]);
    let auth = { backends: [stremio], libraryMirrors: [jellyfinMirror] };
    const store = load('lib/server/sync/store.ts', { '@/lib/server/auth': { getAuthData: async () => auth } }, globals);
    const [merged] = await store.readLibrary(['tt9']);
    assert.equal(merged.state.video_id, 'tt9:1:3', 'Playback in Jellyfin\'s own app shows in Navigator');
    assert.deepEqual(plain(merged.state.watchedVideoIds).sort(), ['tt9:1:1', 'tt9:1:2']);
    await store.writeLibrary([merged]);
    assert.equal(stremio.written.length, 1); assert.equal(jellyfinMirror.written.length, 1);
    auth = { backends: [account('stremio', [], true)], libraryMirrors: [jellyfinMirror] };
    await assert.rejects(store.readLibrary(['tt9']), /down/, 'Jellyfin alone does not hide an account failure');
    auth = { backends: [stremio], libraryMirrors: [account('jellyfin', [], true)] };
    assert.equal((await store.readLibrary(['tt9'])).length, 1, 'A Jellyfin failure leaves the account data');

    // Jellyfin works on its own. With no account, it is the library, and its failures count.
    const alone = account('jellyfin', [{ _id: 'tt9', type: 'series', name: 'Show', _mtime: d(20), state: { video_id: 'tt9:1:3', timeOffset: 5000 } }]);
    auth = { backends: [], libraryMirrors: [alone] };
    assert.equal((await store.readLibrary(['tt9']))[0].state.video_id, 'tt9:1:3');
    await store.writeLibrary([{ _id: 'tt9', type: 'series', name: 'Show', state: { video_id: 'tt9:1:4', timeOffset: 9000 } }]);
    assert.equal(alone.written.length, 1, 'Playback writes to Jellyfin alone');
    const failing = { ...account('jellyfin', [], true), async writeLibrary() { throw new Error('jellyfin down'); } };
    auth = { backends: [], libraryMirrors: [failing] };
    await assert.rejects(store.readLibrary(['tt9']), /down/, 'A failed read is an error, so the player retries');
    await assert.rejects(store.writeLibrary([{ _id: 'tt9', type: 'series', name: 'Show', state: {} }]), /jellyfin down/);

    console.log('PASS: Jellyfin sync reads progress and history, writes playback from any source, Continue Watching, favorites as the saved library, older servers, offline servers and the shared store.');
})().catch(error => { console.error(error); process.exit(1); });
