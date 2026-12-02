import { queryOptions, type QueryClient } from '@tanstack/react-query';
import { mergeTitleDetails } from './detail-presentation';
import { loadTitle } from './home-api';
import { mediaKey, validMediaId, type MediaItem, type MediaType } from './home-catalog';

const MINUTE = 60 * 1000;

// Share the same keys between hero, search, prefetch and detail.
export function titleSummaryKey(type: MediaType, id: string) {
  return ['title-summary', type, id] as const;
}

export type TitleMetadataSource = { titleRevision: number; tmdbToken?: string };

export function titleQueryOptions(type: MediaType, id: string, source?: TitleMetadataSource) {
  return queryOptions({
    queryKey: ['title', type, id, source?.titleRevision ?? 0] as const,
    queryFn: ({ signal }) => loadTitle(type, id, signal, source?.tmdbToken),
    staleTime: 5 * MINUTE,
    gcTime: 15 * MINUTE,
    retry: false,
  });
}

export function rememberTitleSummary(client: QueryClient, item: MediaItem) {
  if (!validMediaId(item.id)) return;
  client.setQueryData<MediaItem>(titleSummaryKey(item.type, item.id), previous => !!previous?.addonMetadata !== !!item.addonMetadata ? item : mergeTitleDetails(previous, item));
}

export function selectPrefetchTitles(items: readonly MediaItem[], limit: number): MediaItem[] {
  const seen = new Set<string>();
  const result: MediaItem[] = [];
  for (const item of items) {
    const key = mediaKey(item);
    if (result.length >= limit) break;
    if (!validMediaId(item.id) || seen.has(key)) continue;
    seen.add(key);
    result.push(item);
  }
  return result;
}

/** Share a small background queue across tabs. Unmounted callers can remove
 * their pending work, but started work can still benefit the detail route. */
export function createPrefetchScheduler<T>(keyFor: (item: T) => string, run: (item: T) => Promise<void>, concurrency = 2, priorityFor: (item: T) => number = () => 0) {
  const pending = new Map<string, { item: T; users: number }>();
  const running = new Set<string>();

  function pump() {
    while (running.size < concurrency && pending.size) {
      // Preserve FIFO for equal priorities, but let newly discovered hero
      // artwork run before lower-priority catalog work that has not started.
      let next = pending.entries().next().value!;
      for (const entry of pending) {
        if (priorityFor(entry[1].item) > priorityFor(next[1].item)) next = entry;
      }
      const [key, { item }] = next;
      pending.delete(key);
      running.add(key);
      void Promise.resolve().then(() => run(item)).catch(() => {}).finally(() => {
        running.delete(key);
        pump();
      });
    }
  }

  return (items: readonly T[]) => {
    const entries = new Map<string, { item: T; users: number }>();
    for (const item of items) {
      const key = keyFor(item);
      if (running.has(key) || entries.has(key)) continue;
      const entry = pending.get(key) ?? { item, users: 0 };
      entry.users++;
      pending.set(key, entry);
      entries.set(key, entry);
    }
    pump();
    return () => {
      for (const [key, entry] of entries) {
        if (pending.get(key) === entry && --entry.users === 0) pending.delete(key);
      }
    };
  };
}
