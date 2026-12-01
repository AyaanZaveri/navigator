import { ContinueWatching } from '@/components/home/continue-watching';
import { CONTINUE_WATCHING_STALE_MS, continueWatchingKey, type ResumeItem } from '@/lib/continue-watching';
import { HomeHero } from '@/components/home/home-hero';
import { useHeroEdgeZoom } from '@/components/home/use-hero-edge-zoom';
import { MediaZoomSection } from '@/components/media/media-zoom-layer';
import { MediaSection } from '@/components/media/media-section';
import { Button } from '@/components/ui/button';
import { Text } from '@/components/ui/text';
import { rememberTitleSummary, useTitlePrefetch } from '@/lib/title-cache';
import { stremioStreams } from '@/lib/stream-session';
import { useMetadataSettings } from '@/lib/metadata-settings';
import { loadTMDBHomeHero, loadTMDBHomeRow, TMDB_HOME_FEEDS } from '@/lib/metadata-api';
import { loadHome } from '@/lib/home-api';
import type { HomeSection, MediaItem } from '@/lib/home-catalog';
import { heroEdgeContentTranslation, heroLayout } from '@/lib/hero-presentation';
import { useArtworkStatusBar } from '@/lib/use-artwork-status-bar';
import { useDeferredScreenFocus } from '@/lib/use-deferred-screen-focus';
import { detailScreenModuleLoaded, warmDetailScreenModule } from '@/lib/detail-screen-module';
import { useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import { useIsFocused, useRouter } from 'expo-router';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { Platform, View, useWindowDimensions } from 'react-native';
import { GestureDetector } from 'react-native-gesture-handler';
import Animated, { useAnimatedStyle, useComposedEventHandler, useReducedMotion } from 'react-native-reanimated';
import { StatusBar } from 'expo-status-bar';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useColorScheme } from 'nativewind';
import { THEME } from '@/lib/theme';
import { HomeLoadingHero, HomeLoadingRail } from '@/components/home/home-loading';

const EMPTY_FEATURED: MediaItem[] = [];

// The destination must own the status bar immediately, even while the source
// retains its native artwork and gestures for the opening transition.
function FocusedHomeStatusBar({ style }: { style: 'light' | 'dark' }) {
  const focused = useIsFocused();
  return focused ? <StatusBar style={style} /> : null;
}

export default function HomeScreen() {
  const insets = useSafeAreaInsets();
  const { width, height } = useWindowDimensions();
  const roomy = width - insets.left - insets.right >= 720;
  const topTabBar = Platform.OS === 'ios' && Platform.isPad && roomy;
  const router = useRouter();
  const queryClient = useQueryClient();
  const focused = useDeferredScreenFocus();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const metadata = useMetadataSettings();
  const tmdbToken = metadata.provider === 'tmdb' ? metadata.tmdbToken : undefined;
  const query = useQuery({ queryKey: ['home-discovery', 'featured-v1'], queryFn: ({ signal }) => loadHome(signal), enabled: metadata.status !== 'loading', staleTime: 5 * 60 * 1000, retry: 2, retryDelay: attempt => Math.min(1000 * 2 ** attempt, 4000) });
  const heroQuery = useQuery({
    queryKey: ['home-tmdb-hero', metadata.titleRevision],
    queryFn: ({ signal }) => loadTMDBHomeHero(tmdbToken!, signal),
    enabled: !!tmdbToken,
    staleTime: 5 * 60 * 1000,
    retry: false,
  });
  const tmdb = useQueries({
    queries: TMDB_HOME_FEEDS.map(feed => ({
      queryKey: ['home-tmdb', metadata.titleRevision, feed.key],
      queryFn: ({ signal }: { signal: AbortSignal }) => {
        const key = ['home-tmdb', metadata.titleRevision, feed.key];
        const cached = queryClient.getQueryData<HomeSection>(key);
        return loadTMDBHomeRow(feed, tmdbToken!, signal, cached?.mediaItems.length ? undefined : section => {
          if (!signal.aborted) queryClient.setQueryData(key, section);
        });
      },
      enabled: !!tmdbToken,
      staleTime: 5 * 60 * 1000,
      retry: false,
    })),
    combine: results => ({
      sections: results.flatMap(result => result.data?.mediaItems.length ? [result.data] : []),
      pending: results.some(result => result.isPending),
      failed: results.some(result => result.isError),
    }),
  });
  const accountQuery = useQuery({ queryKey: ['stremio-account-status'], queryFn: ({ signal }) => stremioStreams.hasSession(signal), enabled: focused, staleTime: 0, retry: false });
  const resumeQuery = useQuery({ queryKey: continueWatchingKey, queryFn: ({ signal }) => stremioStreams.loadContinueWatching(signal), enabled: focused && accountQuery.data === true, staleTime: CONTINUE_WATCHING_STALE_MS, retry: false });
  const openResume = useCallback((item: ResumeItem) => {
    rememberTitleSummary(queryClient, item);
  }, [queryClient]);
  const resumeRail = accountQuery.data !== true ? null : resumeQuery.data?.length ? <MediaZoomSection style={{ paddingTop: roomy ? 16 : 8, paddingBottom: 12 }}><ContinueWatching items={resumeQuery.data} onOpen={openResume} /></MediaZoomSection> : resumeQuery.isError ? <View className="gap-2 px-4 py-3">
    <Text role="heading" className="text-xl font-nav-semibold">Continue Watching</Text>
    <Text variant="muted">Could not load Continue Watching.</Text>
    <Button variant="secondary" className="self-start" onPress={() => void resumeQuery.refetch()}><Text>Try again</Text></Button>
  </View> : null;
  const addonQuery = useQuery({ queryKey: ['home-addon-catalogs'], queryFn: ({ signal }) => stremioStreams.loadHomeCatalogs(signal), enabled: focused, staleTime: 0, retry: false });
  const discoverySections = tmdbToken && tmdb.sections.length ? tmdb.sections : query.data?.sections ?? [];
  const sections = useMemo(() => [...discoverySections, ...(addonQuery.data ?? [])], [discoverySections, addonQuery.data]);
  // Featured titles use the web's independent watch-availability feeds. Do
  // not promote titles from trending, provider or add-on rows into the hero.
  const featured = tmdbToken && heroQuery.data?.length ? heroQuery.data : query.data?.featured ?? EMPTY_FEATURED;
  const heroPending = !featured.length && (metadata.status === 'loading' || (!!tmdbToken && heroQuery.isPending) || query.isPending);
  const heroFailed = !featured.length && (query.isError || (!!tmdbToken && heroQuery.isError));
  const railTitles = useMemo(() => sections.slice(0, 2).flatMap(section => section.mediaItems.slice(0, 3)), [sections]);
  useTitlePrefetch(focused ? railTitles : [], 6);
  const prepareTitle = useCallback((item: MediaItem) => {
    rememberTitleSummary(queryClient, item);
  }, [queryClient]);
  const open = useCallback((item: MediaItem) => {
    prepareTitle(item);
    router.push({ pathname: item.type === 'movie' ? '/movie/[id]' : '/series/[id]', params: { id: item.id } });
  }, [prepareTitle, router]);
  const hasHero = featured.length > 0;
  const canWarmDetail = hasHero || sections.length > 0;
  // Warm one shared JS module after Home is visible. Do not render offscreen
  // native detail pages or perform the first evaluation inside the tap handler.
  useEffect(() => {
    if (!canWarmDetail || !focused || Platform.OS === 'web' || detailScreenModuleLoaded() || typeof requestIdleCallback !== 'function') return;
    const handle = requestIdleCallback(warmDetailScreenModule);
    return () => cancelIdleCallback(handle);
  }, [canWarmDetail, focused]);
  const [artworkUri, setArtworkUri] = useState<string>();
  const heroGeometry = heroLayout(width, height, insets.left, insets.right);
  const artworkHeight = heroGeometry.height - 4;
  const { style: statusStyle, onScroll, scrollY } = useArtworkStatusBar(hasHero ? artworkUri : undefined, colorScheme !== 'dark', focused, insets.top, artworkHeight, true);
  const { scrollGesture, edgeStretch, onEdgeScroll, onScrollLayout, onContentSizeChange } = useHeroEdgeZoom(scrollY, focused && hasHero, artworkHeight);
  const android = Platform.OS === 'android';
  const reducedMotion = useReducedMotion();
  const contentMotion = useAnimatedStyle(() => ({
    transform: [{ translateY: heroEdgeContentTranslation(edgeStretch.get(), android && focused && hasHero && !reducedMotion) }],
  }));
  const scrollHandler = useComposedEventHandler([onScroll, onEdgeScroll]);
  const catalogGap = roomy ? 32 : 20;
  const heroGap = hasHero ? (roomy ? 16 : 8) : 0;
  const showCatalogPlaceholder = !sections.length && ((!!tmdbToken && tmdb.pending) || query.isPending);
  const hasCatalogFooter = showCatalogPlaceholder || (!!tmdbToken && tmdb.failed);
  const hero = hasHero ? <HomeHero focused={focused} items={featured} onOpen={open} onArtworkChange={setArtworkUri} scrollY={scrollY} edgeStretch={edgeStretch} />
    : heroPending ? <HomeLoadingHero layout={heroGeometry} /> : <View className="items-center justify-center gap-4 px-8" style={{ minHeight: 380, paddingTop: insets.top + 64 }}>
        {heroFailed ? <>
          <Text className="text-center text-xl font-nav-semibold">Featured titles are unavailable</Text><Text className="text-center text-muted-foreground">Check your connection and try again.</Text>
          <Button onPress={() => { void query.refetch(); if (tmdbToken) void heroQuery.refetch(); }}><Text>Try again</Text></Button>
        </> : <Text className="text-xl font-nav-semibold">Browse movies and TV shows</Text>}
      </View>;
  const catalogFooter = <>
    {showCatalogPlaceholder && <HomeLoadingRail />}
    {tmdbToken && tmdb.failed && <View className="items-center gap-2 px-4 py-2"><Text variant="muted">Some TMDB catalogs are unavailable.</Text><Button variant="secondary" onPress={() => void queryClient.refetchQueries({ queryKey: ['home-tmdb', metadata.titleRevision], type: 'active' })}><Text>Try again</Text></Button></View>}
  </>;
  // Retain loaded vertical sections. A virtualized outer list can replace a
  // whole rail with an empty spacer while a fast fling outruns JS batching.
  // Horizontal MediaSection lists still virtualize their own poster cells.
  const androidScroll = (
    <Animated.ScrollView testID="home-scroll" style={{ flex: 1, backgroundColor: theme.background }}
      removeClippedSubviews={false}
      onScroll={scrollHandler} onLayout={onScrollLayout} onContentSizeChange={onContentSizeChange} scrollEventThrottle={16}
      contentInsetAdjustmentBehavior="automatic" overScrollMode={hasHero ? 'never' : 'auto'}
      contentContainerStyle={{ paddingBottom: Math.max(insets.bottom, 16) + 8 }}>
      <Animated.View testID="home-scroll-content" style={contentMotion}>{hero}{resumeRail}</Animated.View>
      {sections.map((item: HomeSection, index: number) => (
        // Apply elastic movement only to individual sections, not one huge
        // composited layer spanning the complete catalog.
        <Animated.View key={item.key} style={[{ paddingTop: index === 0 ? heroGap : catalogGap, backgroundColor: theme.background }, contentMotion]}>
          <MediaSection section={item} onOpen={prepareTitle} />
        </Animated.View>
      ))}
      <Animated.View style={[{ gap: catalogGap, paddingTop: hasCatalogFooter && sections.length ? catalogGap : 0, paddingBottom: 8 }, contentMotion]}>{catalogFooter}</Animated.View>
    </Animated.ScrollView>
  );
  const scroll = (
    <Animated.ScrollView testID="home-scroll" style={{ flex: 1, backgroundColor: theme.background }} onScroll={scrollHandler} onLayout={onScrollLayout} onContentSizeChange={onContentSizeChange} scrollEventThrottle={16}
        contentInsetAdjustmentBehavior={Platform.OS === 'ios' ? 'never' : 'automatic'}
        overScrollMode={hasHero ? 'never' : 'auto'}
        alwaysBounceVertical={hasHero}
        // The hero already includes its top safe area. On iOS, preserve the
        // full-bleed artwork and reserve the native floating tab bar at the end.
        contentContainerStyle={{ paddingBottom: Platform.OS === 'ios' && !topTabBar ? Math.max(insets.bottom, 90) + 16 : Math.max(insets.bottom, 16) + 8 }}>
        {/* Android clamps the native offset at zero. Move every scroll child
            together; the backdrop expands upward by precisely this offset.
            iOS already moves the entire content with native rubber-banding. */}
        <Animated.View testID="home-scroll-content" collapsable={false} style={contentMotion}>
          {hero}
          {resumeRail}
          <MediaZoomSection className="pb-2" style={{ gap: catalogGap, paddingTop: heroGap, backgroundColor: theme.background }}>
            {sections.map(section => <MediaSection key={section.key} section={section} onOpen={prepareTitle} />)}
            {catalogFooter}
          </MediaZoomSection>
        </Animated.View>
    </Animated.ScrollView>
  );
  return (
    <>
    <FocusedHomeStatusBar style={statusStyle} />
    {Platform.OS === 'android' ? <GestureDetector gesture={scrollGesture}>{androidScroll}</GestureDetector> : scroll}
    </>
  );
}
