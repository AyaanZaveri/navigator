import type { VideoSourceObject } from 'expo-video';
import { validMediaId, type MediaType } from './home-catalog';

export type StreamTarget = { id: string; type: 'movie' } | { id: string; type: 'series'; season: number; episode: number };
export type EpisodeCoordinates = { season: number; number: number };

export function detailStreamTarget(type: MediaType, id: string, routeEpisode?: EpisodeCoordinates, selectedEpisode?: EpisodeCoordinates): StreamTarget | null {
  if (!validMediaId(id)) return null;
  if (type === 'movie') return { id, type };
  const episode = routeEpisode ?? selectedEpisode;
  if (!episode || !validEpisode(episode.season, episode.number)) return null;
  return { id, type, season: episode.season, episode: episode.number };
}

export function validEpisode(season: number, episode: number) {
  return Number.isSafeInteger(season) && season >= 0 && season <= 10000 &&
    Number.isSafeInteger(episode) && episode >= 1 && episode <= 10000;
}

/** The show route accepts episode coordinates as optional navigation context. */
export function parseEpisodeCoordinates(season: unknown, episode: unknown): EpisodeCoordinates | undefined {
  if (typeof season !== 'string' || typeof episode !== 'string' || !/^\d+$/.test(season) || !/^\d+$/.test(episode)) return undefined;
  const s = Number(season), e = Number(episode);
  return validEpisode(s, e) ? { season: s, number: e } : undefined;
}

/** A saved playback position and the movie or episode it belongs to. */
export type SavedResume = { target: StreamTarget; position: number };

/** The saved position applies only to its own movie or episode. Choosing
 * another episode never inherits a show's progress. */
export function resumePositionFor(target: StreamTarget | null | undefined, saved: SavedResume | null | undefined): number | undefined {
  if (!target || !saved || !Number.isFinite(saved.position) || saved.position <= 0) return undefined;
  const from = saved.target;
  if (from.id !== target.id || from.type !== target.type) return undefined;
  if (target.type === 'series' && from.type === 'series' && (from.season !== target.season || from.episode !== target.episode)) return undefined;
  return saved.position;
}

export type StreamChoice = {
  addonId: string;
  addonName: string;
  addonLogo?: string;
  addonIndex: number;
  url?: string;
  externalUrl?: string;
  ytId?: string;
  infoHash?: string;
  fileIdx?: number;
  name?: string;
  title?: string;
  description?: string;
  behaviorHints?: {
    filename?: string; videoSize?: number; videoHash?: string; notWebReady?: boolean;
    proxyHeaders?: { request?: Record<string, string>; response?: Record<string, string> };
  };
  subtitles?: Array<{ id: string; url: string; lang: string; label?: string }>;
  /** Set for a file on the user's Jellyfin server, so playback can report progress to it. */
  jellyfin?: { itemId: string; mediaSourceId: string };
};

export type StreamSnapshot = {
  streams: StreamChoice[];
  addons: Array<{ id: string; name: string; logo?: string }>;
  pending: number;
  total: number;
  complete: boolean;
  signedIn: boolean | null;
  error?: string;
};

export const streamFilterGroups = [
  { label: 'Resolution', options: ['2160p', '1440p', '1080p', '720p'] },
  { label: 'Source', options: ['bluray', 'remux', 'webdl', 'webrip', 'hdtv', 'dvd'] },
  { label: 'Dynamic range', options: ['dolby-vision', 'hdr10plus', 'hdr10', 'hdr', 'sdr'] },
  { label: 'Audio', options: ['atmos', 'truehd', 'dts-x', 'dts-hd', 'ddp', 'dd', 'dts', 'aac'] },
  { label: 'Video codec', options: ['hevc', 'h264', 'av1'] },
  { label: 'Presentation', options: ['imax'] },
] as const;

export const streamFilterLabels: Record<string, string> = {
  bluray: 'Blu-ray', remux: 'Remux', webdl: 'WEB-DL', webrip: 'WEBRip', hdtv: 'HDTV', dvd: 'DVD',
  'dolby-vision': 'Dolby Vision', hdr10plus: 'HDR10+', hdr10: 'HDR10', hdr: 'HDR', sdr: 'SDR',
  atmos: 'Dolby Atmos', truehd: 'TrueHD', 'dts-x': 'DTS:X', 'dts-hd': 'DTS-HD',
  ddp: 'DD+', dd: 'DD', dts: 'DTS', aac: 'AAC',
  hevc: 'HEVC / H.265', h264: 'H.264', av1: 'AV1', imax: 'IMAX',
};

/** OR within each selected facet and AND between facets. */
export function matchesStreamFilters(tags: ReadonlySet<string>, selected: readonly string[]) {
  return streamFilterGroups.every(group => {
    const active = group.options.filter(option => selected.includes(option));
    return active.length === 0 || active.some(option => tags.has(option));
  });
}

// Portable presentation rules from the web selector. Add-on metadata is
// descriptive, not verification of the underlying video.
const RESOLUTION = /(?<![a-z0-9])(4320p|2160p|1440p|1080p|720p|576p|480p|360p|8k|4k|uhd)(?![a-z0-9])/i;
const SOURCE = /(?<![a-z0-9])(web[ ._-]*dl|web[ ._-]*rip|blu[ ._-]*ray|bd[ ._-]*rip|br[ ._-]*rip|dvd[ ._-]*rip|hdtv|remux|hdcam|cam|telesync|telecine)(?![a-z0-9])/i;
const STAR_RUN = /[★☆⭐](?:[\uFE0F \t]*[★☆⭐])*\uFE0F?/u;
const FILENAME = /\.(mkv|mp4|webm|avi|mov|m4v|m2ts|ts)\b/i;
const MEDIA_FILENAME = /\.(?:mkv|mp4|m4v|avi|mov|webm|ts|m2ts|wmv|flv|m3u8)$/i;
const RELEASE_START = /\b(?:\d{3,4}p|4k|8k|uhd|blu[ .-]?ray|bd[ .-]?rip|br[ .-]?rip|web[ .-]?(?:dl|rip)|hdtv|remux|dvd[ .-]?rip)\b/i;
const IMAX_FORMAT = /\bimax(?:[ ._-]+enhanced)?\b/i;
const VIDEO_CODEC = /\b(?:[hx][ .-]?26[45]|avc|hevc|av1|vp9|mpeg[ .-]?2|xvid|divx|vc[ .-]?1)\b/i;
const AUDIO_CODEC = /\b(?:aac|opus|vorbis|mp3|flac|pcm|dts(?:[ .:-]?(?:hd|ma|hra|x))?|true[ .-]?hd|e?[ .-]?ac[ .-]?3|ddp?|atmos)\b/i;
const CODEC_TAGS = /\b(?:[hx][ .-]?26[45]|avc|hevc|av1|vp9|mpeg[ .-]?2|xvid|divx|vc[ .-]?1|aac|opus|vorbis|mp3|flac|pcm|dts(?:[ .:-]?(?:hd|ma|hra|x))?|true[ .-]?hd|e?[ .-]?ac[ .-]?3|ddp?|atmos|dv|dovi|hdr10\+?|hdr|dolby[ .-]?vision|[0-9][ .][01]|(?:8|10|12)[ .-]?bit)\b/gi;
const SOURCE_LABELS: Record<string, string> = {
  webdl: 'WebDL', webrip: 'WebRip', bluray: 'BluRay', bdrip: 'BDRip', brrip: 'BRRip',
  dvdrip: 'DVDRip', hdtv: 'HDTV', remux: 'Remux', hdcam: 'HDCAM', cam: 'CAM', telesync: 'Telesync', telecine: 'Telecine',
};
function cleanText(value = '') {
  return value.replace(/[\u200B-\u200D\u2060\uFEFF]/g, '').split(/\r\n|\r|\n/)
    .map(line => line.replace(/[^\S\r\n]+/g, ' ').trim()).filter(Boolean).join('\n');
}
function normalizeResolution(raw?: string) {
  const value = raw?.toLowerCase();
  return value === '8k' ? '4320p' : value === '4k' || value === 'uhd' ? '2160p' : value;
}
export function getStreamPresentation(stream: Pick<StreamChoice, 'name' | 'title' | 'description' | 'behaviorHints'>) {
  const filename = cleanText(stream.behaviorHints?.filename);
  const display = [cleanText(stream.name), cleanText(stream.title || stream.description)].filter(Boolean).join('\n');
  const searchable = [display, filename].filter(Boolean).join('\n');
  const resolution = normalizeResolution(searchable.match(RESOLUTION)?.[1]);
  const rawSource = searchable.match(SOURCE)?.[1];
  const source = rawSource ? SOURCE_LABELS[rawSource.toLowerCase().replace(/[ ._-]/g, '')] : undefined;
  const rating = display.split('\n').filter(line => !FILENAME.test(line)).join('\n').match(STAR_RUN)?.[0];
  const stars = rating ? Array.from(rating.matchAll(/[★☆⭐]/gu), match => match[0] !== '☆') : [];
  const lightning = display.includes('⚡');
  const details = Array.from(new Set(display.split('\n').flatMap(line => {
    if (line === filename) return [];
    if (FILENAME.test(line)) return [line];
    if (!RESOLUTION.test(line) && !SOURCE.test(line) && !STAR_RUN.test(line) && !line.includes('⚡')) return line ? [line] : [];
    const remainder = line.replace(RESOLUTION, '').replace(SOURCE, '').replace(/⚡\uFE0F?/gu, '')
      .replace(STAR_RUN, '').replace(/[〈〉〈〉‹›⟨⟩()[\]<>]/g, '').replace(/\s+/g, ' ').trim();
    return remainder ? [remainder] : [];
  })));
  return { resolution, source, lightning, stars, details };
}

export function getSourceLabel(stream: StreamChoice) {
  return stream.name || stream.addonName || 'Stream';
}

function remoteStreamUrl(value: string | undefined) {
  try {
    const url = new URL(value ?? '');
    if ((url.protocol === 'https:' || url.protocol === 'http:') && !url.username && !url.password) return url;
  } catch { /* Add-ons can return invalid URLs. */ }
  return null;
}

export type StreamPlayback =
  | { kind: 'native'; source: VideoSourceObject }
  | { kind: 'external'; uri: string };

export function getStreamPlayback(stream: Pick<StreamChoice, 'url' | 'externalUrl' | 'behaviorHints' | 'jellyfin'>): StreamPlayback | null {
  const url = remoteStreamUrl(stream.url);
  // Home media servers often have no HTTPS. Add-on streams still need it.
  if (url?.protocol === 'https:' || (url?.protocol === 'http:' && stream.jellyfin)) {
    const request = stream.behaviorHints?.proxyHeaders?.request ?? {};
    const headers = Object.fromEntries(Object.entries(request).filter(([name, value]) =>
      /^[!#$%&'*+.^_`|~0-9A-Za-z-]+$/.test(name) && !/[\r\n\0]/.test(value) &&
      !/^(host|content-length|transfer-encoding|connection)$/i.test(name)));
    return { kind: 'native', source: { uri: url.href, ...(Object.keys(headers).length ? { headers } : {}) } };
  }
  const external = remoteStreamUrl(stream.externalUrl);
  return external ? { kind: 'external', uri: external.href } : null;
}

// Match the web selector: inspect release tags, not words in the title prefix.
function releaseContext(raw: string) {
  const text = raw.replace(/[\u200b-\u200f\u2060\ufeff]/g, '').replace(/_+/g, ' ');
  const tags = Array.from(text.matchAll(/\[([^\]]+)\]/g), match => match[1]);
  let start = text.search(RELEASE_START);
  // IMAX often precedes the resolution in release names (e.g. Title.2024.IMAX.2160p).
  if (start >= 0) {
    const precedingFormat = text.slice(0, start).match(/\bimax(?:[ .-]+enhanced)?[ .-]+$/i);
    if (precedingFormat?.index !== undefined) start = precedingFormat.index;
  }
  const videoStart = text.search(VIDEO_CODEC);
  if (videoStart >= 0 && (start < 0 || videoStart < start)) {
    const prefix = text.slice(videoStart, start < 0 ? undefined : start);
    const onlyTags = prefix.replace(CODEC_TAGS, '').replace(/[\s.\-+:[\](),|/]/g, '') === '';
    if (onlyTags && (start >= 0 || AUDIO_CODEC.test(prefix) || tags.length)) start = videoStart;
  }
  let tail = start >= 0 ? text.slice(start) : '';
  if (!tail && (/^\s*(?:audio|video|codecs?)\s*:/i.test(text) || (AUDIO_CODEC.test(text) && /\b[1-7][ .][01]\b/.test(text)))) tail = text;
  return [...tags, tail].join(' ');
}

/** Prefer structured release metadata, then fall back to add-on text. */
export function getStreamFilterTags(stream: Pick<StreamChoice, 'name' | 'title' | 'description' | 'behaviorHints' | 'url'>): Set<string> {
  let urlFilename = stream.url?.split(/[?#]/, 1)[0]?.split('/').pop();
  try { if (urlFilename) urlFilename = decodeURIComponent(urlFilename); } catch { /* keep malformed escapes intact */ }
  if (!urlFilename || !MEDIA_FILENAME.test(urlFilename)) urlFilename = undefined;
  const contexts = [stream.behaviorHints?.filename, urlFilename, stream.title, stream.description, stream.name]
    .filter((value): value is string => !!value).map(releaseContext);
  const technical = [stream.name, stream.title, stream.description].flatMap(value => cleanText(value).split('\n')).filter(isTechnicalLine).join(' ');
  contexts.push(technical);
  const tags = new Set<string>();
  const firstMatches = (patterns: Array<[RegExp, string]>) => {
    for (const text of contexts) {
      const matches = patterns.filter(([pattern]) => pattern.test(text)).map(([, label]) => label);
      if (matches.length) return matches;
    }
    return [];
  };
  const resolution = contexts.map(text => normalizeResolution(text.match(RESOLUTION)?.[1])).find(Boolean);
  if (resolution) tags.add(resolution);
  for (const tag of firstMatches([
    [/\b(?:blu[ .-]?ray|bd[ .-]?rip|br[ .-]?rip)\b/i, 'bluray'], [/\bremux\b/i, 'remux'],
    [/\bweb[ .-]?dl\b/i, 'webdl'], [/\bweb[ .-]?rip\b/i, 'webrip'], [/\bhdtv(?:rip)?\b/i, 'hdtv'],
    [/\bdvd[ .-]?(?:rip|mux)\b/i, 'dvd'],
  ])) tags.add(tag);
  const rangePatterns: Array<[RegExp, string]> = [
    [/\b(?:dv|dovi|dolby[ .-]?vision)\b/i, 'dolby-vision'], [/\bhdr10(?:\+|[ .-]?plus)/i, 'hdr10plus'],
    [/\bhdr10\b(?!\+|[ .-]?plus)/i, 'hdr10'], [/\b(?:hdr|hlg)\b/i, 'hdr'], [/\bsdr\b/i, 'sdr'],
  ];
  const ranges = firstMatches(rangePatterns);
  // A filename often says only HDR. A standalone provider format line can
  // specify the HDR10 fallback without contradicting that release metadata.
  if (ranges.includes('hdr') && !ranges.includes('sdr') && !ranges.some(tag => tag === 'hdr10' || tag === 'hdr10plus')) {
    const explicit = rangePatterns.find(([pattern, tag]) => (tag === 'hdr10' || tag === 'hdr10plus') && pattern.test(technical));
    if (explicit) ranges.push(explicit[1]);
  }
  ranges.forEach(tag => tags.add(tag));
  if (ranges.some(tag => tag !== 'sdr')) tags.add('hdr');
  for (const tag of firstMatches([
    [/\batmos\b/i, 'atmos'], [/\btrue[ .-]?hd\b/i, 'truehd'],
    [/\bdts[ .:-]?x\b/i, 'dts-x'], [/\bdts[ .-]?hd\b/i, 'dts-hd'],
    // Common formats, so a viewer can pick one their device decodes.
    [/\bddp(?=\b|\d)|\bdd\s*\+|\bdolby[ .-]?digital[ .-]?plus\b|\be[ .-]?ac[ .-]?3\b/i, 'ddp'],
    [/(?<!\be[ .-]?)\bac[ .-]?3\b|\bdd(?!\s*\+|p|[ .-]+digital[ .-]+plus)(?=\b|\d)/i, 'dd'],
    [/\bdts\b(?![ .:-]?(?:hd|x)\b)/i, 'dts'], [/\baac(?=\b|\d)/i, 'aac'],
  ])) tags.add(tag);
  for (const tag of firstMatches([
    [/\b(?:hevc|[hx][ .-]?265)\b/i, 'hevc'], [/\b(?:avc|[hx][ .-]?264)\b/i, 'h264'], [/\bav1\b/i, 'av1'],
  ])) tags.add(tag);
  // Presentation is independent of HDR, source and codecs.
  if (contexts.some(text => IMAX_FORMAT.test(text))) tags.add('imax');
  return tags;
}

/** Derive options from the provider's unfiltered results so selecting one
 * option does not hide other choices within the same facet. */
export function getAvailableStreamFilterGroups(streams: readonly StreamChoice[], addonId: string | null) {
  const available = new Set<string>();
  for (const stream of streams) {
    if (addonId !== null && stream.addonId !== addonId) continue;
    for (const tag of getStreamFilterTags(stream)) available.add(tag);
  }
  return streamFilterGroups.map(group => ({ label: group.label, options: group.options.filter(option => available.has(option)) }))
    .filter(group => group.options.length > 0);
}

export function retainAvailableStreamFilters(filters: string[], groups: ReturnType<typeof getAvailableStreamFilterGroups>) {
  const available = new Set<string>(groups.flatMap(group => group.options));
  const retained = filters.filter(option => available.has(option));
  return retained.length === filters.length ? filters : retained;
}

export function filterStreams(streams: StreamChoice[], search: string, addonId: string | null, filters: string[]) {
  const query = search.trim().toLowerCase();
  return streams.filter(stream => {
    if (addonId !== null && stream.addonId !== addonId) return false;
    if (!query && !filters.length) return true;
    const tags = getStreamFilterTags(stream);
    const text = [stream.name, stream.title, stream.description, stream.addonName, stream.behaviorHints?.filename,
      tags.has('2160p') ? '2160p 4k uhd' : ''].filter(Boolean).join(' ').toLowerCase();
    return (!query || text.includes(query)) && matchesStreamFilters(tags, filters);
  });
}

const DISPLAY_SIZE = /(?<![\w.])\d+(?:[.,]\d+)?\s*(?:[KMGT]i?B)(?![\w/]|\s*\/\s*s\b)/gi;
const FILE_PREFIX = /^(?:(?:📄|📑|📁|📂|🗎|📃)\s*|(?:file(?:name)?\s*:\s*))/iu;
const DISPLAY_AUDIO: Array<[RegExp, string]> = [
  [/\batmos\b/i, 'Dolby Atmos'], [/\btrue[ ._-]?hd\b/i, 'TrueHD'],
  [/\bdts[ ._:-]?x\b/i, 'DTS:X'], [/\bdts[ ._-]?hd\b/i, 'DTS-HD'],
  [/\b(?:ddp(?=\b|\d)|dd\s*\+|e[ ._-]?ac[ ._-]?3|dolby[ ._-]?digital[ ._-]?plus)/i, 'DD+'],
  [/\b(?:ac[ ._-]?3|dd(?!\s*\+|p)(?=\b|\d))/i, 'DD'], [/\baac\b/i, 'AAC'], [/\bopus\b/i, 'Opus'],
  [/\bflac\b/i, 'FLAC'], [/\bdts\b/i, 'DTS'],
];
const DISPLAY_VIDEO: Array<[RegExp, string]> = [
  [/\b(?:hevc|[hx][ ._-]?265)\b/i, 'HEVC'], [/\b(?:avc|[hx][ ._-]?264)\b/i, 'H.264'],
  [/\bav1\b/i, 'AV1'], [/\bvp9\b/i, 'VP9'],
];
const DISPLAY_RANGE: Array<[RegExp, string]> = [
  [/\b(?:dv|dovi|dolby[ ._-]?vision)\b/i, 'Dolby Vision'], [/\bhdr10(?:\+|[ ._-]?plus)/i, 'HDR10+'],
  [/\bhdr10\b(?!\+|[ ._-]?plus)/i, 'HDR10'], [/\b(?:hdr|hlg)\b/i, 'HDR'], [/\bsdr\b/i, 'SDR'],
];
const TECHNICAL_LABELS = [...DISPLAY_AUDIO, ...DISPLAY_VIDEO, ...DISPLAY_RANGE, [IMAX_FORMAT, 'IMAX'] as const];
const CHANNELS = /(?<!\d)([1-7]\.[01])(?!\d|\s*(?:[KMGT]i?B|Mbps)\b)/i;

function filePart(line: string) {
  const value = line.replace(FILE_PREFIX, '').trim();
  const match = value.match(FILENAME);
  if (!match || match.index === undefined) return undefined;
  const end = match.index + match[0].length;
  return { filename: value.slice(0, end), remainder: value.slice(end).replace(/^[\s·|:–-]+/, '').trim() };
}

const filenameIdentity = (filename: string) => filename.toLowerCase().normalize('NFC').replace(/[\s._-]+/g, '');
const sizeIdentity = (size: string) => size.toUpperCase().replace(/\s/g, '');

function streamFileSize(bytes?: number) {
  if (typeof bytes !== 'number' || !Number.isFinite(bytes) || bytes <= 0) return undefined;
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  const index = Math.min(units.length - 1, Math.max(0, Math.floor(Math.log(bytes) / Math.log(1024))));
  return `${Number((bytes / 1024 ** index).toFixed(2))} ${units[index]}`;
}

/** Treat a standalone technical line as metadata, but do not infer codecs
 * from words in a movie name or from an add-on's arbitrary prose. */
function isTechnicalLine(line: string) {
  let remainder = line.replace(RESOLUTION, '').replace(SOURCE, '').replace(STAR_RUN, '').replace(/⚡/gu, '');
  for (const [pattern] of TECHNICAL_LABELS) remainder = remainder.replace(pattern, '');
  remainder = remainder.replace(CHANNELS, '').replace(/\b(?:8|10|12)[ ._-]?bit\b/gi, '')
    .replace(/\b(?:audio|video|codecs?)\s*:/gi, '')
    .replace(/[💿📀🎞📺🎧📽🎥🔊🔉🎦🎬\uFE0F]/gu, '')
    .replace(/[\s\p{P}\p{S}]/gu, '');
  return !remainder && (RESOLUTION.test(line) || SOURCE.test(line) || STAR_RUN.test(line) || line.includes('⚡') || TECHNICAL_LABELS.some(([pattern]) => pattern.test(line)));
}

/** Keep the full provider lines, but move a repeated quality heading and
 * star-only rows to the card's dedicated identity area. Technical metadata
 * and arbitrary provider prose remain visible. */
function stripRepeatedCardHeading(line: string) {
  if (FILENAME.test(line)) return line;
  const resolutionStart = line.search(RESOLUTION);
  const leadingResolution = resolutionStart >= 0 && (resolutionStart === 0 || /^[\s⚡\uFE0F[({]+$/.test(line.slice(0, resolutionStart)));
  const remainder = line.replace(RESOLUTION, '').replace(SOURCE, '').replace(STAR_RUN, '').replace(/⚡\uFE0F?/gu, '')
    .replace(/\[\s*\]|\(\s*\)|\{\s*\}/g, '').replace(/\s+/g, ' ')
    .replace(/^[\s·|:–-]+|[\s·|:–-]+$/g, '').trim();
  const headerMarker = resolutionStart >= 0 || SOURCE.test(line) || STAR_RUN.test(line) || line.includes('⚡');
  const onlyHeader = headerMarker && !remainder.replace(/[\s\p{P}\uFE0F]/gu, '');
  return onlyHeader ? '' : leadingResolution ? remainder : line;
}

/** Compact stream-card metadata. The badges report the provider's metadata,
 * not an inspection of the media itself. Keep complete provider text while
 * moving duplicated heading text, filenames and sizes out of it. */
export function getStreamCardMetadata(stream: Pick<StreamChoice, 'name' | 'title' | 'description' | 'behaviorHints' | 'url'>) {
  const lines = Array.from(new Set([stream.name, stream.title, stream.description].flatMap(value => cleanText(value).split('\n')).filter(Boolean)));
  const presentation = getStreamPresentation({ ...stream, title: [stream.title, stream.description].filter(Boolean).join('\n') });
  const tags = getStreamFilterTags(stream);
  const filename = cleanText(stream.behaviorHints?.filename) || lines.map(filePart).find(Boolean)?.filename;
  const textSize = lines.flatMap(line => line.match(DISPLAY_SIZE) ?? [])[0];
  const fileSize = streamFileSize(stream.behaviorHints?.videoSize) ?? textSize;
  const resolution = [...tags].find(tag => /^\d+p$/.test(tag)) ?? presentation.resolution;
  const sourceTag = tags.has('remux') ? 'remux' : streamFilterGroups[1].options.find(option => tags.has(option));
  const source = sourceTag === 'bluray' && ['BDRip', 'BRRip'].includes(presentation.source ?? '') ? presentation.source
    : sourceTag ? streamFilterLabels[sourceTag] : presentation.source === 'WebDL' ? 'WEB-DL' : presentation.source === 'BluRay' ? 'Blu-ray' : presentation.source;

  // The release tail is suitable for parsed filenames. Standalone formatted
  // technical lines also matter when a provider does not supply a filename.
  const contexts = [filename, stream.title, stream.description, stream.name].filter((value): value is string => !!value).map(releaseContext);
  const technical = lines.filter(isTechnicalLine).join(' ');
  const firstMatches = (patterns: Array<[RegExp, string]>) => {
    for (const context of [...contexts, technical]) {
      const matches = patterns.filter(([pattern]) => pattern.test(context)).map(([, label]) => label);
      if (matches.length) return matches;
    }
    return [];
  };
  const video = firstMatches(DISPLAY_VIDEO);
  const range = streamFilterGroups[2].options.filter(tag => tags.has(tag)).map(tag => streamFilterLabels[tag]);
  const audio = firstMatches(DISPLAY_AUDIO);
  if (range.some(label => label === 'Dolby Vision' || label === 'HDR10' || label === 'HDR10+')) {
    const generic = range.indexOf('HDR');
    if (generic >= 0) range.splice(generic, 1);
  }
  if (audio.some(label => label === 'DTS-HD' || label === 'DTS:X')) {
    const generic = audio.indexOf('DTS');
    if (generic >= 0) audio.splice(generic, 1);
  }
  const channels = [...contexts, technical].filter(context => DISPLAY_AUDIO.some(([pattern]) => pattern.test(context)))
    .map(context => context.match(CHANNELS)?.[1]).find(Boolean);
  const badges = [...(tags.has('imax') ? ['IMAX'] : []), ...range, ...video, ...audio, ...(channels ? [channels] : [])];

  const seen = new Set<string>();
  const details = lines.flatMap(original => {
    const part = filePart(original);
    const withoutFilename = filename && part && filenameIdentity(part.filename) === filenameIdentity(filename) ? part.remainder : original;
    let removedSize = false;
    let line = withoutFilename.replace(DISPLAY_SIZE, size => {
      if (![textSize, fileSize].some(display => display && sizeIdentity(size) === sizeIdentity(display))) return size;
      removedSize = true;
      return '';
    });
    if (removedSize) line = line.replace(/(?:📦|💾|💽)\uFE0F?|\b(?:file\s+)?size\s*:/giu, '');
    line = stripRepeatedCardHeading(line.replace(/\s+/g, ' ').replace(/^[\s·|:–-]+|[\s·|:–-]+$/g, '').trim());
    if (!line || seen.has(line)) return [];
    seen.add(line);
    return [line];
  });
  const summary = details.filter(line => !isTechnicalLine(line));
  const label = resolution || source ? undefined : cleanText(stream.name).split('\n').find(line => !isTechnicalLine(line) && !filePart(line));
  return { resolution, source, lightning: presentation.lightning, stars: presentation.stars, badges, filename, fileSize, label, summary, details };
}
