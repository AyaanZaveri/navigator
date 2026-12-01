import { ArtworkImage } from '@/components/media/artwork-image';
import { useMediaZoomLayer } from '@/components/media/media-zoom-layer';
import { MediaZoomSource, useMediaZoomEnabled } from '@/components/media/media-zoom-source';
import type { ArtworkReveal } from '@/components/media/revealing-image';
import { Text } from '@/components/ui/text';
import { triggerHaptic } from '@/lib/haptics';
import { cinemetaPoster, mediaKey, type MediaItem } from '@/lib/home-catalog';
import { memo, useState } from 'react';
import { Link } from 'expo-router';
import { useQuery } from '@tanstack/react-query';
import { loadTMDBPoster } from '@/lib/metadata-api';
import { useMetadataSettings } from '@/lib/metadata-settings';
import { PixelRatio, Pressable, StyleSheet, View } from 'react-native';
import Animated from 'react-native-reanimated';
import { useCardPressMotion } from '@/lib/use-card-press-motion';

interface MediaCardProps {
  item: MediaItem;
  width: number;
  /** Prepare cached title data before the native Link opens the route. */
  onOpen: (item: MediaItem) => void;
  titleLines?: 1 | 2;
  showType?: boolean;
  revealArtwork?: ArtworkReveal;
}

export const MediaCard = memo(function MediaCard({ item, width, onOpen, titleLines = 1, showType = false, revealArtwork = true }: MediaCardProps) {
  const year = item.year?.toString() ?? item.releaseInfo;
  const type = item.type === 'series' ? 'TV Series' : 'Movie';
  const subtitle = [year, showType ? type : undefined].filter(Boolean).join(' · ');
  const id = mediaKey(item);
  const zoomEnabled = useMediaZoomEnabled();
  const zoomLayer = useMediaZoomLayer(zoomEnabled);
  const motion = useCardPressMotion(id, 0.97, !zoomEnabled);
  const canonicalPoster = cinemetaPoster(item.id);
  const [failedCanonical, setFailedCanonical] = useState<string>();
  const metadata = useMetadataSettings();
  const token = metadata.provider === 'tmdb' ? metadata.tmdbToken : undefined;
  const recoveredPoster = useQuery({
    queryKey: ['tmdb-poster', metadata.titleRevision, item.type, item.id],
    queryFn: async ({ signal }) => (await loadTMDBPoster(item.type, item.id, token!, signal)) ?? null,
    enabled: !!token && failedCanonical === id,
    staleTime: 60 * 60 * 1000,
    retry: false,
  }).data;

  return (
    <Link href={{ pathname: item.type === 'movie' ? '/movie/[id]' : '/series/[id]', params: { id: item.id } }} push asChild>
      <Pressable testID={`media-card-${id}`} role="button" accessibilityLabel={`${item.name}${subtitle ? `, ${subtitle}` : ''}`} accessibilityHint="Open title details" style={{ width, zIndex: zoomLayer.raised ? 1 : undefined }}
        pressRetentionOffset={16}
        onPressIn={() => { zoomLayer.prepare(); motion.onPressIn(); }}
        onPressOut={() => { motion.onPressOut(); zoomLayer.releasePress(); }}
        onPress={() => { zoomLayer.activate(); triggerHaptic('selection'); onOpen(item); }}>
        <Animated.View style={zoomEnabled ? undefined : motion.style}>
          <MediaZoomSource enabled={zoomEnabled} radius={styles.poster.borderRadius}>
            <View collapsable={false} className="bg-muted" style={styles.poster}>
              <ArtworkImage key={id} uri={item.poster} alternates={[canonicalPoster, recoveredPoster ?? undefined]} fallback={item.background} recyclingKey={id} pixelWidth={PixelRatio.getPixelSizeForLayoutSize(width)}
                reveal={revealArtwork} onSourceError={source => { if (source === canonicalPoster) setFailedCanonical(id); }} />
            </View>
          </MediaZoomSource>
          <View className="gap-0.5 pt-2">
            <Text className="text-sm font-nav-medium" numberOfLines={titleLines}>{item.name}</Text>
            {subtitle ? <Text className="text-xs text-muted-foreground" numberOfLines={1}>{subtitle}</Text> : null}
          </View>
        </Animated.View>
      </Pressable>
    </Link>
  );
});

const styles = StyleSheet.create({ poster: { aspectRatio: 2 / 3, borderRadius: 10, overflow: 'hidden' } });
