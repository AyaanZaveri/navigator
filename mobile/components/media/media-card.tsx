import { ArtworkImage } from '@/components/media/artwork-image';
import { useMediaZoomLayer } from '@/components/media/media-zoom-layer';
import { MediaZoomSource, useMediaZoomEnabled } from '@/components/media/media-zoom-source';
import type { ArtworkReveal } from '@/components/media/revealing-image';
import { Text } from '@/components/ui/text';
import { triggerHaptic } from '@/lib/haptics';
import { cinemetaPoster, mediaKey, type MediaItem } from '@/lib/home-catalog';
import { memo, useMemo, useRef, useState } from 'react';
import { useRouter } from 'expo-router';
import { CARD_MENU_HOLD, CardLink, useCardPreviewLayout, useCardMenuPress, useHasCardMenu, type BoundCardMenuAction } from '@/components/media/card-menu';
import { CARD_LIFT_POSTER_BOTTOM_PADDING, cardMenuTriggerStyle, cardTriggerZIndex, posterCardMenu } from '@/lib/card-menu';
import { useQuery } from '@tanstack/react-query';
import { loadTMDBPoster } from '@/lib/metadata-api';
import { useMetadataSettings } from '@/lib/metadata-settings';
import { PixelRatio, Platform, Pressable, StyleSheet, View } from 'react-native';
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
  /** Collection cards use title-bearing landscape art when available. */
  landscape?: boolean;
  cardBackdrop?: string;
}

export const MediaCard = memo(function MediaCard({ item, width, onOpen, titleLines = 1, showType = false, revealArtwork = true, landscape = false, cardBackdrop }: MediaCardProps) {
  const year = item.year?.toString() ?? item.releaseInfo;
  const type = item.type === 'series' ? 'TV Series' : 'Movie';
  const subtitle = [year, showType ? type : undefined].filter(Boolean).join(' · ');
  const id = mediaKey(item);
  const zoomEnabled = useMediaZoomEnabled();
  const zoomLayer = useMediaZoomLayer(zoomEnabled);
  const hasMenu = useHasCardMenu();
  const motion = useCardPressMotion(id, 0.97, !zoomEnabled, hasMenu ? { scale: 0.93, duration: CARD_MENU_HOLD } : undefined);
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

  const href = useMemo(() => ({ pathname: item.type === 'movie' ? '/movie/[id]' as const : '/series/[id]' as const, params: { id: item.id } }), [item.type, item.id]);
  const router = useRouter();
  const card = useRef<View>(null);
  const previewLayout = useCardPreviewLayout();
  const label = `${item.name}${subtitle ? `, ${subtitle}` : ''}`;
  const actions = useMemo<BoundCardMenuAction[]>(() => posterCardMenu(item).map(action => ({ ...action, run: () => {
    onOpen(item);
    router.push(action.id === 'play' ? { ...href, params: { ...href.params, play: '1' } } : href);
  } })), [item, href, onOpen, router]);
  const artworkStyle = landscape ? styles.landscape : styles.poster;
  const poster = (preview: boolean) => <View collapsable={false} className="bg-muted" style={artworkStyle}>
    {landscape ? <ArtworkImage key={id} uri={cardBackdrop} alternates={[item.background]} fallback={item.poster ?? canonicalPoster} recyclingKey={id} pixelWidth={PixelRatio.getPixelSizeForLayoutSize(width)} landscape reveal={preview ? false : revealArtwork} /> : <ArtworkImage key={id} uri={item.poster} alternates={[canonicalPoster, recoveredPoster ?? undefined]} fallback={item.background} recyclingKey={id} pixelWidth={PixelRatio.getPixelSizeForLayoutSize(width)}
      reveal={preview ? false : revealArtwork} onSourceError={preview ? undefined : source => { if (source === canonicalPoster) setFailedCanonical(id); }} />}
  </View>;
  const caption = <View className="gap-0.5 pt-2">
    <Text className="text-sm font-nav-medium" numberOfLines={titleLines}>{item.name}</Text>
    {subtitle ? <Text className="text-xs text-muted-foreground" numberOfLines={1}>{subtitle}</Text> : null}
  </View>;
  const previewContent = <View style={{ width }}>{poster(true)}{caption}</View>;
  // Android lifts a copy of the card into the shared card menu. iOS uses the native context menu.
  const menuPress = useCardMenuPress({ anchor: card, scale: motion.scale, onPressIn: motion.onPressIn, onPressOut: motion.onPressOut,
    content: () => ({ actions, label, bottomPadding: CARD_LIFT_POSTER_BOTTOM_PADDING, preview: previewContent }) });

  return (
    <CardLink href={href} actions={actions} onPreviewCommit={() => { zoomLayer.activate(); onOpen(item); }}
      preview={previewLayout.size && { ...previewLayout.size, content: previewContent }}>
      <Pressable testID={`media-card-${id}`} role="button" accessibilityLabel={label} accessibilityHint="Open title details" style={{ ...cardMenuTriggerStyle(width, Platform.OS), zIndex: cardTriggerZIndex(zoomLayer.raised, Platform.OS, actions.length) }}
        pressRetentionOffset={16}
        {...menuPress}
        onPress={() => { zoomLayer.activate(); triggerHaptic('selection'); onOpen(item); }}>
        {/* Measure the full card before the press scale is applied. */}
        <View ref={card} collapsable={false} onLayout={previewLayout.onLayout}><Animated.View style={zoomEnabled ? undefined : motion.style}>
          <MediaZoomSource enabled={zoomEnabled} radius={styles.poster.borderRadius}>
            {poster(false)}
          </MediaZoomSource>
          {caption}
        </Animated.View></View>
      </Pressable>
    </CardLink>
  );
});

const styles = StyleSheet.create({ poster: { aspectRatio: 2 / 3, borderRadius: 10, overflow: 'hidden' }, landscape: { aspectRatio: 16 / 9, borderRadius: 10, overflow: 'hidden' } });
