import { queryOptions, useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query';
import { Image, type ImageRef } from 'expo-image';
import { useCallback, useEffect, useMemo } from 'react';
import { Platform } from 'react-native';
import { artworkUrl, mediaKey, validMediaId, type MediaItem, type MediaType, type MetadataSource } from './home-catalog';
import { artworkCandidates, heroArtworkCandidates, heroLogoFallback } from './artwork-quality';
import { estimateWordmarkBounds, mergeSameSource, mergeTitleDetails, titleSource, type WordmarkBounds } from './detail-presentation';
import { useMetadataSettings } from './metadata-settings';
import { stremioStreams } from './stream-session';
import { accountStatusKey } from './media-source';
import { isStoreBuild } from './distribution';
import { canonicalAddonPreview } from './addon-metadata';
import { loadRottenTomatoesRating, loadTMDBSeasonFacts, loadTMDBSeriesCast } from './metadata-api';
import { createPrefetchScheduler, expectedTitleSources, rememberTitleSummary, selectPrefetchTitles, titleQueryOptions, type TitleMetadataSource } from './title-cache-core';
import { knownJellyfinAvailability, loadJellyfinTitle } from './jellyfin-session';
import { warmArtworkSource } from './artwork-prefetch';
import { titleArtworkKey, titleArtworkSummary } from './home-startup-cache-core';
import { rememberDisplayedArtwork } from './artwork-reveal';
import { measureWordmarkBounds } from './wordmark-alpha';

export { rememberTitleSummary, titleQueryOptions, titleSummaryKey } from './title-cache-core';

const MINUTE = 60 * 1000;
const MAX_INACTIVE_LOGOS = 12;
const LOGO_KEY = ['title-logo'] as const;

function useTitleMetadataSource() {
  const { status, provider, titleRevision, tmdbToken, preferAddonMetadata } = useMetadataSettings();
  return {
    ready: status !== 'loading', titleRevision, preferAddonMetadata, provider,
    tmdbToken: provider === 'tmdb' ? tmdbToken : undefined,
    jellyfin: provider === 'jellyfin' ? loadJellyfinTitle : undefined,
  };
}

/** A summary from another source is only the title's identity. Its art and
 * facts would be replaced when the title's own metadata arrives. */
function trustedSummary(item: MediaItem | undefined, sources: readonly MetadataSource[]) {
  return item && sources.includes(titleSource(item)!) ? item : undefined;
}

export function useTitleQuery(type: MediaType, id: string, placeholderData?: MediaItem, enabled = true) {
  const source = useTitleMetadataSource();
  const client = useQueryClient();
  // The sources this title's metadata can come from. A Jellyfin library
  // without the title uses Cinemeta.
  const libraryMissing = source.provider === 'jellyfin' && knownJellyfinAvailability({ id, type }) === 'missing';
  const artSources = useMemo(() => expectedTitleSources(source.provider, source.preferAddonMetadata, libraryMissing),
    [source.provider, source.preferAddonMetadata, libraryMissing]);
  const cachedArtwork = trustedSummary(client.getQueryData<MediaItem>(titleArtworkKey(type, id, source.titleRevision)), artSources);
  const trusted = trustedSummary(placeholderData, artSources);
  const placeholder = trusted ?? (placeholderData && { id: placeholderData.id, type: placeholderData.type, name: placeholderData.name });
  // Use a persisted artwork-only summary as placeholder, not full query data:
  // details still fetch, but Home does not briefly choose different artwork.
  const select = useCallback((data: MediaItem) => cachedArtwork ? mergeSameSource(cachedArtwork, data) : data, [cachedArtwork]);
  const query = useQuery({ ...titleQueryOptions(type, id, source), enabled: enabled && source.ready && validMediaId(id),
    placeholderData: mergeTitleDetails(placeholder, cachedArtwork), select });
  useEffect(() => {
    if (!query.data || query.isPlaceholderData) return;
    const summary = titleArtworkSummary(query.data);
    if (summary) client.setQueryData<MediaItem>(titleArtworkKey(type, id, source.titleRevision),
      previous => mergeSameSource(previous, summary), { updatedAt: query.dataUpdatedAt });
  }, [client, id, type, source.titleRevision, query.data, query.dataUpdatedAt, query.isPlaceholderData]);
  // Keep account-specific metadata separate from the persisted public title
  // cache, and do not contact installed add-ons when public metadata succeeds
  // unless the user explicitly enables the preference.
  const account = useQuery({
    queryKey: accountStatusKey,
    queryFn: ({ signal }) => stremioStreams.hasSession(signal),
    // Add-on metadata comes from Stremio, which the store build does not have.
    enabled: !isStoreBuild && enabled && source.ready && (source.preferAddonMetadata || query.isError),
    staleTime: 30_000, retry: false,
  });
  const addon = useQuery({
    queryKey: ['addon-title', type, id, source.titleRevision],
    queryFn: ({ signal }) => stremioStreams.loadAddonTitle(type, id, signal),
    enabled: enabled && source.ready && validMediaId(id) && account.data === true && (source.preferAddonMetadata || query.isError),
    staleTime: 5 * MINUTE, retry: false,
  });
  const addonItem = account.data === true ? addon.data : null;
  // Keep the add-on card's art until the account check says otherwise. Waiting
  // for that check first drew the provider's logo, then the add-on's again.
  const addonPreview = account.data !== false && placeholderData?.addonMetadata ? placeholderData : undefined;
  const data = source.preferAddonMetadata
    ? mergeTitleDetails(mergeTitleDetails(query.data, addonPreview), addonItem ?? undefined)
    : query.data ?? (query.isError && addonItem ? canonicalAddonPreview(addonItem) : undefined);
  const addonPending = enabled && (source.preferAddonMetadata || query.isError) && (account.isFetching || (account.data === true && addon.isFetching));
  // Only the first load can change the art. A background refetch must not
  // hide a logo or backdrop that is already on screen.
  const addonLoading = enabled && (source.preferAddonMetadata || query.isError) && (account.isLoading || (account.data === true && addon.isLoading));
  return {
    ...query,
    data,
    /** The sources whose cached art the page may draw before the metadata settles. */
    artSources,
    /** The card summary, when it comes from one of those sources. */
    summary: trusted,
    isFetching: query.isFetching || addonPending,
    isPending: !data && (query.isPending || addonPending),
    isError: query.isError && !data && !addonPending,
    /** True once the title's art will not be replaced by a slower source. */
    metadataSettled: (query.isError || (!query.isPlaceholderData && !!query.data)) && !addonLoading,
    refetch: () => {
      if (account.data === true && (source.preferAddonMetadata || query.isError)) void addon.refetch();
      return query.refetch();
    },
  };
}

export function useSeriesCast(item: MediaItem | undefined, enabled: boolean) {
  const source = useTitleMetadataSource();
  const tmdbId = item?.tmdbId;
  const configured = item?.type === 'series' && !!tmdbId && !!source.tmdbToken;
  const query = useQuery({
    queryKey: ['series-aggregate-cast', tmdbId, source.titleRevision],
    queryFn: ({ signal }) => loadTMDBSeriesCast(tmdbId!, source.tmdbToken!, signal),
    enabled: enabled && configured,
    staleTime: 15 * MINUTE,
    retry: false,
  });
  return configured ? query.data : undefined;
}

export function useEpisodeSeasonFacts(item: MediaItem | undefined, season: number, enabled: boolean) {
  const source = useTitleMetadataSource();
  const tmdbId = item?.tmdbId;
  return useQuery({
    queryKey: ['episode-season-facts', tmdbId, season, source.titleRevision],
    queryFn: ({ signal }) => loadTMDBSeasonFacts(tmdbId!, season, source.tmdbToken!, signal),
    enabled: enabled && item?.type === 'series' && !!tmdbId && !!source.tmdbToken,
    staleTime: 15 * MINUTE,
    retry: false,
  }).data;
}

export function useRottenTomatoesRating(type: MediaType, id: string) {
  const { mdbListKey, ratingsRevision } = useMetadataSettings();
  return useQuery({
    queryKey: ['rotten-tomatoes', type, id, ratingsRevision],
    queryFn: async ({ signal }) => mdbListKey ? (await loadRottenTomatoesRating(type, id, mdbListKey, signal)) ?? null : null,
    enabled: !!mdbListKey && validMediaId(id),
    staleTime: 60 * MINUTE,
    retry: false,
  }).data;
}

export interface TitleLogo {
  image: ImageRef;
  /** True when the source was already available on disk or displayed. */
  cachedAtLoad?: boolean;
  /** The URI actually decoded, which may be the alternate provider. */
  uri?: string;
  /** Embedded alpha information for optical layout. No second image request. */
  thumbhash?: string;
  /** Measured alpha bounds when available, otherwise the ThumbHash estimate. */
  bounds?: WordmarkBounds;
}

export function titleLogoBounds(logo?: TitleLogo): WordmarkBounds {
  // Existing live query entries may predate cached optical bounds.
  return logo?.bounds ?? estimateWordmarkBounds(logo?.thumbhash);
}

// ThumbHash keeps only low-frequency alpha, so a thin subtitle under a large
// mark (Dune: Part Three) reads as empty margin and the mark moves onto the
// badges. Measure a small copy of the real pixels instead, once per URI.
const measuredBounds = new Map<string, Promise<WordmarkBounds | undefined>>();
function measuredLogoBounds(uri: string) {
  let measurement = measuredBounds.get(uri);
  if (!measurement) {
    measurement = measureWordmarkBounds(uri);
    measuredBounds.set(uri, measurement);
    // Retry a failed request on a later load, not in this session's loop.
    void measurement.then(bounds => { if (!bounds) measuredBounds.delete(uri); });
    if (measuredBounds.size > 64) measuredBounds.delete(measuredBounds.keys().next().value!);
  }
  return measurement;
}

/** Wait briefly for the measurement. A cached logo must not wait on the
 * network; a late result updates the live query once it arrives. */
function settleWithin<T>(promise: Promise<T>, ms: number) {
  return Promise.race([promise, new Promise<undefined>(resolve => setTimeout(resolve, ms))]);
}

function logoQueryOptions(uri: string | undefined, client?: QueryClient) {
  const queryKey = [...LOGO_KEY, uri] as const;
  return queryOptions({
    queryKey,
    queryFn: async (): Promise<TitleLogo | null> => {
      if (!uri) return null;
      const measurement = measuredLogoBounds(uri);
      // The native image loader preserves the aspect ratio and uses its disk
      // cache. ImageRef is immediately renderable by Expo Image on navigation.
      // Warm the ordinary URI cache on iOS for correct layout when resized.
      const cachedAtLoad = rememberDisplayedArtwork.has(uri) || !!(await Image.getCachePathAsync(uri).catch(() => null));
      if (Platform.OS === 'ios') await Image.prefetch(uri, 'memory-disk');
      const image = await Image.loadAsync(uri, { maxWidth: 1000, maxHeight: 500 });
      if (!image || !image.width || !image.height) throw new Error('Title logo unavailable');
      const thumbhash = await Image.generateThumbhashAsync(image).catch(() => undefined);
      const measured = await settleWithin(measurement, cachedAtLoad ? 120 : 600);
      if (!measured) {
        void measurement.then(bounds => {
          if (bounds) client?.setQueryData<TitleLogo | null>(queryKey, logo => logo && logo.image === image ? { ...logo, bounds } : logo);
        });
      }
      return { image, uri, cachedAtLoad, thumbhash, bounds: measured ?? estimateWordmarkBounds(thumbhash) };
    },
    staleTime: query => query.state.data === null ? 30_000 : Infinity,
    gcTime: 2 * MINUTE,
    // Network failures are errors, not permanently successful null data.
    retry: 2,
    retryDelay: attempt => Math.min(800 * 2 ** attempt, 3000),
    // Native SharedRefs are not serializable and must not be deep-compared.
    structuralSharing: false,
  });
}

function pruneInactiveLogos(client: QueryClient) {
  const inactive = client.getQueryCache().findAll({ queryKey: LOGO_KEY, type: 'inactive' })
    .filter(query => query.state.fetchStatus === 'idle' && query.state.data)
    .sort((a, b) => b.state.dataUpdatedAt - a.state.dataUpdatedAt);
  for (const query of inactive.slice(MAX_INACTIVE_LOGOS)) {
    // Remove JS ownership of unused native refs. Expo releases them when the
    // last JS reference is collected; never release a ref still used by a view.
    client.removeQueries({ queryKey: query.queryKey, exact: true, type: 'inactive' });
  }
}

export function useTitleLogoState(uri: string | undefined, fallbackUri?: string) {
  const client = useQueryClient();
  const validUri = artworkUrl(uri);
  const alternate = artworkUrl(fallbackUri);
  const query = useQuery({ ...logoQueryOptions(validUri, client), enabled: !!validUri });
  const primaryExhausted = !validUri || query.isError || query.data === null;
  const hasAlternate = !!alternate && alternate !== validUri;
  const fallback = useQuery({ ...logoQueryOptions(alternate, client), enabled: hasAlternate && primaryExhausted });
  const logo = query.data ?? fallback.data;
  useEffect(() => { if (logo) pruneInactiveLogos(client); }, [client, logo]);
  // An absent decoded image is not evidence that a logo is unavailable.
  const unavailable = !logo && primaryExhausted && (!hasAlternate || fallback.isError || fallback.data === null);
  return { logo: logo ?? undefined, unavailable };
}

export function useTitleLogo(uri: string | undefined, fallbackUri?: string): TitleLogo | undefined {
  return useTitleLogoState(uri, fallbackUri).logo;
}

async function warmLogo(client: QueryClient, uri: string | undefined, fallbackUri?: string) {
  const candidates = [...new Set([artworkUrl(uri), artworkUrl(fallbackUri)])];
  for (const candidate of candidates) {
    if (!candidate) continue;
    try {
      if (await client.fetchQuery(logoQueryOptions(candidate, client))) break;
    } catch { /* Try the alternate public source. */ }
  }
  pruneInactiveLogos(client);
}

/** Decode the first restored hero wordmark while the root still loads fonts
 * and the account cache. Never hold startup open for an image request. */
export function primeCachedHeroLogo(client: QueryClient, revision: number, tmdb: boolean) {
  const discovery = client.getQueryData<{ featured: MediaItem[] }>(['home-discovery', 'featured-v1']);
  const tmdbHero = tmdb ? client.getQueryData<MediaItem[]>(['home-tmdb-hero', revision]) : undefined;
  const first = (tmdbHero?.length ? tmdbHero : discovery?.featured)?.[0];
  if (!first) return;
  const cached = client.getQueryData<MediaItem>(titleArtworkKey(first.type, first.id, revision));
  const item = mergeTitleDetails(first, cached) ?? first;
  void warmLogo(client, item.logo, heroLogoFallback(item.id));
}

async function warmBackdrop(client: QueryClient, candidates: readonly string[]) {
  // Warm the exact source used by the screen. Android's carousel uses bounded
  // variants, while detail pages request full-resolution artwork.
  for (const uri of candidates) {
    try {
      await client.fetchQuery({
        queryKey: ['title-backdrop', uri],
        queryFn: async () => {
          if (!(await warmArtworkSource(uri))) throw new Error('Artwork unavailable');
          return true;
        },
        staleTime: 15 * MINUTE,
        gcTime: 15 * MINUTE,
        retry: false,
      });
      return;
    } catch { /* Try the next provider-supported variant. */ }
  }
}

type PrefetchUsage = 'detail' | 'carousel';

async function warmTitle(client: QueryClient, summary: MediaItem, source: TitleMetadataSource, usage: PrefetchUsage) {
  // Start warming the known carousel backdrop before the title metadata arrives.
  // All six heroes can use the same bounded queue without mounting six blur layers.
  const carouselBackdrop = usage === 'carousel'
    ? warmBackdrop(client, heroArtworkCandidates(summary, Platform.OS === 'android'))
    : Promise.resolve();
  const [result] = await Promise.allSettled([
    client.fetchQuery(titleQueryOptions(summary.type, summary.id, source)),
    warmLogo(client, summary.logo, usage === 'carousel' ? heroLogoFallback(summary.id) : undefined),
  ]);
  const detail = result.status === 'fulfilled' ? result.value : undefined;
  const item = mergeTitleDetails(summary, detail) ?? summary;
  await Promise.allSettled([
    item.logo !== summary.logo ? warmLogo(client, item.logo, usage === 'carousel' ? heroLogoFallback(item.id) : undefined) : Promise.resolve(),
    usage === 'carousel' ? carouselBackdrop : warmBackdrop(client, artworkCandidates([item.background, item.poster], 'full')),
  ]);
}

type PrefetchEntry = { item: MediaItem; source: TitleMetadataSource; usage: PrefetchUsage };
const queues = new WeakMap<QueryClient, ReturnType<typeof createPrefetchScheduler<PrefetchEntry>>>();

function prefetchTitles(client: QueryClient, items: readonly MediaItem[], source: TitleMetadataSource, usage: PrefetchUsage): () => void {
  for (const item of items) rememberTitleSummary(client, item);
  let queue = queues.get(client);
  if (!queue) {
    queue = createPrefetchScheduler(entry => `${mediaKey(entry.item)}:${entry.source.titleRevision}:${entry.usage}`, entry => warmTitle(client, entry.item, entry.source, entry.usage), 2, entry => entry.usage === 'carousel' ? 1 : 0);
    queues.set(client, queue);
  }
  return queue(items.map(item => ({ item, source, usage })));
}

export function useTitlePrefetch(items: readonly MediaItem[], limit = 3, usage: PrefetchUsage = 'detail') {
  const client = useQueryClient();
  const { ready, titleRevision, tmdbToken, jellyfin } = useTitleMetadataSource();
  const selected = selectPrefetchTitles(items, limit);
  // The visible hero can rerender per state update; only a changed selection or
  // image URL should schedule new work. Most effects settle long before a tap.
  const signature = JSON.stringify(selected.map(item => [mediaKey(item), item.logo, item.background, item.poster]));
  useEffect(() => {
    if (ready) return prefetchTitles(client, selected, { titleRevision, tmdbToken, jellyfin }, usage);
  }, [client, signature, ready, titleRevision, tmdbToken, jellyfin, usage]);
}
