import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  createJellyfinClient, jellyfinAuthorization, jellyfinReportsFor, jellyfinServerCandidates, jellyfinStreamChoices, normalizeJellyfinServer, parseJellyfinResume, technicalLine,
} from '../lib/jellyfin-api.ts';

const session = {
  server: 'https://demo.example.com/stable', token: 'secret', userId: 'u1', userName: 'demo',
  serverId: 's1', serverName: 'Stable Demo', deviceId: 'device-1',
};

/** A fake server: each route returns a JSON body, and every request is recorded. */
function fakeServer(routes) {
  const calls = [];
  const fetcher = async (href, init) => {
    const url = new URL(href);
    calls.push({ url, init, body: init.body ? JSON.parse(init.body) : undefined });
    const route = routes[`${init.method ?? 'GET'} ${url.pathname}`];
    if (!route) return { ok: false, status: 404, json: async () => ({}), url: href };
    const { status = 200, body, url: finalUrl } = typeof route === 'function' ? route(url, init) : route;
    return { ok: status < 400, status, json: async () => body, url: finalUrl ?? href };
  };
  return { fetcher, calls };
}

test('server addresses keep their path and drop the web client path', () => {
  assert.equal(normalizeJellyfinServer('192.168.1.20:8096'), 'http://192.168.1.20:8096');
  assert.equal(normalizeJellyfinServer(' https://media.example.com/jellyfin/web/index.html#!/home '), 'https://media.example.com/jellyfin');
  assert.equal(normalizeJellyfinServer('https://demo.jellyfin.org/stable/?x=1'), 'https://demo.jellyfin.org/stable');
  assert.throws(() => normalizeJellyfinServer(''), /Enter your Jellyfin server address/);
  assert.throws(() => normalizeJellyfinServer('ftp://example.com'), /valid server address/);
  assert.throws(() => normalizeJellyfinServer('https://user:pass@example.com'), /valid server address/);
});

test('an address without a scheme tries HTTPS, then HTTP, then the default port', () => {
  assert.deepEqual(jellyfinServerCandidates('demo.jellyfin.org/stable'),
    ['https://demo.jellyfin.org/stable', 'http://demo.jellyfin.org/stable', 'http://demo.jellyfin.org:8096/stable']);
  assert.deepEqual(jellyfinServerCandidates('192.168.1.20:8096'), ['https://192.168.1.20:8096', 'http://192.168.1.20:8096']);
  assert.deepEqual(jellyfinServerCandidates('http://192.168.1.20'), ['http://192.168.1.20']);
  assert.deepEqual(jellyfinServerCandidates('HTTPS://jf.example.com/'), ['https://jf.example.com']);
});

test('sign-in keeps the most preferred address that answers', async () => {
  // Only plain HTTP answers, and it upgrades to HTTPS on the same host.
  const calls = [];
  const fetcher = async (href, init) => {
    const url = new URL(href);
    calls.push(url.href);
    if (url.pathname === '/System/Info/Public') {
      if (url.protocol === 'https:') throw new TypeError('TLS failed');
      if (url.port === '8096') return new Promise((_, reject) => init.signal.addEventListener('abort', () => reject(new Error('aborted'))));
      return { ok: true, status: 200, json: async () => ({ Id: 's1', ServerName: 'Home' }), url: 'https://jf.example.com/System/Info/Public' };
    }
    return { ok: true, status: 200, json: async () => ({ AccessToken: 't', ServerId: 's1', User: { Id: 'u1', Name: 'demo' } }), url: href };
  };
  const result = await createJellyfinClient(fetcher).signIn('jf.example.com', 'demo', '', 'd');
  assert.equal(result.server, 'https://jf.example.com', 'the HTTPS upgrade is kept');
  assert.equal(calls.at(-1), 'https://jf.example.com/Users/AuthenticateByName');

  const offline = async () => { throw new TypeError('offline'); };
  await assert.rejects(createJellyfinClient(offline).signIn('jf.example.com', 'demo', '', 'd'), /Could not connect/);
});

test('the authorization header names the client and strips quotes', () => {
  assert.equal(jellyfinAuthorization('d"1', '2.0', 't'), 'MediaBrowser Client="Navigator", Device="Navigator", DeviceId="d1", Version="2.0", Token="t"');
});

test('sign-in checks the server, then returns the session', async () => {
  const { fetcher, calls } = fakeServer({
    'GET /stable/System/Info/Public': { body: { Id: 's1', ServerName: 'Stable Demo', ProductName: 'Jellyfin Server' } },
    'POST /stable/Users/AuthenticateByName': { body: { AccessToken: 'tok', ServerId: 's1', User: { Id: 'u1', Name: 'demo' } } },
  });
  const result = await createJellyfinClient(fetcher).signIn('https://demo.example.com/stable/', 'demo', 'pw', 'device-1');
  assert.deepEqual(result, { server: 'https://demo.example.com/stable', token: 'tok', userId: 'u1', userName: 'demo', deviceId: 'device-1', serverId: 's1', serverName: 'Stable Demo' });
  assert.deepEqual(calls[1].body, { Username: 'demo', Pw: 'pw' });
  assert.doesNotMatch(calls[0].init.headers.Authorization, /Token=/, 'no token before sign-in');
});

test('sign-in returns null for a wrong password and refuses other servers', async () => {
  const wrong = fakeServer({
    'GET /System/Info/Public': { body: { Id: 's1', ProductName: 'Jellyfin Server' } },
    'POST /Users/AuthenticateByName': { status: 401 },
  });
  assert.equal(await createJellyfinClient(wrong.fetcher).signIn('https://jf.example.com', 'demo', 'bad', 'd'), null);

  const redirected = fakeServer({ 'GET /System/Info/Public': { body: { Id: 's1' }, url: 'https://other.example.com/System/Info/Public' } });
  await assert.rejects(createJellyfinClient(redirected.fetcher).signIn('https://jf.example.com', 'demo', 'pw', 'd'), /redirects to a different server/);
  assert.equal(redirected.calls.length, 1, 'the password is never sent');

  const notJellyfin = fakeServer({ 'GET /System/Info/Public': { body: { Id: 's1', ProductName: 'Emby Server' } } });
  await assert.rejects(createJellyfinClient(notJellyfin.fetcher).signIn('https://jf.example.com', 'demo', 'pw', 'd'), /not a Jellyfin server/);
});

test('the library index maps IMDb IDs to Jellyfin items', async () => {
  const { fetcher } = fakeServer({
    'GET /stable/Items': { body: { Items: [
      { Id: 'm1', Type: 'Movie', ProviderIds: { Imdb: 'tt1254207', Tmdb: '10378' } },
      { Id: 'm2', Type: 'Movie', ProviderIds: { Tmdb: '1' } },
      { Id: 's1', Type: 'Series', ProviderIds: { imdb: 'tt0903747' } },
    ] } },
  });
  const index = await createJellyfinClient(fetcher).loadLibraryIndex(session);
  assert.deepEqual(index.movie, { tt1254207: 'm1' });
  assert.deepEqual(index.series, { tt0903747: 's1' });
});

test('a title outside the index is looked up once and must match exactly', async () => {
  const empty = { movie: {}, series: {}, updatedAt: 0 };
  const exact = fakeServer({ 'GET /stable/Items': { body: { Items: [{ Id: 'm9', ProviderIds: { Imdb: 'tt0000009' } }] } } });
  assert.equal(await createJellyfinClient(exact.fetcher).findItemId(session, empty, 'movie', 'tt0000009'), 'm9');
  assert.equal(exact.calls[0].url.searchParams.get('anyProviderIdEquals'), 'imdb.tt0000009');
  // An older server ignores the filter and lists other titles.
  const ignored = fakeServer({ 'GET /stable/Items': { body: { Items: [{ Id: 'x', ProviderIds: { Imdb: 'tt1' } }] } } });
  assert.equal(await createJellyfinClient(ignored.fetcher).findItemId(session, empty, 'movie', 'tt0000009'), null);
});

test('stream snapshots list each file version, with the token in a header', async () => {
  const index = { movie: { tt1254207: 'm1' }, series: {}, updatedAt: 0 };
  const { fetcher } = fakeServer({
    'GET /stable/Items': { body: { Items: [{ Id: 'm1', Name: 'Big Buck Bunny' }] } },
    'GET /stable/Items/m1/PlaybackInfo': { body: { MediaSources: [{
      Id: 'src1', Path: '/media/Big Buck Bunny (2008).mkv', Container: 'mkv', Size: 100,
      MediaStreams: [
        { Type: 'Video', Codec: 'hevc', Width: 3840, Height: 2160, VideoRangeType: 'HDR10', BitDepth: 10 },
        { Type: 'Audio', Codec: 'eac3', Profile: 'Dolby Atmos', Channels: 6 },
        { Type: 'Subtitle', Index: 3, IsExternal: true, IsTextSubtitleStream: true, Language: 'eng' },
      ],
    }] } },
  });
  const snapshot = await createJellyfinClient(fetcher, '2.0').loadStreamSnapshot(session, index, { id: 'tt1254207', type: 'movie' });
  assert.equal(snapshot.complete, true);
  assert.deepEqual(snapshot.addons, [{ id: 'jellyfin', name: 'Stable Demo' }]);
  const [stream] = snapshot.streams;
  assert.equal(stream.url, 'https://demo.example.com/stable/Videos/m1/stream?static=true&mediaSourceId=src1');
  assert.doesNotMatch(stream.url, /secret/, 'no token in the video URL');
  assert.match(stream.behaviorHints.proxyHeaders.request.Authorization, /Token="secret"/);
  assert.equal(stream.description, '2160p HDR10 HEVC 10bit EAC3 Atmos 5.1');
  // The card does not repeat the server name or the title for a single version.
  assert.equal(stream.name, undefined);
  assert.equal(stream.title, undefined);
  assert.equal(stream.behaviorHints.filename, 'Big Buck Bunny (2008).mkv');
  assert.deepEqual(stream.jellyfin, { itemId: 'm1', mediaSourceId: 'src1' });
  assert.equal(stream.subtitles[0].lang, 'eng');
});

test('an episode resolves by season and number, including double episodes', async () => {
  const index = { movie: {}, series: { tt0903747: 's1' }, updatedAt: 0 };
  const { fetcher, calls } = fakeServer({
    'GET /stable/Shows/s1/Episodes': { body: { Items: [
      { Id: 'e1', ParentIndexNumber: 1, IndexNumber: 1, IndexNumberEnd: 2, Name: 'Pilot' },
      { Id: 'e3', ParentIndexNumber: 1, IndexNumber: 3, LocationType: 'Virtual' },
    ] } },
    'GET /stable/Items/e1/PlaybackInfo': { body: { MediaSources: [{ Id: 'src' }] } },
  });
  const client = createJellyfinClient(fetcher);
  const second = await client.loadStreamSnapshot(session, index, { id: 'tt0903747', type: 'series', season: 1, episode: 2 });
  assert.equal(second.streams[0].jellyfin.itemId, 'e1');
  assert.equal(calls[0].url.searchParams.get('season'), '1');
  const missing = await client.loadStreamSnapshot(session, index, { id: 'tt0903747', type: 'series', season: 1, episode: 3 });
  assert.deepEqual(missing.streams, [], 'a missing (virtual) episode has nothing to play');
});

test('a title the library does not have gives an empty, complete snapshot', async () => {
  const { fetcher } = fakeServer({ 'GET /stable/Items': { body: { Items: [] } } });
  const snapshot = await createJellyfinClient(fetcher).loadStreamSnapshot(session, { movie: {}, series: {}, updatedAt: 0 }, { id: 'tt11280740', type: 'series', season: 1, episode: 1 });
  assert.deepEqual(snapshot.streams, []);
  assert.equal(snapshot.complete, true);
});

test('resume entries use IMDb IDs and skip items the app cannot open', () => {
  const index = { movie: { tt1254207: 'm1' }, series: { tt0903747: 's1' }, updatedAt: 0 };
  const entries = parseJellyfinResume({ Items: [
    { Id: 'm1', Type: 'Movie', Name: 'Big Buck Bunny', RunTimeTicks: 6_000_000_000, UserData: { PlaybackPositionTicks: 1_200_000_000 } },
    { Id: 'e5', Type: 'Episode', SeriesId: 's1', SeriesName: 'Breaking Bad', ParentIndexNumber: 2, IndexNumber: 5, RunTimeTicks: 28_000_000_000, UserData: { PlaybackPositionTicks: 100_000_000 } },
    { Id: 'x', Type: 'Episode', SeriesId: 'unknown', SeriesName: 'Home video', ParentIndexNumber: 1, IndexNumber: 1, UserData: { PlaybackPositionTicks: 1 } },
    { Id: 'm2', Type: 'Movie', Name: 'Not started', UserData: { PlaybackPositionTicks: 0 } },
  ] }, index);
  assert.deepEqual(entries.map(entry => [entry.id, entry.position, entry.duration, entry.caption]), [
    ['tt1254207', 120, 600, undefined],
    ['tt0903747', 10, 2800, 'S2 • E5'],
  ]);
  assert.deepEqual(entries[1].target, { id: 'tt0903747', type: 'series', season: 2, episode: 5 });
});

test('resume keeps the most recent entry for each title', () => {
  const index = { movie: { tt0063350: 'm1' }, series: { tt0903747: 's1' }, updatedAt: 0 };
  const entries = parseJellyfinResume({ Items: [
    { Id: 'e6', Type: 'Episode', SeriesId: 's1', SeriesName: 'Breaking Bad', ParentIndexNumber: 2, IndexNumber: 6, UserData: { PlaybackPositionTicks: 10 } },
    { Id: 'm1', Type: 'Movie', Name: 'Night of the Living Dead', UserData: { PlaybackPositionTicks: 10 } },
    { Id: 'e5', Type: 'Episode', SeriesId: 's1', SeriesName: 'Breaking Bad', ParentIndexNumber: 2, IndexNumber: 5, UserData: { PlaybackPositionTicks: 10 } },
    { Id: 'm1b', Type: 'Movie', Name: 'Night of the Living Dead', ProviderIds: { Imdb: 'tt0063350' }, UserData: { PlaybackPositionTicks: 10 } },
  ] }, index);
  assert.deepEqual(entries.map(entry => [entry.type, entry.id, entry.itemId]), [
    ['series', 'tt0903747', 'e6'],
    ['movie', 'tt0063350', 'm1'],
  ]);
});

test('resume falls back to the older endpoint on older servers', async () => {
  const { fetcher, calls } = fakeServer({ 'GET /stable/Users/u1/Items/Resume': { body: { Items: [] } } });
  assert.deepEqual(await createJellyfinClient(fetcher).loadResume(session, { movie: {}, series: {}, updatedAt: 0 }), []);
  assert.deepEqual(calls.map(call => call.url.pathname), ['/stable/UserItems/Resume', '/stable/Users/u1/Items/Resume']);
});

test('playback reports send the position in ticks', async () => {
  const { fetcher, calls } = fakeServer({ 'POST /stable/Sessions/Playing/Progress': { status: 204 } });
  await createJellyfinClient(fetcher).reportPlayback(session, 'progress', { itemId: 'm1', mediaSourceId: 'src1', position: 61.5, paused: true });
  assert.deepEqual(calls[0].body, { ItemId: 'm1', MediaSourceId: 'src1', PositionTicks: 615_000_000, IsPaused: true, PlayMethod: 'DirectPlay', CanSeek: true });
  assert.match(calls[0].init.headers.Authorization, /Token="secret"/);
});

test('a closed player or an ended title sends one stop report', () => {
  assert.deepEqual(jellyfinReportsFor(false, false, false), ['start', 'progress']);
  assert.deepEqual(jellyfinReportsFor(true, false, false), ['progress']);
  // Without a stop report, Jellyfin keeps the session playing until it times out.
  assert.deepEqual(jellyfinReportsFor(true, false, true), ['stop']);
  assert.deepEqual(jellyfinReportsFor(true, true, false), ['stop']);
  // The player also reports on close after the title ends. Do not stop twice.
  assert.deepEqual(jellyfinReportsFor(false, true, true), []);
});

test('stream choices without a source ID are skipped', () => {
  assert.deepEqual(jellyfinStreamChoices(session, '1', 'm1', 'Name', [{ Name: 'no id' }]), []);
  assert.equal(technicalLine({ MediaStreams: [{ Type: 'Audio', Codec: 'dts', Profile: 'DTS-HD MA', Channels: 8 }] }), 'DTS-HD 7.1');
});

test('clearing a resume point sets its position to zero', async () => {
  const { fetcher, calls } = fakeServer({ 'POST /stable/UserItems/m1/UserData': { body: {} } });
  await createJellyfinClient(fetcher).clearResume(session, 'm1');
  assert.equal(calls[0].url.searchParams.get('userId'), 'u1');
  assert.deepEqual(calls[0].body, { PlaybackPositionTicks: 0 });
});
