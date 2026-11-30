import { lightArtworkAlpha } from './progressive-artwork';

const BASE83 = '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#$%*+,-.:;=?@[]^_{|}~';
const decode83 = (value: string) => {
  let result = 0;
  for (const character of value) {
    const digit = BASE83.indexOf(character);
    if (digit < 0) return NaN;
    result = result * 83 + digit;
  }
  return result;
};

function linear(value: number) {
  'worklet';
  return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
}

function srgb(value: number) {
  return value <= 0.0031308 ? value * 12.92 : 1.055 * Math.pow(value, 1 / 2.4) - 0.055;
}

export type ArtworkBrightness = number[][];

/** Decode the three vertical coefficients of a native 1x3 BlurHash. The
 * low-resolution row colors are enough to choose contrasting system icons. */
export function artworkBrightness(hash: string | null): ArtworkBrightness | null {
  if (!hash || hash.length !== 10 || decode83(hash[0]) !== 18) return null;
  const [max, dc, ac1, ac2] = [decode83(hash[1]), decode83(hash.slice(2, 6)), decode83(hash.slice(6, 8)), decode83(hash.slice(8, 10))];
  if (![max, dc, ac1, ac2].every(Number.isFinite)) return null;
  const mean = [(dc >> 16) & 255, (dc >> 8) & 255, dc & 255].map(value => linear(value / 255));
  const ac = [ac1, ac2].map(value => [Math.floor(value / 361), Math.floor(value / 19) % 19, value % 19].map(channel => {
    const signed = (channel - 9) / 9;
    return Math.sign(signed) * signed * signed * (max + 1) / 166;
  }));
  return Array.from({ length: 16 }, (_, index) => mean.map((value, channel) => {
    const y = (index + 0.5) / 16;
    return srgb(Math.max(0, Math.min(1, value + ac[0][channel] * Math.cos(Math.PI * y) + ac[1][channel] * Math.cos(2 * Math.PI * y))));
  }));
}

export function artworkStatusBarStyle(brightness: ArtworkBrightness | null, scrollY: number, topInset: number, artworkHeight: number, carousel: boolean): 'dark' | 'light' {
  'worklet';
  if (!artworkHeight) return 'dark';
  const position = Math.max(0, Math.min(1, (scrollY + topInset / 2) / artworkHeight));
  const alpha = lightArtworkAlpha(position, carousel);
  // Until the native sample is ready, use the normal light-theme icon color.
  if (!brightness?.length) return 'dark';
  const color = brightness[Math.min(brightness.length - 1, Math.floor(position * brightness.length))];
  const luminance = 0.2126 * linear(color[0] * (1 - alpha) + alpha) + 0.7152 * linear(color[1] * (1 - alpha) + alpha) + 0.0722 * linear(color[2] * (1 - alpha) + alpha);
  return luminance >= 0.179 ? 'dark' : 'light';
}
