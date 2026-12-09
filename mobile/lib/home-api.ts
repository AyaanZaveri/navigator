import { parseCatalog, parseMedia, selectCinemetaFeatured, validMediaId, type HomeSection, type MediaItem, type MediaType } from './home-catalog';
import { mergeTitleDetails } from './detail-presentation';
import { loadTMDBRecommendations, loadTMDBTitle, searchTMDBTitles } from './metadata-api';

const CINEMETA = 'https://v3-cinemeta.strem.io';
const CATALOGS = 'https://cinemeta-catalogs.strem.io/top';

async function requestJson(url: string, parent?: AbortSignal): Promise<unknown> {
  const controller = new AbortController();
  const onAbort = () => controller.abort();
  if (parent?.aborted) controller.abort();
  else parent?.addEventListener('abort', onAbort, { once: true });
  const timeout = setTimeout(onAbort, 8000);
  try {
    const response = await fetch(url, { signal: controller.signal, headers: { Accept: 'application/json' } });
    if (!response.ok || !response.headers.get('content-type')?.includes('json')) throw new Error('Catalog unavailable');
    return await response.json();
  } finally {
    clearTimeout(timeout);
    parent?.removeEventListener('abort', onAbort);
  }
}

async function catalog(type: MediaType, search?: string, signal?: AbortSignal, limit = 20): Promise<MediaItem[]> {
  const path = `/catalog/${type}/top${search ? `/search=${encodeURIComponent(search)}` : ''}.json`;
  let response: { metas?: unknown };
  try {
    response = await requestJson(`${search ? CINEMETA : CATALOGS}${path}`, signal) as { metas?: unknown };
  } catch (error) {
    if (search || signal?.aborted) throw error;
    response = await requestJson(`${CINEMETA}${path}`, signal) as { metas?: unknown };
  }
  if (!Array.isArray(response?.metas)) throw new Error('Catalog unavailable');
  return parseCatalog(response.metas, type, limit).map(item => ({ ...item, metadataSource: 'cinemeta' as const }));
}

export async function loadHome(signal?: AbortSignal, today = new Date().toISOString().slice(0, 10)): Promise<{ sections: HomeSection[]; featured: MediaItem[] }> {
  const types = ['movie', 'series'] as const;
  const results = await Promise.allSettled(types.map(type => catalog(type, undefined, signal, Infinity)));
  if (signal?.aborted) throw new Error('Catalog request cancelled');
  const sections = results.flatMap((result, index) => result.status === 'fulfilled' && result.value.length ? [{
    key: `cinemeta-${types[index]}`,
    sectionName: types[index] === 'movie' ? 'Popular movies' : 'Popular TV shows',
    mediaItems: result.value,
  }] : []);
  if (!sections.length) throw new Error('No catalogs are available. Try again.');
  return { featured: selectCinemetaFeatured(sections, today), sections: sections.map(section => ({ ...section, mediaItems: section.mediaItems.slice(0, 20) })) };
}

export async function loadCinemetaTitle(type: MediaType, id: string, signal?: AbortSignal): Promise<MediaItem> {
  const response = await requestJson(`${CINEMETA}/meta/${type}/${id}.json`, signal) as { meta?: unknown } | null;
  const item = parseMedia(response?.meta, type);
  if (!item || item.id !== id) throw new Error('Title metadata is unavailable.');
  return { ...item, metadataSource: 'cinemeta' };
}

/** Loads a title from the signed-in Jellyfin library. Null means the library
 * does not have it. */
export type JellyfinTitleLoader = (type: MediaType, id: string, signal?: AbortSignal) => Promise<MediaItem | null>;

/** One title from one source. Jellyfin supplies its library titles alone;
 * a title outside the library, or a server that does not answer, uses
 * Cinemeta instead. The two are never merged. */
export async function loadTitle(type: MediaType, id: string, signal?: AbortSignal, tmdbToken?: string, jellyfin?: JellyfinTitleLoader): Promise<MediaItem> {
  if (!validMediaId(id)) throw new Error('Invalid title.');
  if (jellyfin) {
    const item = await jellyfin(type, id, signal).catch(error => {
      if (signal?.aborted) throw error;
      return null;
    });
    if (item) return item;
    return loadCinemetaTitle(type, id, signal);
  }
  if (!tmdbToken) return loadCinemetaTitle(type, id, signal);
  const [cinemeta, tmdb] = await Promise.allSettled([
    loadCinemetaTitle(type, id, signal),
    loadTMDBTitle(type, id, tmdbToken, signal),
  ]);
  if (signal?.aborted) throw new Error('Title request cancelled.');
  const cinemetaItem = cinemeta.status === 'fulfilled' ? cinemeta.value : undefined;
  const item = mergeTitleDetails(cinemetaItem, tmdb.status === 'fulfilled' ? tmdb.value : undefined);
  if (!item) throw new Error('Title metadata is unavailable.');
  const cast = [...new Set([...(item.cast ?? []), ...(cinemetaItem?.cast ?? [])])];
  return cast.length ? { ...item, cast } : item;
}

/** Use the selected discovery provider, with the same public top-catalog
 * fallback as web when recommendations are unavailable. */
export async function loadRelatedTitles(item: Pick<MediaItem, 'id' | 'type' | 'tmdbId'>, signal?: AbortSignal, tmdbToken?: string, limit = 12): Promise<MediaItem[]> {
  if (tmdbToken) {
    const recommendations = await loadTMDBRecommendations(item, tmdbToken, signal, limit).catch(() => []);
    if (signal?.aborted) throw new Error('Catalog request cancelled');
    if (recommendations.length) return recommendations;
  }
  const items = await catalog(item.type, undefined, signal, Infinity);
  return items.filter(candidate => candidate.id !== item.id).slice(0, limit);
}

export async function searchTitleType(type: MediaType, query: string, signal?: AbortSignal, tmdbToken?: string, onResults?: (items: MediaItem[]) => void): Promise<MediaItem[]> {
  const q = query.trim();
  if (!q) return [];
  return tmdbToken ? searchTMDBTitles(type, q, tmdbToken, signal, onResults) : catalog(type, q, signal);
}

export function interleaveSearchResults(movies: MediaItem[], series: MediaItem[]): MediaItem[] {
  return Array.from({ length: Math.max(movies.length, series.length) }, (_, i) => [movies[i], series[i]]).flat().filter(Boolean);
}

export async function searchTitles(query: string, signal?: AbortSignal): Promise<MediaItem[]> {
  const q = query.trim();
  if (!q) return [];
  const catalogs = await Promise.allSettled((['movie', 'series'] as const).map(type => catalog(type, q, signal)));
  if (signal?.aborted) throw new Error('Search cancelled');
  if (catalogs.every(result => result.status === 'rejected')) throw new Error('Search is unavailable');
  const [movies, series] = catalogs.map(result => result.status === 'fulfilled' ? result.value : []);
  return interleaveSearchResults(movies, series);
}
