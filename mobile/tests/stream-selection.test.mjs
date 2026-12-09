import test from 'node:test';
import assert from 'node:assert/strict';
import { detailStreamTarget, resumePositionFor, filterStreams, getAvailableStreamFilterGroups, getStreamCardMetadata, getStreamFilterTags, getStreamPlayback, getStreamPresentation, matchesStreamFilters, parseEpisodeCoordinates, retainAvailableStreamFilters } from '../lib/stream-selection.ts';
import { streamTargetId } from '../lib/stream-api.ts';
import { getStreamFilterTags as getWebStreamFilterTags } from '../../lib/media/stream-release-info.ts';

test('Play keeps movie and exact episode stream targets distinct', () => {
  const active = { season: 2, number: 3 };
  const route = { season: 0, number: 4 };
  assert.equal(streamTargetId(detailStreamTarget('movie', 'tt123', undefined, active)), 'tt123');
  assert.equal(streamTargetId(detailStreamTarget('series', 'tt123', undefined, active)), 'tt123:2:3');
  assert.equal(streamTargetId(detailStreamTarget('series', 'tt123', route, active)), 'tt123:0:4');
  assert.equal(detailStreamTarget('series', 'tmdb:123', route), null);
  assert.equal(detailStreamTarget('series', 'tt123'), null);
  assert.equal(detailStreamTarget('series', 'tt123', { season: 1, number: 0 }, active), null);
  assert.equal(detailStreamTarget('movie', 'invalid'), null);
});

test('show navigation accepts exact episode coordinates, including specials, and rejects invalid links', () => {
  assert.deepEqual(parseEpisodeCoordinates('4', '18'), { season: 4, number: 18 });
  assert.deepEqual(parseEpisodeCoordinates('0', '1'), { season: 0, number: 1 });
  for (const [season, episode] of [[undefined, '1'], ['','1'], ['1','0'], ['-1','1'], ['1','1.5'], ['1','10001'], [['1'], '2']]) {
    assert.equal(parseEpisodeCoordinates(season, episode), undefined);
  }
});

test('choosing another episode never inherits the original resume position', () => {
  const saved = { target: detailStreamTarget('series', 'tt123', { season: 4, number: 18 }), position: 235 };
  assert.equal(resumePositionFor(detailStreamTarget('series', 'tt123', { season: 4, number: 18 }), saved), 235);
  assert.equal(resumePositionFor(detailStreamTarget('series', 'tt123', { season: 4, number: 19 }), saved), undefined);
  assert.equal(resumePositionFor(detailStreamTarget('series', 'tt123', { season: 1, number: 18 }), saved), undefined);
  assert.equal(resumePositionFor(detailStreamTarget('series', 'tt999', { season: 4, number: 18 }), saved), undefined, 'another show never inherits progress');
  const movie = { target: detailStreamTarget('movie', 'tt123'), position: 235 };
  assert.equal(resumePositionFor(detailStreamTarget('movie', 'tt123'), movie), 235);
  assert.equal(resumePositionFor(detailStreamTarget('movie', 'tt456'), movie), undefined);
  assert.equal(resumePositionFor(detailStreamTarget('movie', 'tt123'), { ...movie, position: Infinity }), undefined);
  assert.equal(resumePositionFor(detailStreamTarget('movie', 'tt123'), undefined), undefined);
});

test('stream filters use OR within a group and AND across groups', () => {
  assert.equal(matchesStreamFilters(new Set(['2160p', 'hdr10']), ['2160p', '1080p', 'hdr10']), true);
  assert.equal(matchesStreamFilters(new Set(['2160p']), ['2160p', 'hdr10']), false);
  assert.equal(matchesStreamFilters(new Set(), []), true);
});

test('stream tags recognize common labels', () => {
  const tags = getStreamFilterTags({ name: '2160p WEB-DL HEVC HDR10+ Atmos', title: '' });
  for (const tag of ['2160p', 'webdl', 'hevc', 'hdr10plus', 'atmos']) assert.ok(tags.has(tag), tag);
  assert.equal(tags.has('hdr10'), false);
});

test('everyday audio formats are filters on mobile and web', () => {
  const cases = [
    ['Show.S02E08.2160p.AMZN.WEB-DL.DDP5.1.H.265.mkv', ['ddp'], ['dd']],
    ['Show.S02E08.PL.2160p.AMZN.WEB-DL.DD2.0.HEVC-Ralf.mkv', ['dd'], ['ddp']],
    ['Film.1080p.BluRay.E-AC-3.x264.mkv', ['ddp'], ['dd']],
    ['Film.1080p.BluRay.AC-3.x264.mkv', ['dd'], ['ddp']],
    ['Film.1080p.WEB-DL.DD+5.1.Atmos.H264.mkv', ['ddp', 'atmos'], ['dd']],
    ['Film.1080p.BluRay.DTS-HD.MA.5.1.x264.mkv', ['dts-hd'], ['dts']],
    ['Film.1080p.BluRay.DTS.5.1.x264.mkv', ['dts'], ['dts-hd']],
    ['Film.720p.WEBRip.AAC2.0.x264.mkv', ['aac'], []],
  ];
  for (const getTags of [getStreamFilterTags, getWebStreamFilterTags]) {
    for (const [filename, present, absent] of cases) {
      const tags = getTags({ behaviorHints: { filename } });
      for (const tag of present) assert.ok(tags.has(tag), `${filename} has ${tag}`);
      for (const tag of absent) assert.ok(!tags.has(tag), `${filename} lacks ${tag}`);
    }
  }
  const groups = getAvailableStreamFilterGroups([{ addonId: 'a', behaviorHints: { filename: 'Show.2160p.WEB-DL.DDP5.1.H.265.mkv' } }], null);
  assert.deepEqual(groups.find(group => group.label === 'Audio')?.options, ['ddp']);
});

test('IMAX is independent of dynamic range and is recognized from release tags and technical lines', () => {
  for (const stream of [
    { behaviorHints: { filename: 'Example.2024.IMAX.2160p.WEB-DL.H265.mkv' } },
    { title: 'Example 1080p IMAX Enhanced SDR WEB-DL' },
    { name: '2160p WEB-DL', title: '📺 IMAX Enhanced' },
    { description: '[IMAX]' },
    { url: 'https://example.test/Example.2160p.IMAX.mkv' },
  ]) {
    const tags = getStreamFilterTags(stream);
    assert.ok(tags.has('imax'));
    assert.equal(tags.has('hdr'), false);
    assert.ok(getStreamCardMetadata(stream).badges.includes('IMAX'));
  }
  assert.equal(getStreamFilterTags({ title: 'IMAX (2025) 1080p WEB-DL H264' }).has('imax'), false);
  assert.equal(getStreamFilterTags({ name: 'Provider', description: 'See the IMAX cinema experience' }).has('imax'), false);
  assert.equal(matchesStreamFilters(new Set(['imax', 'hdr10']), ['imax', 'hdr10']), true);
  assert.equal(matchesStreamFilters(new Set(['hdr10']), ['imax', 'hdr10']), false);
});

test('available facets omit missing options and empty groups, including when scoped to an add-on', () => {
  const make = (addonId, name) => ({ addonId, addonName: addonId, addonIndex: 0, name });
  const streams = [make('a', '2160p WEB-DL HEVC IMAX'), make('a', '1080p WEB-DL H264'), make('b', '720p HDR10 Atmos')];
  const all = getAvailableStreamFilterGroups(streams, null);
  assert.deepEqual(all.map(group => group.label), ['Resolution', 'Source', 'Dynamic range', 'Audio', 'Video codec', 'Presentation']);
  assert.deepEqual(getAvailableStreamFilterGroups(streams, 'a'), [
    { label: 'Resolution', options: ['2160p', '1080p'] },
    { label: 'Source', options: ['webdl'] },
    { label: 'Video codec', options: ['hevc', 'h264'] },
    { label: 'Presentation', options: ['imax'] },
  ]);
  assert.deepEqual(getAvailableStreamFilterGroups([], null), []);
  const selected = ['imax', '2160p'];
  assert.equal(retainAvailableStreamFilters(selected, all), selected);
  assert.deepEqual(retainAvailableStreamFilters(selected, getAvailableStreamFilterGroups(streams, 'b')), []);
  assert.deepEqual(filterStreams(streams, '', 'a', ['imax']), [streams[0]]);
});

test('release filters agree with web on common provider metadata', () => {
  const streams = [
    { title: 'AV1 (2025) 1080p WEB-DL H264' },
    { title: 'HEVC Atmos 4K HDR10+' },
    { name: '1080p H264', behaviorHints: { filename: 'Title.2160p.REMUX.H265.DV.TrueHD.mkv' } },
    { description: '[1080p] [WEBRip] [H264] [SDR]' },
    { title: 'HDR was in the title, not in the release tags' },
    { url: 'https://example.test/Title%20720p%20HDTV%20h264.m3u8?key=not-indexed' },
  ];
  for (const stream of streams) assert.deepEqual(getStreamFilterTags(stream), getWebStreamFilterTags(stream));
});

test('search, provider and quality filters combine without changing provider order', () => {
  const make = (addonId, name) => ({ addonId, addonName: `Provider ${addonId}`, addonIndex: 0, name });
  const streams = [make('a', '2160p HDR10'), make('b', '4K HDR10'), make('a', '1080p SDR'), make('a', 'UHD Dolby Vision')];
  assert.deepEqual(filterStreams(streams, '  4k ', 'a', ['hdr']), [streams[0], streams[3]]);
  assert.deepEqual(filterStreams(streams, 'provider b', null, ['2160p']), [streams[1]]);
  assert.deepEqual(filterStreams(streams, '', null, []), streams);
});

test('provider notices keep their display metadata', () => {
  assert.deepEqual(getStreamPresentation({ name: '⚡ 4K WEB-DL', title: '★★☆\nTitle.mkv' }), {
    resolution: '2160p', source: 'WebDL', lightning: true, stars: [true, true, false], details: ['Title.mkv'],
  });
});

test('compact cards surface file size and technical metadata without repeating filenames', () => {
  const filename = 'Example.Show.S01E02.2160p.DV.HDR10.WEB-DL.DDP5.1.H265.mkv';
  const data = getStreamCardMetadata({
    name: '2160p ⚡ WEB-DL\nTB 🔑\nTorz',
    title: `💿 HEVC\n📺 DV HDR10 🎧 DDP | 5.1\n📦 9.7 GB 〽️ 2.5 MB/s\n🎙 🇫🇷 🇬🇧\n📄 ${filename}`,
    description: `File: ${filename.toLowerCase()} · 9.74 GB`,
    behaviorHints: { filename, videoSize: 9.74 * 1024 ** 3 },
  });
  assert.equal(data.resolution, '2160p');
  assert.equal(data.source, 'WEB-DL');
  assert.equal(data.lightning, true);
  assert.deepEqual(data.badges, ['Dolby Vision', 'HDR10', 'HEVC', 'DD+', '5.1']);
  assert.equal(data.fileSize, '9.74 GB');
  assert.equal(data.filename, filename);
  assert.deepEqual(data.summary, ['TB 🔑', 'Torz', '〽️ 2.5 MB/s', '🎙 🇫🇷 🇬🇧']);
  assert.ok(data.details.every(line => !line.toLowerCase().includes(filename.toLowerCase()) && !line.includes('9.7 GB') && !line.includes('9.74 GB')));
});

test('cards recognize standalone technical lines and provider sizes without behavior hints', () => {
  const data = getStreamCardMetadata({ name: '1080p TB Instant', title: '📄 Example.mkv\n📺 HDR10+\n🎧 TrueHD 7.1\n💿 HEVC\n8.3 GB' });
  assert.deepEqual(data.badges, ['HDR10+', 'HEVC', 'TrueHD', '7.1']);
  assert.equal(data.fileSize, '8.3 GB');
  assert.equal(data.filename, 'Example.mkv');
  assert.deepEqual(data.summary, ['TB Instant']);
});

test('explicit provider HDR10 metadata refines generic filename HDR and matches filters', () => {
  const stream = { name: '2160p ⚡ WEB-DL', title: '📺 DV HDR10 🎧 DDP | 5.1', behaviorHints: { filename: 'Example.2160p.DV.HDR.WEB-DL.DDP5.1.H265.mkv' } };
  assert.deepEqual(getStreamCardMetadata(stream).badges, ['Dolby Vision', 'HDR10', 'HEVC', 'DD+', '5.1']);
  assert.ok(getStreamFilterTags(stream).has('hdr10'));
});

test('expanded cards preserve provider details without repeating quality or star headings', () => {
  const data = getStreamCardMetadata({
    name: '4K ⚡ 🇬🇧\n{Web-dl}\n★★★★★\nTB Instant',
    title: '📺 DV HDR10\n🎧 DDP | 5.1\nLanguage: English\nRelease Group',
    behaviorHints: { filename: 'Example.2160p.DV.HDR10.WEB-DL.DDP5.1.mkv' },
  });
  assert.equal(data.resolution, '2160p');
  assert.equal(data.stars.filter(Boolean).length, 5);
  assert.deepEqual(data.details, ['🇬🇧', 'TB Instant', '📺 DV HDR10', '🎧 DDP | 5.1', 'Language: English', 'Release Group']);
});

test('cards preserve provider notices and do not assume missing technical fields', () => {
  const notice = getStreamCardMetadata({ name: 'Provider notice', title: 'Missing credentials. Open the provider settings.' });
  assert.equal(notice.label, 'Provider notice');
  assert.ok(notice.details.includes('Missing credentials. Open the provider settings.'));
  assert.equal(notice.resolution, undefined);
  assert.equal(notice.fileSize, undefined);
  assert.deepEqual(notice.badges, []);
  assert.deepEqual(getStreamCardMetadata({ title: 'AV1 (2025) 1080p WEB-DL H264' }).badges, ['H.264']);
  assert.equal(getStreamCardMetadata({ title: 'Download speed: 2.5 MB/s' }).fileSize, undefined);
});

test('native playback receives the secure direct URL and valid provider request headers', () => {
  const url = 'https://example.test/video.m3u8?signature=a%2Bb';
  assert.deepEqual(getStreamPlayback({
    url, externalUrl: 'https://example.test/watch',
    behaviorHints: { proxyHeaders: {
      request: { Referer: 'https://example.test/', Host: 'other.test', 'bad header': 'value', 'X-Unsafe': 'value\r\n' },
      response: { 'Content-Type': 'application/vnd.apple.mpegurl' },
    } },
  }), { kind: 'native', source: { uri: url, headers: { Referer: 'https://example.test/' } } });
  assert.deepEqual(getStreamPlayback({ url }), { kind: 'native', source: { uri: url } });
});

test('external links are handed to the system and unsupported streams stay disabled', () => {
  const externalUrl = 'https://example.test/watch';
  assert.deepEqual(getStreamPlayback({ url: 'http://example.test/video.mp4', externalUrl }),
    { kind: 'external', uri: externalUrl });
  assert.equal(getStreamPlayback({}), null);
  assert.equal(getStreamPlayback({ url: 'http://example.test/video.mp4' }), null);
  assert.equal(getStreamPlayback({ url: 'https://user:password@example.test/video.mp4' }), null);
  assert.equal(getStreamPlayback({ url: 'file:///video.mp4', externalUrl: 'javascript:alert(1)' }), null);
});
