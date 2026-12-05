import { resultRenderPolicy } from '@/lib/list-render-policy';
import { MediaZoomCell } from '@/components/media/media-zoom-layer';
import { MediaCard } from '@/components/media/media-card';
import { useCardMenuOpen } from '@/components/media/card-menu';
import { SearchField } from '@/components/search/search-field';
import { SearchFilters } from '@/components/search/search-filters';
import { Button } from '@/components/ui/button';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { homeDiscoveryOptions, homeTMDBRowOptions } from '@/lib/home-discovery-queries';
import { TMDB_HOME_FEEDS } from '@/lib/metadata-api';
import { useMetadataSettings } from '@/lib/metadata-settings';
import { interleaveSearchResults, searchTitleType } from '@/lib/home-api';
import { mediaKey, type MediaItem } from '@/lib/home-catalog';
import { searchDiscoverySection, searchGridLayout, searchPhase, searchPresentation, searchToolbarLayout, type SearchFilter } from '@/lib/search-presentation';
import { THEME } from '@/lib/theme';
import { rememberTitleSummary, useTitlePrefetch } from '@/lib/title-cache';
import { useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import { useIsFocused, useRouter } from 'expo-router';
import { Search } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { ActivityIndicator, FlatList, Keyboard, Platform, StyleSheet, View, useWindowDimensions } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useTabBarClearance } from '@/components/navigation/floating-tab-bar';

const EMPTY: MediaItem[] = [];
const RowSeparator = () => <View style={styles.rowGap} />;

// A focus event only affects prefetching; it need not redraw the result grid.
function FocusedSearchPrefetch({ items }: { items: MediaItem[] }) {
  const focused = useIsFocused();
  useTitlePrefetch(focused ? items : EMPTY, 3);
  return null;
}

export default function SearchScreen() {
  const { top, left, right } = useSafeAreaInsets();
  const tabBarClearance = useTabBarClearance();
  const { width, fontScale } = useWindowDimensions();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const [measuredWidth, setMeasuredWidth] = useState(0);
  const [value, setValue] = useState('');
  const [term, setTerm] = useState('');
  const [filter, setFilter] = useState<SearchFilter>('all');
  // Android: the finger that opened a card menu must not scroll the results under it.
  const cardMenuOpen = useCardMenuOpen();
  const list = useRef<FlatList<MediaItem>>(null);
  const router = useRouter();
  const client = useQueryClient();
  const editedTerm = value.trim();
  const idle = !editedTerm;
  const metadata = useMetadataSettings();
  const tmdbToken = metadata.provider === 'tmdb' ? metadata.tmdbToken : undefined;
  const catalogs = useQuery({ ...homeDiscoveryOptions(), enabled: idle && metadata.status !== 'loading' });
  const trending = useQuery({
    ...homeTMDBRowOptions(client, metadata.titleRevision, TMDB_HOME_FEEDS[0], tmdbToken),
    enabled: idle && !!tmdbToken,
  });
  const discovery = useMemo(() => idle ? searchDiscoverySection(tmdbToken ? trending.data : undefined, catalogs.data?.sections) : undefined,
    [idle, tmdbToken, trending.data, catalogs.data?.sections]);
  const discoveryPaused = catalogs.fetchStatus === 'paused' || (!!tmdbToken && trending.fetchStatus === 'paused');
  const discoveryPending = !discovery && !discoveryPaused && (metadata.status === 'loading' || catalogs.isPending || (!!tmdbToken && trending.isPending));
  const discoveryFailed = catalogs.isError || (!!tmdbToken && trending.isError);
  const discoveryRefreshFailed = !!discovery && (discovery.key === 'tmdb-trending-movies' ? trending.isError : catalogs.isError);
  const retryDiscovery = () => {
    void catalogs.refetch();
    if (tmdbToken) void trending.refetch();
  };
  useEffect(() => {
    if (editedTerm === term) return;
    const timer = setTimeout(() => setTerm(editedTerm), 300);
    return () => clearTimeout(timer);
  }, [editedTerm, term]);
  const queries = useQueries({
    queries: (['movie', 'series'] as const).map(type => {
      const queryKey = ['title-search', metadata.titleRevision, type, term];
      return {
        queryKey,
        queryFn: ({ signal }: { signal: AbortSignal }) => searchTitleType(type, term, signal, tmdbToken,
          client.getQueryData<MediaItem[]>(queryKey)?.length ? undefined : items => {
            if (!signal.aborted) client.setQueryData(queryKey, items);
          }),
        enabled: !!term && term === editedTerm && metadata.status !== 'loading', staleTime: 5 * 60 * 1000, retry: false,
      };
    }),
  });
  const [movies, series] = queries;
  const results = useMemo(() => interleaveSearchResults(movies.data ?? EMPTY, series.data ?? EMPTY), [movies.data, series.data]);
  const pending = queries.some(query => query.isPending || query.isFetching);
  const failed = queries.every(query => query.isError);
  const contentWidth = measuredWidth || width - left - right;
  const { gutter, columns, cardWidth, columnGap } = searchGridLayout(contentWidth, fontScale);
  const toolbar = searchToolbarLayout(contentWidth - gutter * 2, fontScale);
  const presentation = useMemo(() => searchPresentation(term === editedTerm ? results : EMPTY, filter, term), [term, editedTerm, results, filter]);
  const phase = searchPhase(value, term, pending, failed, presentation.counts.all, presentation.items.length);
  const visibleItems = phase === 'idle' ? discovery?.mediaItems ?? EMPTY : phase === 'results' ? presentation.items : EMPTY;
  const showFilters = phase === 'results' || phase === 'filtered-empty' || phase === 'empty';
  const scrollToTop = useCallback(() => list.current?.scrollToOffset({ offset: 0, animated: false }), []);
  const changeText = useCallback((next: string) => {
    setValue(next);
    setFilter('all');
    if (!next.trim()) setTerm('');
    scrollToTop();
  }, [scrollToTop]);
  const clear = useCallback(() => changeText(''), [changeText]);
  const changeFilter = useCallback((next: SearchFilter) => { setFilter(next); scrollToTop(); }, [scrollToTop]);
  const open = useCallback((item: MediaItem) => {
    Keyboard.dismiss();
    rememberTitleSummary(client, item);
  }, [client]);
  const renderItem = useCallback(({ item }: { item: MediaItem }) =>
    <MediaCard item={item} width={cardWidth} onOpen={open} titleLines={2} showType={cardWidth >= 132} revealArtwork="new" />, [cardWidth, open]);
  const browse = () => { Keyboard.dismiss(); router.navigate('/(tabs)'); };

  return (
    <View testID="search-page" className="flex-1 bg-background" style={{ paddingTop: top, paddingLeft: left, paddingRight: right }}>
      <FocusedSearchPrefetch items={visibleItems} />
      <View className="flex-1" onLayout={({ nativeEvent }) => setMeasuredWidth(nativeEvent.layout.width)}>
        <View style={{ paddingHorizontal: gutter, paddingTop: 12, paddingBottom: 24, gap: 16 }}>
          <Text role="heading" className="text-3xl font-nav-semibold tracking-tight">Search</Text>
          <View style={{ flexDirection: toolbar.horizontal ? 'row' : 'column', alignItems: toolbar.horizontal ? 'center' : 'flex-start', gap: toolbar.horizontal ? toolbar.gap : 16 }}>
            <View style={{ width: toolbar.fieldWidth }}>
              <SearchField value={value} onChangeText={changeText} onClear={clear} onSubmit={() => { setTerm(editedTerm); Keyboard.dismiss(); }} />
            </View>
            {showFilters && <View style={{ width: toolbar.filterWidth }}>
              <SearchFilters value={filter} counts={presentation.counts} onChange={changeFilter} />
            </View>}
          </View>
        </View>
        <FlatList ref={list} key={columns} testID="search-results" data={visibleItems}
          keyExtractor={mediaKey} scrollEnabled={!cardMenuOpen} CellRendererComponent={Platform.OS === 'ios' ? MediaZoomCell : undefined} numColumns={columns} keyboardShouldPersistTaps="handled" keyboardDismissMode="on-drag"
          contentInsetAdjustmentBehavior="automatic" automaticallyAdjustKeyboardInsets={Platform.OS === 'ios'}
          contentContainerStyle={{ paddingHorizontal: gutter, paddingBottom: Math.max(24, tabBarClearance) }}
          columnWrapperStyle={columns > 1 ? { gap: columnGap } : undefined}
          ItemSeparatorComponent={RowSeparator} renderItem={renderItem} {...resultRenderPolicy(columns * 3)}
          ListHeaderComponent={phase === 'idle' ? <Text testID="search-discovery-heading" role="heading" className="text-xl font-nav-semibold tracking-tight pb-3">
            {discovery?.sectionName ?? (tmdbToken ? 'Trending movies' : 'Popular movies')}
          </Text> : null}
          ListFooterComponent={phase === 'idle' && discoveryRefreshFailed ? (
            <View className="items-start gap-2 pt-6">
              <Text variant="muted">Could not refresh movies.</Text>
              <Button variant="secondary" onPress={retryDiscovery}><Text>Try again</Text></Button>
            </View>
          ) : phase === 'results' && pending ? (
            <View className="items-center gap-2 py-4" accessibilityLiveRegion="polite">
              <ActivityIndicator color={theme.foreground} accessibilityLabel="Finding more titles" />
            </View>
          ) : null}
          ListEmptyComponent={phase === 'idle' ? discoveryPending ? (
            <View accessibilityRole="progressbar" accessibilityLabel="Loading movies" style={{ flexDirection: 'row', gap: columnGap }}>
              {Array.from({ length: columns }, (_, index) => <View key={index} className="bg-muted rounded-[10px]" style={{ width: cardWidth, aspectRatio: 2 / 3 }} />)}
            </View>
          ) : (
            <View className="items-start gap-3 py-3">
              <Text variant="muted" accessibilityLiveRegion="polite">{discoveryPaused ? 'Connect to the internet to load movies.' : discoveryFailed ? 'Movies are unavailable.' : 'No movies to show. Search for a title.'}</Text>
              {(discoveryFailed || discoveryPaused) && <Button variant="secondary" onPress={retryDiscovery}><Text>Try again</Text></Button>}
            </View>
          ) : <View className="items-center justify-center gap-3 px-2 py-8" style={styles.empty}>
            {phase === 'loading' ? <>
              <ActivityIndicator color={theme.foreground} />
              <Text variant="muted" accessibilityLiveRegion="polite">Searching titles…</Text>
            </> : <>
              <View className="size-12 items-center justify-center rounded-[14px] bg-muted">
                <Icon as={Search} size={24} className="text-muted-foreground" accessible={false} />
              </View>
              <Text role="heading" className="text-center text-xl font-nav-semibold tracking-tight" accessibilityLiveRegion="polite">
                {phase === 'error' ? 'Search is unavailable' : phase === 'filtered-empty' ? 'No results for this type' : 'No titles found'}
              </Text>
              <Text variant="muted" className="text-center" style={styles.description}>
                {phase === 'error' ? 'Check your connection and try again.' : phase === 'filtered-empty' ? 'Choose another result type.' : 'Try another title or spelling.'}
              </Text>
              <View className="flex-row flex-wrap justify-center gap-2 pt-1">
                {phase === 'error' ? <Button variant="outline" onPress={() => queries.forEach(query => void query.refetch())}><Text>Try again</Text></Button> : null}
                {phase === 'filtered-empty' ? <Button variant="outline" onPress={() => changeFilter('all')}><Text>Show all types</Text></Button> : null}
                <Button variant="secondary" onPress={browse}><Text>Browse titles</Text></Button>
              </View>
            </>}
          </View>} />
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  rowGap: { height: 24 },
  empty: { minHeight: 260 },
  description: { maxWidth: 320 },
});
