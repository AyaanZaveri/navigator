const linear = (value: number) => value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
const BYTE_LINEAR = Array.from({ length: 256 }, (_, value) => linear(value / 255));
const srgb = (value: number) => value <= 0.0031308 ? value * 12.92 : 1.055 * value ** (1 / 2.4) - 0.055;

/** Encode linear RGB into unclamped-hue sRGB for the edge-clamped blur layer.
 * Frosted glass toning and contrast protection are applied uniformly over both
 * the blurred still and this extension by the shared glass gradient. */
export function episodeMaterialColor(rgb: readonly number[]) {
  return rgb.map(value => srgb(Math.max(0, Math.min(1, value))));
}

export type EpisodeArtworkSample = { brightness: number[][]; diffusionUri: string };

/** Build an un-toned, edge-clamped progressive blur field from the lower edge
 * of the 16:9 still. Horizontal Gaussian spread widens continuously downward
 * to match Apple TV's lower card glass blur without desaturating the artwork. */
export function diffuseEpisodeArtwork(grid: readonly (readonly (readonly number[])[])[], width = 32, height = 20) {
  const rows = grid.length, columns = grid[0]?.length ?? 0;
  if (!rows || !columns) return null;
  const pixels = new Uint8Array(width * height * 3);
  const gaussian = (distance: number, sigma: number) => Math.exp(-0.5 * (distance / sigma) ** 2);
  // Project the bottom edge of the still once in linear RGB so upper scene
  // features never bleed into the clamped lower extension.
  const sourceY = rows - 1;
  const verticalSigma = Math.max(0.65, rows * 0.04);
  const firstRow = Math.floor(rows * 0.72);
  const verticalWeights = Array.from({ length: rows - firstRow }, (_, index) => gaussian(firstRow + index - sourceY, verticalSigma));
  const verticalWeight = verticalWeights.reduce((sum, weight) => sum + weight, 0);
  const vertical = Array.from({ length: columns }, (_, column) => {
    const rgb = [0, 0, 0];
    for (let row = firstRow; row < rows; row++) {
      const w = verticalWeights[row - firstRow];
      for (let channel = 0; channel < 3; channel++) rgb[channel] += grid[row][column][channel] * w;
    }
    return rgb.map(value => value / verticalWeight);
  });
  for (let y = 0; y < height; y++) {
    const progress = y / Math.max(1, height - 1);
    const horizontalSigma = Math.max(0.9, columns * (0.04 + 0.125 * progress));
    for (let x = 0; x < width; x++) {
      const sourceX = (columns - 1) * x / Math.max(1, width - 1);
      const rgb = [0, 0, 0];
      let weight = 0;
      for (let column = 0; column < columns; column++) {
        const w = gaussian(column - sourceX, horizontalSigma);
        for (let channel = 0; channel < 3; channel++) rgb[channel] += vertical[column][channel] * w;
        weight += w;
      }
      const color = episodeMaterialColor(rgb.map(value => value / weight));
      for (let channel = 0; channel < 3; channel++) pixels[(y * width + x) * 3 + channel] = Math.round(255 * color[channel]);
    }
  }
  return { width, height, pixels };
}

export function createEpisodeArtworkSample(grid: readonly (readonly (readonly number[])[])[]): EpisodeArtworkSample | null {
  const columns = grid[0]?.length ?? 0;
  if (!columns) return null;
  const brightness = grid.map(row => [0, 1, 2].map(channel => srgb(row.reduce((sum, color) => sum + color[channel], 0) / columns)));
  const field = diffuseEpisodeArtwork(grid);
  return field ? { brightness, diffusionUri: episodeDiffusionDataUri(field) } : null;
}

/** Average actual JPEG pixels into linear-RGB cells. BlurHash stores a
 * quantized global approximation, which can invent purple in dark blue and
 * brown scenes. The small provider JPEG gives us the real local colors. */
export function sampleEpisodeJpeg(bytes: Uint8Array): EpisodeArtworkSample | null {
  if (bytes.length < 3 || bytes.length > 256 * 1024 || bytes[0] !== 0xff || bytes[1] !== 0xd8 || bytes[2] !== 0xff) return null;
  // Do not execute the JPEG decoder module when Home first imports the shared
  // status-bar or artwork helpers; episode sampling is its only consumer.
  const { decode } = require('jpeg-js') as typeof import('jpeg-js');
  const { width, height, data } = decode(bytes, { useTArray: true, formatAsRGBA: false, maxResolutionInMP: 0.25, maxMemoryUsageInMB: 24 });
  if (width < 2 || height < 2 || data.length !== width * height * 3) return null;
  const columns = Math.min(24, width), rows = Math.min(16, height);
  const grid = Array.from({ length: rows }, (_, y) => Array.from({ length: columns }, (_, x) => {
    const rgb = [0, 0, 0];
    const x0 = Math.floor(x * width / columns), x1 = Math.floor((x + 1) * width / columns);
    const y0 = Math.floor(y * height / rows), y1 = Math.floor((y + 1) * height / rows);
    const count = (x1 - x0) * (y1 - y0);
    for (let py = y0; py < y1; py++) for (let px = x0; px < x1; px++) {
      const offset = (py * width + px) * 3;
      for (let channel = 0; channel < 3; channel++) rgb[channel] += BYTE_LINEAR[data[offset + channel]];
    }
    return rgb.map(value => value / count);
  }));
  return createEpisodeArtworkSample(grid);
}

const u32 = (value: number) => [(value >>> 24) & 255, (value >>> 16) & 255, (value >>> 8) & 255, value & 255];

/** Encode the small RGB field as an ordinary PNG. A stored DEFLATE block is
 * cheaper than adding a runtime image/ZIP dependency for less than 3 KB. */
export function episodeDiffusionDataUri(field: NonNullable<ReturnType<typeof diffuseEpisodeArtwork>>) {
  const { width, height, pixels } = field;
  const raw: number[] = [];
  for (let row = 0; row < height; row++) raw.push(0, ...pixels.subarray(row * width * 3, (row + 1) * width * 3));
  let a = 1, b = 0;
  for (const byte of raw) { a = (a + byte) % 65521; b = (b + a) % 65521; }
  const len = raw.length, inverse = (~len) & 0xffff;
  const deflate = [0x78, 0x01, 0x01, len & 255, len >>> 8, inverse & 255, inverse >>> 8, ...raw, ...u32((b << 16) | a)];
  const chunk = (name: string, data: number[]) => {
    const bytes = [...Array.from(name, char => char.charCodeAt(0)), ...data];
    let crc = 0xffffffff;
    for (const byte of bytes) {
      crc ^= byte;
      for (let bit = 0; bit < 8; bit++) crc = (crc >>> 1) ^ (crc & 1 ? 0xedb88320 : 0);
    }
    return [...u32(data.length), ...bytes, ...u32(crc ^ 0xffffffff)];
  };
  const png = [137, 80, 78, 71, 13, 10, 26, 10,
    ...chunk('IHDR', [...u32(width), ...u32(height), 8, 2, 0, 0, 0]), ...chunk('IDAT', deflate), ...chunk('IEND', [])];
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  let base64 = '';
  for (let i = 0; i < png.length; i += 3) {
    const value = (png[i] << 16) | ((png[i + 1] ?? 0) << 8) | (png[i + 2] ?? 0);
    base64 += alphabet[(value >>> 18) & 63] + alphabet[(value >>> 12) & 63] +
      (i + 1 < png.length ? alphabet[(value >>> 6) & 63] : '=') + (i + 2 < png.length ? alphabet[value & 63] : '=');
  }
  return `data:image/png;base64,${base64}`;
}
