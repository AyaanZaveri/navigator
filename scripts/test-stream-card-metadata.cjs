const assert = require('node:assert/strict');
const fs = require('node:fs');
const postcss = require('postcss');
const { load } = require('./test-support/react-hooks.cjs');

const { getStreamCardMetadata } = load('lib/media/stream-card-metadata.ts');
const plain = value => JSON.parse(JSON.stringify(value));

const remux = plain(getStreamCardMetadata({
    name: 'Torrentio\n4k DV | HDR',
    title: 'Movie.2024.2160p.BluRay.REMUX.DV.HDR10.HEVC.TrueHD.Atmos.7.1.mkv\n👤 12 💾 58.2 GB',
    behaviorHints: { videoSize: 62_500_000_000 },
}));
assert.equal(remux.resolution, '2160p');
assert.equal(remux.source, 'Remux', 'Remux wins over the Blu-ray source tag');
assert.equal(remux.fileSize, '58.21 GB');
assert.equal(remux.filename, 'Movie.2024.2160p.BluRay.REMUX.DV.HDR10.HEVC.TrueHD.Atmos.7.1.mkv');
assert.deepEqual(remux.badges, ['Dolby Vision', 'HDR10', 'HEVC', 'Dolby Atmos', 'TrueHD', '7.1'],
    'Specific dynamic ranges replace the generic HDR badge');

const web = plain(getStreamCardMetadata({ name: '[TB+] Provider 1080p', title: 'Show.S01E02.1080p.WEB-DL.DDP5.1.H.264.mkv' }));
assert.equal(web.source, 'WEB-DL');
assert.deepEqual(web.badges, ['H.264', 'DD+', '5.1']);
assert.ok(!web.details.includes('Show.S01E02.1080p.WEB-DL.DDP5.1.H.264.mkv'), 'The filename moves to its own line');

const imax = plain(getStreamCardMetadata({ title: 'Film.2023.IMAX.2160p.WEB-DL.DV.HDR10+.HEVC.DTS-HD.MA.5.1.mkv' }));
assert.deepEqual(imax.badges, ['IMAX', 'Dolby Vision', 'HDR10+', 'HEVC', 'DTS-HD', '5.1']);

const prose = plain(getStreamCardMetadata({ name: 'Custom source', title: 'Some description without tags' }));
assert.equal(prose.resolution, undefined);
assert.equal(prose.label, 'Custom source');
assert.deepEqual(prose.badges, []);

const css = postcss.parse(fs.readFileSync('components/media-actions.module.css', 'utf8'));
const declarations = selector => Object.fromEntries(css.nodes.find(rule => rule.selector === selector).nodes.map(node => [node.prop, node.value]));
const badge = declarations('.streamBadge');
assert.equal(badge['min-height'], '1.625rem', 'Give logos a roomy 26px pill');
assert.equal(badge['padding-inline'], '0.625rem', 'Keep logos clear of the curved pill edges');
assert.equal(badge['padding-block'], '0.25rem', 'Balance the vertical inset around large marks');
for (const format of ['dolby-vision', 'dolby-atmos']) {
    const logo = declarations(`.streamBadgeLogo[data-format-logo="${format}"]`);
    assert.ok(parseFloat(logo.height) >= 0.9, 'Preserve legibility of the stacked logo rather than shrinking it');
    assert.ok((parseFloat(badge['min-height']) - parseFloat(logo.height)) / 2 >= 0.3, 'Allow visible breathing room above and below the mark');
}

console.log('PASS: stream card heading, file size, filename and readable format badges match the Expo card.');
