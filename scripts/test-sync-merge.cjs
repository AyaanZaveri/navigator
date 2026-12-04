const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

async function main() {
    const types = load('lib/server/sync/types.ts');
    const merge = load('lib/server/sync/merge.ts');
    const fanout = load('lib/server/sync/fanout.ts', { './types': types }, { console: { error() {} } });

    // Latest record wins; episode IDs from both services are kept.
    const stremio = [{ _id: 'tt1', type: 'series', name: 'Show', _mtime: '2026-01-01T00:00:00Z',
        state: { timeOffset: 5, video_id: 'tt1:1:1', watched: 'tt1:1:1:1:eJxjBAAAAgAB' } }];
    const nuvio = [{ _id: 'tt1', type: 'series', name: 'Show', _mtime: '2026-02-01T00:00:00Z',
        state: { timeOffset: 9, video_id: 'tt1:1:2', watchedVideoIds: ['tt1:1:2'] } },
    { _id: 'tt2', type: 'movie', name: 'Film', _mtime: '2026-01-01T00:00:00Z', state: { timeOffset: 1 } }];
    const merged = merge.mergeLibraryItems([stremio, nuvio]);
    assert.equal(merged.length, 2);
    const show = merged.find(item => item._id === 'tt1');
    assert.equal(show.state.timeOffset, 9, 'The newest progress wins');
    assert.equal(show.state.video_id, 'tt1:1:2');
    assert.equal(show.state.watched, stremio[0].state.watched, 'Stremio bitfield history is kept');
    assert.deepEqual([...show.state.watchedVideoIds], ['tt1:1:2']);
    assert.equal(merge.mergeLibraryItems([stremio]), stremio, 'One backend is returned unchanged');

    // Add-ons are de-duplicated by URL, primary order first.
    const a = { transportUrl: 'https://a/manifest.json', manifest: { id: 'a' } };
    const b = { transportUrl: 'https://b/manifest.json', manifest: { id: 'b' } };
    assert.deepEqual([...merge.mergeAddons([[a], [b, a]]).map(item => item.manifest.id)], ['a', 'b']);

    // Reads skip one failing backend. Writes follow the primary backend only.
    const ok = { provider: 'stremio', key: 'one' }, bad = { provider: 'nuvio', key: 'two' };
    assert.deepEqual([...await fanout.readAll([ok, bad], async backend => {
        if (backend === bad) throw new Error('offline');
        return 1;
    })], [1]);
    await assert.rejects(fanout.readAll([bad], async () => { throw new Error('offline'); }), /offline/);
    const writes = [];
    await fanout.writeAll([ok, bad], async backend => {
        writes.push(backend.key);
        if (backend === bad) throw new Error('mirror failed');
    });
    assert.deepEqual(writes.sort(), ['one', 'two'], 'A mirror failure does not fail the primary write');
    await assert.rejects(fanout.writeAll([bad, ok], async backend => {
        if (backend === bad) throw new Error('primary failed');
    }), /primary failed/);
    console.log('PASS: multi-account library merge, add-on de-duplication, and primary write rules');
}

main().catch(error => { console.error(error); process.exit(1); });
