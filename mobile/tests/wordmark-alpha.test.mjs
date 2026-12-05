import assert from 'node:assert/strict';
import test from 'node:test';
import { zlibSync } from 'fflate';
import { estimateWordmarkBounds } from '../lib/detail-presentation.ts';
import { decodePngAlpha, measureAlphaBounds, wordmarkMeasurementUrl } from '../lib/wordmark-alpha.ts';

const CRC = Uint32Array.from({ length: 256 }, (_, byte) => {
  let crc = byte;
  for (let bit = 0; bit < 8; bit++) crc = (crc >>> 1) ^ ((crc & 1) ? 0xedb88320 : 0);
  return crc >>> 0;
});
function chunk(name, data) {
  const bytes = new Uint8Array(data.length + 12);
  const view = new DataView(bytes.buffer);
  view.setUint32(0, data.length);
  for (let i = 0; i < 4; i++) bytes[4 + i] = name.charCodeAt(i);
  bytes.set(data, 8);
  let crc = 0xffffffff;
  for (let i = 4; i < bytes.length - 4; i++) crc = (crc >>> 8) ^ CRC[(crc ^ bytes[i]) & 255];
  view.setUint32(bytes.length - 4, crc ^ 0xffffffff);
  return bytes;
}
/** Encode `pixel(x, y)` channel values, cycling through all five filters. */
function png(width, height, channels, colorType, pixel, { trns, depth = 8, interlace = 0 } = {}) {
  const stride = width * channels;
  const rows = Array.from({ length: height }, (_, y) => Uint8Array.from({ length: stride }, (_, i) => pixel(Math.floor(i / channels), y)[i % channels]));
  const raw = new Uint8Array((stride + 1) * height);
  rows.forEach((row, y) => {
    const filter = y % 5;
    const up = y ? rows[y - 1] : new Uint8Array(stride);
    raw[y * (stride + 1)] = filter;
    for (let i = 0; i < stride; i++) {
      const a = i >= channels ? row[i - channels] : 0, b = up[i], c = i >= channels ? up[i - channels] : 0;
      const p = a + b - c, pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - c);
      const predictor = [0, a, b, (a + b) >> 1, pa <= pb && pa <= pc ? a : pb <= pc ? b : c][filter];
      raw[y * (stride + 1) + 1 + i] = (row[i] - predictor) & 255;
    }
  });
  const header = new Uint8Array(13);
  new DataView(header.buffer).setUint32(0, width);
  new DataView(header.buffer).setUint32(4, height);
  header[8] = depth; header[9] = colorType; header[12] = interlace;
  const parts = [new Uint8Array([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', header),
    ...(trns ? [chunk('tRNS', trns)] : []), chunk('IDAT', zlibSync(raw)), chunk('IEND', new Uint8Array(0))];
  return Uint8Array.from(parts.flatMap(part => [...part]));
}

// A 300x65 mark shaped like the Dune: Part Three logo: a large title in rows
// 15-45 and a thin, partly transparent subtitle line in rows 56-63.
const alphaAt = (x, y) => (y >= 15 && y <= 45 && x >= 2 && x < 289) ? 230
  : (y >= 56 && y <= 63 && x >= 70 && x < 200 && x % 3 === 0) ? 140
  : (x + y) % 17 === 0 ? 12 : 0;

test('RGBA alpha bounds keep a thin subtitle that ThumbHash reads as margin', () => {
  const decoded = decodePngAlpha(png(300, 65, 4, 6, (x, y) => [200, 160, 90, alphaAt(x, y)]));
  assert.ok(decoded);
  assert.equal(decoded.width, 300);
  assert.equal(decoded.alpha[30 * 300 + 100], 230);
  const bounds = measureAlphaBounds(decoded);
  assert.equal(bounds.top, 15 / 65);
  assert.ok(Math.abs(1 - bounds.top - bounds.height - 1 / 65) < 1e-9);
  assert.equal(bounds.left, 2 / 300);
  // The real Dune: Part Three ThumbHash. Its estimate drops the subtitle and
  // reports the maximum 28% lower margin, which moved the mark onto the badges.
  const estimate = estimateWordmarkBounds('8zmCAYARX6aDdxWgega6aIZZd4igZqg=');
  assert.ok(1 - estimate.top - estimate.height > 0.25);
});

test('gray-alpha and palette transparency decode to the same alpha', () => {
  const gray = decodePngAlpha(png(40, 20, 2, 4, (x, y) => [255, y >= 5 && y < 12 && x >= 10 ? 255 : 0]));
  assert.deepEqual(measureAlphaBounds(gray), { left: 10 / 40, top: 5 / 20, width: 30 / 40, height: 7 / 20 });
  const palette = decodePngAlpha(png(40, 20, 1, 3, (x, y) => [y >= 5 && y < 12 && x >= 10 ? 1 : 0], { trns: new Uint8Array([0, 255]) }));
  assert.deepEqual(measureAlphaBounds(palette), measureAlphaBounds(gray));
});

test('unsupported or empty images keep the ThumbHash estimate', () => {
  const opaque = (x, y) => [x, y, 0];
  assert.equal(decodePngAlpha(png(10, 10, 3, 2, opaque)), undefined);
  assert.equal(decodePngAlpha(png(10, 10, 1, 3, () => [0])), undefined);
  assert.equal(decodePngAlpha(png(10, 10, 4, 6, () => [0, 0, 0, 255], { interlace: 1 })), undefined);
  assert.equal(decodePngAlpha(png(10, 10, 4, 6, () => [0, 0, 0, 255], { depth: 16 })), undefined);
  assert.equal(decodePngAlpha(png(500, 500, 4, 6, () => [0, 0, 0, 255])), undefined);
  assert.equal(decodePngAlpha(new Uint8Array([1, 2, 3])), undefined);
  assert.equal(measureAlphaBounds(decodePngAlpha(png(10, 10, 4, 6, () => [0, 0, 0, 10]))), undefined);
});

test('only TMDB PNG logos are measured, from the small 300-pixel copy', () => {
  assert.equal(wordmarkMeasurementUrl('https://image.tmdb.org/t/p/original/oMAcqZReIpMm5SIH02bNuIdyIU0.png'), 'https://image.tmdb.org/t/p/w300/oMAcqZReIpMm5SIH02bNuIdyIU0.png');
  assert.equal(wordmarkMeasurementUrl('https://image.tmdb.org/t/p/w500/a.png'), 'https://image.tmdb.org/t/p/w300/a.png');
  for (const uri of [undefined, 'https://image.tmdb.org/t/p/original/a.svg', 'https://images.metahub.space/logo/medium/tt1/img', 'https://example.com/t/p/original/a.png']) {
    assert.equal(wordmarkMeasurementUrl(uri), undefined);
  }
});
