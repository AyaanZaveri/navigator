const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

const native = load('mobile/lib/episode-glass.ts', {
    './artwork-idle-queue': { runArtworkIdle() {} },
    './artwork-png': { encodeArtworkPng() {} },
});
const web = load('lib/episode-glass.ts');
const cases = [
    { width: 320, height: 180, color: (x, y) => [x % 256, y % 256, 45] },
    { width: 160, height: 200, color: (x, y) => [x < 80 ? 255 : 200, 244, 248 - y % 10] },
    { width: 300, height: 169, color: (x, y) => [x < 150 ? 10 : 80, 24, 38 + y % 18] },
];

for (const fixture of cases) {
    const { width, height, color } = fixture;
    const data = new Uint8Array(width * height * 3);
    for (let y = 0; y < height; y++) for (let x = 0; x < width; x++) {
        data.set(color(x, y), (y * width + x) * 3);
    }
    // Test both iPad and compact card geometry, plus a larger copy area.
    for (const [cardWidth, cardHeight] of [[216, 232], [272, 258], [245, 315]]) {
        const end = web.episodeGlassGeometry(Math.round(cardWidth * 9 / 16), cardHeight);
        assert.equal(end, native.episodeGlassGeometry(Math.round(cardWidth * 9 / 16), cardHeight));
        const a = web.renderEpisodeGlass({ width, height, data }, end);
        const b = native.renderEpisodeGlass({ width, height, data }, end);
        assert.equal(a.width, b.width);
        assert.equal(a.height, b.height);
        assert.deepEqual(Buffer.from(a.data), Buffer.from(b.data),
            'The web composite must match the Expo portable renderer byte for byte');
        // The dark lower surface derives from the real still; neither a flat
        // black fade nor an arbitrary replacement color may supply its pixels.
        const bottom = ((a.height - 1) * a.width + Math.floor(a.width / 2)) * 4;
        assert.ok(a.data[bottom] > 0 && a.data[bottom + 1] > 0 && a.data[bottom + 2] > 0);
        assert.equal(a.data[bottom + 3], 255);
    }
}
const source = { width: 4, height: 4, data: Uint8Array.from({ length: 48 }, (_, i) => i) };
const extended = web.extendEpisodePixels(source, 4, 8, 4);
const last = extended.slice(36, 48);
for (let y = 4; y < 8; y++) assert.deepEqual(extended.slice(y * 12, (y + 1) * 12), last);
assert.equal(web.episodeGlassPosition(0.44, 0.57), native.episodeGlassPosition(0.44, 0.57));
console.log('PASS: Expo and web episode glass match exactly across nine artwork/geometry fixtures; the extended pixels come from the actual last row.');

let handle, reply, transfer;
load('lib/episode-glass.worker.ts', { './episode-glass': web }, {
    self: {
        addEventListener(type, callback) { assert.equal(type, 'message'); handle = callback; },
        postMessage(result, options) { reply = result; transfer = options.transfer; },
    },
});
handle({ data: { source, imageEnd: 0.56 } });
const expected = web.renderEpisodeGlass(source, 0.56);
assert.equal(reply.width, expected.width);
assert.equal(reply.height, expected.height);
assert.deepEqual(Buffer.from(reply.data), Buffer.from(expected.data));
assert.equal(transfer[0], reply.data.buffer, 'The worker transfers the completed pixel buffer');
console.log('PASS: web worker returns the exact renderer output as a transferable pixel buffer.');
