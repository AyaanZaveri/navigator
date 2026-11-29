import { useAndroidStreamBackPreview } from '@/lib/android-predictive-back';
import { ProgressiveArtwork } from '@/components/effects/progressive-artwork';
import { artworkCandidates } from '@/lib/artwork-quality';
import { GlassAvailabilityProvider } from '@/components/effects/glass-surface';
import { useHeroEdgeZoom } from '@/components/home/use-hero-edge-zoom';
import { Button } from '@/components/ui/button';
import { GlassButton } from '@/components/ui/glass-button';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { TitleWordmark } from '@/components/media/title-wordmark';
import { detailCompactWordmarkLayout, detailIdentityGap } from '@/lib/detail-presentation';
import { heroEdgeContentTranslation, heroEdgeZoomScale } from '@/lib/hero-presentation';
import { titleLogoBounds, useTitleLogo } from '@/lib/title-cache';
import { filterStreams, getAvailableStreamFilterGroups, getStreamPlayback, retainAvailableStreamFilters, streamFilterLabels, type StreamChoice, type StreamPlayback, type StreamSnapshot } from '@/lib/stream-selection';
import { THEME } from '@/lib/theme';
import { groupStreamResults, streamAddonTabs, streamMovieWordmarkLayout, streamResultKeys, streamScreenLayout, type StreamIdentity } from '@/lib/stream-screen';
import { Image } from 'expo-image';
import { LinearGradient } from 'expo-linear-gradient';
import { useIsFocused } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { ChevronLeft, RefreshCw, SearchX, SlidersHorizontal } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { forwardRef, useCallback, useEffect, useMemo, useState, type ComponentProps } from 'react';
import { ActivityIndicator, BackHandler, Platform, ScrollView, SectionList, StyleSheet, View, useWindowDimensions, type LayoutChangeEvent, type ScrollViewProps } from 'react-native';
import { Gesture, GestureDetector, type ComposedGesture } from 'react-native-gesture-handler';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import Animated, { useAnimatedScrollHandler, useAnimatedStyle, useComposedEventHandler, useReducedMotion, useSharedValue } from 'react-native-reanimated';
import { useCollapsibleHeader } from '@/lib/use-collapsible-header';
import { StreamCard } from './stream-card';
import { AndroidBackOutline } from './android-back-outline';
import { StreamFilterChip } from './stream-filter-chip';
import { StreamFilterActions } from './stream-filter-actions';
import { TitleMetadataBadges } from './title-metadata-badges';
import { streamTabletColumns } from '@/lib/stream-tablet-layout';

const AnimatedStreamList = Animated.createAnimatedComponent(SectionList<StreamChoice, ReturnType<typeof groupStreamResults>[number]>);
// Keep scroll view clipping at the viewport, not at the resting glass edges.
const glassPressInset = 16;
const glassRailVerticalInset = 12;

// VirtualizedList supplies its cells and native scroll ref after calling
// renderScrollComponent. Keep the real scroll view and move its virtualized
// content together, without replacing the list with an eager ScrollView.
const ElasticStreamScroll = forwardRef<ScrollView, ScrollViewProps & {
  gesture: ComposedGesture;
  contentMotion: ComponentProps<typeof Animated.View>['style'];
}>(({ gesture, contentMotion, children, ...props }, ref) => (
  <GestureDetector gesture={gesture}>
    <ScrollView {...props} ref={ref}>
      <Animated.View collapsable={false} style={contentMotion}>{children}</Animated.View>
    </ScrollView>
  </GestureDetector>
));

function AddonLogo({ uri }: { uri?: string }) {
  const [failed, setFailed] = useState<string>();
  if (!uri || failed === uri) return null;
  return <Image source={uri} style={{ width: 16, height: 16, borderRadius: 4 }} contentFit="contain"
    cachePolicy="memory-disk" accessible={false} onError={() => setFailed(uri)} />;
}

export function StreamResultsScreen({ identity, episodeLabel, snapshot, onClose, onSelect, onRetry, onSignOut, authPending, authError }: {
  identity: StreamIdentity;
  episodeLabel?: string;
  snapshot: StreamSnapshot;
  onClose: () => void;
  onSelect: (playback: StreamPlayback) => void;
  onRetry: () => void;
  onSignOut: () => void;
  authPending: boolean;
  authError: string | null;
}) {
  const { colorScheme } = useColorScheme();
  const dark = colorScheme === 'dark';
  const theme = THEME[colorScheme ?? 'light'];
  const { width, height, fontScale } = useWindowDimensions();
  const { top, bottom, left, right } = useSafeAreaInsets();
  const [addon, setAddon] = useState<string | null>(null);
  const [filters, setFilters] = useState<string[]>([]);
  const [filterPane, setFilterPane] = useState(false);
  const [failedArtwork, setFailedArtwork] = useState<string[]>([]);
  const artwork = artworkCandidates([identity.artwork, identity.fallbackArtwork], 'full').find(uri => !failedArtwork.includes(uri));
  const hasArtwork = !!artwork;
  const isPad = Platform.OS === 'ios' && Platform.isPad;
  const fullBackdrop = isPad && hasArtwork;
  const { gutter, backGutter, contentWidth: singleContentWidth, toolbarHeight, toolbarPaddingTop, toolbarPaddingBottom, artworkHeight, paddingLeft, paddingRight } = streamScreenLayout(width, { top, left, right }, hasArtwork, height, fontScale, isPad);
  const movie = identity.type === 'movie';
  const safeWidth = width - left - right;
  const tabletColumns = isPad ? streamTabletColumns(safeWidth, fontScale) : null;
  const contentWidth = tabletColumns?.rightWidth ?? singleContentWidth;
  const logoUri = tabletColumns ? identity.titleLogo ?? identity.movieLogo : movie ? identity.movieLogo : undefined;
  const logo = useTitleLogo(logoUri);
  const roomy = safeWidth >= 720;
  const aspect = logo && logo.image.width / logo.image.height;
  const bounds = titleLogoBounds(logo);
  const movieLogo = streamMovieWordmarkLayout(contentWidth, roomy, height, aspect, bounds);
  const tabletLogo = streamMovieWordmarkLayout(tabletColumns?.leftWidth ?? contentWidth, true, height, aspect, bounds);
  const compactLogo = detailCompactWordmarkLayout(safeWidth, gutter, roomy, aspect, bounds);
  const centerMovie = movie && !filterPane && !tabletColumns;
  const focused = useIsFocused();
  const backPreviewView = useAndroidStreamBackPreview(focused, filterPane);
  const scrollY = useSharedValue(0);
  const { surfaceStyle, compactTitleStyle, largeTitleStyle, visibility: headerVisibility, onTitleLayout } = useCollapsibleHeader({
    scrollY, toolbarHeight, initialTitleBounds: { top: Math.max(0, artworkHeight - 100), height: 80 }, forceCollapsed: filterPane, enabled: !tabletColumns,
  });
  const onScroll = useAnimatedScrollHandler(event => { scrollY.set(event.contentOffset.y); });
  const edgeActive = focused && hasArtwork && !filterPane;
  const { edgeGesture, edgeStretch, onEdgeScroll, onScrollLayout, onContentSizeChange } = useHeroEdgeZoom(scrollY, edgeActive, artworkHeight);
  const android = Platform.OS === 'android';
  const reducedMotion = useReducedMotion();
  const measuredArtworkHeight = useSharedValue(artworkHeight);
  const onArtworkLayout = useCallback((event: LayoutChangeEvent) => measuredArtworkHeight.set(event.nativeEvent.layout.height), [measuredArtworkHeight]);
  const artworkMotion = useAnimatedStyle(() => ({
    transform: [{ scale: reducedMotion || !edgeActive ? 1 : heroEdgeZoomScale(scrollY.get(), edgeStretch.get(), measuredArtworkHeight.get(), android) }],
  }));
  const contentMotion = useAnimatedStyle(() => ({
    transform: [{ translateY: heroEdgeContentTranslation(edgeStretch.get(), android && edgeActive && !reducedMotion) }],
  }));
  const scrollHandler = useComposedEventHandler([onScroll, onEdgeScroll]);
  const scrollGesture = useMemo(() => Gesture.Simultaneous(Gesture.Native(), edgeGesture), [edgeGesture]);
  const renderScrollComponent = useCallback((props: ScrollViewProps) => (
    <ElasticStreamScroll {...props} gesture={scrollGesture} contentMotion={contentMotion} />
  ), [scrollGesture, contentMotion]);
  const body = tabletColumns ? { paddingLeft: glassPressInset, paddingRight: glassPressInset } : { paddingLeft, paddingRight };
  const availableAddons = useMemo(() => streamAddonTabs(snapshot), [snapshot.addons, snapshot.streams]);
  const availableFilterGroups = useMemo(() => getAvailableStreamFilterGroups(snapshot.streams, addon), [snapshot.streams, addon]);
  const hasFilters = addon !== null || filters.length > 0;
  const results = useMemo(() => filterStreams(snapshot.streams, '', addon, filters), [snapshot.streams, addon, filters]);
  const keys = useMemo(() => streamResultKeys(snapshot.streams), [snapshot.streams]);
  const sections = useMemo(() => groupStreamResults(results), [results]);
  useEffect(() => {
    if (!snapshot.complete) return;
    if (addon !== null && !availableAddons.some(row => row.id === addon)) { setAddon(null); return; }
    setFilters(previous => retainAvailableStreamFilters(previous, availableFilterGroups));
  }, [snapshot.complete, availableAddons, availableFilterGroups, addon]);
  const changeAddon = (id: string | null) => {
    if (id === addon) return;
    setAddon(id);
    setFilters(previous => retainAvailableStreamFilters(previous, getAvailableStreamFilterGroups(snapshot.streams, id)));
  };
  const back = () => {
    if (filterPane) { scrollY.set(0); setFilterPane(false); }
    else onClose();
  };
  useEffect(() => {
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      if (filterPane) { scrollY.set(0); setFilterPane(false); }
      else onClose();
      return true;
    });
    return () => subscription.remove();
  }, [filterPane, onClose, scrollY]);
  const reset = () => { setAddon(null); setFilters([]); };
  const contrastBack = hasArtwork && !fullBackdrop && !headerVisibility.surface && !filterPane;
  const collapsedBackFill = dark ? '#303030' : theme.muted;
  const heading = identity.episodeTitle || identity.title;
  const titleSubtitle = identity.episodeTitle ? identity.title : undefined;
  const toolbar = <View pointerEvents="box-none" style={[styles.toolbar, {
    height: toolbarHeight, paddingTop: toolbarPaddingTop, paddingBottom: toolbarPaddingBottom,
    paddingLeft: left + gutter, paddingRight: right + gutter,
  }]}>
    {!tabletColumns && <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, { backgroundColor: fullBackdrop ? (dark ? '#0a0a0ae0' : '#fffffff0') : theme.background }, surfaceStyle]} />}
    <View pointerEvents="box-none" style={{ marginStart: backGutter - gutter, marginEnd: gutter - backGutter }}>
      {Platform.OS === 'ios' ? <GlassButton testID="stream-selector-close" size="icon-compact" androidVariant="ghost" className="rounded-full active:bg-transparent"
        glassAppearance={contrastBack ? 'dark' : dark ? 'dark' : 'light'}
        haptic="selection" accessibilityLabel={filterPane ? 'Back to streams' : 'Back to title'} onPress={back}>
        <Icon as={ChevronLeft} size={22} color={contrastBack ? '#fff' : theme.foreground} />
      </GlassButton> : <Button testID="stream-selector-close" size="icon-compact" variant="ghost" className="rounded-full active:bg-transparent"
        style={{ backgroundColor: hasArtwork && !filterPane ? '#28282880' : collapsedBackFill, borderWidth: 0 }}
        haptic="selection" accessibilityLabel={filterPane ? 'Back to streams' : 'Back to title'} onPress={back}>
        <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, styles.backSurface, { backgroundColor: collapsedBackFill }, surfaceStyle]} />
        <AndroidBackOutline lightSurface={!contrastBack && !dark} />
        <Icon as={ChevronLeft} size={22} color={contrastBack ? '#fff' : theme.foreground} />
      </Button>}
    </View>
    {!tabletColumns && <Animated.View pointerEvents="none" accessibilityElementsHidden={!filterPane && !headerVisibility.title}
      accessible={centerMovie ? headerVisibility.title : undefined} accessibilityLabel={centerMovie ? identity.title : undefined}
      importantForAccessibility={filterPane || headerVisibility.title ? 'auto' : 'no-hide-descendants'}
      style={[centerMovie ? { position: 'absolute', top: toolbarPaddingTop, bottom: toolbarPaddingBottom,
        left: left + compactLogo.inset, right: right + compactLogo.inset, alignItems: 'center', justifyContent: 'center' } : styles.toolbarTitle, compactTitleStyle]}>
      {centerMovie && logo ? <TitleWordmark logo={logo} uri={identity.movieLogo} light={!dark}
        slot={{ width: compactLogo.width, height: compactLogo.height }} />
        : <Text role="heading" className={centerMovie ? 'text-base leading-5 font-nav-semibold text-center' : 'text-lg font-nav-semibold'}
          numberOfLines={centerMovie ? 2 : 1}>{filterPane ? 'Filters' : heading}</Text>}
      {!filterPane && !movie && (titleSubtitle || episodeLabel) && <Text variant="muted" numberOfLines={1}>{titleSubtitle ?? episodeLabel}</Text>}
    </Animated.View>}
  </View>;
  const empty = !snapshot.complete && !snapshot.streams.length ? <View style={[body, { gap: 10, paddingTop: 12 }]}>
    {Array.from({ length: 3 }, (_, index) => <View key={index} accessible={false} style={[styles.skeleton, { backgroundColor: dark ? theme.card : theme.muted }]}>
      <View style={{ width: 92, height: 18, borderRadius: 5, backgroundColor: theme.secondary }} />
      <View style={{ width: '85%', height: 14, borderRadius: 5, backgroundColor: theme.secondary }} />
      <View style={{ width: '55%', height: 14, borderRadius: 5, backgroundColor: theme.secondary }} />
    </View>)}
  </View> : <View style={[body, { alignItems: 'center', gap: 10, paddingTop: 32, paddingBottom: 24 }]}>
    <Icon as={SearchX} size={30} color={theme.mutedForeground} />
    <Text className="text-lg font-nav-semibold text-center">{hasFilters ? snapshot.complete ? 'No matching streams' : 'No matching streams yet' : snapshot.error ? 'Could not load streams' : !snapshot.total ? 'No stream add-ons connected' : 'No streams found'}</Text>
    <Text variant="muted" className="text-center">{hasFilters ? 'Try a different filter.' : snapshot.error ?? (!snapshot.total ? 'Install a stream add-on in Stremio, then try again.' : 'Your add-ons returned no streams for this title.')}</Text>
    <GlassButton androidVariant="secondary" className="rounded-full" haptic="selection" onPress={hasFilters ? reset : onRetry}><Text className="text-[15px] font-nav-semibold">{hasFilters ? 'Clear filters' : 'Try again'}</Text></GlassButton>
  </View>;
  return <GlassAvailabilityProvider><View ref={backPreviewView} collapsable={false} testID="stream-selector" accessibilityViewIsModal onAccessibilityEscape={back} style={[StyleSheet.absoluteFill, { backgroundColor: theme.background, zIndex: 10 }]}>
    {fullBackdrop && <Animated.View testID="stream-ipad-backdrop" pointerEvents="none" accessible={false}
      importantForAccessibility="no-hide-descendants" onLayout={onArtworkLayout} style={[styles.artworkStage, artworkMotion]}>
      <Image key={artwork} source={artwork} style={StyleSheet.absoluteFill} contentFit="cover" contentPosition="center"
        cachePolicy="memory-disk" transition={0} onError={() => setFailedArtwork(previous => [...previous, artwork!])} />
      <LinearGradient style={StyleSheet.absoluteFill}
        start={tabletColumns ? { x: 0, y: 0.5 } : undefined} end={tabletColumns ? { x: 1, y: 0.5 } : undefined}
        colors={dark ? ['#000000a8', '#000000c4', '#000000c4'] : ['#ffffffd2', '#ffffffd9', '#ffffffd9']}
        locations={[0, 0.35, 1]} />
    </Animated.View>}
    <StatusBar style={contrastBack || dark ? 'light' : 'dark'} />
    <View style={tabletColumns ? [styles.columns, { paddingLeft: left + tabletColumns.inset, paddingRight: right + tabletColumns.inset, gap: tabletColumns.gap }] : styles.fill}>
      {tabletColumns && <ScrollView testID="stream-tablet-identity" style={{ width: tabletColumns.leftWidth }}
        contentInsetAdjustmentBehavior="never" showsVerticalScrollIndicator={false}
        contentContainerStyle={[styles.tabletIdentity, { paddingTop: toolbarHeight, paddingBottom: bottom + 24 }]}>
        <View style={styles.tabletTitleGroup}>
          <View testID="stream-selector-title" style={styles.tabletTitle}>
            {logo ? <TitleWordmark logo={logo} uri={logoUri} light={!dark} slot={tabletLogo} canvasWidth={tabletColumns.leftWidth} accessibilityLabel={identity.title} />
              : <Text role="heading" className="text-[32px] leading-[37px] font-nav-semibold tracking-tight text-center">{identity.title}</Text>}
          </View>
          {((!movie && (episodeLabel || identity.episodeTitle)) || identity.metadata) && <View style={styles.tabletDetailsGroup}>
            {!movie && (episodeLabel || identity.episodeTitle) && <View style={styles.tabletEpisode}>
              {episodeLabel && <Text className="text-sm font-nav-semibold text-center text-foreground">{episodeLabel}</Text>}
              {identity.episodeTitle && <Text role="heading" className="text-[36px] leading-[42px] font-nav-semibold tracking-tight text-center">{identity.episodeTitle}</Text>}
            </View>}
            {identity.metadata && <TitleMetadataBadges {...identity.metadata} centered />}
          </View>}
        </View>
        {!!identity.description && <Text className="text-[15px] leading-[23px] text-center" numberOfLines={6} accessibilityLabel={identity.description}>{identity.description}</Text>}
      </ScrollView>}
      <View testID={tabletColumns ? 'stream-tablet-results' : undefined} style={tabletColumns ? [styles.resultsPane, {
        width: tabletColumns.rightWidth + glassPressInset * 2,
        marginHorizontal: -glassPressInset,
        paddingTop: Math.max(0, top + 8 - glassRailVerticalInset),
      }] : styles.fill}>
    {filterPane ? <ScrollView style={{ flex: 1 }} contentContainerStyle={[body, { flexGrow: 1, paddingTop: tabletColumns ? 8 + glassRailVerticalInset : toolbarHeight + 12, paddingBottom: bottom + 24, gap: 20 }]} keyboardShouldPersistTaps="handled">
      {tabletColumns && <Text role="heading" className="text-xl font-nav-semibold">Filters</Text>}
      {availableFilterGroups.length === 0 && <Text variant="muted">{snapshot.complete ? 'No quality filters available for these streams.' : 'Waiting for stream details…'}</Text>}
      {availableFilterGroups.map(group => <View key={group.label} style={{ gap: 8 }}>
        <Text role="heading" className="text-base font-nav-semibold">{group.label}</Text>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 8 }}>
          {group.options.map(option => <StreamFilterChip key={option} option={option} label={streamFilterLabels[option] ?? option} dark={dark} glass={Platform.OS === 'ios'}
            selected={filters.includes(option)} onToggle={value => setFilters(previous => previous.includes(value) ? previous.filter(item => item !== value) : [...previous, value])} />)}
        </View>
      </View>)}
      <StreamFilterActions count={results.length} active={filters.length > 0} contentWidth={contentWidth} fontScale={fontScale}
        onApply={() => { scrollY.set(0); setFilterPane(false); }} onClear={() => setFilters([])} />
    </ScrollView> : <AnimatedStreamList sections={sections} keyExtractor={stream => keys.get(stream)!} stickySectionHeadersEnabled={false}
      contentInsetAdjustmentBehavior="never"
      initialNumToRender={8} windowSize={5} showsVerticalScrollIndicator={false}
      renderScrollComponent={android ? renderScrollComponent : undefined}
      onScroll={scrollHandler} onLayout={onScrollLayout} onContentSizeChange={onContentSizeChange} scrollEventThrottle={16}
      overScrollMode={hasArtwork ? 'never' : 'auto'} alwaysBounceVertical={hasArtwork}
      contentContainerStyle={{ paddingTop: tabletColumns ? glassRailVerticalInset : 0, paddingBottom: bottom + 20 }}
      ListHeaderComponent={<>
        {!tabletColumns && <View style={[body, { minHeight: artworkHeight, paddingTop: toolbarHeight + 12, paddingBottom: 20, justifyContent: 'flex-end' }]}>
          {hasArtwork && !fullBackdrop && <Animated.View pointerEvents="none" onLayout={onArtworkLayout} style={[styles.artworkStage, artworkMotion]}>
            <ProgressiveArtwork uri={artwork!} backgroundColor={theme.background} light={!dark} contentPosition="center" onError={() => setFailedArtwork(previous => [...previous, artwork!])} />
            <LinearGradient style={StyleSheet.absoluteFill} colors={['#000000a6', '#00000070', 'transparent', theme.background, theme.background]} locations={[0, .12, .46, .88, 1]} />
          </Animated.View>}
          <Animated.View onLayout={onTitleLayout} accessibilityElementsHidden={headerVisibility.title}
            accessible={movie ? !headerVisibility.title : undefined} accessibilityLabel={movie ? identity.title : undefined}
            testID={movie ? 'stream-selector-title' : undefined}
            importantForAccessibility={headerVisibility.title ? 'no-hide-descendants' : 'auto'} style={[styles.largeTitle, movie && styles.centerTitle, largeTitleStyle]}>
            {movie && logo ? <TitleWordmark logo={logo} uri={identity.movieLogo} light={!dark} slot={movieLogo} canvasWidth={contentWidth} /> : <>
              {episodeLabel && <Text className="text-sm font-nav-semibold text-muted-foreground">{episodeLabel}</Text>}
              <Text testID={movie ? undefined : 'stream-selector-title'} role="heading" className="text-[30px] leading-[35px] font-nav-semibold tracking-tight"
                style={movie ? { textAlign: 'center' } : undefined}>{heading}</Text>
              {titleSubtitle && <Text className="text-base text-muted-foreground">{titleSubtitle}</Text>}
            </>}
          </Animated.View>
        </View>}
        <View style={[body, { gap: 8, paddingBottom: 12 }]}>
          <ScrollView horizontal showsHorizontalScrollIndicator={false} style={[styles.pillScroll, Platform.OS === 'ios' && styles.glassPillScroll]}
            contentContainerStyle={[styles.pillRail, Platform.OS === 'ios' && styles.glassPillRail]}>
            {/* Account for the icon target insets so Refresh, Filters and All have equal visible gaps. */}
            <View style={[styles.toolbarActions, { gap: filters.length ? 4 : 0, marginEnd: filters.length ? 2 : -2 }]}>
              <GlassButton testID="stream-refresh" size="icon-compact" androidVariant="secondary" className="rounded-full active:bg-secondary"
                accessibilityLabel={snapshot.complete ? 'Refresh streams' : 'Loading streams. Refresh'} haptic="selection" onPress={onRetry}>
                {snapshot.complete ? <Icon as={RefreshCw} size={18} color={theme.foreground} /> : <ActivityIndicator size="small" color={theme.foreground} />}
              </GlassButton>
              <GlassButton testID="stream-quality-filter" size={filters.length ? 'compact' : 'icon-compact'} androidVariant={filters.length ? 'default' : 'secondary'}
                glassAppearance={filters.length ? dark ? 'light' : 'dark' : undefined}
                glassTintColor={filters.length ? theme.foreground : undefined}
                className={filters.length ? 'rounded-full active:opacity-100' : 'rounded-full active:bg-secondary'} accessibilityLabel={`Filters${filters.length ? `, ${filters.length} selected` : ''}`}
                accessibilityState={{ selected: !!filters.length }} haptic="selection" onPress={() => setFilterPane(true)}>
                <Icon as={SlidersHorizontal} size={18} color={filters.length ? theme.background : theme.foreground} />
                {!!filters.length && <Text className="text-sm font-nav-medium" style={{ color: theme.background }}>{filters.length}</Text>}
              </GlassButton>
            </View>
            {[{ id: null, name: 'All', logo: undefined, count: snapshot.streams.length }, ...availableAddons].map((row, index) => {
              const selected = addon === row.id;
              const showCount = row.count > 0 || snapshot.complete;
              const mutedColor = selected ? THEME[dark ? 'light' : 'dark'].mutedForeground : theme.mutedForeground;
              return <GlassButton key={row.id ?? 'all'} testID={`stream-addon-${index}`} size="compact"
                androidVariant={selected ? 'default' : 'secondary'} androidFeedback="scale" haptic="selection"
                glassAppearance={selected ? dark ? 'light' : 'dark' : undefined}
                glassTintColor={selected ? theme.foreground : undefined}
                className={selected ? 'rounded-full min-w-12 active:opacity-100' : 'rounded-full min-w-12 active:bg-secondary'}
                accessibilityLabel={`${row.name}${showCount ? `, ${row.count} ${row.count === 1 ? 'stream' : 'streams'}` : ''}`}
                accessibilityState={{ selected }} onPress={() => changeAddon(row.id)}>
                <AddonLogo uri={row.logo} />
                <Text className="text-sm font-nav-semibold" numberOfLines={1} style={{ color: selected ? theme.background : theme.foreground, maxWidth: 180 }}>{row.name}</Text>
                {showCount && <Text className="text-sm font-nav" style={{ color: mutedColor, fontVariant: ['tabular-nums'] }}>{row.count}</Text>}
              </GlassButton>;
            })}
          </ScrollView>
          {authError && <Text accessibilityRole="alert" className="text-sm text-destructive">{authError}</Text>}
        </View>
      </>}
      renderSectionHeader={({ section }) => <View style={[body, styles.sectionHeading]}>
        <Text role="heading" className="shrink text-base font-nav-bold">{section.title}</Text>
        <AddonLogo uri={section.data[0]?.addonLogo} />
      </View>}
      renderItem={({ item }) => {
        const playback = getStreamPlayback(item);
        return <View style={[body, { paddingBottom: 12 }]}><StreamCard stream={item} action={playback?.kind} onSelect={() => { if (playback) onSelect(playback); }} /></View>;
      }}
      ListEmptyComponent={empty}
      ListFooterComponent={snapshot.complete ? <View style={[body, { gap: 8, paddingTop: 12 }]}>
        {snapshot.error && !!snapshot.streams.length && <GlassButton androidVariant="secondary" className={android ? undefined : "rounded-full"} onPress={onRetry}><Text>Retry add-ons</Text></GlassButton>}
        <GlassButton androidVariant="ghost" className={android ? undefined : "rounded-full"} loading={authPending} onPress={onSignOut}><Text className="text-muted-foreground">Sign out</Text></GlassButton>
      </View> : null} />}
      </View>
    </View>
    {toolbar}
  </View></GlassAvailabilityProvider>;
}

const styles = StyleSheet.create({
  fill: { flex: 1, minWidth: 0 },
  columns: { flex: 1, flexDirection: 'row', alignItems: 'stretch' },
  tabletIdentity: { flexGrow: 1, justifyContent: 'center', alignItems: 'center', gap: 16 },
  tabletTitleGroup: { alignItems: 'center', width: '100%', gap: detailIdentityGap(true) },
  tabletTitle: { alignItems: 'center', width: '100%' },
  tabletDetailsGroup: { alignItems: 'center', width: '100%', gap: 12 },
  tabletEpisode: { alignItems: 'center', gap: 4, width: '100%' },
  resultsPane: { minWidth: 0, flexShrink: 0 },
  artworkStage: { ...StyleSheet.absoluteFill, overflow: 'hidden', transformOrigin: 'center bottom' },
  toolbar: { position: 'absolute', top: 0, left: 0, right: 0, flexDirection: 'row', alignItems: 'center', gap: 12 },
  toolbarTitle: { flex: 1, minWidth: 0 },
  backSurface: { borderRadius: 999 },
  largeTitle: { gap: 4 },
  centerTitle: { alignItems: 'center' },
  // Include the leading half of Refresh's larger touch target in the gutter.
  pillScroll: { marginStart: -4 },
  pillRail: { gap: 6, alignItems: 'center' },
  // Native glass grows outside its 40-point pill. Widen the clipped viewport
  // and add matching content padding so the resting alignment stays the same.
  glassPillScroll: { marginStart: -glassPressInset, marginEnd: -glassPressInset, marginVertical: -glassRailVerticalInset },
  glassPillRail: { paddingStart: glassPressInset - 4, paddingEnd: glassPressInset, paddingVertical: glassRailVerticalInset },
  toolbarActions: { flexDirection: 'row', alignItems: 'center' },
  sectionHeading: { flexDirection: 'row', alignItems: 'center', gap: 8, paddingTop: 12, paddingBottom: 10 },
  skeleton: { minHeight: 104, borderRadius: 16, padding: 14, gap: 10 },
});
