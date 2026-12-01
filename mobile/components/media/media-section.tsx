import { MediaZoomSection } from '@/components/media/media-zoom-layer';
import { HorizontalRail } from '@/components/media/horizontal-rail';
import { MediaCard } from '@/components/media/media-card';
import { Text } from '@/components/ui/text';
import { artworkCandidates } from '@/lib/artwork-quality';
import { cinemetaPoster, mediaKey, type HomeSection, type MediaItem } from '@/lib/home-catalog';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { memo, useCallback } from 'react';
import { PixelRatio, useWindowDimensions } from 'react-native';

const GAP = 12;

export const MediaSection = memo(function MediaSection({ section, onOpen }: { section: HomeSection; onOpen: (item: MediaItem) => void }) {
  const { width } = useWindowDimensions();
  const { left, right } = useSafeAreaInsets();
  const availableWidth = width - left - right;
  const roomy = availableWidth >= 720;
  const gutter = roomy ? (availableWidth >= 1024 ? 32 : 24) : 16;
  const padding = { paddingLeft: gutter + left, paddingRight: gutter + right };
  const cardWidth = roomy ? 144 : Math.min(152, Math.max(116, Math.floor((availableWidth - 32 - 2.35 * GAP) / 2.7)));
  const artworkForItem = useCallback((item: MediaItem) => artworkCandidates([item.poster, cinemetaPoster(item.id)], 'poster', PixelRatio.getPixelSizeForLayoutSize(cardWidth))[0]
    ?? artworkCandidates([item.background], 'full')[0], [cardWidth]);
  const renderItem = useCallback(({ item }: { item: MediaItem }) => <MediaCard item={item} width={cardWidth} onOpen={onOpen} revealArtwork="new" />, [cardWidth, onOpen]);
  return (
    <MediaZoomSection className="gap-3" testID={`catalog-${section.key}`}>
      <Text role="heading" className={roomy ? "text-2xl font-nav-semibold tracking-tight" : "text-xl font-nav-semibold tracking-tight"} style={padding}>{section.sectionName}</Text>
      <HorizontalRail kind="catalog" data={section.mediaItems} keyExtractor={mediaKey} renderItem={renderItem}
        viewport={availableWidth} artworkForItem={artworkForItem} itemWidth={cardWidth} gap={GAP} leadingInset={padding.paddingLeft}
        contentContainerStyle={{ ...padding, paddingBottom: 4 }} />
    </MediaZoomSection>
  );
});
