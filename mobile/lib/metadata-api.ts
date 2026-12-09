import { artworkUrl, hasPremiered, HOME_HERO_ITEM_LIMIT, normalizeRating, parseNetworks, releaseYear, selectFeatured, validMediaId, type HomeSection, type MediaCastMember, type MediaItem, type MediaType } from './home-catalog';

const TMDB = 'https://api.themoviedb.org/3';
const MDBLIST = 'https://api.mdblist.com';
const TMDB_IMAGES = 'https://image.tmdb.org/t/p';
const REQUEST_TIMEOUT = 4_000;
type Provider = 'TMDB' | 'MDBList';
type JsonRecord = Record<string, unknown>;

function record(value: unknown): JsonRecord | undefined {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as JsonRecord : undefined;
}

function rows(value: unknown): JsonRecord[] {
  return Array.isArray(value) ? value.flatMap<JsonRecord>(row => record(row) ?? []) : [];
}

function nonBlank(value: unknown): string | undefined {
  return typeof value === 'string' ? value.trim() || undefined : undefined;
}

function positiveInteger(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value > 0;
}

function image(path: unknown, size: string) {
  return typeof path === 'string' && path.startsWith('/') ? artworkUrl(`${TMDB_IMAGES}/${size}${path}`) : undefined;
}

class ProviderResponseError extends Error {
  constructor(provider: Provider, readonly status: number) {
    super(`${provider} could not complete this request. Try again.`);
  }
}

async function requestJson(provider: Provider, url: string, { parent, token, timeoutMs = REQUEST_TIMEOUT }: {
  parent?: AbortSignal;
  token?: string;
  timeoutMs?: number;
}) {
  if (parent?.aborted) throw new Error(`${provider} request was cancelled.`);
  if (timeoutMs <= 0) throw new Error(`${provider} request timed out. Try again.`);
  const controller = new AbortController();
  const abort = () => controller.abort();
  parent?.addEventListener('abort', abort, { once: true });
  const timeout = setTimeout(abort, timeoutMs);
  try {
    const response = await fetch(url, {
      credentials: 'omit',
      redirect: 'error',
      signal: controller.signal,
      headers: { Accept: 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : undefined) },
    });
    if (!response.ok) throw new ProviderResponseError(provider, response.status);
    return record(await response.json());
  } catch (error) {
    if (error instanceof ProviderResponseError) throw error;
    if (parent?.aborted) throw new Error(`${provider} request was cancelled.`);
    if (controller.signal.aborted) throw new Error(`${provider} request timed out. Try again.`);
    throw new Error(`Could not reach ${provider}. Check your connection and try again.`);
  } finally {
    clearTimeout(timeout);
    parent?.removeEventListener('abort', abort);
  }
}

function validCredential(value: string): boolean {
  return value.length <= 2048 && /^[\x21-\x7e]+$/.test(value);
}

function credentialRejected(error: unknown): boolean {
  return error instanceof ProviderResponseError && [400, 401, 403].includes(error.status);
}

export async function validateTMDBToken(input: string, signal?: AbortSignal): Promise<void> {
  const token = input.trim();
  if (!validCredential(token)) throw new Error('Enter your TMDB read access token.');
  const rejected = 'TMDB did not accept this read access token.';
  const data = await requestJson('TMDB', `${TMDB}/authentication`, { parent: signal, token }).catch(error => {
    if (credentialRejected(error)) throw new Error(rejected);
    throw error;
  });
  if (data?.success !== true) throw new Error(rejected);
}

export async function validateMDBListKey(input: string, signal?: AbortSignal): Promise<void> {
  const key = input.trim();
  if (!validCredential(key)) throw new Error('Enter your MDBList API key.');
  const rejected = 'MDBList did not accept this API key.';
  const params = new URLSearchParams({ apikey: key });
  const data = await requestJson('MDBList', `${MDBLIST}/user?${params}`, { parent: signal }).catch(error => {
    if (credentialRejected(error)) throw new Error(rejected);
    throw error;
  });
  if (!data || data.error || data.success === false) throw new Error(rejected);
}

function tmdbCertification(details: JsonRecord, type: MediaType) {
  if (type === 'series') {
    const codes = ['TV-Y', 'TV-Y7', 'TV-Y7-FV', 'TV-G', 'TV-PG', 'TV-14', 'TV-MA'];
    return rows(record(details.content_ratings)?.results)
      .filter(result => result.iso_3166_1 === 'US')
      .map(result => nonBlank(result.rating))
      .find(rating => rating !== undefined && codes.includes(rating));
  }
  const codes = ['G', 'PG', 'PG-13', 'R', 'NC-17', 'X'];
  const releases = rows(record(details.release_dates)?.results)
    .filter(result => result.iso_3166_1 === 'US')
    .flatMap(result => rows(result.release_dates));
  // Prefer the general theatrical release, then limited theatrical, premiere,
  // digital, physical and TV releases.
  const order = [3, 2, 1, 4, 5, 6];
  const priority = (type: unknown) => typeof type === 'number' && order.includes(type) ? order.indexOf(type) : order.length;
  return releases.sort((a, b) => priority(a.type) - priority(b.type))
    .map(result => nonBlank(result.certification))
    .find(rating => rating !== undefined && codes.includes(rating));
}

function tmdbLogo(details: JsonRecord) {
  const logos = rows(record(details.images)?.logos);
  for (const language of ['en', null]) {
    const logo = logos.find(logo => (logo.iso_639_1 ?? null) === language && image(logo.file_path, 'original'));
    if (logo) return image(logo.file_path, 'original');
  }
  return undefined;
}

/** TMDB marks textless backdrops with a null language. Resume cards draw
 * the title logo over this art, as on the web. Keep the ordinary backdrop
 * unchanged for hero and detail views. */
function tmdbTextlessBackdrop(details: JsonRecord) {
  return rows(record(details.images)?.backdrops)
    .filter(backdrop => backdrop.iso_639_1 === null && image(backdrop.file_path, 'w1280'))
    .map(backdrop => image(backdrop.file_path, 'w1280'))[0];
}

function tmdbNetworks(value: unknown) {
  return parseNetworks(rows(value).filter(company => positiveInteger(company.id)).map(company => ({
    id: company.id, name: company.name, logo: image(company.logo_path, 'w300'),
  })));
}

/** Standard credits use `character`; aggregate TV credits have `roles`.
 * Retain the provider's order and every unique credited person. */
function tmdbCastMembers(value: unknown): MediaCastMember[] {
  const seen = new Set<number>();
  return rows(value).flatMap(person => {
    const name = nonBlank(person.name);
    if (!positiveInteger(person.id) || !name || seen.has(person.id)) return [];
    seen.add(person.id);
    const characters = [...new Set(rows(person.roles).flatMap(role => nonBlank(role.character) ?? []))];
    const role = characters.length ? characters.join(' / ') : nonBlank(person.character);
    return [{ id: String(person.id), name, role, image: image(person.profile_path, 'w185') }];
  });
}

/** The ordinary TV credits only describe the latest season. Fetch the
 * complete show cast separately on the detail screen, not during Home prefetch. */
export async function loadTMDBSeriesCast(tmdbId: number, token: string, signal?: AbortSignal): Promise<MediaCastMember[]> {
  if (!positiveInteger(tmdbId)) return [];
  const data = await requestJson('TMDB', `${TMDB}/tv/${tmdbId}/aggregate_credits?language=en-US`, { parent: signal, token });
  if (data?.id !== tmdbId || !Array.isArray(data.cast)) throw new Error('TMDB returned invalid series credits.');
  return tmdbCastMembers(data.cast);
}

function tmdbTitle(details: JsonRecord, type: MediaType, id: string): MediaItem | undefined {
  const movie = type === 'movie';
  const name = nonBlank(movie ? details.title : details.name) ?? nonBlank(movie ? details.original_title : details.original_name);
  if (!name) return undefined;

  const released = nonBlank(movie ? details.release_date : details.first_air_date);
  const duration = movie ? details.runtime : Array.isArray(details.episode_run_time) ? details.episode_run_time.find(positiveInteger) : undefined;
  const credits = record(details.credits);
  const castMembers = tmdbCastMembers(credits?.cast);
  const crew = rows(credits?.crew);
  const director = crew.filter(person => person.job === 'Director').flatMap(person => nonBlank(person.name) ?? []);
  const writer = crew.filter(person => person.job === 'Writer' || person.job === 'Screenplay')
    .flatMap(person => nonBlank(person.name) ?? []);
  const genres = rows(details.genres).flatMap(genre => nonBlank(genre.name) ?? []).slice(0, 4);

  return {
    id, type, name, tmdbId: positiveInteger(details.id) ? details.id : undefined,
    metadataSource: 'tmdb',
    poster: image(details.poster_path, 'w500'),
    background: image(details.backdrop_path, 'w1280'),
    textlessBackdrop: tmdbTextlessBackdrop(details),
    logo: tmdbLogo(details),
    description: nonBlank(details.overview),
    released,
    releaseInfo: released,
    year: releaseYear({ releaseInfo: released }),
    runtime: positiveInteger(duration) ? `${duration} min` : undefined,
    contentRating: tmdbCertification(details, type),
    genres: genres.length ? genres : undefined,
    cast: castMembers.length ? castMembers.map(person => person.name) : undefined,
    castMembers: castMembers.length ? castMembers : undefined,
    networks: movie ? undefined : tmdbNetworks(details.networks),
    director: director.length ? [...new Set(director)] : undefined,
    writer: writer.length ? [...new Set(writer)] : undefined,
  };
}

// Match the web Home discovery feeds and its default US watch region.
const TMDB_WATCH_REGION = 'US';
const netflixParams = { with_watch_providers: '8', watch_region: TMDB_WATCH_REGION, with_watch_monetization_types: 'flatrate', sort_by: 'popularity.desc' };
export const TMDB_HOME_FEEDS = [
  { key: 'trending-movies', sectionName: 'Trending movies', path: 'trending/movie/week', type: 'movie' },
  { key: 'trending-series', sectionName: 'Trending TV shows', path: 'trending/tv/week', type: 'series' },
  { key: 'netflix-movies', sectionName: 'Popular on Netflix • Movies • US', path: 'discover/movie', type: 'movie', params: netflixParams },
  { key: 'netflix-series', sectionName: 'Popular on Netflix • TV Shows • US', path: 'discover/tv', type: 'series', params: netflixParams },
  { key: 'top-rated-movies', sectionName: 'Top-rated movies', path: 'movie/top_rated', type: 'movie' },
  { key: 'top-rated-series', sectionName: 'Top-rated TV shows', path: 'tv/top_rated', type: 'series' },
] as const;

type TMDBHomeFeed = typeof TMDB_HOME_FEEDS[number];

async function resolveTMDBCatalogItem(candidate: JsonRecord, type: MediaType, token: string, signal?: AbortSignal): Promise<MediaItem | undefined> {
  if (!positiveInteger(candidate.id)) return undefined;
  const external = await requestJson('TMDB', `${TMDB}/${type === 'movie' ? 'movie' : 'tv'}/${candidate.id}/external_ids`, { parent: signal, token });
  if (external?.id !== candidate.id || !validMediaId(external.imdb_id)) return undefined;
  return tmdbTitle(candidate, type, external.imdb_id);
}

/** The hero uses the same dedicated watch-availability feeds as the web, not
 * the trending or Netflix-only catalog rails. Keep the original popularity
 * order and resolve only the identities needed for the six featured slots. */
export async function loadTMDBHomeHero(token: string, signal?: AbortSignal, today = new Date().toISOString().slice(0, 10)): Promise<MediaItem[]> {
  const types = ['movie', 'series'] as const;
  const results = await Promise.allSettled(types.map(async type => {
    const movie = type === 'movie';
    const params = new URLSearchParams({
      language: 'en-US',
      include_adult: 'false',
      watch_region: TMDB_WATCH_REGION,
      with_watch_monetization_types: 'flatrate|free|ads',
      sort_by: 'popularity.desc',
      'vote_count.gte': '30',
      [movie ? 'primary_release_date.lte' : 'first_air_date.lte']: today,
    });
    const data = await requestJson('TMDB', `${TMDB}/discover/${movie ? 'movie' : 'tv'}?${params}`, { parent: signal, token });
    if (!Array.isArray(data?.results)) throw new Error('TMDB returned an invalid featured catalog.');
    const seen = new Set<number>();
    const candidates = rows(data.results).filter(candidate => {
      if (candidate.adult === true || !positiveInteger(candidate.id) || seen.has(candidate.id)
        || typeof candidate.vote_count !== 'number' || candidate.vote_count < 30
        || !hasPremiered({ released: nonBlank(movie ? candidate.release_date : candidate.first_air_date) }, today)
        || !image(candidate.backdrop_path, 'w1280')
        || !(nonBlank(movie ? candidate.title : candidate.name) ?? nonBlank(movie ? candidate.original_title : candidate.original_name))) return false;
      seen.add(candidate.id);
      return true;
    });
    return { type, candidates, cursor: 0, mediaItems: [] as MediaItem[] };
  }));
  if (signal?.aborted) throw new Error('TMDB request was cancelled.');
  const queues = results.flatMap(result => result.status === 'fulfilled' ? [result.value] : []);
  let failures = results.some(result => result.status === 'rejected');

  async function fill(queue: typeof queues[number], target: number) {
    const seen = new Set(queue.mediaItems.map(item => item.id));
    while (!signal?.aborted && queue.mediaItems.length < target && queue.cursor < queue.candidates.length) {
      const count = Math.min(3, target - queue.mediaItems.length);
      const batch = queue.candidates.slice(queue.cursor, queue.cursor + count);
      queue.cursor += batch.length;
      const resolved = await Promise.allSettled(batch.map(candidate => resolveTMDBCatalogItem(candidate, queue.type, token, signal)));
      for (const result of resolved) {
        if (result.status === 'rejected') { failures = true; continue; }
        const item = result.value;
        if (!item || seen.has(item.id)) continue;
        seen.add(item.id);
        queue.mediaItems.push(item);
      }
    }
  }

  // Three movies and three TV shows when both feeds have enough candidates.
  // If one feed is short or unavailable, fill the remaining slots from the other.
  await Promise.all(queues.map(queue => fill(queue, HOME_HERO_ITEM_LIMIT / 2)));
  for (const queue of queues) {
    const remaining = HOME_HERO_ITEM_LIMIT - queues.reduce((total, entry) => total + entry.mediaItems.length, 0);
    if (remaining <= 0) break;
    await fill(queue, queue.mediaItems.length + remaining);
  }
  if (signal?.aborted) throw new Error('TMDB request was cancelled.');
  const featured = selectFeatured(queues);
  if (!featured.length && failures) throw new Error('TMDB featured titles are unavailable. Try again.');
  return featured;
}

/** Resolve a discovery item to its IMDb identity before it can open native
 * details or request Stremio streams. Each rail has two workers, so six
 * independently loading rails never launch more than twelve identity lookups. */
export async function loadTMDBHomeRow(feed: TMDBHomeFeed, token: string, signal?: AbortSignal, onFirstBatch?: (section: HomeSection) => void): Promise<HomeSection> {
  const params = new URLSearchParams({ language: 'en-US', include_adult: 'false', ...('params' in feed ? feed.params : {}) });
  const data = await requestJson('TMDB', `${TMDB}/${feed.path}?${params}`, { parent: signal, token });
  if (!Array.isArray(data?.results)) throw new Error('TMDB returned an invalid catalog.');
  const candidates = rows(data.results).filter(item => item.adult !== true && positiveInteger(item.id)).slice(0, 20);
  const items: (MediaItem | undefined)[] = Array(candidates.length);
  const ids = new Map<number, Promise<MediaItem | undefined>>();
  const firstBatch = Math.min(4, candidates.length);
  let settledFirstBatch = 0;
  const sectionFor = (values: readonly (MediaItem | undefined)[]): HomeSection => {
    const seen = new Set<string>();
    const mediaItems = values.flatMap(item => {
      if (!item || seen.has(item.id)) return [];
      seen.add(item.id);
      return [item];
    });
    return { key: `tmdb-${feed.key}`, sectionName: feed.sectionName, mediaItems };
  };
  let next = 0;
  let failures = 0;
  await Promise.all(Array.from({ length: Math.min(2, candidates.length) }, async () => {
    while (!signal?.aborted && next < candidates.length) {
      const index = next++;
      const candidate = candidates[index];
      const id = candidate.id as number;
      try {
        let lookup = ids.get(id);
        if (!lookup) {
          lookup = resolveTMDBCatalogItem(candidate, feed.type, token, signal);
          ids.set(id, lookup);
        }
        items[index] = await lookup;
      } catch { failures++; }
      finally {
        if (index < firstBatch && ++settledFirstBatch === firstBatch && !signal?.aborted && onFirstBatch) {
          const section = sectionFor(items.slice(0, firstBatch));
          if (section.mediaItems.length) onFirstBatch(section);
        }
      }
    }
  }));
  if (signal?.aborted) throw new Error('TMDB request was cancelled.');
  const section = sectionFor(items);
  if (!section.mediaItems.length && failures) throw new Error('Could not resolve TMDB titles. Try again.');
  return section;
}

/** Resolve the same provider ranking as discovery to native IMDb route
 * identities. Movies and shows call this independently on Search. */
export async function searchTMDBTitles(type: MediaType, query: string, token: string, signal?: AbortSignal, onResults?: (items: MediaItem[]) => void): Promise<MediaItem[]> {
  const mediaType = type === 'movie' ? 'movie' : 'tv';
  const params = new URLSearchParams({ query, language: 'en-US', include_adult: 'false' });
  const data = await requestJson('TMDB', `${TMDB}/search/${mediaType}?${params}`, { parent: signal, token });
  if (!Array.isArray(data?.results)) throw new Error('TMDB returned invalid search results.');
  const candidates = [...new Map(rows(data.results).filter(candidate => candidate.adult !== true && positiveInteger(candidate.id))
    .map(candidate => [candidate.id, candidate])).values()].slice(0, 20);
  const results: (MediaItem | undefined)[] = new Array(candidates.length);
  const snapshot = () => [...new Map(results.filter((item): item is MediaItem => !!item).map(item => [item.id, item])).values()];
  let next = 0;
  let failures = 0;
  await Promise.all(Array.from({ length: Math.min(6, candidates.length) }, async () => {
    while (next < candidates.length && !signal?.aborted) {
      const index = next++;
      try {
        results[index] = await resolveTMDBCatalogItem(candidates[index], type, token, signal);
        if (results[index] && !signal?.aborted) onResults?.(snapshot());
      } catch { failures++; }
    }
  }));
  if (signal?.aborted) throw new Error('Search cancelled');
  const items = snapshot();
  if (!items.length && failures) throw new Error('Could not resolve TMDB titles. Try again.');
  return items;
}

type RelatedTitle = Pick<MediaItem, 'type' | 'id' | 'tmdbId'>;
export type MovieCollection = { name: string; parts: { item: MediaItem; backdrop?: string }[] };

async function tmdbIdForRelatedTitle(title: RelatedTitle, token: string, signal?: AbortSignal) {
  if (positiveInteger(title.tmdbId)) return title.tmdbId;
  if (!validMediaId(title.id)) return undefined;
  const data = await requestJson('TMDB', `${TMDB}/find/${title.id}?external_source=imdb_id&language=en-US`, { parent: signal, token });
  const result = rows(title.type === 'movie' ? data?.movie_results : data?.tv_results)
    .find(candidate => positiveInteger(candidate.id));
  return positiveInteger(result?.id) ? result.id : undefined;
}

function relatedCandidates(value: unknown, current: number) {
  const seen = new Set<number>();
  return rows(value).filter(candidate => {
    if (candidate.adult === true || !positiveInteger(candidate.id) || candidate.id === current || seen.has(candidate.id)) return false;
    seen.add(candidate.id);
    return true;
  });
}

/** TMDB returns numeric IDs in discovery responses. As on Home, only
 * resolved IMDb identities can open native detail or playback routes. */
export async function loadTMDBRecommendations(title: RelatedTitle, token: string, signal?: AbortSignal, limit = 12): Promise<MediaItem[]> {
  const tmdbId = await tmdbIdForRelatedTitle(title, token, signal);
  if (!tmdbId) return [];
  const data = await requestJson('TMDB', `${TMDB}/${title.type === 'movie' ? 'movie' : 'tv'}/${tmdbId}/recommendations?language=en-US`, { parent: signal, token });
  if (!Array.isArray(data?.results)) throw new Error('TMDB returned invalid recommendations.');
  const candidates = relatedCandidates(data.results, tmdbId);
  const seen = new Set<string>([title.id]);
  const items: MediaItem[] = [];
  // Work in ranked batches so unavailable identities do not displace
  // later valid recommendations or start an unbounded request fan-out.
  for (let cursor = 0; cursor < candidates.length && items.length < limit; cursor += 4) {
    const settled = await Promise.allSettled(candidates.slice(cursor, cursor + 4).map(candidate => resolveTMDBCatalogItem(candidate, title.type, token, signal)));
    if (signal?.aborted) throw new Error('TMDB request was cancelled.');
    for (const result of settled) {
      const item = result.status === 'fulfilled' ? result.value : undefined;
      if (item && !seen.has(item.id)) { seen.add(item.id); items.push(item); }
    }
  }
  return items.slice(0, limit);
}

function rankedEnglishBackdrop(value: unknown) {
  const score = (value: unknown) => typeof value === 'number' && Number.isFinite(value) ? value : 0;
  return image(rows(value)
    .filter(row => row.iso_639_1 === 'en' && image(row.file_path, 'w780'))
    .sort((a, b) => score(b.vote_average) - score(a.vote_average)
      || score(b.vote_count) - score(a.vote_count) || score(b.width) - score(a.width))[0]?.file_path, 'w780');
}

/** Match the web collection rail: exclude the current movie, sort by release
 * date, and prefer ranked English backdrops over ordinary landscape art. */
export async function loadTMDBMovieCollection(title: RelatedTitle, token: string, signal?: AbortSignal): Promise<MovieCollection | null> {
  if (title.type !== 'movie') return null;
  const tmdbId = await tmdbIdForRelatedTitle(title, token, signal);
  if (!tmdbId) return null;
  const movie = await requestJson('TMDB', `${TMDB}/movie/${tmdbId}?language=en-US`, { parent: signal, token });
  const collectionId = record(movie?.belongs_to_collection)?.id;
  if (movie?.id !== tmdbId || !positiveInteger(collectionId)) return null;
  const collection = await requestJson('TMDB', `${TMDB}/collection/${collectionId}?language=en-US`, { parent: signal, token });
  const name = nonBlank(collection?.name);
  if (!name || collection?.id !== collectionId || !Array.isArray(collection.parts)) return null;
  const candidates = relatedCandidates(collection.parts, tmdbId)
    .sort((a, b) => (nonBlank(a.release_date) ?? '9999').localeCompare(nonBlank(b.release_date) ?? '9999'));
  const seen = new Set<string>([title.id]);
  const parts: MovieCollection['parts'] = [];
  for (let cursor = 0; cursor < candidates.length; cursor += 4) {
    const settled = await Promise.allSettled(candidates.slice(cursor, cursor + 4).map(async candidate => {
      const item = await resolveTMDBCatalogItem(candidate, 'movie', token, signal);
      if (!item || item.id === title.id) return undefined;
      // An unavailable art list should not hide the movie itself.
      const artwork = await requestJson('TMDB', `${TMDB}/movie/${candidate.id}/images?include_image_language=en,null`, { parent: signal, token }).catch(() => undefined);
      return { item, backdrop: rankedEnglishBackdrop(artwork?.backdrops) };
    }));
    if (signal?.aborted) throw new Error('TMDB request was cancelled.');
    for (const result of settled) {
      const part = result.status === 'fulfilled' ? result.value : undefined;
      if (part && !seen.has(part.item.id)) { seen.add(part.item.id); parts.push(part); }
    }
  }
  return parts.length ? { name, parts } : null;
}

/** Resolve add-on catalog metadata with one public TMDB lookup. Preserve the
 * IMDb route ID and avoid requesting full credits and artwork for every card. */
export async function loadTMDBCatalogTitle(type: MediaType, id: string, token: string, signal?: AbortSignal): Promise<MediaItem | undefined> {
  if (!validMediaId(id)) return undefined;
  const data = await requestJson('TMDB', `${TMDB}/find/${id}?external_source=imdb_id&language=en-US`, { parent: signal, token });
  const result = rows(type === 'movie' ? data?.movie_results : data?.tv_results).find(item => positiveInteger(item.id));
  return result ? tmdbTitle(result, type, id) : undefined;
}

/** A low-cost recovery path for an unavailable IMDb poster. */
export async function loadTMDBPoster(type: MediaType, id: string, token: string, signal?: AbortSignal): Promise<string | undefined> {
  if (!validMediaId(id)) return undefined;
  const data = await requestJson('TMDB', `${TMDB}/find/${id}?external_source=imdb_id`, { parent: signal, token });
  const result = rows(type === 'movie' ? data?.movie_results : data?.tv_results).find(item => item.adult !== true && positiveInteger(item.id));
  return image(result?.poster_path, 'w500');
}

export async function loadTMDBTitle(type: MediaType, id: string, token: string, signal?: AbortSignal): Promise<MediaItem | undefined> {
  if (!validMediaId(id)) return undefined;
  const movie = type === 'movie';
  const started = performance.now();
  const find = await requestJson('TMDB', `${TMDB}/find/${id}?external_source=imdb_id`, { parent: signal, token });
  const match = rows(movie ? find?.movie_results : find?.tv_results).find(item => positiveInteger(item.id));
  if (!match) return undefined;

  const params = new URLSearchParams({
    language: 'en-US',
    append_to_response: `credits,images,external_ids,${movie ? 'release_dates' : 'content_ratings'}`,
    include_image_language: 'en,null',
  });
  const details = await requestJson('TMDB', `${TMDB}/${movie ? 'movie' : 'tv'}/${match.id}?${params}`, {
    parent: signal, token, timeoutMs: REQUEST_TIMEOUT - (performance.now() - started),
  });
  if (!details || details.id !== match.id) return undefined;
  const imdb = nonBlank(details.imdb_id) ?? nonBlank(record(details.external_ids)?.imdb_id);
  if (imdb && imdb !== id) return undefined;
  return tmdbTitle(details, type, id);
}

export type TMDBEpisodeFacts = Record<number, { runtime?: string; rating?: string }>;

/** One request for the selected season, never one request per episode card. */
export async function loadTMDBSeasonFacts(tmdbId: number, season: number, token: string, signal?: AbortSignal): Promise<TMDBEpisodeFacts> {
  if (!positiveInteger(tmdbId) || !Number.isSafeInteger(season) || season < 0) return {};
  const data = await requestJson('TMDB', `${TMDB}/tv/${tmdbId}/season/${season}?language=en-US`, { parent: signal, token });
  if (data?.season_number !== season || !Array.isArray(data.episodes)) throw new Error('TMDB returned an invalid season.');
  return Object.fromEntries(rows(data.episodes).flatMap(episode => {
    if (episode.season_number !== season || !positiveInteger(episode.episode_number)) return [];
    const runtime = positiveInteger(episode.runtime) ? `${episode.runtime} min` : undefined;
    const rating = positiveInteger(episode.vote_count) ? normalizeRating(episode.vote_average) : undefined;
    return [[episode.episode_number, { runtime, rating }]];
  }));
}

export async function loadRottenTomatoesRating(type: MediaType, id: string, key: string, signal?: AbortSignal): Promise<number | undefined> {
  if (!validMediaId(id)) return undefined;
  const mediaType = type === 'movie' ? 'movie' : 'show';
  const params = new URLSearchParams({ apikey: key });
  const data = await requestJson('MDBList', `${MDBLIST}/imdb/${mediaType}/${id}?${params}`, { parent: signal }).catch(error => {
    if (error instanceof ProviderResponseError && error.status === 404) return undefined;
    throw error;
  });
  if (data?.type !== mediaType || record(data.ids)?.imdb !== id) return undefined;
  const score = rows(data.ratings).find(rating => rating.source === 'tomatoes')?.value;
  return typeof score === 'number' && Number.isInteger(score) && score >= 0 && score <= 100 ? score : undefined;
}
