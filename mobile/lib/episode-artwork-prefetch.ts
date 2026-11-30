import { useQueryClient, type QueryClient } from '@tanstack/react-query';
import { useEffect } from 'react';
import { Platform } from 'react-native';
import { episodeArtworkSampleQueryOptions } from './artwork-brightness-query';
import { warmArtworkSource } from './artwork-prefetch';
import { episodeArtworkUrls } from './episode-card';
import type { MediaEpisode } from './home-catalog';
import { createPrefetchScheduler } from './title-cache-core';

const MINUTE = 60_000;
const CONCURRENCY = Platform.OS === 'android' ? 2 : 6;
type ArtworkJob = { uri: string; imageEnd: number; active: () => boolean };
const queues = new WeakMap<QueryClient, ReturnType<typeof createPrefetchScheduler<ArtworkJob>>>();

function prefetchSeason(client: QueryClient, urls: readonly string[], imageEnd: number) {
  let active = true;
  let queue = queues.get(client);
  if (!queue) {
    queue = createPrefetchScheduler(job => job.uri + ':' + job.imageEnd, async ({ uri, imageEnd, active }) => {
      if (!active()) return;
      // Warm the original disk asset used by the sharp artwork layer.
      // Do not retain a native ImageRef for every episode in a long season.
      await client.fetchQuery({
        queryKey: ['episode-artwork', uri],
        queryFn: async () => {
          if (!(await warmArtworkSource(uri))) throw new Error('Episode artwork unavailable');
          return true;
        },
        staleTime: 10 * MINUTE,
        gcTime: 10 * MINUTE,
        retry: false,
      });
      if (active()) await client.prefetchQuery(episodeArtworkSampleQueryOptions(uri, imageEnd));
    }, CONCURRENCY);
    queues.set(client, queue);
  }
  const cancel = queue(urls.map(uri => ({ uri, imageEnd, active: () => active })));
  return () => {
    active = false;
    cancel();
    const sources = new Set(urls);
    const key = episodeArtworkSampleQueryOptions(undefined, imageEnd).queryKey[0];
    void client.cancelQueries({ queryKey: [key], type: 'inactive',
      predicate: query => query.queryKey[2] === imageEnd && sources.has(String(query.queryKey[1])) });
  };
}

/** Start before the rail mounts, and fetch the whole selected season without
 * tying network work to its virtualized cells. Season changes remove old
 * pending jobs; completed cache entries are shared on subsequent visits. */
export function useEpisodeArtworkPrefetch(episodes: readonly MediaEpisode[], fallback: string | undefined, enabled: boolean, imageEnd: number) {
  const client = useQueryClient();
  const signature = JSON.stringify(episodeArtworkUrls(episodes, fallback));
  useEffect(() => {
    if (!enabled) return;
    const urls: string[] = JSON.parse(signature);
    return prefetchSeason(client, urls, imageEnd);
  }, [client, signature, enabled, imageEnd]);
}
