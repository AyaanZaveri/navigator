import { useQueryClient } from '@tanstack/react-query';
import { useEffect } from 'react';
import { Platform } from 'react-native';
import { artworkCandidates } from './artwork-quality';
import { episodeCardLayout } from './episode-card';
import { episodeGlassGeometry } from './episode-glass';
import type { MediaEpisode } from './home-catalog';
import { nativeArtworkAvailable, nativeArtworkQueryOptions } from './native-artwork';
import { nativeArtworkSpec } from './native-artwork-spec';

const LEADING_CARD_LIMIT = 2;

/** Begin just the leading glass rasters after the destination's first layout.
 * A mounted card uses the same query and joins the work already in progress. */
export function useEpisodeGlassPrefetch(episodes: readonly MediaEpisode[], fallback: string | undefined, availableWidth: number, fontScale: number, enabled: boolean) {
  const client = useQueryClient();
  const layout = episodeCardLayout(availableWidth, fontScale);
  const height = layout.artworkHeight + layout.copyHeight;
  const imageEnd = episodeGlassGeometry(layout.imageHeight, height);
  const spec = nativeArtworkSpec({ width: layout.width, height, imageEnd, quality: 'episode', platform: Platform.OS });
  const sources = [...new Set(episodes.slice(0, LEADING_CARD_LIMIT).flatMap(episode => artworkCandidates([episode.thumbnail, fallback], 'episode').slice(0, 1)))];
  const signature = JSON.stringify([sources, spec]);
  useEffect(() => {
    if (!enabled || !nativeArtworkAvailable()) return;
    const [uris, geometry] = JSON.parse(signature) as [string[], typeof spec];
    let cancelled = false;
    // Native rendering is already serialized. Avoid filling that queue with
    // an entire season. Cancel not-yet-started work on a route/season change.
    void (async () => {
      for (const uri of uris) {
        if (cancelled) return;
        await client.prefetchQuery(nativeArtworkQueryOptions(uri, geometry));
      }
    })();
    return () => { cancelled = true; };
  }, [client, enabled, signature]);
}
