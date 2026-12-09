import { ContinueWatching } from '@/components/home/continue-watching';
import { useViewport } from '@/lib/viewport';
import { CONTINUE_WATCHING_STALE_MS, continueWatchingKey, type ResumeItem } from '@/lib/continue-watching';
import { HomeHero } from '@/components/home/home-hero';
import { useHeroEdgeZoom } from '@/components/home/use-hero-edge-zoom';
import { MediaZoomSection } from '@/components/media/media-zoom-layer';
import { MediaSection } from '@/components/media/media-section';
import { useCardMenuOpen } from '@/components/media/card-menu';
import { Button } from '@/components/ui/button';
import { Text } from '@/components/ui/text';
import { rememberTitleSummary, useTitlePrefetch } from '@/lib/title-cache';
import { stremioStreams } from '@/lib/stream-session';
import { accountStatusKey, mediaSource } from '@/lib/media-source';
import { isStoreBuild } from '@/lib/distribution';
import { useMetadataSettings } from '@/lib/metadata-settings';
import { loadTMDBHomeHero, TMDB_HOME_FEEDS } from '@/lib/metadata-api';
import { homeDiscoveryOptions, homeTMDBRowOptions } from '@/lib/home-discovery-queries';
import type { HomeSection, MediaItem } from '@/lib/home-catalog';
import { heroEdgeContentTranslation, heroLayout } from '@/lib/hero-presentation';
import { useArtworkStatusBar } from '@/lib/use-artwork-status-bar';
import { useDeferredScreenFocus } from '@/lib/use-deferred-screen-focus';
import { detailScreenModuleLoaded, warmDetailScreenModule } from '@/lib/detail-screen-module';
import { useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import { useIsFocused, useRouter } from 'expo-router';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { Platform, View } from 'react-native';
import { GestureDetector } from 'react-native-gesture-handler';
import Animated, { useAnimatedStyle, useComposedEventHandler, useReducedMotion } from 'react-native-reanimated';
import { StatusBar } from 'expo-status-bar';
import { useTabBarClearance } from '@/components/navigation/floating-tab-bar';
import { useColorScheme } from 'nativewind';
import { THEME } from '@/lib/theme';
import { HomeLoadingHero, HomeLoadingRail } from '@/components/home/home-loading';
import { HomeSignInCard, HomeSignInSheet, useFirstLaunchSignIn } from '@/components/home/home-sign-in';
import { jellyfinHomeQuery } from '@/lib/jellyfin-queries';
import { libraryDiscoverySections } from '@/lib/jellyfin-home';

const EMPTY_FEATURED: MediaItem[] = [];

// The destination must own the status bar immediately, even while the source
// retains its native artwork and gestures for the opening transition.
function FocusedHomeStatusBar({ style }: { style: 'light' | 'dark' }) {
  const focused = useIsFocused();
  return focused ? <StatusBar style={style} /> : null;
}

export default function HomeScreen() {
  const { width, height, insets } = useViewport();
  const tabBarClearance = useTabBarClearance();
  const roomy = width - insets.left - insets.right >= 720;
  const topTabBar = Platform.OS === 'ios' && Platform.isPad && roomy;
  const router = useRouter();
  const queryClient = useQueryClient();
  const focused = useDeferredScreenFocus();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const metadata = useMetadataSettings();
  const tmdbToken = metadata.provider === 'tmdb' ? metadata.tmdbToken : undefined;
  const query = useQuery({ ...homeDiscoveryOptions(), enabled: metadata.status !== 'loading' });
  const accountQuery = useQuery({ queryKey: accountStatusKey, queryFn: ({ signal }) => mediaSource.hasSession(signal), enabled: focused, staleTime: 0, retry: false });
  // A signed-in store build shows only the Jellyfin library. Signed out, it
  // browses like any other build, and sign-in waits for the person to ask.
  const libraryMode = isStoreBuild && accountQuery.data === true;
  const accountPending = isStoreBuild && accountQuery.isPending;
  const signedOutStore = isStoreBuild && accountQuery.data === false;
  const [signInOpen, setSignInOpen] = useState(false);
  const openSignIn = useCallback(() => setSignInOpen(true), []);
  useFirstLaunchSignIn(signedOutStore, focused, openSignIn);
  const heroQuery = useQuery({
    queryKey: ['home-tmdb-hero', metadata.titleRevision],
    queryFn: ({ signal }) => loadTMDBHomeHero(tmdbToken!, signal),
    // A signed-in store build features the Jellyfin library instead.
    enabled: !!tmdbToken && (!isStoreBuild || accountQuery.data === false),
    staleTime: 5 * 60 * 1000,
    retry: false,
  });
  const tmdb = useQueries({
    queries: TMDB_HOME_FEEDS.map(feed => homeTMDBRowOptions(queryClient, metadata.titleRevision, feed, tmdbToken)),
    combine: results => ({
      sections: results.flatMap(result => result.data?.mediaItems.length ? [result.data] : []),
      pending: results.some(result => result.isPending),
      failed: results.some(result => result.isError),
    }),
  });
  const resumeQuery = useQuery({ queryKey: continueWatchingKey, queryFn: ({ signal }) => mediaSource.loadContinueWatching(signal), enabled: focused && accountQuery.data === true, staleTime: CONTINUE_WATCHING_STALE_MS, retry: false });
  const openResume = useCallback((item: ResumeItem) => {
    rememberTitleSummary(queryClient, item);
  }, [queryClient]);
  const resumeRail = signedOutStore ? <View style={{ paddingTop: roomy ? 16 : 8, paddingBottom: 12 }}><HomeSignInCard onSignIn={openSignIn} /></View> : accountQuery.data !== true ? null : resumeQuery.data?.length ? <MediaZoomSection style={{ paddingTop: roomy ? 16 : 8, paddingBottom: 12 }}><ContinueWatching items={resumeQuery.data} onOpen={openResume} /></MediaZoomSection> : resumeQuery.isError ? <View className="gap-2 px-4 py-3">
    <Text role="heading" className="text-xl font-nav-semibold">Continue Watching</Text>
    <Text variant="muted">Could not load Continue Watching.</Text>
    <Button variant="secondary" className="self-start" onPress={() => void resumeQuery.refetch()}><Text>Try again</Text></Button>
  </View> : null;
  const libraryQuery = useQuery({ ...jellyfinHomeQuery, enabled: libraryMode });
  const library = libraryQuery.data;
  const addonQuery = useQuery({ queryKey: ['home-addon-catalogs', metadata.titleRevision], queryFn: ({ signal }) => stremioStreams.loadHomeCatalogs(signal), enabled: !isStoreBuild && focused && metadata.status !== 'loading' && accountQuery.data === true, staleTime: 0, retry: false });
  const discoverySections = tmdbToken && tmdb.sections.length ? tmdb.sections : query.data?.sections ?? [];
  // The store build plays only from Jellyfin, so Home leads with the library.
  // Discovery rows stay only where they point at titles the library has.
  const sections = useMemo(() => libraryMode
    ? library ? [...library.sections, ...libraryDiscoverySections(discoverySections, library.index, library.sections)] : []
    : accountPending ? [] : [...discoverySections, ...(addonQuery.data ?? [])], [libraryMode, accountPending, discoverySections, addonQuery.data, library]);
  // Featured titles use the web's independent watch-availability feeds. Do
  // not promote titles from trending, provider or add-on rows into the hero.
  const featured = libraryMode ? library?.featured ?? EMPTY_FEATURED : accountPending ? EMPTY_FEATURED
    : tmdbToken && heroQuery.data?.length ? heroQuery.data : query.data?.featured ?? EMPTY_FEATURED;
  const heroPending = !featured.length && (accountPending || (libraryMode ? libraryQuery.isPending
    : metadata.status === 'loading' || (!!tmdbToken && heroQuery.isPending) || query.isPending));
  const heroFailed = !featured.length && (libraryMode ? libraryQuery.isError : query.isError || (!!tmdbToken && heroQuery.isError));
  const libraryEmpty = libraryMode && !!library && !featured.length;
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
  // Android: the finger that opened a card menu must not scroll the page under it.
  const cardMenuOpen = useCardMenuOpen();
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
  const showCatalogPlaceholder = !sections.length && (accountPending || (libraryMode ? libraryQuery.isPending : (!!tmdbToken && tmdb.pending) || query.isPending));
  const discoveryFailed = !libraryMode && !!tmdbToken && tmdb.failed;
  const hasCatalogFooter = showCatalogPlaceholder || discoveryFailed;
  const hero = hasHero ? <HomeHero focused={focused} items={featured} onOpen={open} onPrepare={prepareTitle} onArtworkChange={setArtworkUri} scrollY={scrollY} edgeStretch={edgeStretch} />
    : heroPending ? <HomeLoadingHero layout={heroGeometry} /> : <View className="items-center justify-center gap-4 px-8" style={{ minHeight: 380, paddingTop: insets.top + 64 }}>
        {heroFailed ? <>
          <Text className="text-center text-xl font-nav-semibold">{libraryMode ? 'Could not load your library' : 'Featured titles are unavailable'}</Text><Text className="text-center text-muted-foreground">Check your connection and try again.</Text>
          <Button onPress={() => { if (libraryMode) { void libraryQuery.refetch(); return; } void query.refetch(); if (tmdbToken) void heroQuery.refetch(); }}><Text>Try again</Text></Button>
        </> : libraryEmpty ? <>
          <Text className="text-center text-xl font-nav-semibold">Nothing in your library yet</Text>
          <Text className="text-center text-muted-foreground">Add movies and shows to your Jellyfin server. Navigator shows titles that have an IMDb ID.</Text>
        </> : <Text className="text-xl font-nav-semibold">Browse movies and TV shows</Text>}
      </View>;
  const catalogFooter = <>
    {showCatalogPlaceholder && <HomeLoadingRail />}
    {discoveryFailed && <View className="items-center gap-2 px-4 py-2"><Text variant="muted">Some TMDB catalogs are unavailable.</Text><Button variant="secondary" onPress={() => void queryClient.refetchQueries({ queryKey: ['home-tmdb', metadata.titleRevision], type: 'active' })}><Text>Try again</Text></Button></View>}
  </>;
  // Retain loaded vertical sections. A virtualized outer list can replace a
  // whole rail with an empty spacer while a fast fling outruns JS batching.
  // Horizontal MediaSection lists still virtualize their own poster cells.
  const androidScroll = (
    <Animated.ScrollView testID="home-scroll" style={{ flex: 1, backgroundColor: theme.background }}
      removeClippedSubviews={false} scrollEnabled={!cardMenuOpen}
      onScroll={scrollHandler} onLayout={onScrollLayout} onContentSizeChange={onContentSizeChange} scrollEventThrottle={16}
      contentInsetAdjustmentBehavior="automatic" overScrollMode={hasHero ? 'never' : 'auto'}
      // Rails scroll beneath the floating tab bar and end clear of it.
      contentContainerStyle={{ paddingBottom: tabBarClearance }}>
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
    {isStoreBuild && <HomeSignInSheet open={signInOpen && !libraryMode} onClose={() => setSignInOpen(false)} />}
    </>
  );
}
