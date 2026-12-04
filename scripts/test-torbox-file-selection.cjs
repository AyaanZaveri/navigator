const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

const { selectTorrentFile } = load('lib/torbox-file-selection.ts');
const file = (id, name, size = 1, extra = {}) => ({ id, name, size, ...extra });

// The add-on's file name wins, even over a larger file.
const movie = [file(1, 'Movie/Movie.2014.2160p.mkv', 40), file(2, 'Movie/Sample.mkv', 1), file(3, 'Movie/Extras.mkv', 50)];
assert.equal(selectTorrentFile(movie, { filename: 'Movie.2014.2160p.mkv' }).id, 1);
assert.equal(selectTorrentFile(movie, { filename: 'movie.2014.2160P.MKV' }).id, 1, 'case is ignored after an exact match fails');
assert.equal(selectTorrentFile([file(1, 'Tom and Jerry.mkv')], { filename: 'Tom & Jerry.mkv' }).id, 1, '& matches and');

// A movie whose name does not match falls back to the file index, then the largest video.
assert.equal(selectTorrentFile(movie, { filename: 'Other.mkv' }).id, 3);
assert.equal(selectTorrentFile(movie, { fileIdx: 0 }).id, 1);
assert.equal(selectTorrentFile(movie, {}).id, 3);

// Episodes must match their own file.
const season = [file(10, 'Show/Show.S01E01.mkv', 5), file(11, 'Show/Show.S01E02.mkv', 6), file(12, 'Show/Show.1x10.mkv', 7)];
assert.equal(selectTorrentFile(season, { season: 1, episode: 2 }).id, 11);
assert.equal(selectTorrentFile(season, { season: 1, episode: 10 }).id, 12);
assert.equal(selectTorrentFile(season, { season: 1, episode: 1 }).id, 10, 'E01 does not match E10');
assert.equal(selectTorrentFile(season, { season: 2, episode: 1 }), null, 'a missing episode is not replaced by another');

// Only video files are playable.
assert.equal(selectTorrentFile([file(1, 'readme.txt', 99), file(2, 'clip', 1, { mimetype: 'video/mp4' })], {}).id, 2);
assert.equal(selectTorrentFile([file(1, 'readme.txt')], {}), null);

console.log('PASS: TorBox file selection prefers names, matches episodes and falls back to the largest movie file.');
