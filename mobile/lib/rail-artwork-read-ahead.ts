import { Image } from 'expo-image';
import { useCallback, useEffect, useLayoutEffect, useRef } from 'react';
import type { ViewToken } from 'react-native';
import { warmArtworkSource } from './artwork-prefetch';
import { createPrefetchScheduler } from './title-cache-core';
import { railReadAheadIndices } from './list-render-policy';

// Share a small disk-only read-ahead budget across all horizontal rails.
// Do not decode entire catalogs into memory or initiate work on every frame.
const enqueue = createPrefetchScheduler<string>(uri => uri, async uri => {
  if (!(await Image.getCachePathAsync(uri))) await warmArtworkSource(uri);
}, 2);

export function useRailArtworkReadAhead<T>(items: readonly T[], sourceFor?: (item: T) => string | undefined) {
  const latest = useRef({ items, sourceFor });
  useLayoutEffect(() => { latest.current = { items, sourceFor }; }, [items, sourceFor]);
  const cancelPending = useRef<(() => void) | undefined>(undefined);
  const viewabilityConfig = useRef({ itemVisiblePercentThreshold: 25, waitForInteraction: true }).current;
  useEffect(() => () => cancelPending.current?.(), []);
  const onViewableItemsChanged = useCallback(({ viewableItems }: { viewableItems: ViewToken[] }) => {
    const { items, sourceFor } = latest.current;
    if (!sourceFor) return;
    const indices = viewableItems.flatMap(token => token.index == null ? [] : [token.index]);
    if (!indices.length) return;
    const urls = railReadAheadIndices(items.length, Math.min(...indices), Math.max(...indices))
      .flatMap(index => { const source = sourceFor(items[index]); return source ? [source] : []; });
    cancelPending.current?.();
    cancelPending.current = enqueue(urls);
  }, []);
  return { viewabilityConfig, onViewableItemsChanged: sourceFor ? onViewableItemsChanged : undefined };
}
