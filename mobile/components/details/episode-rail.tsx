import { railRenderPolicy } from '@/lib/list-render-policy';
import { EpisodeCard } from '@/components/details/episode-card';
import { SeasonMenu } from '@/components/details/season-menu';
import type { AnchoredMenuOverlayHost } from '@/components/ui/anchored-menu';
import { episodeCardLayout, episodeFocusIndex } from '@/lib/episode-card';
import { Text } from '@/components/ui/text';
import { type MediaEpisode, type MediaItem } from '@/lib/home-catalog';
import type { EpisodeCoordinates } from '@/lib/stream-selection';
import { THEME } from '@/lib/theme';
import { useColorScheme } from 'nativewind';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useCallback, useEffect, useMemo, useRef } from 'react';
import { ActivityIndicator, FlatList, Platform, View, useWindowDimensions, type LayoutChangeEvent, type ViewToken } from 'react-native';

export { episodeCode } from '@/components/details/episode-card';

const CARD_GAP = 12;
function EpisodeSeparator() { return <View style={{ width: CARD_GAP }} />; }

export function EpisodeRail({ item, season, onSeason, episodes, onPressEpisode, focusEpisode, onLayout, loading, overlayHost, artworkActive = true }: {
  item: MediaItem; season: number; onSeason: (season: number) => void; episodes: MediaEpisode[];
  onPressEpisode: (episode: MediaEpisode) => void; loading?: boolean; artworkActive?: boolean;
  overlayHost: AnchoredMenuOverlayHost;
  focusEpisode?: EpisodeCoordinates;
  onLayout?: (event: LayoutChangeEvent) => void;
}) {
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const { width, fontScale } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const availableWidth = width - insets.left - insets.right;
  const roomy = availableWidth >= 720;
  const cardLayout = useMemo(() => episodeCardLayout(availableWidth, fontScale), [availableWidth, fontScale]);
  const railGutter = roomy ? 6 : 16;
  const cardStride = cardLayout.width + CARD_GAP;
  const list = useRef<FlatList<MediaEpisode>>(null);
  const focusIndex = episodeFocusIndex(episodes, focusEpisode);
  const focusId = episodes[focusIndex]?.id;
  const visibleIds = useRef(new Set<string>());
  const viewabilityConfig = useRef({ itemVisiblePercentThreshold: 90 }).current;
  const onViewableItemsChanged = useCallback(({ viewableItems }: { viewableItems: ViewToken<MediaEpisode>[] }) => {
    visibleIds.current = new Set(viewableItems.flatMap(token => token.isViewable ? [token.item.id] : []));
  }, []);
  // An initial resume/deep link can arrive before the episode metadata.
  // Retry when the matching card becomes available. Ordinary taps never
  // change the rail position while opening streams. On return, check whether
  // the requested card is already visible before moving the horizontal list.
  useEffect(() => {
    if (focusIndex < 0 || !focusId || loading || visibleIds.current.has(focusId)) return;
    list.current?.scrollToIndex({ index: focusIndex, animated: false, viewOffset: railGutter });
  }, [focusIndex, focusId, focusEpisode, loading, season, railGutter]);
  const renderItem = useCallback(({ item: episode }: { item: MediaEpisode }) => <EpisodeCard episode={episode} layout={cardLayout} fallback={item.background} artworkActive={artworkActive} onPress={onPressEpisode} />, [cardLayout, item.background, artworkActive, onPressEpisode]);
  return (
    <View testID="episode-carousel" onLayout={onLayout}>
      <SeasonMenu seasons={item.seasons ?? []} season={season} onSeason={onSeason} overlayHost={overlayHost} />
      {loading ? <ActivityIndicator color={theme.foreground} /> : episodes.length ? <FlatList key={season} ref={list} initialScrollIndex={focusIndex > 0 ? focusIndex : undefined} horizontal data={episodes} keyExtractor={value => value.id} showsHorizontalScrollIndicator={false}
        {...railRenderPolicy('episode', episodes.length, availableWidth, cardStride, Platform.OS)}
        onViewableItemsChanged={onViewableItemsChanged} viewabilityConfig={viewabilityConfig}
        ItemSeparatorComponent={EpisodeSeparator}
        getItemLayout={(_, index) => ({ length: cardLayout.width, offset: railGutter + cardStride * index, index })}
        contentContainerStyle={{ paddingHorizontal: railGutter, paddingBottom: 6 }} style={{ marginHorizontal: -railGutter }}
        renderItem={renderItem} /> : <Text variant="muted">Episode details are not available for this season.</Text>}
    </View>
  );
}
