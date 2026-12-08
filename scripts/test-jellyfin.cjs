const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

const env = { NODE_ENV: 'production' };
const globals = { process: { env }, Request, Response, Headers, URL, AbortController, AbortSignal, Error, Date,
    console: { log() {}, error() {} } };
const transport = load('lib/server/outbound-fetch.ts', {
    'server-only': {}, 'ipaddr.js': require('ipaddr.js'),
    'undici': { Agent: class {} }, 'node:dns': { lookup() {} },
}, globals);
const desktop = run => {
    env.NAVIGATOR_DESKTOP = '1'; env.HOSTNAME = '127.0.0.1';
    try { run(); } finally { delete env.NAVIGATOR_DESKTOP; delete env.HOSTNAME; }
};
const plain = value => JSON.parse(JSON.stringify(value));
const home = ['http://192.168.1.20:8096', 'http://10.0.0.5', 'http://100.101.102.103', 'http://[fd00::5]',
    'http://jellyfin.local:8096', 'http://nas:8096', 'http://media.lan'];

// Hosted web: a Jellyfin server must be public.
for (const url of home) assert.throws(() => transport.outboundUrl(url, { privateNetwork: true }), Error, url);
assert.equal(transport.outboundUrl('https://jellyfin.example.com', { privateNetwork: true }).hostname, 'jellyfin.example.com');

desktop(() => {
    for (const url of home) assert.ok(transport.outboundUrl(url, { privateNetwork: true }), url);
    // Cloud metadata, unspecified and reserved test names stay blocked even for a home server.
    for (const url of ['http://169.254.169.254', 'http://[fe80::1]', 'http://0.0.0.0', 'http://server.test']) {
        assert.throws(() => transport.outboundUrl(url, { privateNetwork: true }), Error, url);
    }
    // Other callers keep their narrower reach.
    assert.throws(() => transport.outboundUrl('http://192.168.1.20', { provider: true }));
    assert.throws(() => transport.outboundUrl('http://192.168.1.20'));
});
assert.equal(transport.addressAllowed('192.168.1.20', 'private'), true);
assert.equal(transport.addressAllowed('192.168.1.20', true), false);
assert.equal(transport.addressAllowed('169.254.169.254', 'private'), false);

const api = load('lib/server/jellyfin/api.ts', { 'server-only': {}, '@/lib/server/outbound-fetch': transport }, globals);
desktop(() => {
    assert.equal(api.normalizeJellyfinServer(' 192.168.1.20:8096 '), 'http://192.168.1.20:8096');
    assert.equal(api.normalizeJellyfinServer('http://nas:8096/web/#/home.html'), 'http://nas:8096');
    assert.equal(api.normalizeJellyfinServer('https://media.example.com/jellyfin/web/index.html?x=1'), 'https://media.example.com/jellyfin');
    assert.throws(() => api.normalizeJellyfinServer('ftp://media.example.com'));
    assert.throws(() => api.normalizeJellyfinServer('https://user:pass@media.example.com'));
    assert.throws(() => api.normalizeJellyfinServer('   '));
});
assert.throws(() => api.normalizeJellyfinServer('192.168.1.20:8096'), Error, 'Hosted web refuses a home address');

const streams = load('lib/server/jellyfin/streams.ts', { 'server-only': {}, './api': api }, globals);
assert.deepEqual(plain(streams.parseMediaId('tt0111161')), { key: 'imdb:tt0111161' });
assert.deepEqual(plain(streams.parseMediaId('tt0903747:2:5')), { key: 'imdb:tt0903747', season: 2, episode: 5 });
assert.deepEqual(plain(streams.parseMediaId('tmdb:1396:0:1')), { key: 'tmdb:1396', season: 0, episode: 1 });
for (const id of ['kitsu:1', 'tt', 'tmdb:0', 'tt1:1', 'tt1:a:b']) assert.equal(streams.parseMediaId(id), null, id);

const source = {
    Id: 'source 1', Name: 'Director cut', Path: '/media/Movies/Film (2020)/Film.2020.2160p.mkv', Container: 'mkv', Size: 42,
    MediaStreams: [
        { Type: 'Video', Codec: 'hevc', Width: 3840, Height: 2076, VideoRangeType: 'DOVIWithHDR10', BitDepth: 10 },
        { Type: 'Audio', Codec: 'truehd', Profile: 'Dolby TrueHD + Dolby Atmos', Channels: 8 },
        { Type: 'Subtitle', Index: 3, Codec: 'subrip', Language: 'eng', DisplayTitle: 'English', IsExternal: true, IsTextSubtitleStream: true },
        { Type: 'Subtitle', Index: 4, Codec: 'pgssub', IsExternal: false, IsTextSubtitleStream: false },
    ],
};
assert.equal(streams.technicalLine(source), '2160p DV HDR10 HEVC 10bit TrueHD Atmos 7.1');
assert.equal(streams.technicalLine({ MediaStreams: [{ Type: 'Video', Codec: 'h264', Width: 1920, Height: 800 }, { Type: 'Audio', Codec: 'dts', Profile: 'DTS-HD MA', Channels: 6 }] }),
    '1080p H.264 DTS-HD 5.1');

const session = { server: 'http://192.168.1.20:8096', token: 'tok en', userId: 'user', userName: 'Sam', serverId: 'srv', serverName: 'Home', deviceId: 'device' };
const [stream] = streams.toStreams(session, { Id: 'item', Name: 'Film', MediaSources: [source] });
assert.equal(stream.name, 'Home');
assert.equal(stream.title, 'Film\nFilm.2020.2160p.mkv');
assert.equal(stream.url, 'http://192.168.1.20:8096/Videos/item/stream?static=true&mediaSourceId=source%201&ApiKey=tok%20en');
assert.deepEqual(plain(stream.behaviorHints), { bingeGroup: 'jellyfin-srv', filename: 'Film.2020.2160p.mkv', videoSize: 42, notWebReady: true });
assert.equal(stream.subtitles.length, 1, 'Only external text subtitles become separate tracks');
assert.equal(stream.subtitles[0].url, 'http://192.168.1.20:8096/Videos/item/source%201/Subtitles/3/Stream.vtt?ApiKey=tok%20en');
const versions = streams.toStreams(session, { Id: 'item', Name: 'Film', MediaSources: [{ ...source, Container: 'mp4' }, { ...source, Id: 'b', Name: 'Theatrical' }] });
assert.equal(versions.length, 2);
assert.equal(versions[0].behaviorHints.notWebReady, undefined, 'MP4 can play in the browser');
assert.match(versions[1].title, /^Theatrical\n/);
assert.deepEqual(plain(streams.toStreams(session, { Id: 'item', LocationType: 'Virtual', MediaSources: [source] })), [], 'Missing episodes have no streams');

// A Jellyfin path that points at a remote URL gives its decoded file name.
const [remote] = streams.toStreams(session, { Id: 'item', Name: 'Film', MediaSources: [{ ...source, Path: 'https://cdn.example.com/a/Film%20(2020).mkv?x=1' }] });
assert.equal(remote.behaviorHints.filename, 'Film (2020).mkv');

/** A fake server: `catalog` is what the library index lists, `titles` what an ID lookup finds. */
function fakeServer({ catalog = [], titles = {}, ignoresFilter = false }) {
    const calls = [];
    const jellyfin = async (_session, path, { query = {} } = {}) => {
        calls.push(path + (query.anyProviderIdEquals ? `?${query.anyProviderIdEquals}` : ''));
        if (path === '/Items' && query.anyProviderIdEquals) {
            if (ignoresFilter) return { Items: catalog.filter(item => item.Type === query.includeItemTypes).slice(0, 1) };
            const item = titles[query.anyProviderIdEquals];
            return { Items: item && item.Type === query.includeItemTypes ? [item] : [] };
        }
        if (path === '/Items' && query.ids) return { Items: [{ Id: query.ids, Name: 'Film', Type: 'Movie' }] };
        if (path === '/Items') return { Items: catalog };
        if (path.endsWith('/Episodes')) return { Items: [{ Id: 'ep', Name: 'Pilot', ParentIndexNumber: query.season, IndexNumber: 1 }] };
        if (path.endsWith('/PlaybackInfo')) return { MediaSources: [{ ...source, Id: `src-${path.split('/')[2]}` }] };
        throw new Error(`Unexpected ${path}`);
    };
    return { calls, streams: load('lib/server/jellyfin/streams.ts', { 'server-only': {}, './api': { jellyfin } }, globals) };
}
const user = n => ({ ...session, userId: `user-${n}` });

(async () => {
    // A title in the library index needs no ID lookup. Files come from PlaybackInfo.
    let server = fakeServer({ catalog: [{ Id: 'm1', Type: 'Movie', ProviderIds: { Imdb: 'tt1' } }] });
    let found = await server.streams.jellyfinStreams(user(1), 'movie', 'tt1');
    assert.equal(found.length, 1);
    assert.match(found[0].url, /\/Videos\/m1\/stream\?static=true&mediaSourceId=src-m1&/);
    assert.ok(!server.calls.some(call => call.includes('?imdb.')), 'Index hit skips the lookup');

    // A server that lists only part of its catalog finds a show by ID, even without IMDb in ProviderIds.
    server = fakeServer({ catalog: [{ Id: 'm1', Type: 'Movie', ProviderIds: { Imdb: 'tt1' } }], titles: { 'imdb.tt9': { Id: 's9', Type: 'Series', ProviderIds: { Tmdb: '9' } } } });
    found = await server.streams.jellyfinStreams(user(2), 'series', 'tt9:1:1');
    assert.equal(found.length, 1);
    assert.match(found[0].url, /\/Videos\/ep\/stream\?static=true&mediaSourceId=src-ep&/, 'Episode files come from PlaybackInfo');
    assert.ok(server.calls.includes('/Items?imdb.tt0000000000'), 'Unlisted ID is checked against an unknown ID');
    await server.streams.jellyfinStreams(user(2), 'series', 'tt9:1:2');
    assert.equal(server.calls.filter(call => call === '/Items?imdb.tt9').length, 1, 'Later episodes reuse the lookup');

    // A movie lookup is limited to movies, so a show with the same TMDB number doesn't match.
    server = fakeServer({ titles: { 'tmdb.5': { Id: 's5', Type: 'Series', ProviderIds: { Tmdb: '5' } } } });
    assert.deepEqual(plain(await server.streams.jellyfinStreams(user(3), 'movie', 'tmdb:5')), []);

    // An older server that ignores the filter returns an unrelated title. It must not match.
    server = fakeServer({ ignoresFilter: true, catalog: [{ Id: 'other', Type: 'Movie', ProviderIds: { Imdb: 'tt2' } }] });
    assert.deepEqual(plain(await server.streams.jellyfinStreams(user(4), 'movie', 'tt7')), []);

    console.log('PASS: Jellyfin private-network reach, server address normalization, media IDs, technical lines, direct-play streams and title lookup.');
})().catch(error => { console.error(error); process.exit(1); });
