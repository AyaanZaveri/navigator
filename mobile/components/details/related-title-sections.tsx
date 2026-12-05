import { HorizontalRail } from '@/components/media/horizontal-rail';
import { MediaCard } from '@/components/media/media-card';
import { MediaZoomSection } from '@/components/media/media-zoom-layer';
import { Text } from '@/components/ui/text';
import { artworkCandidates } from '@/lib/artwork-quality';
import { loadRelatedTitles } from '@/lib/home-api';
import { cinemetaPoster, mediaKey, validMediaId, type MediaItem } from '@/lib/home-catalog';
import { loadTMDBMovieCollection } from '@/lib/metadata-api';
import { useMetadataSettings } from '@/lib/metadata-settings';
import { rememberTitleSummary } from '@/lib/title-cache';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useCallback, useMemo } from 'react';
import { PixelRatio, useWindowDimensions } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

const GAP = 12;
const STALE_TIME = 15 * 60_000;
type Bleed = { left: number; right: number };
type RelatedCard = { item: MediaItem; backdrop?: string };
const keyExtractor = ({ item }: RelatedCard) => mediaKey(item);

function RelatedRail({ name, cards, landscape = false, bleed, onOpen, testID }: {
  name: string; cards: readonly RelatedCard[]; landscape?: boolean; bleed: Bleed;
  onOpen: (item: MediaItem) => void; testID: string;
}) {
  const { width } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const availableWidth = width - insets.left - insets.right;
  const roomy = availableWidth >= 720;
  const cardWidth = landscape
    ? Math.min(320, Math.max(1, Math.floor((width - bleed.left - bleed.right) * 0.78)))
    : roomy ? 144 : Math.min(152, Math.max(116, Math.floor((availableWidth - 32 - 2.35 * GAP) / 2.7)));
  const artworkForItem = useCallback(({ item, backdrop }: RelatedCard) => landscape
    ? artworkCandidates([backdrop, item.background], 'episode')[0]
      ?? artworkCandidates([item.poster, cinemetaPoster(item.id)], 'poster', PixelRatio.getPixelSizeForLayoutSize(cardWidth))[0]
    : artworkCandidates([item.poster, cinemetaPoster(item.id)], 'poster', PixelRatio.getPixelSizeForLayoutSize(cardWidth))[0]
      ?? artworkCandidates([item.background], 'full')[0], [cardWidth, landscape]);
  const renderItem = useCallback(({ item: card }: { item: RelatedCard }) =>
    <MediaCard item={card.item} width={cardWidth} onOpen={onOpen} landscape={landscape} cardBackdrop={card.backdrop} titleLines={landscape ? 2 : 1} revealArtwork="new" />,
  [landscape, cardWidth, onOpen]);
  return <MediaZoomSection className="gap-3" testID={testID}>
    <Text role="heading" className="text-xl font-nav-semibold">{name}</Text>
    <HorizontalRail kind="catalog" data={cards} keyExtractor={keyExtractor} renderItem={renderItem}
      viewport={availableWidth} artworkForItem={artworkForItem} itemWidth={cardWidth} gap={GAP} leadingInset={bleed.left}
      style={{ marginLeft: -bleed.left, marginRight: -bleed.right }}
      contentContainerStyle={{ paddingLeft: bleed.left, paddingRight: bleed.right, paddingBottom: 4 }} />
  </MediaZoomSection>;
}

/** Keep both rails independent and off the opening title's critical path.
 * An absent or unavailable collection does not reserve blank vertical space. */
export function RelatedTitleSections({ item, enabled, bleed }: { item: MediaItem; enabled: boolean; bleed: Bleed }) {
  const settings = useMetadataSettings();
  const recommendationToken = settings.provider === 'tmdb' ? settings.tmdbToken : undefined;
  // Collections are TMDB-specific even when title discovery uses Cinemeta.
  const collectionToken = settings.tmdbToken;
  const ready = enabled && settings.status !== 'loading' && validMediaId(item.id);
  const queryClient = useQueryClient();
  const onOpen = useCallback((title: MediaItem) => rememberTitleSummary(queryClient, title), [queryClient]);
  const recommended = useQuery({
    queryKey: ['title-recommendations', item.type, item.id, settings.titleRevision],
    queryFn: ({ signal }) => loadRelatedTitles(item, signal, recommendationToken),
    enabled: ready, staleTime: STALE_TIME, retry: false,
  });
  const collection = useQuery({
    queryKey: ['movie-collection', item.id, settings.tmdbRevision],
    queryFn: ({ signal }) => loadTMDBMovieCollection(item, collectionToken!, signal),
    enabled: ready && item.type === 'movie' && !!collectionToken, staleTime: STALE_TIME, retry: false,
  });
  const recommendations = useMemo(() => recommended.data?.map(item => ({ item })) ?? [], [recommended.data]);
  const parts = item.type === 'movie' && collectionToken ? collection.data?.parts : undefined;
  return <>
    {!!parts?.length && <RelatedRail testID="title-collection" name={collection.data!.name} cards={parts} landscape bleed={bleed} onOpen={onOpen} />}
    {!!recommendations.length && <RelatedRail testID="title-recommendations" name="More like this" cards={recommendations} bleed={bleed} onOpen={onOpen} />}
  </>;
}
