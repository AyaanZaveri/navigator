const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');
const { streamUnplayableNote } = load('lib/media/stream-playability-note.ts');

assert.equal(streamUnplayableNote({ url: 'https://example.invalid/a.mkv', infoHash: 'abc' }), undefined);
assert.equal(streamUnplayableNote({ externalUrl: 'https://example.invalid/watch' }), undefined);
assert.equal(streamUnplayableNote({ infoHash: 'abc', fileIdx: 1 }), 'Needs a debrid service');
assert.equal(streamUnplayableNote({ ytId: 'abc' }), 'Can’t be played in Navigator');
console.log('PASS: streams without a link explain why they cannot play');
