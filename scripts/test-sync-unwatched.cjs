const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

const plain = value => JSON.parse(JSON.stringify(value));
const minute = 60_000;
const start = Date.UTC(2026, 11, 1, 12);

(async () => {
    const globals = { Date, Promise, Map, Set, Buffer, console: { log() {}, error() {} } };
    const watched = load('lib/stremio-watched.ts', {}, globals);
    const base = load('lib/server/sync/watch-base.ts', {}, globals);
    const unwatched = load('lib/server/sync/unwatched.ts', { './watch-base': base, '@/lib/stremio-watched': watched }, globals);

    const order = ['tt9:1:1', 'tt9:1:2', 'tt9:1:3', 'tt9:1:4'];
    const bits = ids => ids.reduce((value, id) => watched.setVideoWatched(value, order, id, true), null);
    const episodes = async () => order;
    const backend = provider => ({ provider, key: provider });
    const stremio = backend('stremio'), nuvio = backend('nuvio'), jellyfin = backend('jellyfin');
    const series = (state, extra = {}) => ({ _id: 'tt9', type: 'series', name: 'Show', _mtime: new Date(start).toISOString(), state, ...extra });
    const movie = (count, extra = {}) => ({ _id: 'tt1', type: 'movie', name: 'Film', _mtime: new Date(start).toISOString(), state: { timesWatched: count, flaggedWatched: count }, ...extra });

    // Runs one read: each service's records, merged as the store would, then reconciled.
    const run = async (records, now, backends = [stremio, nuvio, jellyfin]) => {
        const writes = [];
        const sources = backends.filter(item => records[item.key] !== undefined).map(item => ({ backend: item, records: records[item.key] }));
        const merged = [series({ watched: null, watchedVideoIds: [] })];
        const type = Object.values(records).flat()[0]?.type ?? 'series';
        if (type === 'movie') merged[0] = movie(Math.max(0, ...Object.values(records).flat().map(item => item.state.timesWatched)));
        else {
            const ids = new Set(Object.values(records).flat().flatMap(item => item.state.watchedVideoIds ?? []));
            const stremioRecord = records.stremio?.[0];
            merged[0] = series({ watched: stremioRecord?.state.watched ?? null, watchedVideoIds: [...ids], video_id: 'tt9:1:2', flaggedWatched: 1 });
        }
        const result = await unwatched.reconcileUnwatched(sources, backends, merged, async changes => { writes.push(plain(changes)); }, episodes, now);
        return { result: plain(result), writes };
    };
    const watchedIds = record => record.state.watchedVideoIds;

    // The first read only learns what each service has. Nothing is removed.
    let { result, writes } = await run({
        stremio: [series({ watched: bits(['tt9:1:1', 'tt9:1:2']) })],
        nuvio: [series({ watchedVideoIds: ['tt9:1:1', 'tt9:1:2'] })],
        jellyfin: [series({ watchedVideoIds: ['tt9:1:1', 'tt9:1:2'] })],
    }, start);
    assert.deepEqual(watchedIds(result[0]), ['tt9:1:1', 'tt9:1:2']);
    assert.equal(writes.length, 0, 'A first read writes nothing');

    // Unmarked in Infuse. Jellyfin no longer has episode 2, so every service drops it.
    ({ result, writes } = await run({
        stremio: [series({ watched: bits(['tt9:1:1', 'tt9:1:2']) })],
        nuvio: [series({ watchedVideoIds: ['tt9:1:1', 'tt9:1:2'] })],
        jellyfin: [series({ watchedVideoIds: ['tt9:1:1'] })],
    }, start + minute));
    assert.deepEqual(watchedIds(result[0]), ['tt9:1:1'], 'Navigator shows the unmark at once');
    assert.deepEqual(watched.watchedVideoIds(result[0].state.watched, order), ['tt9:1:1'], 'Stremio’s history drops the episode too');
    assert.equal(result[0].state.flaggedWatched, 0, 'The unmarked current episode is no longer flagged');
    assert.equal(writes.length, 1);
    assert.deepEqual(writes[0][0].navigatorChange, { unwatchedVideoIds: ['tt9:1:2'] }, 'The other services get an explicit removal');

    // The next read is within a minute and Stremio has not caught up. The removal still applies, but is not sent again.
    ({ result, writes } = await run({
        stremio: [series({ watched: bits(['tt9:1:1', 'tt9:1:2']) })],
        nuvio: [series({ watchedVideoIds: ['tt9:1:1'] })],
        jellyfin: [series({ watchedVideoIds: ['tt9:1:1'] })],
    }, start + minute + 1000));
    assert.deepEqual(watchedIds(result[0]), ['tt9:1:1'], 'A service that is behind does not bring the episode back');
    assert.equal(writes.length, 0, 'A removal is sent at most once a minute');

    // A minute later Stremio still has it, so it is sent again. Then every service confirms it.
    ({ writes } = await run({
        stremio: [series({ watched: bits(['tt9:1:1', 'tt9:1:2']) })],
        nuvio: [series({ watchedVideoIds: ['tt9:1:1'] })],
        jellyfin: [series({ watchedVideoIds: ['tt9:1:1'] })],
    }, start + 3 * minute));
    assert.equal(writes.length, 1, 'A removal is sent again while a service still has the episode');
    ({ result, writes } = await run({
        stremio: [series({ watched: bits(['tt9:1:1']) })],
        nuvio: [series({ watchedVideoIds: ['tt9:1:1'] })],
        jellyfin: [series({ watchedVideoIds: ['tt9:1:1'] })],
    }, start + 4 * minute));
    assert.equal(writes.length, 0, 'Nothing is left to send once every service confirms');
    assert.deepEqual(plain(await base.readEntry(base.entryKey('stremio', 'series', 'tt9'))).drop, undefined);

    // A newer mark anywhere wins. Episode 2 is watched again on the TV, after the unmark.
    ({ result, writes } = await run({
        stremio: [series({ watched: bits(['tt9:1:1', 'tt9:1:2']) })],
        nuvio: [series({ watchedVideoIds: ['tt9:1:1'] })],
        jellyfin: [series({ watchedVideoIds: ['tt9:1:1'] })],
    }, start + 5 * minute));
    assert.deepEqual(watched.watchedVideoIds(result[0].state.watched, order), ['tt9:1:1', 'tt9:1:2'], 'A new mark is kept');
    assert.equal(writes.length, 0, 'A new mark is not undone');

    // Unmarked in Stremio, while Jellyfin's read fails. Jellyfin keeps the removal until a read confirms it.
    await run({
        stremio: [series({ watched: bits(['tt9:1:1', 'tt9:1:2']) })],
        nuvio: [series({ watchedVideoIds: ['tt9:1:1', 'tt9:1:2'] })],
        jellyfin: [series({ watchedVideoIds: ['tt9:1:1', 'tt9:1:2'] })],
    }, start + 6 * minute);
    ({ result, writes } = await run({
        stremio: [series({ watched: bits(['tt9:1:1']) })],
        nuvio: [series({ watchedVideoIds: ['tt9:1:1', 'tt9:1:2'] })],
    }, start + 7 * minute));
    assert.deepEqual(writes[0][0].navigatorChange, { unwatchedVideoIds: ['tt9:1:2'] });
    assert.deepEqual(plain(await base.readEntry(base.entryKey('jellyfin', 'series', 'tt9'))).drop, ['tt9:1:2'], 'A service that was not read keeps the removal');

    // A Stremio history that the episode list cannot place is unknown, not an unmark of every episode.
    ({ result, writes } = await run({
        stremio: [series({ watched: 'tt9:9:9:5:eJwDAAAAAAE=' })],
        nuvio: [series({ watchedVideoIds: ['tt9:1:1'] })],
        jellyfin: [series({ watchedVideoIds: ['tt9:1:1'] })],
    }, start + 8 * minute));
    assert.equal(writes.length, 0, 'An unreadable history removes nothing');

    // Movies: unmarked in Nuvio, while Stremio and Jellyfin still have it watched.
    await run({ stremio: [movie(1)], nuvio: [movie(1)], jellyfin: [movie(1)] }, start);
    ({ result, writes } = await run({ stremio: [movie(1)], nuvio: [], jellyfin: [movie(1)] }, start + minute));
    assert.equal(result[0].state.timesWatched, 0);
    assert.equal(result[0].state.flaggedWatched, 0);
    assert.deepEqual(writes[0][0].navigatorChange, { unwatchedMovie: true });

    // A title missing from Jellyfin says nothing about it. Jellyfin only answers for titles in its library.
    await run({ stremio: [movie(1, { _id: 'tt2' })], nuvio: [movie(1, { _id: 'tt2' })], jellyfin: [] }, start);
    ({ writes } = await run({ stremio: [movie(1, { _id: 'tt2' })], nuvio: [movie(1, { _id: 'tt2' })], jellyfin: [] }, start + minute));
    assert.equal(writes.length, 0);

    // The store keeps Jellyfin's empty records out of the merged library, but uses them to notice an unmark.
    const records = { stremio: [movie(1, { _id: 'tt3' })], jellyfin: [movie(1, { _id: 'tt3' })] };
    const service = provider => ({
        provider, key: `${provider}-store`, written: [],
        async readLibrary() { return records[provider]; },
        async writeLibrary(changes) { this.written.push(plain(changes)); },
    });
    const accounts = [service('stremio')], mirrors = [service('jellyfin')];
    const store = load('lib/server/sync/store.ts', {
        '@/lib/server/auth': { getAuthData: async () => ({ backends: accounts, libraryMirrors: mirrors }) },
        './unwatched': unwatched,
    }, globals);
    await store.readLibrary(['tt3']);
    records.jellyfin = [{ _id: 'tt3', type: 'movie', name: '', removed: true, temp: true, _mtime: new Date(0).toISOString(), state: { timesWatched: 0, flaggedWatched: 0 }, navigatorPlaceholder: true }];
    const [read] = plain(await store.readLibrary(['tt3']));
    assert.equal(read.navigatorPlaceholder, undefined, 'An empty record is never merged');
    assert.equal(read.state.timesWatched, 0, 'The movie unmarked in Infuse reads as not watched');
    assert.deepEqual(accounts[0].written[0][0].navigatorChange, { unwatchedMovie: true }, 'Stremio gets the unmark');

    console.log('PASS: a newer unwatch in any app wins, a newer mark wins over it, services that are behind or offline get it later, and unreadable history removes nothing.');
})().catch(error => { console.error(error); process.exit(1); });
