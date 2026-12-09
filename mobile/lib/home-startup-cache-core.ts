import type { QueryClient, QueryKey } from '@tanstack/react-query';
import { artworkUrl, validMediaId, type MediaItem, type MediaType } from './home-catalog';
import { mergeSameSource } from './detail-presentation';

export const HOME_CACHE_MAX_AGE = 7 * 24 * 60 * 60 * 1000;
export const HOME_CACHE_PUBLIC_KEY = 'navigator.home.public.v1';
export const HOME_CACHE_ACCOUNT_KEY = 'navigator.home.account.v1';
const MAX_TITLE_ENTRIES = 32;
const MAX_ARTWORK_ENTRIES = 96;
const MAX_ENTRY_CHARS = 96 * 1024;
// Stay well below Android AsyncStorage single-row limits even with Unicode.
const MAX_CACHE_CHARS = 400_000;

export type HomeCacheStorage = {
  getItem(key: string): Promise<string | null>;
  setItem(key: string, value: string): Promise<void>;
  removeItem(key: string): Promise<void>;
};
type Entry = { key: QueryKey; data: unknown; updatedAt: number };

function eligible(key: QueryKey, titleRevision?: number) {
  if (key[0] === 'home-discovery') return true;
  if (key[0] === 'home-tmdb' || key[0] === 'home-tmdb-hero') return titleRevision === undefined || key[1] === titleRevision;
  if (key[0] === 'title' || key[0] === 'title-artwork') return titleRevision === undefined || key[3] === titleRevision;
  return false;
}

function validEntry(entry: unknown, now: number): entry is Entry {
  if (!entry || typeof entry !== 'object') return false;
  const value = entry as Entry;
  return Array.isArray(value.key) && value.data !== undefined && Number.isFinite(value.updatedAt)
    && value.updatedAt > now - HOME_CACHE_MAX_AGE && value.updatedAt <= now + 60_000;
}

function validData(entry: Entry) {
  const data = entry.data as { sections?: unknown; featured?: unknown; mediaItems?: unknown; id?: unknown; type?: unknown } | null;
  if (!data || typeof data !== 'object') return false;
  switch (entry.key[0]) {
    case 'home-discovery': return Array.isArray(data.sections) && Array.isArray(data.featured);
    case 'home-tmdb-hero': return Array.isArray(data);
    case 'home-tmdb': return Array.isArray(data.mediaItems);
    case 'title':
    case 'title-artwork': return data.id === entry.key[2] && data.type === entry.key[1];
    default: return false;
  }
}

export function titleArtworkKey(type: MediaType, id: string, revision: number) {
  return ['title-artwork', type, id, revision] as const;
}

/** A title can have thousands of episodes and exceed the detail cache
 * budget. Keep its small artwork identity independently so every resumed
 * title and featured slide can render the intended artwork at startup. */
export function titleArtworkSummary(item: MediaItem): MediaItem | undefined {
  if (!validMediaId(item.id) || !item.name || (item.type !== 'movie' && item.type !== 'series')) return;
  const { id, type, name, tmdbId, metadataSource, addonMetadata, year, genres, contentRating, description, releaseInfo, released } = item;
  return {
    id, type, name, tmdbId, metadataSource, addonMetadata, year, genres, contentRating, description, releaseInfo, released,
    background: artworkUrl(item.background), poster: artworkUrl(item.poster),
    logo: artworkUrl(item.logo), textlessBackdrop: artworkUrl(item.textlessBackdrop),
  };
}

export async function restorePublicHome(client: QueryClient, storage: HomeCacheStorage, titleRevision: number, now = Date.now()) {
  try {
    const entries: unknown = JSON.parse(await storage.getItem(HOME_CACHE_PUBLIC_KEY) ?? '[]');
    if (!Array.isArray(entries)) return;
    for (const entry of entries) {
      if (!validEntry(entry, now) || !eligible(entry.key, titleRevision) || !validData(entry)) continue;
      if (client.getQueryData(entry.key) !== undefined) continue;
      client.setQueryData(entry.key, entry.data, { updatedAt: entry.updatedAt });
      // Preserve the actual timestamp. Query staleTime controls refresh,
      // so restarting twice in a minute does not trigger every catalog again.
    }
  } catch { /* A missing or damaged cache must never block startup. */ }
}

export function persistPublicHome(client: QueryClient, storage: HomeCacheStorage, getRevision: () => number) {
  let timer: ReturnType<typeof setTimeout> | undefined;
  let writes = Promise.resolve();
  const flush = () => {
    if (timer) clearTimeout(timer);
    timer = undefined;
    const now = Date.now();
    const entries: Entry[] = [];
    let size = 2;
    let titles = 0;
    const revision = getRevision();
    const queries = client.getQueryCache().getAll().slice().sort((a, b) => b.state.dataUpdatedAt - a.state.dataUpdatedAt);
    const valid = queries.flatMap(query => {
      if (!eligible(query.queryKey, revision) || query.state.data === undefined || query.state.dataUpdatedAt <= now - HOME_CACHE_MAX_AGE) return [];
      const entry = { key: query.queryKey, data: query.state.data, updatedAt: query.state.dataUpdatedAt };
      return validData(entry) ? [entry] : [];
    });
    const add = (entry: Entry) => {
      const length = JSON.stringify(entry).length + 1;
      if (length > MAX_ENTRY_CHARS || size + length > MAX_CACHE_CHARS) return false;
      size += length;
      entries.push(entry);
      return true;
    };
    // Catalogs first, then compact artwork for ALL recent titles, then full
    // detail entries if there is still room. Never let a large TV season
    // evict the resume or hero artwork metadata needed at startup.
    for (const entry of valid) {
      if (entry.key[0] !== 'title' && entry.key[0] !== 'title-artwork') add(entry);
    }
    const artwork = new Map<string, Entry>();
    // Prefer an already merged compact entry when timestamps tie. Merge
    // missing fields from older successful data so a transient provider miss
    // cannot discard known logo/backdrop URLs. Data from another source is
    // never merged in: the newest source wins.
    const artworkEntries = valid.slice().sort((a, b) => b.updatedAt - a.updatedAt ||
      Number(b.key[0] === 'title-artwork') - Number(a.key[0] === 'title-artwork'));
    for (const entry of artworkEntries) {
      if (entry.key[0] !== 'title' && entry.key[0] !== 'title-artwork') continue;
      const summary = titleArtworkSummary(entry.data as MediaItem);
      if (!summary) continue;
      const key = titleArtworkKey(summary.type, summary.id, revision);
      const signature = JSON.stringify(key);
      const previous = artwork.get(signature);
      if (!previous && artwork.size >= MAX_ARTWORK_ENTRIES) continue;
      artwork.set(signature, { key, data: previous ? mergeSameSource(summary, previous.data as MediaItem) : summary, updatedAt: previous?.updatedAt ?? entry.updatedAt });
    }
    for (const entry of artwork.values()) add(entry);
    for (const entry of valid) {
      if (entry.key[0] !== 'title' || titles >= MAX_TITLE_ENTRIES) continue;
      if (add(entry)) titles++;
    }
    const serialized = JSON.stringify(entries);
    writes = writes.catch(() => {}).then(() => storage.setItem(HOME_CACHE_PUBLIC_KEY, serialized)).catch(() => {});
    return writes;
  };
  const unsubscribe = client.getQueryCache().subscribe(event => {
    if (event.type !== 'updated' || event.action.type !== 'success' || !eligible(event.query.queryKey, getRevision())) return;
    if (timer) clearTimeout(timer);
    timer = setTimeout(flush, 500);
  });
  return { flush, dispose: () => { unsubscribe(); if (timer) clearTimeout(timer); } };
}

type AccountCache = { scope: string; updatedAt: number; resume?: unknown; addons?: unknown; addonsRevision?: number };
export async function readAccountHome(storage: HomeCacheStorage, scope: string | null, now = Date.now()): Promise<AccountCache | undefined> {
  if (!scope) return;
  try {
    const data = JSON.parse(await storage.getItem(HOME_CACHE_ACCOUNT_KEY) ?? 'null') as AccountCache | null;
    if (data?.scope === scope && Number.isFinite(data.updatedAt) && data.updatedAt > now - HOME_CACHE_MAX_AGE
      && data.updatedAt <= now + 60_000) return {
        scope, updatedAt: data.updatedAt,
        resume: Array.isArray(data.resume) ? data.resume : undefined,
        addons: Array.isArray(data.addons) ? data.addons : undefined, addonsRevision: data.addonsRevision,
      };
  } catch { /* Cache is optional. */ }
}

export function createAccountHomeCache(storage: HomeCacheStorage, getScope: () => Promise<string | null>) {
  let writes = Promise.resolve();
  return {
    async read() { return readAccountHome(storage, await getScope()); },
    async store(scope: string | null, field: 'resume' | 'addons', data: unknown, addonsRevision?: number) {
      if (!scope) return;
      const op = writes.catch(() => {}).then(async () => {
        if (await getScope() !== scope) return;
        const old = await readAccountHome(storage, scope);
        await storage.setItem(HOME_CACHE_ACCOUNT_KEY, JSON.stringify({ ...old, scope, updatedAt: Date.now(), [field]: data, ...(field === 'addons' ? { addonsRevision } : undefined) }));
      });
      writes = op.catch(() => {});
      await writes;
    },
    async clear() {
      const op = writes.catch(() => {}).then(() => storage.removeItem(HOME_CACHE_ACCOUNT_KEY));
      writes = op.catch(() => {});
      await writes;
    },
  };
}
