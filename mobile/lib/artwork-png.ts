const CRC = Uint32Array.from({ length: 256 }, (_, byte) => {
  let crc = byte;
  for (let bit = 0; bit < 8; bit++) crc = (crc >>> 1) ^ ((crc & 1) ? 0xedb88320 : 0);
  return crc >>> 0;
});

function writeU32(target: Uint8Array, offset: number, value: number) {
  new DataView(target.buffer, target.byteOffset, target.byteLength).setUint32(offset, value >>> 0);
}

function chunk(name: string, data: Uint8Array) {
  const bytes = new Uint8Array(data.length + 12);
  writeU32(bytes, 0, data.length);
  for (let i = 0; i < 4; i++) bytes[4 + i] = name.charCodeAt(i);
  bytes.set(data, 8);
  let crc = 0xffffffff;
  for (let i = 4; i < bytes.length - 4; i++) crc = (crc >>> 8) ^ CRC[(crc ^ bytes[i]) & 255];
  writeU32(bytes, bytes.length - 4, crc ^ 0xffffffff);
  return bytes;
}

/** Encode the opaque glass pixels without Node's Buffer, filesystem or zlib.
 * PNG's Sub filter keeps the mostly blurred raster compact and lossless. */
export function encodeArtworkPng({ width, height, data }: { width: number; height: number; data: Uint8Array }) {
  const stride = 1 + width * 3;
  const raw = new Uint8Array(stride * height);
  for (let y = 0; y < height; y++) {
    const row = y * stride;
    raw[row] = 1;
    for (let x = 0; x < width; x++) for (let c = 0; c < 3; c++) {
      const offset = (y * width + x) * 4 + c;
      raw[row + 1 + x * 3 + c] = data[offset] - (x ? data[offset - 4] : 0);
    }
  }
  const header = new Uint8Array(13);
  writeU32(header, 0, width);
  writeU32(header, 4, height);
  header[8] = 8;
  header[9] = 2;
  const { zlibSync } = require('fflate/browser') as typeof import('fflate/browser');
  const parts = [new Uint8Array([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', header),
    chunk('IDAT', zlibSync(raw, { level: 3 })), chunk('IEND', new Uint8Array(0))];
  const png = new Uint8Array(parts.reduce((total, part) => total + part.length, 0));
  let offset = 0;
  for (const part of parts) { png.set(part, offset); offset += part.length; }
  return png;
}
