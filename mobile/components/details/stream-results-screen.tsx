import { FlashList } from '@shopify/flash-list';
import { useViewport } from '@/lib/viewport';
import { resultRenderPolicy } from '@/lib/list-render-policy';
import { useAndroidStreamBackPreview } from '@/lib/android-predictive-back';
import { ProgressiveArtwork } from '@/components/effects/progressive-artwork';
import { artworkCandidates } from '@/lib/artwork-quality';
import { useHeroEdgeZoom } from '@/components/home/use-hero-edge-zoom';
import { GlassButton } from '@/components/ui/glass-button';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { ShimmerText } from '@/components/ui/shimmer-text';
import { TitleWordmark } from '@/components/media/title-wordmark';
import { RevealingImage } from '@/components/media/revealing-image';
import { detailCompactWordmarkLayout, detailIdentityGap } from '@/lib/detail-presentation';
import { heroEdgeContentTranslation, heroEdgeZoomScale } from '@/lib/hero-presentation';
import { titleLogoBounds, useTitleLogoState } from '@/lib/title-cache';
import { filterStreams, getAvailableStreamFilterGroups, getStreamPlayback, retainAvailableStreamFilters, streamFilterLabels, type StreamChoice, type StreamPlayback, type StreamSnapshot } from '@/lib/stream-selection';
import { THEME } from '@/lib/theme';
import { groupStreamResults, STREAM_GLASS_PRESS_INSET, streamGlassRailFits, streamAddonTabs, streamEmptyState, streamMovieWordmarkLayout, streamResultEntries, streamResultKeys, streamScreenLayout, type StreamEntry, type StreamIdentity } from '@/lib/stream-screen';
import { Image } from 'expo-image';
import { LinearGradient } from 'expo-linear-gradient';
import { useIsFocused } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { RefreshCw, SearchX, SlidersHorizontal } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { forwardRef, memo, useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { BackHandler, I18nManager, Platform, ScrollView, SectionList, StyleSheet, View, type LayoutChangeEvent, type ScrollViewProps } from 'react-native';
import { Gesture, GestureDetector, type ComposedGesture } from 'react-native-gesture-handler';
import Animated, { useAnimatedScrollHandler, useAnimatedStyle, useComposedEventHandler, useDerivedValue, useReducedMotion, useSharedValue } from 'react-native-reanimated';
import { useCollapsibleHeader } from '@/lib/use-collapsible-header';
import { StreamCard, StreamCardSkeleton } from './stream-card';
import { BackControl } from './back-control';
import { StreamFilterChip } from './stream-filter-chip';
import { StreamFilterActions } from './stream-filter-actions';
import { Synopsis } from './synopsis';
import { TitleMetadataBadges } from './title-metadata-badges';
import { useStreamDismissPan, type StreamDismissGeometry } from './stream-page-transition';
import { streamTabletColumns, streamTabletSynopsisLines } from '@/lib/stream-tablet-layout';

const AnimatedFlashStreamList = Animated.createAnimatedComponent(FlashList<StreamEntry>);
const AnimatedStreamList = Animated.createAnimatedComponent(SectionList<StreamChoice, ReturnType<typeof groupStreamResults>[number]>);
// Keep scroll view clipping at the viewport, not at the resting glass edges.
const glassPressInset = STREAM_GLASS_PRESS_INSET;
const glassRailVerticalInset = STREAM_GLASS_PRESS_INSET;

/** Compact glass grows beyond its resting frame. Preserve the actual
 * horizontal scroll edge when content overflows, but not when all pills fit.
 * At rest the pills line up with the stream column. Overflow scrolls to the
 * window edge on the trailing side, as Apple's horizontal shelves do. The
 * leading edge stays at the column in the iPad split layout. */
function StreamProviderRail({ leadingBleed, trailingBleed, geometry, children }: { leadingBleed: number; trailingBleed: number; geometry: StreamDismissGeometry; children: ReactNode }) {
  const ios = Platform.OS === 'ios';
  const [viewportWidth, setViewportWidth] = useState(0);
  const [contentWidth, setContentWidth] = useState(0);
  const fits = ios && streamGlassRailFits(viewportWidth, contentWidth);
  // Sideways pans on an overflowing rail scroll it instead of starting an
  // edge dismissal. The value is reset when the rail leaves the page.
  const { providerRailOverflows } = geometry;
  const overflows = ios && viewportWidth > 0 && contentWidth > 0 && !fits;
  useLayoutEffect(() => { providerRailOverflows.set(overflows); }, [providerRailOverflows, overflows]);
  useLayoutEffect(() => () => providerRailOverflows.set(false), [providerRailOverflows]);
  const dismissPan = useStreamDismissPan();
  const nativeScroll = useMemo(() => dismissPan ? Gesture.Native().requireExternalGestureToFail(dismissPan) : undefined, [dismissPan]);
  const rail = <ScrollView horizontal showsHorizontalScrollIndicator={false}
    onLayout={ios ? event => setViewportWidth(event.nativeEvent.layout.width) : undefined}
    onContentSizeChange={ios ? content => setContentWidth(content) : undefined}
    style={[{ marginStart: -leadingBleed, marginEnd: -trailingBleed }, ios && { marginVertical: -glassRailVerticalInset }, fits && styles.unclippedRail]}
    contentContainerStyle={[styles.pillRail, { paddingStart: Math.max(0, leadingBleed - 4), paddingEnd: trailingBleed }, ios && { paddingVertical: glassRailVerticalInset }]}>
    {children}
  </ScrollView>;
  return <Animated.View ref={geometry.providerRail} collapsable={false}>
    {nativeScroll ? <GestureDetector gesture={nativeScroll}>{rail}</GestureDetector> : rail}
  </Animated.View>;
}

// Translate individual recycled cells at the overscroll edge instead of
// wrapping the entire recycler in one animated native view.
const ElasticStreamScroll = forwardRef<ScrollView, ScrollViewProps & { gesture: ComposedGesture }>(({ gesture, ...props }, ref) => (
  <GestureDetector gesture={gesture}>
    <ScrollView {...props} ref={ref} />
  </GestureDetector>
));

function AddonLogo({ uri }: { uri?: string }) {
  const [failed, setFailed] = useState<string>();
  if (!uri || failed === uri) return null;
  return <Image source={uri} recyclingKey={uri} style={{ width: 16, height: 16, borderRadius: 4 }} contentFit="contain"
    cachePolicy="memory-disk" accessible={false} onError={() => setFailed(uri)} />;
}

const StreamResultRow = memo(function StreamResultRow({ stream, body, onSelect }: {
  stream: StreamChoice;
  body: { paddingLeft: number; paddingRight: number };
  onSelect: (playback: StreamPlayback) => void;
}) {
  const playback = useMemo(() => getStreamPlayback(stream), [stream]);
  const select = useCallback(() => { if (playback) onSelect(playback); }, [playback, onSelect]);
  return <View style={[body, styles.streamRow]}><StreamCard stream={stream} action={playback?.kind} onSelect={select} /></View>;
});

export function StreamResultsScreen({ dismissGeometry, identity, episodeLabel, snapshot, onClose, onSelect, onRetry }: {
  dismissGeometry: StreamDismissGeometry;
  identity: StreamIdentity;
  episodeLabel?: string;
  snapshot: StreamSnapshot;
  onClose: () => void;
  onSelect: (playback: StreamPlayback) => void;
  onRetry: () => void;
}) {
  const { colorScheme } = useColorScheme();
  const dark = colorScheme === 'dark';
  const theme = THEME[colorScheme ?? 'light'];
  const { width, height, fontScale, insets: { top, bottom, left, right } } = useViewport();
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
  const tabletColumns = isPad && height - toolbarHeight - bottom >= 280 * Math.max(1, fontScale) ? streamTabletColumns(safeWidth, fontScale) : null;
  const contentWidth = tabletColumns?.rightWidth ?? singleContentWidth;
  const logoUri = tabletColumns ? identity.titleLogo ?? identity.movieLogo : movie ? identity.movieLogo : undefined;
  const { logo, unavailable: logoUnavailable } = useTitleLogoState(logoUri);
  const lateLogo = useRef(!logo).current;
  const roomy = safeWidth >= 720;
  const aspect = logo && logo.image.width / logo.image.height;
  const bounds = titleLogoBounds(logo);
  const movieLogo = streamMovieWordmarkLayout(contentWidth, roomy, height, aspect, bounds);
  const tabletLogo = streamMovieWordmarkLayout(tabletColumns?.leftWidth ?? contentWidth, true, height, aspect, bounds);
  const compactLogo = detailCompactWordmarkLayout(safeWidth, gutter, roomy, aspect, bounds);
  const centerMovie = movie && !filterPane && !tabletColumns;
  const focused = useIsFocused();
  const backPreviewView = useAndroidStreamBackPreview(focused, filterPane);
  const { scrollY, identityRight, filterPane: dragFilterPane } = dismissGeometry;
  useLayoutEffect(() => {
    identityRight.set(tabletColumns ? left + tabletColumns.inset + tabletColumns.leftWidth : 0);
    dragFilterPane.set(filterPane);
  }, [identityRight, dragFilterPane, filterPane, left, tabletColumns?.inset, tabletColumns?.leftWidth]);
  const { surfaceStyle, compactTitleStyle, largeTitleStyle, visibility: headerVisibility, onTitleLayout } = useCollapsibleHeader({
    scrollY, toolbarHeight, initialTitleBounds: { top: Math.max(0, artworkHeight - 100), height: 80 }, forceCollapsed: filterPane, enabled: !tabletColumns,
  });
  const onScroll = useAnimatedScrollHandler(event => { scrollY.set(event.contentOffset.y); });
  // Match the title page stretch. On iOS the scale follows only the native
  // negative scroll offset: the dismiss pan runs first and the list scrolls only
  // after it fails, so the artwork stays at rest while a dismissal owns the pull.
  const edgeActive = focused && !isPad && hasArtwork && !filterPane;
  const { scrollGesture, edgeStretch, onEdgeScroll, onScrollLayout, onContentSizeChange } = useHeroEdgeZoom(scrollY, edgeActive, artworkHeight);
  const android = Platform.OS === 'android';
  const reducedMotion = useReducedMotion();
  const measuredArtworkHeight = useSharedValue(artworkHeight);
  const onArtworkLayout = useCallback((event: LayoutChangeEvent) => measuredArtworkHeight.set(event.nativeEvent.layout.height), [measuredArtworkHeight]);
  const artworkScale = useDerivedValue(() => reducedMotion || !edgeActive ? 1 : heroEdgeZoomScale(scrollY.get(), edgeStretch.get(), measuredArtworkHeight.get(), android));
  const artworkMotion = useAnimatedStyle(() => ({ transform: [{ scale: artworkScale.get() }] }));
  const contentMotion = useAnimatedStyle(() => ({
    transform: [{ translateY: heroEdgeContentTranslation(edgeStretch.get(), android && edgeActive && !reducedMotion) }],
  }));
  const scrollHandler = useComposedEventHandler([onScroll, onEdgeScroll]);
  const dismissPan = useStreamDismissPan();
  // Let the pan decide intent first. It fails within 14 points for normal
  // scrolling, allowing the native list to take over without a JS roundtrip.
  const iosScrollGesture = useMemo(() => dismissPan ? Gesture.Simultaneous(Gesture.Native().requireExternalGestureToFail(dismissPan)) : undefined, [dismissPan]);
  const renderIosScrollComponent = useCallback((props: ScrollViewProps) => (
    iosScrollGesture ? <ElasticStreamScroll {...props} gesture={iosScrollGesture} /> : <ScrollView {...props} />
  ), [iosScrollGesture]);
  const renderScrollComponent = useCallback((props: ScrollViewProps) => (
    <ElasticStreamScroll {...props} gesture={scrollGesture} />
  ), [scrollGesture]);
  // The iPad results pane runs to the window's trailing edge, so the addon
  // rail and list scrolling are not cut off in the margin beside the cards.
  const rtl = I18nManager.isRTL;
  const trailingMargin = tabletColumns ? (rtl ? left : right) + tabletColumns.inset : 0;
  const body = useMemo(() => tabletColumns
    ? { paddingLeft: rtl ? trailingMargin : glassPressInset, paddingRight: rtl ? glassPressInset : trailingMargin }
    : { paddingLeft, paddingRight }, [!!tabletColumns, rtl, trailingMargin, paddingLeft, paddingRight]);
  const railLeading = tabletColumns ? glassPressInset : rtl ? body.paddingRight : body.paddingLeft;
  const railTrailing = tabletColumns ? trailingMargin : rtl ? body.paddingLeft : body.paddingRight;
  const renderStream = useCallback(({ item }: { item: StreamChoice }) => <StreamResultRow stream={item} body={body} onSelect={onSelect} />, [body, onSelect]);
  const availableAddons = useMemo(() => streamAddonTabs(snapshot), [snapshot.addons, snapshot.streams]);
  const availableFilterGroups = useMemo(() => getAvailableStreamFilterGroups(snapshot.streams, addon), [snapshot.streams, addon]);
  const hasFilters = addon !== null || filters.length > 0;
  const results = useMemo(() => filterStreams(snapshot.streams, '', addon, filters), [snapshot.streams, addon, filters]);
  const keys = useMemo(() => streamResultKeys(snapshot.streams), [snapshot.streams]);
  const sections = useMemo(() => groupStreamResults(results), [results]);
  const entries = useMemo(() => streamResultEntries(sections, keys), [sections, keys]);
  const renderEntry = useCallback(({ item }: { item: StreamEntry }) => <Animated.View style={contentMotion}>
    {item.kind === 'heading' ? <View style={[body, styles.sectionHeading]}>
      <Text role="heading" className="shrink text-base font-nav-bold">{item.section.title}</Text>
      <AddonLogo uri={item.section.data[0]?.addonLogo} />
    </View> : <StreamResultRow stream={item.stream} body={body} onSelect={onSelect} />}
  </Animated.View>, [body, contentMotion, onSelect]);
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
  const heading = identity.episodeTitle || identity.title;
  const titleSubtitle = identity.episodeTitle ? identity.title : undefined;
  const showSynopsisFallback = !movie && !!identity.description && !identity.metadata?.episode?.description?.trim();
  const [tabletTitleHeight, setTabletTitleHeight] = useState<number>();
  const synopsisLines = streamTabletSynopsisLines(
    height - toolbarHeight - bottom - 24,
    tabletTitleHeight ?? tabletLogo.height + (movie ? 56 : 160) * Math.max(1, fontScale),
    fontScale, movie, showSynopsisFallback,
  );
  const toolbar = <View pointerEvents="box-none" style={[styles.toolbar, {
    height: toolbarHeight, paddingTop: toolbarPaddingTop, paddingBottom: toolbarPaddingBottom,
    paddingLeft: left + gutter, paddingRight: right + gutter,
  }]}>
    {/* The filter pane has no artwork to blend into, so its surface ends at
        the control row, like a standard navigation bar. */}
    {!tabletColumns && <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, { backgroundColor: fullBackdrop ? (dark ? '#0a0a0ae0' : '#fffffff0') : theme.background }, filterPane && { bottom: toolbarPaddingBottom }, surfaceStyle]} />}
    <View pointerEvents="box-none" style={{ marginStart: backGutter - gutter, marginEnd: gutter - backGutter }}>
      <BackControl testID="stream-selector-close" accessibilityLabel={filterPane ? 'Back to streams' : 'Back to title'}
        onBack={back} collapsed={!contrastBack} collapsedSurfaceStyle={hasArtwork && !filterPane ? surfaceStyle : undefined} />
    </View>
    {!tabletColumns && <Animated.View pointerEvents="none" accessibilityElementsHidden={!filterPane && !headerVisibility.title}
      accessible={centerMovie ? headerVisibility.title : undefined} accessibilityLabel={centerMovie ? identity.title : undefined}
      importantForAccessibility={filterPane || headerVisibility.title ? 'auto' : 'no-hide-descendants'}
      style={[centerMovie ? { position: 'absolute', top: toolbarPaddingTop, bottom: toolbarPaddingBottom,
        left: left + compactLogo.inset, right: right + compactLogo.inset, alignItems: 'center', justifyContent: 'center' } : styles.toolbarTitle, compactTitleStyle]}>
      {centerMovie && logo ? <TitleWordmark logo={logo} uri={identity.movieLogo} light={!dark} reveal={false}
        slot={{ width: compactLogo.width, height: compactLogo.height }} />
        : (!centerMovie || logoUnavailable) && <Text role="heading" className={centerMovie ? 'text-base leading-5 font-nav-semibold text-center' : 'text-lg font-nav-semibold'}
          numberOfLines={centerMovie ? 2 : 1}>{filterPane ? 'Filters' : heading}</Text>}
      {!filterPane && !movie && (titleSubtitle || episodeLabel) && <Text variant="muted" numberOfLines={1}>{titleSubtitle ?? episodeLabel}</Text>}
    </Animated.View>}
  </View>;
  const emptyState = streamEmptyState(snapshot, hasFilters);
  const empty = emptyState.kind === 'loading' ? <>
    <View style={[body, styles.sectionHeading]}>
      <ShimmerText className="text-base font-nav-bold" color={theme.mutedForeground} highlightColor={theme.foreground} active={focused}>Finding streams…</ShimmerText>
    </View>
    {Array.from({ length: tabletColumns ? 3 : 2 }, (_, index) => <View key={index} style={[body, styles.streamRow]}><StreamCardSkeleton /></View>)}
  </> : <View style={[body, { alignItems: 'center', gap: 10, paddingTop: 32, paddingBottom: 24 }]}>
    {snapshot.complete && <Icon as={SearchX} size={30} color={theme.mutedForeground} />}
    <Text className="text-lg font-nav-semibold text-center" accessibilityLiveRegion="polite">{emptyState.title}</Text>
    <Text variant="muted" className="text-center">{emptyState.detail}</Text>
    {hasFilters && <GlassButton androidVariant="secondary" className="rounded-full" haptic="selection" onPress={reset}><Text className="text-[15px] font-nav-semibold">Clear filters</Text></GlassButton>}
  </View>;
  const listHeader = <Animated.View style={android ? contentMotion : undefined}>
        {!tabletColumns && <View style={[body, { minHeight: artworkHeight, paddingTop: toolbarHeight + 12, paddingBottom: movie ? 24 : 16, justifyContent: 'flex-end' }]}>
          {hasArtwork && !fullBackdrop && <Animated.View pointerEvents="none" onLayout={onArtworkLayout} style={[styles.artworkStage, artworkMotion]}>
            <ProgressiveArtwork uri={artwork!} backgroundColor={theme.background} light={!dark} contentPosition="center"
              // The screen stays up only until the player covers it. Do not
              // drop the artwork when the player route takes focus.
              holdOnBlur onError={() => setFailedArtwork(previous => [...previous, artwork!])} />
            <LinearGradient style={StyleSheet.absoluteFill} colors={['#000000a6', '#00000070', 'transparent', theme.background, theme.background]} locations={[0, .12, .46, .88, 1]} />
          </Animated.View>}
          <Animated.View onLayout={onTitleLayout} accessibilityElementsHidden={headerVisibility.title}
            accessible={movie ? !headerVisibility.title : undefined} accessibilityLabel={movie ? identity.title : undefined}
            testID={movie ? 'stream-selector-title' : undefined}
            importantForAccessibility={headerVisibility.title ? 'no-hide-descendants' : 'auto'} style={[styles.largeTitle, movie && styles.centerTitle, largeTitleStyle]}>
            {movie && logo ? <TitleWordmark logo={logo} uri={identity.movieLogo} light={!dark} slot={movieLogo} canvasWidth={contentWidth} revealArrival={lateLogo} /> : movie && !logoUnavailable ? <View style={movieLogo} /> : <>
              {episodeLabel && <Text className="text-sm font-nav-semibold text-muted-foreground">{episodeLabel}</Text>}
              <Text testID={movie ? undefined : 'stream-selector-title'} role="heading" className="text-[30px] leading-[35px] font-nav-semibold tracking-tight"
                style={movie ? { textAlign: 'center' } : undefined}>{heading}</Text>
              {titleSubtitle && <Text className="text-base text-muted-foreground">{titleSubtitle}</Text>}
            </>}
          </Animated.View>
        </View>}
        {!tabletColumns && !movie && <View style={[body, { gap: 12, paddingBottom: 20 }]}>
          {identity.metadata && <TitleMetadataBadges {...identity.metadata} />}
          {showSynopsisFallback && <Text variant="muted">About the show</Text>}
          {!!identity.description && <Synopsis description={identity.description} />}
        </View>}
        <View style={[body, { gap: 8, paddingBottom: 4 }]}>
          <StreamProviderRail leadingBleed={railLeading} trailingBleed={railTrailing} geometry={dismissGeometry}>
            {/* Account for icon touch insets: 8 points within groups, 12 between actions and providers. */}
            <View style={[styles.toolbarActions, { gap: filters.length ? 4 : 0, marginEnd: filters.length ? 4 : 0 }]}>
              <GlassButton testID="stream-refresh" size="icon-compact" androidVariant="secondary" className="rounded-full active:bg-secondary"
                loading={!snapshot.complete} accessibilityLabel={snapshot.complete ? 'Refresh streams' : 'Finding streams'} haptic="selection" onPress={onRetry}>
                <Icon as={RefreshCw} size={18} color={theme.foreground} />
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
            {/* One configured provider, such as a Jellyfin server, needs no provider filter. */}
            {snapshot.addons.length > 1 && [{ id: null, name: 'All', logo: undefined, count: snapshot.streams.length }, ...availableAddons].map((row, index) => {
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
          </StreamProviderRail>
        </View>
      </Animated.View>;
  return <View ref={backPreviewView} collapsable={false} testID="stream-selector" accessibilityViewIsModal onAccessibilityEscape={back} style={[StyleSheet.absoluteFill, { backgroundColor: theme.background, zIndex: 10 }]}>
    {fullBackdrop && <View testID="stream-ipad-backdrop" pointerEvents="none" accessible={false}
      importantForAccessibility="no-hide-descendants" style={styles.artworkStage}>
      <RevealingImage key={artwork} source={artwork} style={StyleSheet.absoluteFill} contentFit="cover" contentPosition="center"
        cachePolicy="memory-disk" onError={() => setFailedArtwork(previous => [...previous, artwork!])} />
      <LinearGradient style={StyleSheet.absoluteFill}
        start={tabletColumns ? { x: 0, y: 0.5 } : undefined} end={tabletColumns ? { x: 1, y: 0.5 } : undefined}
        colors={dark ? ['#000000a8', '#000000c4', '#000000c4'] : ['#ffffffd2', '#ffffffd9', '#ffffffd9']}
        locations={[0, 0.35, 1]} />
    </View>}
    <StatusBar style={contrastBack || dark ? 'light' : 'dark'} />
    <View style={tabletColumns ? [styles.columns, { paddingLeft: left + tabletColumns.inset, paddingRight: right + tabletColumns.inset, gap: tabletColumns.gap }] : styles.fill}>
      {tabletColumns && <View testID="stream-tablet-identity" style={[styles.tabletIdentity, { width: tabletColumns.leftWidth, paddingTop: toolbarHeight, paddingBottom: bottom + 24 }]}>
        <View style={styles.tabletTitleGroup} onLayout={event => setTabletTitleHeight(event.nativeEvent.layout.height)}>
          <View testID="stream-selector-title" style={styles.tabletTitle}>
            {logo ? <TitleWordmark logo={logo} uri={logoUri} light={!dark} slot={tabletLogo} canvasWidth={tabletColumns.leftWidth} accessibilityLabel={identity.title} revealArrival={lateLogo} />
              : !logoUnavailable ? <View style={tabletLogo} /> : <Text role="heading" className="text-[32px] leading-[37px] font-nav-semibold tracking-tight text-center" numberOfLines={3}>{identity.title}</Text>}
          </View>
          {((!movie && (episodeLabel || identity.episodeTitle)) || identity.metadata) && <View style={styles.tabletDetailsGroup}>
            {!movie && (episodeLabel || identity.episodeTitle) && <View style={styles.tabletEpisode}>
              {episodeLabel && <Text className="text-sm font-nav-semibold text-center text-foreground">{episodeLabel}</Text>}
              {identity.episodeTitle && <Text role="heading" className="text-[36px] leading-[42px] font-nav-semibold tracking-tight text-center" numberOfLines={3}>{identity.episodeTitle}</Text>}
            </View>}
            {identity.metadata && <TitleMetadataBadges {...identity.metadata} centered />}
          </View>}
        </View>
        {showSynopsisFallback && synopsisLines > 0 && <Text variant="muted" className="text-center">About the show</Text>}
        {!!identity.description && synopsisLines > 0 && <Text className="text-[15px] leading-[23px] text-center" numberOfLines={synopsisLines} accessibilityLabel={identity.description}>{identity.description}</Text>}
      </View>}
      <View testID={tabletColumns ? 'stream-tablet-results' : undefined} style={tabletColumns ? [styles.resultsPane, {
        width: tabletColumns.rightWidth + glassPressInset + trailingMargin,
        marginStart: -glassPressInset, marginEnd: -trailingMargin,
        paddingTop: Math.max(0, top + 8 - glassRailVerticalInset),
      }] : styles.fill}>
    {filterPane ? <ScrollView style={{ flex: 1 }} contentContainerStyle={[body, { flexGrow: 1, paddingTop: tabletColumns ? 8 + glassRailVerticalInset : toolbarHeight - toolbarPaddingBottom + 16, paddingBottom: bottom + 24, gap: 20 }]} keyboardShouldPersistTaps="handled">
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
    </ScrollView> : android ? <AnimatedFlashStreamList data={entries}
      keyExtractor={item => item.key} getItemType={item => item.kind}
      renderItem={renderEntry} drawDistance={height * 1.5}
      maxItemsInRecyclePool={12} maintainVisibleContentPosition={{ disabled: true }}
      contentInsetAdjustmentBehavior="never" showsVerticalScrollIndicator={false}
      renderScrollComponent={renderScrollComponent}
      onScroll={scrollHandler} onLayout={onScrollLayout} onContentSizeChange={onContentSizeChange} scrollEventThrottle={16}
      overScrollMode={hasArtwork ? 'never' : 'auto'} alwaysBounceVertical={!isPad && hasArtwork}
      contentContainerStyle={{ paddingBottom: bottom + 20 }}
      ListHeaderComponent={listHeader}
      ListEmptyComponent={<Animated.View style={contentMotion}>{empty}</Animated.View>}
    /> : <AnimatedStreamList sections={sections} keyExtractor={stream => keys.get(stream)!} stickySectionHeadersEnabled={false}
      contentInsetAdjustmentBehavior="never"
      renderScrollComponent={renderIosScrollComponent}
      {...resultRenderPolicy(8)} showsVerticalScrollIndicator={false}
      onScroll={scrollHandler} onLayout={onScrollLayout} onContentSizeChange={onContentSizeChange} scrollEventThrottle={16}
      overScrollMode={hasArtwork ? 'never' : 'auto'} alwaysBounceVertical={!isPad && hasArtwork}
      contentContainerStyle={{ paddingTop: tabletColumns ? glassRailVerticalInset : 0, paddingBottom: bottom + 20 }}
      ListHeaderComponent={listHeader}
      renderSectionHeader={({ section }) => <View style={[body, styles.sectionHeading]}>
        <Text role="heading" className="shrink text-base font-nav-bold">{section.title}</Text>
        <AddonLogo uri={section.data[0]?.addonLogo} />
      </View>}
      renderItem={renderStream}
      ListEmptyComponent={empty} />}
      </View>
    </View>
    {toolbar}
  </View>;
}

const styles = StyleSheet.create({
  fill: { flex: 1, minWidth: 0 },
  columns: { flex: 1, flexDirection: 'row', alignItems: 'stretch' },
  tabletIdentity: { flexShrink: 0, minHeight: 0, justifyContent: 'center', alignItems: 'center', gap: 16 },
  tabletTitleGroup: { alignItems: 'center', width: '100%', gap: detailIdentityGap(true) },
  tabletTitle: { alignItems: 'center', width: '100%' },
  tabletDetailsGroup: { alignItems: 'center', width: '100%', gap: 8 },
  tabletEpisode: { alignItems: 'center', gap: 4, width: '100%' },
  resultsPane: { minWidth: 0, flexShrink: 0 },
  artworkStage: { ...StyleSheet.absoluteFill, overflow: 'hidden', transformOrigin: 'center bottom' },
  toolbar: { position: 'absolute', top: 0, left: 0, right: 0, flexDirection: 'row', alignItems: 'center', gap: 12 },
  toolbarTitle: { flex: 1, minWidth: 0 },
  largeTitle: { gap: 4 },
  centerTitle: { alignItems: 'center' },
  pillRail: { gap: 8, alignItems: 'center' },
  unclippedRail: { overflow: 'visible' },
  toolbarActions: { flexDirection: 'row', alignItems: 'center' },
  sectionHeading: { flexDirection: 'row', alignItems: 'center', gap: 8, paddingTop: 8, paddingBottom: 8 },
  streamRow: { paddingBottom: 12 },
});
