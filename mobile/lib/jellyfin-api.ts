// A small Jellyfin client for the mobile app. Jellyfin decides what the user
// can play and where they stopped. Titles keep their IMDb IDs. With Jellyfin
// as the metadata source, the server also supplies title facts and artwork.
import { validEpisode, type StreamChoice, type StreamSnapshot, type StreamTarget } from './stream-selection';
import { cinemetaPoster, parseNetworks, validMediaId, type MediaCastMember, type MediaEpisode, type MediaItem, type MediaType } from './home-catalog';
import { networkLogoFor } from './network-logos';

const CLIENT = 'Navigator';
const TICKS_PER_SECOND = 10_000_000;
const REQUEST_TIMEOUT_MS = 15_000;
export const JELLYFIN_SOURCE_ID = 'jellyfin';

export type JellyfinSession = {
  server: string;
  token: string;
  userId: string;
  userName: string;
  serverId: string;
  serverName: string;
  deviceId: string;
};

/** The user's movies and shows by IMDb ID. Small enough to keep on disk, so
 * every card and title page knows at once whether a title is playable. */
export type JellyfinLibraryIndex = {
  movie: Record<string, string>;
  series: Record<string, string>;
  updatedAt: number;
};

export type JellyfinResumeEntry = {
  /** The IMDb ID of the movie or show. */
  id: string;
  type: MediaType;
  name: string;
  target: StreamTarget;
  itemId: string;
  position: number;
  duration: number;
  caption?: string;
};

export type JellyfinPlaybackEvent = 'start' | 'progress' | 'stop';

export class JellyfinError extends Error {
  constructor(message: string, readonly status = 0) { super(message); this.name = 'JellyfinError'; }
}

type JellyfinFetch = (url: string, init: RequestInit) => Promise<Pick<Response, 'ok' | 'status' | 'json'> & { url?: string }>;
type Query = Record<string, string | number | boolean | undefined>;
type ProviderIds = Record<string, string | undefined>;
type MediaStream = {
  Type?: string; Index?: number; Codec?: string; Profile?: string; Width?: number; Height?: number;
  VideoRangeType?: string; Channels?: number; Language?: string; DisplayTitle?: string; Title?: string;
  IsExternal?: boolean; IsTextSubtitleStream?: boolean; BitDepth?: number;
};
type MediaSource = { Id?: string; Name?: string; Path?: string; Container?: string; Size?: number; MediaStreams?: MediaStream[] };
type Item = {
  Id?: string; Name?: string; Type?: string; SeriesId?: string; SeriesName?: string; ProviderIds?: ProviderIds;
  IndexNumber?: number; IndexNumberEnd?: number; ParentIndexNumber?: number; LocationType?: string;
  RunTimeTicks?: number; UserData?: { PlaybackPositionTicks?: number };
  Overview?: string; ProductionYear?: number; OfficialRating?: string; Genres?: string[];
  PremiereDate?: string; ImageTags?: Record<string, string | undefined>; BackdropImageTags?: string[];
  People?: { Name?: string; Id?: string; Role?: string; Type?: string; PrimaryImageTag?: string }[];
  Studios?: { Name?: string; Id?: string }[];
};

const record = (value: unknown): Record<string, unknown> =>
  value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {};
const text = (value: unknown) => typeof value === 'string' && value.trim() ? value.trim() : undefined;
const abortError = () => new DOMException('Request cancelled.', 'AbortError');

/** Accepts `192.168.1.20:8096`, `https://media.example.com/jellyfin/` and
 * similar input. Keeps a reverse-proxy path. Drops the query, a trailing slash
 * and the `/web` client path. */
export function normalizeJellyfinServer(input: string): string {
  const trimmed = input.trim();
  if (!trimmed || trimmed.length > 2048) throw new JellyfinError('Enter your Jellyfin server address.');
  let url: URL;
  try { url = new URL(/^[a-z][a-z\d+.-]*:\/\//i.test(trimmed) ? trimmed : `http://${trimmed}`); }
  catch { throw new JellyfinError('Enter a valid server address, such as 192.168.1.20:8096.'); }
  if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password) {
    throw new JellyfinError('Enter a valid server address, such as 192.168.1.20:8096.');
  }
  url.search = '';
  url.hash = '';
  url.pathname = url.pathname.replace(/\/web(\/.*)?$/i, '').replace(/\/+$/, '');
  return url.href.replace(/\/+$/, '');
}

const DEFAULT_HTTP_PORT = '8096';

/** The addresses to try for what the user typed, most preferred first. Like
 * the official Jellyfin SDKs, an address without a scheme tries HTTPS first,
 * then plain HTTP, then Jellyfin's default HTTP port. An address with a
 * scheme is used as typed. */
export function jellyfinServerCandidates(input: string): string[] {
  const server = normalizeJellyfinServer(input);
  if (/^[a-z][a-z\d+.-]*:\/\//i.test(input.trim())) return [server];
  const url = new URL(server);
  const candidates = [new URL(url), url];
  candidates[0].protocol = 'https:';
  if (!url.port) {
    const local = new URL(url);
    local.port = DEFAULT_HTTP_PORT;
    candidates.push(local);
  }
  return [...new Set(candidates.map(candidate => candidate.href.replace(/\/+$/, '')))];
}

const quote = (value: string) => `"${value.replace(/["\\\r\n]/g, '')}"`;

/** Jellyfin identifies each client and device in one header, with the token once signed in. */
export function jellyfinAuthorization(deviceId: string, version: string, token?: string) {
  return `MediaBrowser Client=${quote(CLIENT)}, Device=${quote(CLIENT)}, DeviceId=${quote(deviceId)}, Version=${quote(version)}`
    + (token ? `, Token=${quote(token)}` : '');
}

export const ticksToSeconds = (ticks: unknown) => typeof ticks === 'number' && Number.isFinite(ticks) && ticks > 0 ? ticks / TICKS_PER_SECOND : 0;
const secondsToTicks = (seconds: number) => Math.max(0, Math.round((Number.isFinite(seconds) ? seconds : 0) * TICKS_PER_SECOND));

function imdbId(ids: ProviderIds | undefined): string | undefined {
  for (const [name, value] of Object.entries(ids ?? {})) {
    if (name.toLowerCase() === 'imdb' && validMediaId(value)) return value;
  }
  return undefined;
}

function resolution(video: MediaStream | undefined) {
  const width = video?.Width ?? 0, height = video?.Height ?? 0;
  if (height >= 1800 || width >= 3400) return '2160p';
  if (height >= 900 || width >= 1700) return '1080p';
  if (height >= 650 || width >= 1200) return '720p';
  if (height >= 540) return '576p';
  return height > 0 ? '480p' : undefined;
}

function dynamicRange(video: MediaStream | undefined) {
  const range = video?.VideoRangeType?.toUpperCase() ?? '';
  if (range.startsWith('DOVI')) return range.includes('HDR10') ? 'DV HDR10' : 'DV';
  if (range === 'HDR10PLUS') return 'HDR10+';
  if (range === 'HDR10') return 'HDR10';
  if (range === 'HLG') return 'HLG';
  return undefined;
}

const VIDEO_CODECS: Record<string, string> = { hevc: 'HEVC', h265: 'HEVC', h264: 'H.264', avc: 'H.264', av1: 'AV1', vp9: 'VP9', mpeg2video: 'MPEG-2' };
const AUDIO_CODECS: Record<string, string> = { truehd: 'TrueHD', eac3: 'EAC3', ac3: 'AC3', aac: 'AAC', flac: 'FLAC', opus: 'Opus', mp3: 'MP3', pcm_s16le: 'PCM', pcm_s24le: 'PCM' };

function audioLabel(audio: MediaStream | undefined) {
  if (!audio?.Codec) return undefined;
  const codec = audio.Codec.toLowerCase(), profile = audio.Profile ?? '';
  const name = codec === 'dts' ? /x\b|dts:x/i.test(profile) ? 'DTS:X' : /hd|ma/i.test(profile) ? 'DTS-HD' : 'DTS'
    : AUDIO_CODECS[codec] ?? codec.toUpperCase();
  const atmos = /atmos/i.test(profile) ? ' Atmos' : '';
  const channels = audio.Channels === 8 ? ' 7.1' : audio.Channels === 6 ? ' 5.1' : audio.Channels === 2 ? ' 2.0' : '';
  return `${name}${atmos}${channels}`;
}

/** A release-style technical line, so stream cards and filters read Jellyfin files like other sources. */
export function technicalLine(source: MediaSource): string {
  const streams = source.MediaStreams ?? [];
  const video = streams.find(stream => stream.Type === 'Video');
  const audio = streams.find(stream => stream.Type === 'Audio');
  const codec = video?.Codec ? VIDEO_CODECS[video.Codec.toLowerCase()] ?? video.Codec.toUpperCase() : undefined;
  const bitDepth = video?.BitDepth && video.BitDepth > 8 ? `${video.BitDepth}bit` : undefined;
  return [resolution(video), dynamicRange(video), codec, bitDepth, audioLabel(audio)].filter(Boolean).join(' ');
}

function basename(path: string | undefined) {
  if (!path) return undefined;
  if (/^https?:\/\//i.test(path)) {
    try { path = decodeURIComponent(new URL(path).pathname); } catch { return undefined; }
  }
  return path.split(/[\\/]/).pop() || undefined;
}

/** Each file version of an item becomes one stream choice. The token travels
 * in a request header, not in the video URL. */
export function jellyfinStreamChoices(session: JellyfinSession, version: string, itemId: string, itemName: string | undefined, sources: MediaSource[]): StreamChoice[] {
  const usable = sources.filter(source => typeof source.Id === 'string');
  const id = encodeURIComponent(itemId);
  return usable.map(source => {
    const sourceId = encodeURIComponent(source.Id!);
    const filename = basename(source.Path);
    const subtitles = (source.MediaStreams ?? [])
      .filter(stream => stream.Type === 'Subtitle' && stream.IsExternal && stream.IsTextSubtitleStream && typeof stream.Index === 'number')
      .map(stream => ({
        id: `jellyfin-${source.Id}-${stream.Index}`,
        // Subtitle files load without custom headers, so they carry the key in the URL.
        url: `${session.server}/Videos/${id}/${sourceId}/Subtitles/${stream.Index}/Stream.vtt?ApiKey=${encodeURIComponent(session.token)}`,
        lang: stream.Language || 'und',
        label: stream.DisplayTitle || stream.Title || undefined,
      }));
    return {
      addonId: JELLYFIN_SOURCE_ID,
      addonName: session.serverName,
      addonIndex: 0,
      // Direct play: the server sends the original file without converting it.
      url: `${session.server}/Videos/${id}/stream?static=true&mediaSourceId=${sourceId}`,
      // The section heading already names the server, and the page names the
      // title. Name a version only when the item has more than one.
      title: usable.length > 1 ? source.Name || itemName : undefined,
      description: technicalLine(source) || undefined,
      behaviorHints: {
        ...(filename ? { filename } : {}),
        ...(typeof source.Size === 'number' && source.Size > 0 ? { videoSize: source.Size } : {}),
        proxyHeaders: { request: { Authorization: jellyfinAuthorization(session.deviceId, version, session.token) } },
      },
      ...(subtitles.length ? { subtitles } : {}),
      jellyfin: { itemId, mediaSourceId: source.Id! },
    } satisfies StreamChoice;
  });
}

/** Parses an /Items/Resume response. Episodes use their show's IMDb ID from the library index. */
export function parseJellyfinResume(items: unknown, index: JellyfinLibraryIndex): JellyfinResumeEntry[] {
  const seriesImdb = new Map(Object.entries(index.series).map(([imdb, itemId]) => [itemId, imdb]));
  const list = Array.isArray(record(items).Items) ? record(items).Items as Item[] : [];
  const entries = list.flatMap((item): JellyfinResumeEntry[] => {
    if (typeof item.Id !== 'string') return [];
    const position = ticksToSeconds(item.UserData?.PlaybackPositionTicks);
    const duration = ticksToSeconds(item.RunTimeTicks);
    if (position <= 0) return [];
    if (item.Type === 'Movie') {
      const id = imdbId(item.ProviderIds) ?? Object.entries(index.movie).find(([, value]) => value === item.Id)?.[0];
      const name = text(item.Name);
      return id && name ? [{ id, type: 'movie', name, target: { id, type: 'movie' }, itemId: item.Id, position, duration }] : [];
    }
    if (item.Type === 'Episode') {
      const id = typeof item.SeriesId === 'string' ? seriesImdb.get(item.SeriesId) : undefined;
      const season = item.ParentIndexNumber, episode = item.IndexNumber;
      const name = text(item.SeriesName);
      if (!id || !name || typeof season !== 'number' || typeof episode !== 'number' || !validEpisode(season, episode)) return [];
      return [{ id, type: 'series', name, target: { id, type: 'series', season, episode }, itemId: item.Id, position, duration, caption: `S${season} • E${episode}` }];
    }
    return [];
  });
  // Two episodes of a show, or two copies of a movie, are one title. Jellyfin
  // lists the most recent first, so keep that one.
  const seen = new Set<string>();
  return entries.filter(entry => !seen.has(`${entry.type}:${entry.id}`) && !!seen.add(`${entry.type}:${entry.id}`));
}

/** The fields a title page needs. The library rows ask for fewer. */
const TITLE_FIELDS = 'Overview,Genres,OfficialRating,CommunityRating,ProductionYear,PremiereDate,RunTimeTicks,People,Studios,ProviderIds';
const CARD_FIELDS = 'ProviderIds,Genres,Overview,ProductionYear,OfficialRating,PremiereDate';
const IMAGE_QUERY = { enableImageTypes: 'Primary,Backdrop,Logo', imageTypeLimit: 1 };

export type JellyfinImageKind = 'Primary' | 'Logo' | 'Backdrop';

/** A server image. Jellyfin serves images without credentials, so the URL
 * never carries the token. The tag changes when the image changes. */
export function jellyfinImageUrl(server: string, itemId: string, kind: JellyfinImageKind, tag: string, maxWidth?: number): string {
  const path = kind === 'Backdrop' ? 'Backdrop/0' : kind;
  return `${server}/Items/${encodeURIComponent(itemId)}/Images/${path}?tag=${encodeURIComponent(tag)}${maxWidth ? `&maxWidth=${maxWidth}&quality=90` : ''}`;
}

/** The poster, backdrop and logo an item has, at card and page sizes. */
function itemArtwork(server: string, item: Item): Pick<MediaItem, 'poster' | 'background' | 'logo'> {
  if (typeof item.Id !== 'string') return {};
  const primary = text(item.ImageTags?.Primary), logo = text(item.ImageTags?.Logo), backdrop = text(item.BackdropImageTags?.[0]);
  return {
    ...(primary ? { poster: jellyfinImageUrl(server, item.Id, 'Primary', primary, 500) } : {}),
    ...(backdrop ? { background: jellyfinImageUrl(server, item.Id, 'Backdrop', backdrop, 1280) } : {}),
    ...(logo ? { logo: jellyfinImageUrl(server, item.Id, 'Logo', logo) } : {}),
  };
}

const date = (value: unknown) => typeof value === 'string' && /^\d{4}-\d{2}-\d{2}/.test(value) ? value.slice(0, 10) : undefined;
const minutes = (ticks: unknown) => {
  const value = Math.round(ticksToSeconds(ticks) / 60);
  return value > 0 ? `${value} min` : undefined;
};
const names = (values: string[]) => values.length ? [...new Set(values)] : undefined;

/** Some servers add the year to a title's name. The page shows the year
 * already, so drop it when it matches. */
function titleName(item: Item) {
  const name = text(item.Name);
  if (!name || typeof item.ProductionYear !== 'number') return name;
  const suffix = ` (${item.ProductionYear})`;
  return name.endsWith(suffix) && name.length > suffix.length ? name.slice(0, -suffix.length).trim() : name;
}

function itemGenres(item: Item) {
  return Array.isArray(item.Genres) ? item.Genres.flatMap(genre => text(genre) ?? []).slice(0, 4) : [];
}

/** Library titles as app media items. The app opens titles by IMDb ID, so a
 * title without one is left out. With a server address, cards use the
 * server's own artwork, so cards and title pages agree. Without one, artwork
 * comes from the same public sources as other cards. */
export function parseJellyfinLibraryItems(items: unknown, type: MediaType, server?: string): MediaItem[] {
  const list = Array.isArray(record(items).Items) ? record(items).Items as Item[] : [];
  const seen = new Set<string>();
  return list.flatMap((item): MediaItem[] => {
    const id = imdbId(item.ProviderIds);
    const name = titleName(item);
    if (item.Type !== (type === 'movie' ? 'Movie' : 'Series') || !id || !name || seen.has(id)) return [];
    seen.add(id);
    const genres = itemGenres(item);
    const released = date(item.PremiereDate);
    return [{
      id, type, name,
      // The facts come from the server either way.
      metadataSource: 'jellyfin',
      ...(server ? itemArtwork(server, item) : {
        poster: cinemetaPoster(id),
        background: `https://images.metahub.space/background/medium/${id}/img`,
        logo: `https://images.metahub.space/logo/medium/${id}/img`,
      }),
      ...(text(item.Overview) ? { description: text(item.Overview) } : {}),
      ...(typeof item.ProductionYear === 'number' ? { year: item.ProductionYear, releaseInfo: String(item.ProductionYear) } : {}),
      ...(released ? { released } : {}),
      ...(text(item.OfficialRating) ? { contentRating: text(item.OfficialRating) } : {}),
      ...(genres.length ? { genres } : {}),
    }];
  });
}

/** Episodes of a show, in the app's episode shape. Missing (virtual)
 * episodes stay listed, as other sources list unaired episodes. */
export function parseJellyfinEpisodes(server: string, seriesId: string, items: unknown): MediaEpisode[] {
  const list = Array.isArray(record(items).Items) ? record(items).Items as Item[] : [];
  const seen = new Set<string>();
  return list.flatMap((item): MediaEpisode[] => {
    const season = item.ParentIndexNumber, number = item.IndexNumber;
    if (item.Type !== 'Episode' || typeof season !== 'number' || typeof number !== 'number' || !validEpisode(season, number)) return [];
    const id = `${seriesId}:${season}:${number}`;
    if (seen.has(id)) return [];
    seen.add(id);
    const thumb = text(item.ImageTags?.Primary);
    return [{
      id, season, number,
      name: text(item.Name) ?? `Episode ${number}`,
      description: text(item.Overview),
      thumbnail: thumb && typeof item.Id === 'string' ? jellyfinImageUrl(server, item.Id, 'Primary', thumb, 780) : undefined,
      released: date(item.PremiereDate),
      runtime: minutes(item.RunTimeTicks),
    }];
  }).sort((a, b) => a.season - b.season || a.number - b.number);
}

/** Seasons from the episodes the server lists. */
export function jellyfinSeasons(episodes: readonly MediaEpisode[]): MediaItem['seasons'] {
  const counts = new Map<number, number>();
  for (const episode of episodes) counts.set(episode.season, (counts.get(episode.season) ?? 0) + 1);
  return [...counts].sort(([a], [b]) => a - b)
    .map(([number, episodeCount]) => ({ number, name: number ? `Season ${number}` : 'Specials', episodeCount }));
}

/** One movie or show from the server, as a title page shows it. The IMDb ID
 * stays the title's ID, as everywhere else in the app. */
export function parseJellyfinTitle(server: string, value: unknown, type: MediaType, id: string, episodeItems?: unknown): MediaItem | null {
  const item = record(value) as Item;
  const name = titleName(item);
  if (!validMediaId(id) || item.Type !== (type === 'movie' ? 'Movie' : 'Series') || !name) return null;
  const found = imdbId(item.ProviderIds);
  if (found && found !== id) return null;
  const tmdb = Number(Object.entries(item.ProviderIds ?? {}).find(([key]) => key.toLowerCase() === 'tmdb')?.[1]);
  const people = Array.isArray(item.People) ? item.People : [];
  const crew = (kind: string) => names(people.flatMap(person => person.Type === kind ? text(person.Name) ?? [] : []));
  const seenCast = new Set<string>();
  const castMembers = people.flatMap((person): MediaCastMember[] => {
    const name = text(person.Name), personId = text(person.Id);
    if (person.Type !== 'Actor' || !name || !personId || seenCast.has(personId)) return [];
    seenCast.add(personId);
    const tag = text(person.PrimaryImageTag);
    return [{ id: `jellyfin:${personId}`, name, role: text(person.Role), image: tag ? jellyfinImageUrl(server, personId, 'Primary', tag, 300) : undefined }];
  });
  const genres = itemGenres(item);
  const released = date(item.PremiereDate);
  const year = typeof item.ProductionYear === 'number' ? item.ProductionYear : released ? Number(released.slice(0, 4)) : undefined;
  // Studios mix production companies and networks. Keep known networks only.
  const networks = type === 'series' && Array.isArray(item.Studios)
    ? parseNetworks(item.Studios.flatMap(studio => text(studio.Name) && networkLogoFor(text(studio.Name)!) ? [{ name: text(studio.Name) }] : []))
    : undefined;
  const episodes = type === 'series' ? parseJellyfinEpisodes(server, id, episodeItems) : undefined;
  return {
    id, type, name,
    metadataSource: 'jellyfin',
    ...(Number.isSafeInteger(tmdb) && tmdb > 0 ? { tmdbId: tmdb } : {}),
    ...itemArtwork(server, item),
    description: text(item.Overview),
    year,
    released,
    releaseInfo: released ?? (year ? String(year) : undefined),
    runtime: minutes(item.RunTimeTicks),
    contentRating: text(item.OfficialRating),
    genres: genres.length ? genres : undefined,
    cast: castMembers.length ? castMembers.map(person => person.name) : undefined,
    castMembers: castMembers.length ? castMembers : undefined,
    director: crew('Director'),
    writer: crew('Writer'),
    networks,
    ...(episodes ? { episodes, seasons: jellyfinSeasons(episodes) } : {}),
  };
}

/** The reports to send for one progress update. Jellyfin needs a start report
 * before progress, and a stop report to end the session and save the position.
 * A player that closes, or a title that ends, sends one stop report only. */
export function jellyfinReportsFor(started: boolean, ended: boolean, closed: boolean): JellyfinPlaybackEvent[] {
  if (ended || closed) return started ? ['stop'] : [];
  return started ? ['progress'] : ['start', 'progress'];
}

export function createJellyfinClient(fetcher: JellyfinFetch = (...args) => fetch(...args), version = '1.0.0') {
  async function request<T>(server: string, deviceId: string, path: string, options: {
    method?: 'GET' | 'POST'; body?: unknown; token?: string; query?: Query; signal?: AbortSignal; timeoutMs?: number;
  } = {}): Promise<{ data: T; url?: string }> {
    const url = new URL(server + path);
    for (const [key, value] of Object.entries(options.query ?? {})) if (value !== undefined) url.searchParams.set(key, String(value));
    const controller = new AbortController();
    const abort = () => controller.abort();
    if (options.signal?.aborted) throw abortError();
    options.signal?.addEventListener('abort', abort, { once: true });
    const timer = setTimeout(abort, options.timeoutMs ?? REQUEST_TIMEOUT_MS);
    let response: Awaited<ReturnType<JellyfinFetch>>;
    try {
      response = await fetcher(url.href, {
        method: options.method ?? 'GET',
        credentials: 'omit',
        signal: controller.signal,
        headers: {
          Accept: 'application/json',
          Authorization: jellyfinAuthorization(deviceId, version, options.token),
          ...(options.body === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(options.body === undefined ? {} : { body: JSON.stringify(options.body) }),
      });
    } catch {
      if (options.signal?.aborted) throw abortError();
      if (controller.signal.aborted) throw new JellyfinError('Jellyfin did not respond. Try again.');
      throw new JellyfinError('Could not connect to Jellyfin. Check the address and your connection.');
    } finally {
      clearTimeout(timer);
      options.signal?.removeEventListener('abort', abort);
    }
    if (!response.ok) throw new JellyfinError('Jellyfin rejected the request.', response.status);
    const data = response.status === 204 ? undefined : await response.json().catch(() => undefined);
    return { data: data as T, url: response.url };
  }

  const call = <T>(session: JellyfinSession, path: string, options: Parameters<typeof request>[3] = {}) =>
    request<T>(session.server, session.deviceId, path, { ...options, token: session.token }).then(result => result.data);

  /** Confirms that one address is a Jellyfin server, before any password is sent. */
  async function probeServer(candidate: string, deviceId: string, signal?: AbortSignal) {
    const { data: info, url } = await request<Record<string, unknown>>(candidate, deviceId, '/System/Info/Public', { signal });
    let server = candidate;
    if (url) {
      const final = new URL(url), typed = new URL(candidate);
      // A password goes only to the host the user typed, never to a host it redirects to.
      if (final.host !== typed.host) throw new JellyfinError('This address redirects to a different server.');
      // Keep an upgrade from HTTP to HTTPS, so later requests do not repeat the redirect.
      if (final.protocol === 'https:' && typed.protocol === 'http:' && final.pathname.endsWith('/System/Info/Public')) {
        final.search = '';
        final.hash = '';
        final.pathname = final.pathname.slice(0, -'/System/Info/Public'.length);
        server = final.href.replace(/\/+$/, '');
      }
    }
    if (typeof info?.Id !== 'string' || (typeof info.ProductName === 'string' && !/jellyfin/i.test(info.ProductName))) {
      throw new JellyfinError('This address is not a Jellyfin server.');
    }
    return { server, info: info as Record<string, unknown> & { Id: string } };
  }

  /** Tries each address at the same time and keeps the most preferred one that
   * answers, then cancels the others. When none answers, reports the error of
   * the most preferred one. */
  async function findServer(candidates: string[], deviceId: string, signal?: AbortSignal) {
    const controller = new AbortController();
    const abort = () => controller.abort();
    if (signal?.aborted) throw abortError();
    signal?.addEventListener('abort', abort, { once: true });
    const probes = candidates.map(candidate => probeServer(candidate, deviceId, controller.signal).then(
      value => ({ value }), (error: unknown) => ({ error })));
    try {
      let first: unknown;
      for (const probe of probes) {
        const result = await probe;
        if (signal?.aborted) throw abortError();
        if ('value' in result) return result.value;
        first ??= result.error;
      }
      throw first;
    } finally {
      controller.abort();
      signal?.removeEventListener('abort', abort);
    }
  }

  /** Signs in with a username and password. Returns null when Jellyfin rejects them. */
  async function signIn(address: string, username: string, password: string, deviceId: string, signal?: AbortSignal): Promise<JellyfinSession | null> {
    const { server, info } = await findServer(jellyfinServerCandidates(address), deviceId, signal);
    let result: Record<string, unknown>;
    try {
      ({ data: result } = await request<Record<string, unknown>>(server, deviceId, '/Users/AuthenticateByName', {
        method: 'POST', body: { Username: username, Pw: password }, signal,
      }));
    } catch (error) {
      if (error instanceof JellyfinError && [400, 401, 403].includes(error.status)) return null;
      throw error;
    }
    const user = record(result?.User);
    const token = text(result?.AccessToken), userId = text(user.Id), userName = text(user.Name);
    if (!token || !userId || !userName) throw new JellyfinError('Jellyfin sent an unexpected sign-in response.');
    return {
      server, token, userId, userName, deviceId,
      serverId: text(result.ServerId) ?? info.Id,
      serverName: (text(info.ServerName) ?? 'Jellyfin').slice(0, 256),
    };
  }

  /** Ends this device's session on the server, so the token stops working. */
  async function signOut(session: JellyfinSession) {
    await call(session, '/Sessions/Logout', { method: 'POST' });
  }

  /** One request maps the user's movies and shows by IMDb ID. */
  async function loadLibraryIndex(session: JellyfinSession, signal?: AbortSignal): Promise<JellyfinLibraryIndex> {
    const result = await call<{ Items?: Item[] }>(session, '/Items', {
      signal, timeoutMs: 30_000,
      query: {
        userId: session.userId, recursive: true, includeItemTypes: 'Movie,Series', fields: 'ProviderIds',
        enableImages: false, enableUserData: false, enableTotalRecordCount: false,
      },
    });
    const index: JellyfinLibraryIndex = { movie: {}, series: {}, updatedAt: Date.now() };
    for (const item of result?.Items ?? []) {
      const target = item.Type === 'Movie' ? index.movie : item.Type === 'Series' ? index.series : null;
      const id = imdbId(item.ProviderIds);
      if (target && id && typeof item.Id === 'string' && !target[id]) target[id] = item.Id;
    }
    return index;
  }

  /** The newest movies or shows in the library, newest first. With
   * `serverArtwork`, cards use the server's images. */
  async function loadRecentlyAdded(session: JellyfinSession, type: MediaType, signal?: AbortSignal, limit = 24, serverArtwork = false): Promise<MediaItem[]> {
    const result = await call<unknown>(session, '/Items', {
      signal,
      query: {
        userId: session.userId, recursive: true, includeItemTypes: type === 'movie' ? 'Movie' : 'Series',
        sortBy: 'DateCreated', sortOrder: 'Descending', limit, fields: CARD_FIELDS,
        ...(serverArtwork ? IMAGE_QUERY : { enableImages: false }), enableUserData: false, enableTotalRecordCount: false,
      },
    });
    return parseJellyfinLibraryItems(result, type, serverArtwork ? session.server : undefined);
  }

  /** Some servers list only part of a large catalog. Ask for a missing title by its ID.
   * Older servers ignore the filter and return other titles, so require one exact match. */
  async function lookupItemId(session: JellyfinSession, type: MediaType, id: string, signal?: AbortSignal): Promise<string | null> {
    const result = await call<{ Items?: Item[] }>(session, '/Items', {
      signal,
      query: {
        userId: session.userId, recursive: true, includeItemTypes: type === 'movie' ? 'Movie' : 'Series',
        anyProviderIdEquals: `imdb.${id}`, fields: 'ProviderIds', limit: 2,
        enableImages: false, enableUserData: false, enableTotalRecordCount: false,
      },
    });
    const items = result?.Items ?? [];
    return items.length === 1 && imdbId(items[0].ProviderIds) === id && typeof items[0].Id === 'string' ? items[0].Id : null;
  }

  /** The Jellyfin item for a title, from the index first. */
  async function findItemId(session: JellyfinSession, index: JellyfinLibraryIndex, type: MediaType, id: string, signal?: AbortSignal) {
    return index[type][id] ?? lookupItemId(session, type, id, signal);
  }

  async function playbackSources(session: JellyfinSession, itemId: string, signal?: AbortSignal): Promise<MediaSource[]> {
    const result = await call<{ MediaSources?: MediaSource[] }>(session, `/Items/${encodeURIComponent(itemId)}/PlaybackInfo`, {
      signal, query: { userId: session.userId },
    });
    return result?.MediaSources ?? [];
  }

  /** The playable item for a movie or an episode, or null when the library doesn't have it. */
  async function findPlayable(session: JellyfinSession, index: JellyfinLibraryIndex, target: StreamTarget, signal?: AbortSignal) {
    const itemId = await findItemId(session, index, target.type, target.id, signal);
    if (!itemId) return null;
    if (target.type === 'movie') {
      const result = await call<{ Items?: Item[] }>(session, '/Items', { signal, query: { userId: session.userId, ids: itemId, enableImages: false, enableUserData: false } });
      const item = result?.Items?.[0];
      return item && item.LocationType !== 'Virtual' ? { itemId, name: text(item.Name) } : null;
    }
    const result = await call<{ Items?: Item[] }>(session, `/Shows/${encodeURIComponent(itemId)}/Episodes`, {
      signal, query: { userId: session.userId, season: target.season, enableImages: false, enableUserData: false },
    });
    // One file can hold several episodes, such as a double-length premiere.
    const episode = (result?.Items ?? []).find(item => item.ParentIndexNumber === target.season && typeof item.IndexNumber === 'number'
      && item.IndexNumber <= target.episode && target.episode <= (item.IndexNumberEnd ?? item.IndexNumber));
    return typeof episode?.Id === 'string' && episode.LocationType !== 'Virtual' ? { itemId: episode.Id, name: text(episode.Name) } : null;
  }

  /** Streams for a title, in the same shape the stream selector already shows. */
  async function loadStreamSnapshot(session: JellyfinSession, index: JellyfinLibraryIndex, target: StreamTarget, signal?: AbortSignal): Promise<StreamSnapshot> {
    const addons = [{ id: JELLYFIN_SOURCE_ID, name: session.serverName }];
    const playable = await findPlayable(session, index, target, signal);
    const streams = playable ? jellyfinStreamChoices(session, version, playable.itemId, playable.name, await playbackSources(session, playable.itemId, signal)) : [];
    if (signal?.aborted) throw abortError();
    return { streams, addons, pending: 0, total: 1, complete: true, signedIn: true };
  }

  /** Movies and episodes the user started and did not finish, newest first. */
  async function loadResume(session: JellyfinSession, index: JellyfinLibraryIndex, signal?: AbortSignal) {
    const query = { userId: session.userId, limit: 24, mediaTypes: 'Video', fields: 'ProviderIds', enableImages: false, enableTotalRecordCount: false };
    // Jellyfin 10.9 moved this endpoint. Older servers answer only the user path.
    const result = await call<unknown>(session, '/UserItems/Resume', { signal, query }).catch(error => {
      if (!(error instanceof JellyfinError) || error.status !== 404) throw error;
      return call<unknown>(session, `/Users/${encodeURIComponent(session.userId)}/Items/Resume`, { signal, query });
    });
    return parseJellyfinResume(result, index);
  }

  /** A title's details, artwork and episodes from the server. Null when the
   * library does not have the title. */
  async function loadTitle(session: JellyfinSession, index: JellyfinLibraryIndex, type: MediaType, id: string, signal?: AbortSignal): Promise<MediaItem | null> {
    const itemId = await findItemId(session, index, type, id, signal);
    if (!itemId) return null;
    const path = `/Users/${encodeURIComponent(session.userId)}/Items/${encodeURIComponent(itemId)}`;
    const [item, episodes] = await Promise.all([
      call<unknown>(session, path, { signal, query: { fields: TITLE_FIELDS } }),
      type === 'series' ? call<unknown>(session, `/Shows/${encodeURIComponent(itemId)}/Episodes`, {
        signal, timeoutMs: 30_000,
        query: { userId: session.userId, fields: 'Overview,PremiereDate,RunTimeTicks', enableImageTypes: 'Primary', imageTypeLimit: 1, enableUserData: false },
      }) : Promise.resolve(undefined),
    ]);
    if (signal?.aborted) throw abortError();
    const title = parseJellyfinTitle(session.server, item, type, id, episodes);
    if (!title) throw new JellyfinError('Jellyfin sent an unexpected title.');
    return title;
  }

  /** Reports playback, so the server, its other apps and sync tools see the position. */
  async function reportPlayback(session: JellyfinSession, event: JellyfinPlaybackEvent, state: { itemId: string; mediaSourceId: string; position: number; paused?: boolean; playSessionId?: string }) {
    const path = event === 'start' ? '/Sessions/Playing' : event === 'progress' ? '/Sessions/Playing/Progress' : '/Sessions/Playing/Stopped';
    await call(session, path, {
      method: 'POST',
      body: {
        ItemId: state.itemId, MediaSourceId: state.mediaSourceId, PositionTicks: secondsToTicks(state.position),
        IsPaused: state.paused === true, PlayMethod: 'DirectPlay', CanSeek: true,
        ...(state.playSessionId ? { PlaySessionId: state.playSessionId } : {}),
      },
    });
  }

  /** Resets an item's resume point, which removes it from Continue Watching. */
  async function clearResume(session: JellyfinSession, itemId: string) {
    await call(session, `/UserItems/${encodeURIComponent(itemId)}/UserData`, {
      method: 'POST', query: { userId: session.userId }, body: { PlaybackPositionTicks: 0 },
    });
  }

  return { signIn, signOut, loadLibraryIndex, loadRecentlyAdded, findItemId, loadTitle, loadStreamSnapshot, loadResume, reportPlayback, clearResume };
}
