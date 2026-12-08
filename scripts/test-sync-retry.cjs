const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

const plain = value => JSON.parse(JSON.stringify(value));
const d = minutes => new Date(Date.UTC(2026, 11, 1, 12, minutes)).toISOString();

(async () => {
    // Fake timers: each scheduled retry runs only when the test says so.
    const timers = [];
    const setTimeout = (run, delay) => { const timer = { run, delay, unref() {} }; timers.push(timer); return timer; };
    const clearTimeout = timer => { const index = timers.indexOf(timer); if (index >= 0) timers.splice(index, 1); };
    const fire = async () => { const timer = timers.shift(); timer.run(); for (let i = 0; i < 10; i++) await Promise.resolve(); return timer.delay; };
    const globals = { setTimeout, clearTimeout, Date, Promise, Map, Set, console: { log() {}, error() {} } };

    const service = (provider, { failures = 0, current = null } = {}) => ({
        provider, key: provider, written: [], failures, current,
        async readLibrary() { return this.current ? [this.current] : []; },
        async writeLibrary(changes) {
            if (this.failures > 0) { this.failures--; throw new Error(`${provider} down`); }
            this.written.push(plain(changes));
        },
    });
    let auth;
    const retry = load('lib/server/sync/retry.ts', {}, globals);
    const store = load('lib/server/sync/store.ts', { '@/lib/server/auth': { getAuthData: async () => auth }, './retry': retry }, globals);
    const change = (extra = {}) => ({ _id: 'tt9', type: 'series', name: 'Show', _mtime: d(10), state: { video_id: 'tt9:1:2', timeOffset: 60000, lastWatched: d(10) }, ...extra });

    // The primary account succeeds, Jellyfin is offline. Jellyfin gets the change on its own retry.
    let stremio = service('stremio'), jellyfin = service('jellyfin', { failures: 2 });
    auth = { backends: [stremio], libraryMirrors: [jellyfin] };
    await store.writeLibrary([change()]);
    assert.equal(stremio.written.length, 1);
    assert.deepEqual(plain(retry.pendingRetries().map(entry => [entry.key, entry.attempt])), [['jellyfin|series:tt9', 0]]);
    assert.equal(await fire(), 30_000, 'The first retry waits 30 seconds');
    assert.deepEqual(plain(retry.pendingRetries().map(entry => entry.attempt)), [1], 'A failed retry waits longer');
    assert.equal(await fire(), 120_000);
    assert.equal(jellyfin.written.length, 1, 'Jellyfin gets the change once it answers');
    assert.equal(retry.pendingRetries().length, 0);

    // A service that never answers is given up after four retries.
    jellyfin = service('jellyfin', { failures: 99 });
    auth = { backends: [stremio], libraryMirrors: [jellyfin] };
    await store.writeLibrary([change()]);
    const delays = [];
    while (timers.length) delays.push(await fire());
    assert.deepEqual(delays, [30_000, 120_000, 600_000, 1_800_000]);
    assert.equal(retry.pendingRetries().length, 0);

    // A second account is a mirror too, so Nuvio gets retries when Stremio is primary.
    const nuvio = service('nuvio', { failures: 1 });
    auth = { backends: [stremio, nuvio], libraryMirrors: [] };
    await store.writeLibrary([change()]);
    await fire();
    assert.equal(nuvio.written.length, 1);

    // The primary's own failure goes back to the caller, which retries it. It is not queued twice.
    stremio = service('stremio', { failures: 1 });
    auth = { backends: [stremio], libraryMirrors: [] };
    await assert.rejects(store.writeLibrary([change()]), /stremio down/);
    assert.equal(retry.pendingRetries().length, 0);

    // A newer change delivered to the service clears its retry, and carries the older removal along.
    stremio = service('stremio'); jellyfin = service('jellyfin', { failures: 1 });
    auth = { backends: [stremio], libraryMirrors: [jellyfin] };
    await store.writeLibrary([change({ navigatorChange: { unwatchedVideoIds: ['tt9:1:1'] } })]);
    await store.writeLibrary([change({ _mtime: d(11), state: { video_id: 'tt9:1:2', timeOffset: 90000, lastWatched: d(11) } })]);
    assert.equal(timers.length, 0, 'The waiting retry is cancelled');
    assert.deepEqual(jellyfin.written[0][0].navigatorChange, { unwatchedVideoIds: ['tt9:1:1'] }, 'The removal still reaches Jellyfin');
    assert.equal(jellyfin.written[0][0].state.timeOffset, 90000, 'with the newer progress');
    assert.equal(stremio.written[1][0].navigatorChange, undefined, 'Stremio already had the removal');

    // Newer data in the service wins over an old retry. An explicit removal still applies to it.
    jellyfin = service('jellyfin', { failures: 1, current: { _id: 'tt9', type: 'series', name: 'Show', _mtime: d(30), state: { video_id: 'tt9:1:5', timeOffset: 5000 } } });
    auth = { backends: [stremio], libraryMirrors: [jellyfin] };
    await store.writeLibrary([change()]);
    await fire();
    assert.equal(jellyfin.written.length, 0, 'Playback in Jellyfin\'s own app after the failed write is kept');
    jellyfin.failures = 1;
    await store.writeLibrary([change({ navigatorChange: { unwatchedVideoIds: ['tt9:1:1'] } })]);
    await fire();
    assert.equal(jellyfin.written[0][0].state.video_id, 'tt9:1:5');
    assert.deepEqual(jellyfin.written[0][0].navigatorChange, { unwatchedVideoIds: ['tt9:1:1'] });

    // Combining: playing again replaces a cleared resume point, and marking watched again cancels a removal.
    const combined = retry.combineChanges(
        change({ state: { timeOffset: 5000, watchedVideoIds: ['tt9:1:1'] } }),
        change({ navigatorChange: { clearProgress: true, unwatchedVideoIds: ['tt9:1:1', 'tt9:1:3'] } }));
    assert.deepEqual(plain(combined.navigatorChange), { unwatchedVideoIds: ['tt9:1:3'] });
    assert.deepEqual(plain(retry.combineChanges(change({ type: 'movie', state: { flaggedWatched: 0 } }), change({ type: 'movie', navigatorChange: { unwatchedMovie: true } })).navigatorChange), { unwatchedMovie: true });

    console.log('PASS: each service retries missed changes on its own schedule, gives up after four tries, keeps removals and yields to newer data.');
})().catch(error => { console.error(error); process.exit(1); });
