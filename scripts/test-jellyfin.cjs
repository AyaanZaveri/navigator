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

console.log('PASS: Jellyfin private-network reach, server address normalization, media IDs, technical lines and direct-play streams.');
