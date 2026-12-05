import { railRenderPolicy } from '@/lib/list-render-policy';
import { EpisodeCard } from '@/components/details/episode-card';
import { useCardMenuOpen } from '@/components/media/card-menu';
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
import { ActivityIndicator, FlatList, Platform, StyleSheet, View, useWindowDimensions } from 'react-native';

export { episodeCode } from '@/components/details/episode-card';

const CARD_GAP = 12;
function EpisodeSeparator() { return <View style={{ width: CARD_GAP }} />; }

export function EpisodeRail({ item, season, onSeason, episodes, onPressEpisode, focusEpisode, loading, overlayHost, artworkActive = true, bleed }: {
  item: MediaItem; season: number; onSeason: (season: number) => void; episodes: MediaEpisode[];
  onPressEpisode: (episode: MediaEpisode) => void; loading?: boolean; artworkActive?: boolean;
  overlayHost: AnchoredMenuOverlayHost;
  focusEpisode?: EpisodeCoordinates;
  /** Distance from the body column to each window edge. The rail scrolls
   * through it so cards pass the edge instead of clipping at the column. */
  bleed: { left: number; right: number };
}) {
  const { colorScheme } = useColorScheme();
  const cardMenuOpen = useCardMenuOpen();
  const theme = THEME[colorScheme ?? 'light'];
  const { width, fontScale } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const availableWidth = width - insets.left - insets.right;
  const cardLayout = useMemo(() => episodeCardLayout(availableWidth, fontScale), [availableWidth, fontScale]);
  const cardStride = cardLayout.width + CARD_GAP;
  const list = useRef<FlatList<MediaEpisode>>(null);
  const focusIndex = episodeFocusIndex(episodes, focusEpisode);
  // An initial resume/deep link can arrive before the episode metadata.
  // Retry when the matching card becomes available. Ordinary taps never
  // change the rail position; only an explicit initial focus or shuffle does.
  useEffect(() => {
    if (focusIndex < 0 || loading) return;
    list.current?.scrollToIndex({ index: focusIndex, animated: false });
  }, [focusIndex, focusEpisode, loading, season]);
  const renderItem = useCallback(({ item: episode }: { item: MediaEpisode }) => <EpisodeCard episode={episode} layout={cardLayout} fallback={item.background} artworkActive={artworkActive} onPress={onPressEpisode} />, [cardLayout, item.background, artworkActive, onPressEpisode]);
  return (
    <View testID="episode-carousel">
      <SeasonMenu seasons={item.seasons ?? []} season={season} onSeason={onSeason} overlayHost={overlayHost} />
      {loading ? <ActivityIndicator color={theme.foreground} /> : episodes.length ? <FlatList key={season} ref={list} initialScrollIndex={focusIndex > 0 ? focusIndex : undefined} horizontal scrollEnabled={!cardMenuOpen} data={episodes} keyExtractor={value => value.id} showsHorizontalScrollIndicator={false}
        {...railRenderPolicy('episode', episodes.length, width, cardStride, Platform.OS)}
        ItemSeparatorComponent={EpisodeSeparator}
        getItemLayout={(_, index) => ({ length: cardLayout.width, offset: bleed.left + cardStride * index, index })}
        contentContainerStyle={{ paddingLeft: bleed.left, paddingRight: bleed.right, paddingBottom: 6 }} style={[{ marginLeft: -bleed.left, marginRight: -bleed.right }, Platform.OS === 'ios' && styles.previewRail]}
        renderItem={renderItem} /> : <Text variant="muted">Episode details are not available for this season.</Text>}
    </View>
  );
}

// Let UIKit lift the native card past this short horizontal viewport. The
// enclosing vertical scroll view still clips at the actual screen edges.
const styles = StyleSheet.create({ previewRail: { overflow: 'visible' } });
