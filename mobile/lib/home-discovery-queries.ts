import { queryOptions, type QueryClient } from '@tanstack/react-query';
import { loadHome } from './home-api';
import type { HomeSection } from './home-catalog';
import { loadTMDBHomeRow, TMDB_HOME_FEEDS } from './metadata-api';

// Home and Search share these options, including the persisted catalog keys.
export function homeDiscoveryOptions() {
  return queryOptions({
    queryKey: ['home-discovery', 'featured-v1'] as const,
    queryFn: ({ signal }) => loadHome(signal),
    staleTime: 5 * 60 * 1000,
    retry: 2,
    retryDelay: attempt => Math.min(1000 * 2 ** attempt, 4000),
  });
}

export function homeTMDBRowOptions(client: QueryClient, titleRevision: number, feed: typeof TMDB_HOME_FEEDS[number], token?: string) {
  const queryKey = ['home-tmdb', titleRevision, feed.key] as const;
  return queryOptions({
    queryKey,
    queryFn: ({ signal }) => {
      const cached = client.getQueryData<HomeSection>(queryKey);
      return loadTMDBHomeRow(feed, token!, signal, cached?.mediaItems.length ? undefined : section => {
        if (!signal.aborted) client.setQueryData(queryKey, section);
      });
    },
    enabled: !!token,
    staleTime: 5 * 60 * 1000,
    retry: false,
  });
}
