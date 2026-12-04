const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

const window = { location: { origin: 'http://127.0.0.1:3000' } };
const torbox = load('lib/media/torbox-streams.ts', {}, { window, URL, AbortSignal, Date, JSON });
const { getStreamCacheStatus } = load('lib/media/stream-cache-status.ts');
const { streamUnplayableNote } = load('lib/media/stream-playability-note.ts');

const hashA = 'a'.repeat(40), hashB = 'b'.repeat(40);
const streams = [
    { name: '[TORRENT🧲] Comet 2160p', title: '📄 Movie.mkv', infoHash: hashA, behaviorHints: { filename: 'Movie.mkv' } },
    { name: '[TORRENT🧲] Comet 1080p', infoHash: hashB, fileIdx: 2 },
    { name: 'Debrid 1080p', url: 'https://cdn.example/movie.mkv' },
];

(async () => {
    const requests = [];
    const connected = async (url, options) => {
        requests.push({ url, body: JSON.parse(options.body) });
        return Response.json({ connected: true, results: [{ cached: true, url: '/api/debrid/torbox/play/sealed' }, { cached: false }] });
    };
    const result = await torbox.withTorboxLinks(streams, 'tt1:1:2', new AbortController().signal, connected);
    assert.equal(requests.length, 1);
    assert.equal(requests[0].url, '/api/debrid/torbox/streams');
    assert.deepEqual(requests[0].body.streams.map(item => item.hash), [hashA, hashB], 'only torrents without a link are checked');
    assert.equal(requests[0].body.id, 'tt1:1:2');

    assert.equal(result[0].url, 'http://127.0.0.1:3000/api/debrid/torbox/play/sealed', 'cached torrents get an absolute play link');
    assert.equal(result[0].name, '[TB⚡] Comet 2160p');
    assert.equal(getStreamCacheStatus(result[0]), 'cached');
    assert.equal(streamUnplayableNote(result[0]), undefined);

    assert.equal(result[1].url, undefined);
    assert.equal(getStreamCacheStatus(result[1]), 'uncached');
    assert.equal(streamUnplayableNote(result[1]), 'Not cached on TorBox');
    assert.equal(result[2], streams[2], 'streams with links are untouched');

    // Without TorBox, torrents keep the add-on's own note and later checks wait a minute.
    let calls = 0;
    const disconnected = async () => { calls++; return Response.json({ connected: false }); };
    torbox.resetTorboxStreams();
    assert.equal(await torbox.withTorboxLinks(streams, 'tt1', new AbortController().signal, disconnected), streams);
    assert.equal(await torbox.withTorboxLinks(streams, 'tt1', new AbortController().signal, disconnected), streams);
    assert.equal(calls, 1);
    assert.equal(streamUnplayableNote(streams[1]), 'Needs a debrid service');

    // A failed check never hides the add-on's results.
    torbox.resetTorboxStreams();
    const failing = async () => new Response(null, { status: 502 });
    assert.equal(await torbox.withTorboxLinks(streams, 'tt1', new AbortController().signal, failing), streams);
    assert.equal(torbox.torboxCachedName('Torrentio\n4k'), '[TB⚡] Torrentio\n4k');

    console.log('PASS: TorBox gives cached torrents play links and marks the rest without hiding results.');
})().catch(error => { console.error(error); process.exitCode = 1; });
