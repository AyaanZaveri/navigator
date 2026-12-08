const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');
const context = { exports: {}, require: () => ({}) };
vm.runInNewContext(ts.transpileModule(fs.readFileSync('lib/media/stream-release-info.ts', 'utf8'), {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText, context);
const parse = context.exports.parseStreamReleaseInfo;

let info = parse({ behaviorHints: { filename: 'Film.[Bluray-2160p][EAC3 Atmos 5.1][DV HDR10][x265].mkv' },
  url: 'https://host/other.mp4', title: 'Movie title' });
assert.equal(info.resolution, '2160p');
assert.deepEqual(Array.from(info.videoCodecs), ['x265']);
assert.deepEqual(Array.from(info.audioCodecs), ['EAC3']);
assert.equal(info.dynamicRange, 'dolby-vision-hdr10');
assert.equal(info.source, 'bluray');
assert.equal(info.container, 'mkv');
assert.equal(parse({ title: 'Silent TrueHD Dolby Vision' }).videoCodecs.length, 0, 'plain title is not release metadata');
assert.equal(parse({ title: 'Silent TrueHD Dolby Vision' }).dynamicRange, undefined);
assert.equal(parse({ title: 'Dolby Vision' }).dynamicRange, undefined);
assert.deepEqual(Array.from(parse({ title: 'TrueHD' }).audioCodecs), [], 'a codec-like movie title alone is not evidence');
assert.deepEqual(Array.from(parse({ title: '[Atmos]' }).audioCodecs), [], 'Atmos alone does not declare its carrier codec');
assert.deepEqual(Array.from(parse({ title: 'H264 | AAC' }).audioCodecs), ['AAC']);
assert.deepEqual(Array.from(parse({ url: 'https://host/file.mp4', title: '1080p H264 AAC' }).audioCodecs), ['AAC'], 'an opaque URL must not block descriptive release metadata');
assert.equal(parse({ name: 'Provider\n1080p', title: 'Movie' }).resolution, '1080p');
assert.equal(parse({ url: 'https://host/Movie%2E1080p%2Ex264%2EAAC%2Emp4?token=secret' }).container, 'mp4');
assert.deepEqual(Array.from(parse({ title: 'AAC 1080p H264' }).audioCodecs), [], 'movie-name prefix is not metadata');
assert.deepEqual(Array.from(parse({ title: 'Movie_1080p_x264_AAC.mkv' }).audioCodecs), ['AAC']);
info = parse({ title: 'Film.1080p.H264.AAC+DTS.mkv' });
assert.deepEqual(Array.from(info.audioCodecs), ['AAC', 'DTS']);
info = parse({ title: 'Film 2160p DV HEVC TrueHD' });
assert.equal(info.dynamicRange, 'dolby-vision');
assert.deepEqual(Array.from(info.audioCodecs), ['TrueHD']);
info = parse({ title: 'Film WEB-DL 10bit H.264 DDP5.1 no audio' });
assert.equal(info.bitDepth, 10);
assert.equal(info.noAudio, true);
assert.deepEqual(Array.from(info.videoCodecs), ['H.264']);
assert.deepEqual(Array.from(info.audioCodecs), ['DDP']);
info = parse({ behaviorHints: { filename: 'release.720p.x265.AAC.mkv' }, title: 'Film.2160p.H264.DTS' });
assert.equal(info.resolution, '720p', 'filename source wins over conflicting title metadata');
assert.deepEqual(Array.from(info.videoCodecs), ['x265']);
info = parse({ behaviorHints: { filename: 'release.720p.x265.AAC.mkv' }, title: 'Film 2160p H264 DTS', description: 'WEB-DL 10bit DTS-HD MA' });
assert.equal(info.resolution, '720p');
assert.deepEqual(Array.from(info.audioCodecs), ['AAC'], 'authoritative filename wins for present fields');
assert.equal(info.source, 'webdl', 'description fills missing filename attributes');
assert.deepEqual(Array.from(parse({ title: 'Film.1080p.H-264.E-AC-3.DTS-HD_HRA.DTS-X' }).audioCodecs), ['DTS-HD', 'DTS:X', 'EAC3']);
assert.deepEqual(Array.from(parse({ title: 'Film.1080p.H-264.AC-3.DD' }).audioCodecs), ['AC3']);
const tags = stream => context.exports.getStreamFilterTags(stream);
let filterTags = tags({ behaviorHints: { filename: 'Film.2160p.BluRay.REMUX.DV.HDR10+.TrueHD.Atmos.HEVC.mkv' } });
for (const tag of ['2160p', 'bluray', 'remux', 'dolby-vision', 'hdr10plus', 'hdr', 'truehd', 'atmos', 'hevc']) assert.ok(filterTags.has(tag), tag);
assert.ok(!filterTags.has('hdr10'), 'HDR10+ does not imply a separately declared HDR10 tag');
assert.ok(!filterTags.has('sdr'));
assert.ok(tags({ title: 'Film 1080p BDRip H264' }).has('bluray'));
assert.ok(tags({ title: 'Film UHD WEB_DL SDR AV1' }).has('2160p'));
assert.ok(tags({ title: 'Film UHD WEB_DL SDR AV1' }).has('sdr'));
assert.ok(!tags({ title: 'Film UHD WEB_DL SDR AV1' }).has('hdr'));
assert.ok(tags({ title: 'Film.1080p.WEBRip.DTS-HD.MA' }).has('dts-hd'));
assert.ok(tags({ title: 'Film.1080p.BluRay.DTS-X' }).has('dts-x'));
assert.ok(!tags({ title: 'Dolby Vision (2020) 1080p WEB-DL' }).has('dolby-vision'), 'Title prefix is not a format');
assert.ok(!tags({ title: 'Film 1080p WEB-DL' }).has('sdr'), 'Missing HDR metadata does not prove SDR');
filterTags = tags({ behaviorHints: { filename: 'Film.720p.WEBRip.SDR.mkv' }, title: 'Film 2160p BluRay HDR10' });
assert.ok(filterTags.has('720p') && filterTags.has('sdr') && filterTags.has('webrip'));
assert.ok(!filterTags.has('2160p') && !filterTags.has('hdr10') && !filterTags.has('bluray'));
console.log('PASS: structured release fields, codec sets, explicit audio flags, and filename precedence.');
assert.ok(tags({ behaviorHints: { filename: 'Film.2024.IMAX.2160p.WEB-DL.SDR.mkv' } }).has('imax'));
assert.ok(tags({ title: 'Film.2160p.IMAX_Enhanced.HDR10' }).has('imax'));
assert.ok(tags({ name: 'Provider\nIMAX', title: 'Film 1080p' }).has('imax'));
assert.ok(tags({ url: 'https://host/Film.IMAX.2160p.mkv' }).has('imax'));
assert.ok(!tags({ title: 'Film IMAX Adventures (2020) 1080p WEB-DL' }).has('imax'));
assert.ok(!tags({ title: 'Film.2160p.DV.HDR10' }).has('imax'));
assert.ok(!tags({ title: 'Film.2160p.IMAX' }).has('hdr'));
const filters = { exports: {} };
vm.runInNewContext(ts.transpileModule(fs.readFileSync('lib/media/stream-filter-options.ts', 'utf8'), {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText, filters);
const matches = filters.exports.matchesStreamFilters;
assert.ok(matches(tags({ title: 'Film.2160p.IMAX.SDR' }), ['imax', 'sdr']));
assert.ok(!matches(tags({ title: 'Film.2160p.IMAX.SDR' }), ['imax', 'hdr']));
assert.ok(!matches(tags({ title: 'Film.2160p.HDR10' }), ['imax', 'hdr']));
console.log('PASS: IMAX presentation detection and independent filtering.');

const { getAvailableStreamFilterGroups, retainAvailableStreamFilters } = filters.exports;
const indexedStreams = [
  { addonId: 'a', tags: tags({ title: 'Film.2160p.IMAX.HDR10.HEVC' }) },
  { addonId: 'a', tags: tags({ title: 'Film.1080p.SDR.H264' }) },
  { addonId: 'b', tags: tags({ title: 'Film.720p.WEB-DL.AV1' }) },
  { addonId: 'b', tags: tags({ title: 'No streams found' }) },
];
const options = groups => Array.from(groups.flatMap(group => group.options.map(option => option.value)));
const allGroups = getAvailableStreamFilterGroups(indexedStreams, null);
assert.deepEqual(options(allGroups), ['2160p', '1080p', '720p', 'webdl', 'hdr10', 'hdr', 'sdr', 'imax', 'hevc', 'h264', 'av1']);
const addonA = getAvailableStreamFilterGroups(indexedStreams, 'a');
assert.deepEqual(options(addonA), ['2160p', '1080p', 'hdr10', 'hdr', 'sdr', 'imax', 'hevc', 'h264']);
assert.ok(!addonA.some(group => group.label === 'Source'), 'Unavailable groups are omitted');
const addonB = getAvailableStreamFilterGroups(indexedStreams, 'b');
assert.deepEqual(options(addonB), ['720p', 'webdl', 'av1']);
assert.deepEqual(Array.from(retainAvailableStreamFilters(['imax', 'hdr', 'av1'], addonB)), ['av1']);
const retained = ['imax', 'hdr'];
assert.equal(retainAvailableStreamFilters(retained, addonA), retained, 'Unchanged selection retains its identity');
assert.deepEqual(options(getAvailableStreamFilterGroups([], null)), []);
assert.deepEqual(options(getAvailableStreamFilterGroups(indexedStreams, 'missing')), []);
assert.deepEqual(options(getAvailableStreamFilterGroups([{ addonId: 'a', tags: new Set() }], null)), []);
const imaxResults = indexedStreams.filter(row => matches(row.tags, ['imax']));
assert.equal(imaxResults.length, 1);
assert.ok(options(allGroups).includes('1080p'), 'Unfiltered facet options retain alternatives');
const initialGroups = getAvailableStreamFilterGroups(indexedStreams.slice(0, 1), null);
assert.ok(!options(initialGroups).includes('1080p'));
assert.ok(options(allGroups).includes('1080p'), 'Newly returned streams extend available options');
console.log('PASS: available stream filter groups, add-on scope, and selection retention.');
for (const [title, tag] of [['Film.2160p.WEB-DL.DDP5.1.H.265', 'ddp'], ['Film.2160p.WEB-DL.DD2.0.HEVC', 'dd'], ['Film.1080p.BluRay.DTS.5.1.x264', 'dts'], ['Film.720p.WEBRip.AAC2.0.x264', 'aac']]) {
  assert.ok(tags({ title }).has(tag), `${title} has ${tag}`);
  assert.ok(matches(tags({ title }), [tag]), `${tag} filter keeps ${title}`);
}
assert.ok(!tags({ title: 'Film.1080p.BluRay.DTS-HD.MA.5.1' }).has('dts'), 'DTS-HD has its own option');
assert.ok(!tags({ title: 'Film.1080p.BluRay.E-AC-3' }).has('dd'), 'E-AC-3 is DD+, not DD');
