import type { QueryClient, QueryKey } from '@tanstack/react-query';

export const HOME_CACHE_MAX_AGE = 7 * 24 * 60 * 60 * 1000;
export const HOME_CACHE_PUBLIC_KEY = 'navigator.home.public.v1';
export const HOME_CACHE_ACCOUNT_KEY = 'navigator.home.account.v1';
const MAX_TITLE_ENTRIES = 32;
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
  if (key[0] === 'title') return titleRevision === undefined || key[3] === titleRevision;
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
    case 'title': return data.id === entry.key[2] && data.type === entry.key[1];
    default: return false;
  }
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
    let titles = 0;
    let size = 2;
    // Catalog and hero entries take priority over recent title details.
    const queries = client.getQueryCache().getAll().slice().sort((a, b) =>
      Number(a.queryKey[0] === 'title') - Number(b.queryKey[0] === 'title') || b.state.dataUpdatedAt - a.state.dataUpdatedAt);
    for (const query of queries) {
      if (!eligible(query.queryKey, getRevision()) || query.state.data === undefined || query.state.dataUpdatedAt <= now - HOME_CACHE_MAX_AGE) continue;
      if (query.queryKey[0] === 'title' && titles >= MAX_TITLE_ENTRIES) continue;
      const entry = { key: query.queryKey, data: query.state.data, updatedAt: query.state.dataUpdatedAt };
      if (!validData(entry)) continue;
      const length = JSON.stringify(entry).length + 1;
      if (length > MAX_ENTRY_CHARS || size + length > MAX_CACHE_CHARS) continue;
      size += length;
      entries.push(entry);
      if (query.queryKey[0] === 'title') titles++;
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

type AccountCache = { scope: string; updatedAt: number; resume?: unknown; addons?: unknown };
export async function readAccountHome(storage: HomeCacheStorage, scope: string | null, now = Date.now()): Promise<AccountCache | undefined> {
  if (!scope) return;
  try {
    const data = JSON.parse(await storage.getItem(HOME_CACHE_ACCOUNT_KEY) ?? 'null') as AccountCache | null;
    if (data?.scope === scope && Number.isFinite(data.updatedAt) && data.updatedAt > now - HOME_CACHE_MAX_AGE
      && data.updatedAt <= now + 60_000) return {
        scope, updatedAt: data.updatedAt,
        resume: Array.isArray(data.resume) ? data.resume : undefined,
        addons: Array.isArray(data.addons) ? data.addons : undefined,
      };
  } catch { /* Cache is optional. */ }
}

export function createAccountHomeCache(storage: HomeCacheStorage, getScope: () => Promise<string | null>) {
  let writes = Promise.resolve();
  return {
    async read() { return readAccountHome(storage, await getScope()); },
    async store(scope: string | null, field: 'resume' | 'addons', data: unknown) {
      if (!scope) return;
      const op = writes.catch(() => {}).then(async () => {
        if (await getScope() !== scope) return;
        const old = await readAccountHome(storage, scope);
        await storage.setItem(HOME_CACHE_ACCOUNT_KEY, JSON.stringify({ ...old, scope, updatedAt: Date.now(), [field]: data }));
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
