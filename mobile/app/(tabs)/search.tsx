import { resultRenderPolicy } from '@/lib/list-render-policy';
import { MediaZoomCell } from '@/components/media/media-zoom-layer';
import { MediaCard } from '@/components/media/media-card';
import { SearchField } from '@/components/search/search-field';
import { SearchFilters } from '@/components/search/search-filters';
import { Button } from '@/components/ui/button';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { searchTitles } from '@/lib/home-api';
import { mediaKey, type MediaItem } from '@/lib/home-catalog';
import { searchGridLayout, searchPhase, searchPresentation, searchToolbarLayout, type SearchFilter } from '@/lib/search-presentation';
import { THEME } from '@/lib/theme';
import { rememberTitleSummary, useTitlePrefetch } from '@/lib/title-cache';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useIsFocused, useRouter } from 'expo-router';
import { Search } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { ActivityIndicator, FlatList, Keyboard, Platform, StyleSheet, View, useWindowDimensions } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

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
  const { width, fontScale } = useWindowDimensions();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const [measuredWidth, setMeasuredWidth] = useState(0);
  const [value, setValue] = useState('');
  const [term, setTerm] = useState('');
  const [filter, setFilter] = useState<SearchFilter>('all');
  const list = useRef<FlatList<MediaItem>>(null);
  const router = useRouter();
  const client = useQueryClient();
  const editedTerm = value.trim();
  useEffect(() => {
    if (editedTerm === term) return;
    const timer = setTimeout(() => setTerm(editedTerm), 300);
    return () => clearTimeout(timer);
  }, [editedTerm, term]);
  const query = useQuery({
    queryKey: ['title-search', term], queryFn: ({ signal }) => searchTitles(term, signal),
    enabled: !!term && term === editedTerm, staleTime: 5 * 60 * 1000, retry: false,
  });
  const contentWidth = measuredWidth || width - left - right;
  const { gutter, columns, cardWidth, columnGap } = searchGridLayout(contentWidth, fontScale);
  const toolbar = searchToolbarLayout(contentWidth - gutter * 2, fontScale);
  const presentation = useMemo(() => searchPresentation(term === editedTerm ? query.data ?? EMPTY : EMPTY, filter, term), [term, editedTerm, query.data, filter]);
  const phase = searchPhase(value, term, query.isPending, query.isError, presentation.counts.all, presentation.items.length);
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
      <FocusedSearchPrefetch items={phase === 'results' ? presentation.items : EMPTY} />
      <View className="flex-1" onLayout={({ nativeEvent }) => setMeasuredWidth(nativeEvent.layout.width)}>
        <View style={{ paddingHorizontal: gutter, paddingTop: 12, paddingBottom: 20, gap: 24 }}>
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
        <FlatList ref={list} key={columns} testID="search-results" data={phase === 'results' ? presentation.items : EMPTY}
          keyExtractor={mediaKey} CellRendererComponent={Platform.OS === 'ios' ? MediaZoomCell : undefined} numColumns={columns} keyboardShouldPersistTaps="handled" keyboardDismissMode="on-drag"
          contentInsetAdjustmentBehavior="automatic" automaticallyAdjustKeyboardInsets={Platform.OS === 'ios'}
          contentContainerStyle={{ paddingHorizontal: gutter, paddingBottom: 24 }}
          columnWrapperStyle={columns > 1 ? { gap: columnGap } : undefined}
          ItemSeparatorComponent={RowSeparator} renderItem={renderItem} {...resultRenderPolicy(columns * 3)}
          ListEmptyComponent={phase === 'idle' ? null : <View className="items-center justify-center gap-3 px-2 py-8" style={styles.empty}>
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
                {phase === 'error' ? <Button variant="outline" onPress={() => void query.refetch()}><Text>Try again</Text></Button> : null}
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
