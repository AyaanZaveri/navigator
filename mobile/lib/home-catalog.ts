export type MediaType = 'movie' | 'series';
export interface MediaEpisode {
  id: string;
  season: number;
  number: number;
  name: string;
  description?: string;
  thumbnail?: string;
  released?: string;
  runtime?: string;
  imdbRating?: string;
  rating?: string;
  ratingSource?: 'Cinemeta' | 'TMDB';
}
export interface MediaNetwork {
  id: string;
  name: string;
  logo?: string;
}
export interface MediaCastMember {
  id: string;
  name: string;
  role?: string;
  image?: string;
}
/** The service that produced a title's art and facts. A title page draws
 * cached art only from the source its own metadata will come from. */
export type MetadataSource = 'cinemeta' | 'tmdb' | 'jellyfin' | 'addon';
export interface MediaItem {
  id: string;
  type: MediaType;
  name: string;
  tmdbId?: number;
  addonMetadata?: boolean;
  metadataSource?: MetadataSource;
  poster?: string;
  background?: string;
  textlessBackdrop?: string;
  logo?: string;
  description?: string;
  year?: number;
  releaseInfo?: string;
  released?: string;
  contentRating?: string;
  imdbRating?: string;
  genres?: string[];
  runtime?: string;
  cast?: string[];
  director?: string[];
  writer?: string[];
  networks?: MediaNetwork[];
  castMembers?: MediaCastMember[];
  seasons?: { number: number; name: string; episodeCount: number }[];
  episodes?: MediaEpisode[];
}
export interface HomeSection {
  key: string;
  sectionName: string;
  mediaItems: MediaItem[];
}

export const mediaKey = (item: MediaItem) => `${item.type}:${item.id}`;

const TMDB_IMAGE = /^https:\/\/image\.tmdb\.org\/t\/p\/(?:w\d+|original)\/[\w.-]+\.(?:jpg|jpeg|png|webp|svg)$/i;
const CINEMETA_EPISODE = /^https:\/\/episodes\.metahub\.space\/tt\d+\/\d+\/\d+\/(?:w\d+|original)\.(?:jpg|jpeg|png|webp)$/i;
const CINEMETA_IMAGE = /^https:\/\/images\.metahub\.space\/(?:poster|background|logo)\/(?:small|medium|large|original)\/tt\d+\/img$/i;

// This public add-on CDN is also accepted by desktop and web. Never accept
// arbitrary transport URLs or credentials as artwork.
const BINGECAT_IMAGE = /^https:\/\/bingecat\.com\/ui\/artwork-cache\/(?:(?!\.{1,2}(?:\/|$))[\w.-]+\/)+(?!\.{1,2}$)[\w.-]+$/i;

// Images from the signed-in Jellyfin server. The server serves them without
// credentials, so a URL never carries a token. Only that server's own image
// path is accepted, with the tag and the size the app asks for.
const JELLYFIN_IMAGE_PATH = /^\/Items\/(?:[0-9a-f]{32}|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\/Images\/(?:Primary|Logo|Backdrop\/\d{1,2})\?tag=[A-Za-z0-9]{1,64}(?:&maxWidth=\d{2,4})?(?:&quality=\d{2})?$/i;
let jellyfinImageServer: string | undefined;

/** Called with the signed-in Jellyfin server, or undefined after sign-out. */
export function setJellyfinArtworkServer(server: string | undefined) {
  jellyfinImageServer = server && /^https?:\/\/[^/?#@\s]+(?:\/[^?#\s]*)?$/i.test(server) ? server.replace(/\/+$/, '') : undefined;
}

export function jellyfinArtworkUrl(value: unknown): string | undefined {
  const server = jellyfinImageServer;
  if (!server || typeof value !== 'string' || !value.startsWith(`${server}/Items/`)) return undefined;
  return JELLYFIN_IMAGE_PATH.test(value.slice(server.length)) ? value : undefined;
}

export function providerArtworkUrl(value: unknown): string | undefined {
  return typeof value === 'string' && (TMDB_IMAGE.test(value) || CINEMETA_IMAGE.test(value) || CINEMETA_EPISODE.test(value)) ? value : jellyfinArtworkUrl(value);
}

export function artworkUrl(value: unknown): string | undefined {
  return providerArtworkUrl(value) ?? (typeof value === 'string' && BINGECAT_IMAGE.test(value) ? value : undefined);
}

/** Use the public Cinemeta poster for an IMDb title when an add-on supplies
 * no trusted poster. Never forward private add-on artwork URLs. */
export function cinemetaPoster(id: string): string | undefined {
  return validMediaId(id) ? `https://images.metahub.space/poster/small/${id}/img` : undefined;
}

export function resizeBackdrop(url: string | undefined, width: 780 | 1280 = 780): string | undefined {
  return artworkUrl(url)?.replace(/\/t\/p\/[^/]+\//, `/t/p/w${width}/`);
}

function text(value: unknown): string | undefined {
  return typeof value === 'string' && value.trim() ? value.trim() : undefined;
}

export function releaseYear(item: { year?: unknown; releaseInfo?: unknown }): number | undefined {
  const raw = [item.year, item.releaseInfo].map(value => typeof value === 'string' ? /^\s*(\d{4})/.exec(value)?.[1] : value).find(value => value != null);
  const parsed = Number(raw);
  return Number.isInteger(parsed) && parsed >= 1888 && parsed <= new Date().getFullYear() + 1 ? parsed : undefined;
}

export function validMediaId(id: unknown): id is string {
  return typeof id === 'string' && /^tt\d{1,12}$/.test(id);
}

function parseSeasons(seasons: unknown, videos: unknown): MediaItem['seasons'] {
  if (Array.isArray(seasons)) {
    return seasons.flatMap(value => {
      if (!value || typeof value !== 'object') return [];
      const { number, name, episodeCount } = value as Record<string, unknown>;
      if (typeof number !== 'number' || !Number.isSafeInteger(number) || number < 0 || number > 10000 ||
          typeof episodeCount !== 'number' || !Number.isSafeInteger(episodeCount) || episodeCount < 1) return [];
      return [{ number, name: text(name) ?? (number ? `Season ${number}` : 'Specials'), episodeCount }];
    }).sort((a, b) => a.number - b.number);
  }
  if (!Array.isArray(videos)) return undefined;
  const grouped = new Map<number, Set<number>>();
  for (const video of videos) {
    if (!video || typeof video !== 'object') continue;
    const { season, episode } = video as Record<string, unknown>;
    if (typeof season !== 'number' || !Number.isSafeInteger(season) || season < 0 || season > 10000 ||
        typeof episode !== 'number' || !Number.isSafeInteger(episode) || episode < 1) continue;
    const episodes = grouped.get(season) ?? new Set<number>();
    episodes.add(episode);
    grouped.set(season, episodes);
  }
  return [...grouped.entries()].sort(([a], [b]) => a - b).map(([number, episodes]) => ({ number, name: number ? `Season ${number}` : 'Specials', episodeCount: episodes.size }));
}

export function parseEpisodes(values: unknown, seriesId: string): MediaEpisode[] {
  if (!Array.isArray(values)) return [];
  const seen = new Set<string>();
  return values.flatMap(value => {
    if (!value || typeof value !== 'object') return [];
    const row = value as Record<string, unknown>;
    const season = row.season, number = row.episode ?? row.number;
    if (typeof season !== 'number' || !Number.isSafeInteger(season) || season < 0 || season > 10000 ||
        typeof number !== 'number' || !Number.isSafeInteger(number) || number < 1 || number > 10000) return [];
    const id = `${seriesId}:${season}:${number}`;
    if (seen.has(id)) return [];
    seen.add(id);
    const rating = normalizeRating(row.rating);
    const imdbRating = normalizeRating(row.imdbRating);
    return [{ id, season, number, name: text(row.title) ?? text(row.name) ?? `Episode ${number}`,
      description: text(row.description) ?? text(row.overview), thumbnail: artworkUrl(row.thumbnail), released: text(row.released),
      runtime: text(row.runtime) ?? (typeof row.runtime === 'number' && row.runtime > 0 ? `${row.runtime} min` : undefined),
      imdbRating, rating, ratingSource: rating ? 'Cinemeta' as const : undefined }];
  }).sort((a, b) => a.season - b.season || a.number - b.number);
}

export function formatReleaseDate(value?: string, year?: number): string | undefined {
  if (value && /^\d{4}-\d{2}-\d{2}/.test(value)) {
    const date = new Date(value.slice(0, 10) + 'T00:00:00Z');
    if (!Number.isNaN(date.valueOf())) return new Intl.DateTimeFormat('en-US', { month: 'short', day: 'numeric', year: 'numeric', timeZone: 'UTC' }).format(date);
  }
  return year?.toString();
}

/** Title pages show the release year, like Apple TV. A title that has not
 * been released yet keeps its full date, which tells people when to watch. */
export function formatTitleRelease(value?: string, year?: number, now = Date.now()): string | undefined {
  if (value && /^\d{4}-\d{2}-\d{2}/.test(value)) {
    const date = new Date(value.slice(0, 10) + 'T00:00:00Z');
    if (!Number.isNaN(date.valueOf())) return date.valueOf() > now ? formatReleaseDate(value) : String(date.getUTCFullYear());
  }
  return year?.toString();
}

/** Accept provider-supplied names and public logos only, preserving order. */
export function parseNetworks(values: unknown): MediaNetwork[] | undefined {
  if (!Array.isArray(values)) return undefined;
  const seenIds = new Set<string>();
  const seenNames = new Set<string>();
  const networks = values.flatMap(value => {
    const row = value && typeof value === 'object' ? value as Record<string, unknown> : undefined;
    const name = text(typeof value === 'string' ? value : row?.name);
    if (!name) return [];
    const nameKey = name.toLowerCase();
    const id = typeof row?.id === 'number' && Number.isSafeInteger(row.id) && row.id > 0
      ? String(row.id) : text(row?.id) ?? `name:${nameKey}`;
    if (seenIds.has(id) || seenNames.has(nameKey)) return [];
    seenIds.add(id);
    seenNames.add(nameKey);
    return [{ id, name, logo: artworkUrl(row?.logo) }];
  }).slice(0, 30);
  return networks.length ? networks : undefined;
}

export function parseMedia(value: unknown, expected?: MediaType): MediaItem | null {
  if (!value || typeof value !== 'object') return null;
  const item = value as Record<string, unknown>;
  if ((item.type !== 'movie' && item.type !== 'series') || (expected && item.type !== expected)) return null;
  const id = text(item.id);
  const name = text(item.name);
  if (!validMediaId(id) || !name) return null;
  return {
    id, type: item.type, name,
    poster: artworkUrl(item.poster), background: artworkUrl(item.background), logo: artworkUrl(item.logo),
    description: text(item.description), year: releaseYear(item), releaseInfo: text(item.releaseInfo), released: text(item.released),
    contentRating: text(item.contentRating) ?? (item.contentRating && typeof item.contentRating === "object" ? text((item.contentRating as Record<string, unknown>).value) : undefined) ?? text(item.certification),
    imdbRating: normalizeRating(item.imdbRating),
    genres: Array.isArray(item.genres) ? item.genres.flatMap(value => text(value) ?? []).slice(0, 4) : undefined,
    runtime: text(item.runtime),
    cast: Array.isArray(item.cast) ? item.cast.flatMap(value => text(value) ?? []) : undefined,
    director: Array.isArray(item.director) ? item.director.flatMap(value => text(value) ?? []) : undefined,
    writer: Array.isArray(item.writer) ? item.writer.flatMap(value => text(value) ?? []) : undefined,
    networks: item.type === 'series' ? parseNetworks(item.networks) : undefined,
    castMembers: Array.isArray(item.castMembers) ? item.castMembers.flatMap(value => {
      if (!value || typeof value !== 'object') return [];
      const member = value as Record<string, unknown>;
      const id = text(member.id), name = text(member.name);
      return id && name ? [{ id, name, role: text(member.role), image: artworkUrl(member.image) }] : [];
    }) : undefined,
    seasons: item.type === 'series' ? parseSeasons(item.seasons, item.videos) : undefined,
    episodes: item.type === 'series' ? parseEpisodes(item.videos ?? item.episodes, id) : undefined,
  };
}

export function parseCatalog(values: unknown, type?: MediaType, limit = 20): MediaItem[] {
  if (!Array.isArray(values)) return [];
  const seen = new Set<string>();
  return values.flatMap(value => {
    const item = parseMedia(value, type);
    if (!item || seen.has(mediaKey(item))) return [];
    seen.add(mediaKey(item));
    return [item];
  }).slice(0, limit);
}

/** The web hero requires a real premiere date, not just a release year. */
export function hasPremiered(item: Pick<MediaItem, 'released' | 'releaseInfo'>, today: string): boolean {
  const date = (item.released || item.releaseInfo)?.slice(0, 10);
  if (!date || !/^\d{4}-\d{2}-\d{2}$/.test(date)) return false;
  const timestamp = Date.parse(date);
  return Number.isFinite(timestamp) && new Date(timestamp).toISOString().slice(0, 10) === date && date <= today;
}

export const HOME_HERO_ITEM_LIMIT = 6;

/** Match the web's round-robin selection, skipping duplicates within each
 * source before advancing to the next source. */
export function selectFeatured(sections: Pick<HomeSection, 'mediaItems'>[], limit = HOME_HERO_ITEM_LIMIT): MediaItem[] {
  const queues = sections.map(section => ({
    items: section.mediaItems.filter(item => item.name.trim() && artworkUrl(item.background)),
    cursor: 0,
  }));
  const selected: MediaItem[] = [];
  const seen = new Set<string>();
  while (selected.length < limit) {
    let added = false;
    for (const queue of queues) {
      while (queue.cursor < queue.items.length) {
        const item = queue.items[queue.cursor++];
        const key = mediaKey(item);
        if (seen.has(key)) continue;
        seen.add(key);
        selected.push(item);
        added = true;
        break;
      }
      if (selected.length >= limit) break;
    }
    if (!added) break;
  }
  return selected;
}

export function selectCinemetaFeatured(sections: Pick<HomeSection, 'mediaItems'>[], today: string): MediaItem[] {
  return selectFeatured(sections.map(section => ({
    mediaItems: section.mediaItems.filter(item => hasPremiered(item, today) && !!ratingLabel(item)),
  }))).map(item => ({ ...item, logo: item.logo ?? `https://images.metahub.space/logo/medium/${item.id}/img` }));
}

export function normalizeRating(value: unknown): string | undefined {
  if (typeof value !== 'number' && typeof value !== 'string') return undefined;
  const score = Number(value);
  return Number.isFinite(score) && score > 0 && score <= 10 ? score.toFixed(1) : undefined;
}

export function ratingLabel(item: Pick<MediaItem, 'imdbRating'>): string | undefined {
  return normalizeRating(item.imdbRating);
}
