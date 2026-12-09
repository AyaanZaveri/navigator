import { useRailArtworkReadAhead } from '@/lib/rail-artwork-read-ahead';
import { useViewport } from '@/lib/viewport';
import { railRenderPolicy } from '@/lib/list-render-policy';
import { CONTINUE_WATCHING_STALE_MS, continueWatchingKey, titleResume } from '@/lib/continue-watching';
import { accountStatusKey, mediaSource } from '@/lib/media-source';
import { DetailActions } from './detail-actions';
import { BackControl } from './back-control';
import { EpisodeRail, episodeCode } from './episode-rail';
import { DetailChip } from './detail-chip';
import { Synopsis } from './synopsis';
import { useCardMenuOpen } from '@/components/media/card-menu';
import { RelatedTitleSections } from './related-title-sections';
import { NetworkCredits } from './network-credits';
import { TitleMetadataBadges } from './title-metadata-badges';
import type { StreamSelector as StreamSelectorComponent } from './stream-selector';
import { streamScreenIdentity } from '@/lib/stream-screen';
import { useMediaZoomEnabled } from '@/components/media/media-zoom-source';
import { titleNativeGestureOptions } from '@/lib/title-navigation-gesture';
import { ProgressiveArtwork } from '@/components/effects/progressive-artwork';
import type { CatalogPlayerProps } from '@/components/playback/player-types';
import { buildPlayerMetadata, type PlayerMetadata } from '@/lib/player-presentation';
import { setPlayerLaunch } from '@/lib/player-launch';
import { Button } from '@/components/ui/button';
import { useAnchoredMenuHost } from '@/components/ui/anchored-menu';
import { TitleWordmark } from '@/components/media/title-wordmark';
import { RevealingImage } from '@/components/media/revealing-image';
import { Text } from '@/components/ui/text';
import { validMediaId, type MediaCastMember, type MediaEpisode, type MediaItem } from '@/lib/home-catalog';
import { artworkCandidates, detailBackdropCandidates } from '@/lib/artwork-quality';
import { useExhaustedArtworkRetry } from '@/lib/use-exhausted-artwork-retry';
import { Image } from 'expo-image';
import { TITLE_ARTWORK_HANDOFF_RETAIN, titleArtworkHandoff } from '@/lib/title-artwork-handoff';
import { creditLabelWidth, detailArtworkHeight, detailArtworkLayers, detailArtworkOverlap, detailCompactWordmarkLayout, detailIdentityGap, detailWordmarkSize } from '@/lib/detail-presentation';
import { episodeForSeason, mergeEpisodeFacts } from '@/lib/episode-card';
import { castRailLayout, castRoleLineLimit, mergeCastCredits } from '@/lib/cast-credits';
import { useEpisodeArtworkPrefetch } from '@/lib/episode-artwork-prefetch';
import { useEpisodeGlassPrefetch } from '@/lib/episode-glass-prefetch';
import type { MediaDetailParams } from './media-detail-route';
import { THEME } from '@/lib/theme';
import { detailStreamTarget, resumePositionFor, type EpisodeCoordinates, type SavedResume, type StreamPlayback, type StreamTarget } from '@/lib/stream-selection';
import { titleLogoBounds, useEpisodeSeasonFacts, useRottenTomatoesRating, useSeriesCast, type useTitleLogoState, type useTitleQuery, type TitleLogo } from '@/lib/title-cache';
import { useArtworkStatusBar } from '@/lib/use-artwork-status-bar';
import { artworkToolbarMetrics } from '@/lib/collapsible-header';
import { useCollapsibleHeader } from '@/lib/use-collapsible-header';
import { useHeroEdgeZoom } from '@/components/home/use-hero-edge-zoom';
import { heroEdgeContentTranslation, heroEdgeZoomScale } from '@/lib/hero-presentation';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { isStoreBuild } from '@/lib/distribution';
import { jellyfinAvailabilityQuery } from '@/lib/jellyfin-queries';
import { BottomSheetModalProvider } from '@gorhom/bottom-sheet';
import { PortalHost } from '@rn-primitives/portal';
import { LinearGradient } from 'expo-linear-gradient';
import { useIsFocused, useNavigation, useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { BlurTargetView } from 'expo-blur';
import { useColorScheme } from 'nativewind';
import { memo, useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { ActivityIndicator, Alert, FlatList, I18nManager, Linking, Platform, StyleSheet, View, type LayoutChangeEvent } from 'react-native';
import { GestureDetector } from 'react-native-gesture-handler';
import Animated, { FadeIn, FadeOut, ReduceMotion, useAnimatedStyle, useComposedEventHandler, useDerivedValue, useReducedMotion, useSharedValue } from 'react-native-reanimated';

type StackTransitionEvents = {
  addListener(type: 'transitionEnd', listener: (event: { data: { closing: boolean } }) => void): () => void;
};

/** Stream and playback components are optional while browsing. */
function StreamSelector(props: React.ComponentProps<typeof StreamSelectorComponent>) {
  const { StreamSelector: Selector } = require('./stream-selector') as typeof import('./stream-selector');
  return <Selector {...props} />;
}

function ActiveCatalogPlayer(props: CatalogPlayerProps) {
  const { CatalogPlayer } = require('@/components/playback/catalog-player') as typeof import('@/components/playback/catalog-player');
  return <CatalogPlayer {...props} />;
}

function TitleIdentity({ item, logo, logoUnavailable, width, roomy, left, right, light, hidden, animatedStyle, onLayout }: {
  /** Left and right include the body gutter. Width only sizes the wordmark. */
  item: MediaItem; logo?: TitleLogo; logoUnavailable: boolean; width: number; roomy: boolean; left: number; right: number; light: boolean;
  hidden: boolean; animatedStyle: ReturnType<typeof useCollapsibleHeader>['largeTitleStyle']; onLayout: (event: LayoutChangeEvent) => void;
}) {
  const size = detailWordmarkSize(width, roomy, logo && logo.image.width / logo.image.height, titleLogoBounds(logo));
  const logoUri = logo?.uri ?? item.logo;
  const lateArrival = useRef(!logo).current;
  const titleFallback = <Animated.View exiting={FadeOut.duration(160).reduceMotion(ReduceMotion.System)} style={[StyleSheet.absoluteFill, { justifyContent: 'flex-end' }]}>
    <Text className="text-[32px] font-nav-semibold tracking-tight leading-[37px]" style={{ textAlign: roomy ? 'auto' : 'center' }} role="heading">{item.name}</Text>
  </Animated.View>;
  return (
    <Animated.View
      accessible={!hidden}
      accessibilityElementsHidden={hidden}
      importantForAccessibility={hidden ? 'no-hide-descendants' : 'auto'}
      accessibilityLabel={item.name}
      testID="title-detail-name"
      onLayout={onLayout}
      // Position with margins, not a JS width: on rotation, native layout gets
      // the new window size several frames before the JS viewport does.
      style={[{ alignSelf: 'stretch', alignItems: roomy ? 'flex-start' : 'center', justifyContent: 'flex-end', marginLeft: left, marginRight: right }, animatedStyle]}>
      <View style={logo ? size : { width: Math.min(width, size.width), minHeight: size.height }}>
        {logoUnavailable && !logo && titleFallback}
        {logo && <TitleWordmark logo={logo} uri={logoUri} light={light} slot={size} canvasWidth={Math.min(width * 0.96, roomy ? 520 : width)}
          alignment={{ x: roomy ? I18nManager.isRTL ? 1 : 0 : 0.5, y: 1 }} revealArrival={lateArrival} />}
      </View>
    </Animated.View>
  );
}

function TitleCredits({ item, fontScale, width }: { item: MediaItem; fontScale: number; width: number }) {
  const labelWidth = creditLabelWidth(!!item.director?.length, fontScale);
  // At high text sizes the values need the full available line width.
  const stacked = labelWidth + 8 > width * 0.3;
  const labelStyle = stacked ? undefined : { width: labelWidth };
  return (
    <View className="gap-3">
      {!!item.genres?.length && <View className={stacked ? 'gap-1' : 'flex-row items-start gap-2'}>
        <Text className="text-sm text-muted-foreground" style={stacked ? undefined : { width: labelWidth, paddingTop: 2 }}>Genres</Text>
        <View className={stacked ? 'flex-row flex-wrap items-start gap-1.5' : 'flex-1 min-w-0 flex-row flex-wrap items-start gap-1.5'}>
          {item.genres.map(genre => <DetailChip key={genre} material={false}><Text>{genre}</Text></DetailChip>)}
        </View>
      </View>}
      {([['Director', item.director], ['Writer', item.writer]] as const).map(([label, values]) => !!values?.length && <View key={label} className={stacked ? 'gap-1' : 'flex-row items-start gap-2'}>
        <Text className="text-sm text-muted-foreground" style={labelStyle}>{label}</Text>
        <Text className={stacked ? 'text-sm' : 'flex-1 min-w-0 text-sm'}>{values.join(', ')}</Text>
      </View>)}
    </View>
  );
}

const CastAvatar = memo(function CastAvatar({ name, image, size }: { name: string; image?: string; size: number }) {
  const [failed, setFailed] = useState<string[]>([]);
  const source = artworkCandidates([image], 'portrait').find(uri => !failed.includes(uri));
  const initials = name.trim().split(/\s+/).slice(0, 2).map(part => Array.from(part)[0]).join('');
  return <View className="overflow-hidden rounded-full bg-muted items-center justify-center" style={{ width: size, height: size }}>
    <Text accessible={false} accessibilityElementsHidden importantForAccessibility="no" className="text-xl font-nav-medium text-muted-foreground">{initials}</Text>
    {source && <RevealingImage key={source} source={source} style={StyleSheet.absoluteFill} contentFit="cover" cachePolicy="memory-disk" reveal="new" onError={() => setFailed(previous => [...previous, source])} />}
  </View>;
});

const CastCreditCard = memo(function CastCreditCard({ person, layout }: { person: MediaCastMember; layout: ReturnType<typeof castRailLayout> }) {
  // Until text is measured, reserve one role line rather than briefly showing four lines.
  const [nameLines, setNameLines] = useState(2);
  const textStyle = { width: '100%' as const, lineHeight: layout.lineHeight, includeFontPadding: false };
  return <View accessible accessibilityLabel={[person.name, person.role].filter(Boolean).join(', ')}
    style={{ width: layout.width, height: layout.height, alignItems: 'center', gap: layout.avatarGap }}>
    <CastAvatar name={person.name} image={person.image} size={layout.avatarSize} />
    <View style={{ width: '100%', height: layout.copyHeight, gap: layout.textGap, overflow: 'hidden' }}>
      <Text className="text-center text-[15px] font-nav-semibold" style={textStyle} numberOfLines={person.role ? 2 : 3}
        onTextLayout={event => { const lines = Math.max(1, Math.min(2, event.nativeEvent.lines.length)); setNameLines(previous => previous === lines ? previous : lines); }}>{person.name}</Text>
      {!!person.role && <Text variant="muted" className="text-center" style={textStyle} numberOfLines={castRoleLineLimit(nameLines)}>{person.role}</Text>}
    </View>
  </View>;
});

export function MediaDetailScreen({ type, id, episode, resumePosition, autoPlay, item, query, cached, secondaryReady, logoState, metadataSettled, artworkReady, nativeGestureReady }: MediaDetailParams & {
  item?: MediaItem;
  cached?: MediaItem;
  query: ReturnType<typeof useTitleQuery>;
  secondaryReady: boolean;
  artworkReady: boolean;
  nativeGestureReady: boolean;
  logoState: ReturnType<typeof useTitleLogoState>;
  metadataSettled: boolean;
}) {
  const router = useRouter();
  const navigation = useNavigation();
  const queryClient = useQueryClient();
  // The store build plays only from the signed-in Jellyfin library.
  const availability = useQuery({ ...jellyfinAvailabilityQuery({ id, type }), enabled: isStoreBuild });
  const libraryMissing = isStoreBuild && availability.data === 'missing';
  const { width, height, fontScale, insets: { top, bottom, left, right } } = useViewport();
  const nativeZoomEnabled = useMediaZoomEnabled();
  const availableWidth = width - left - right;
  const roomy = availableWidth >= 720;
  const isPad = Platform.OS === 'ios' && Platform.isPad;
  const leadingCompact = isPad && roomy;
  const gutter = roomy ? 32 : 16;
  const bodyWidth = Math.max(1, availableWidth - 2 * gutter);
  // Rails start at the body column but scroll through the gutter and safe
  // area to the window edge, as the Home rails do.
  const railBleed = useMemo(() => ({ left: left + gutter, right: right + gutter }), [left, right, gutter]);
  const castLayout = useMemo(() => castRailLayout(fontScale, roomy), [fontScale, roomy]);
  const renderCast = useCallback(({ item: person }: { item: MediaCastMember }) => <CastCreditCard person={person} layout={castLayout} />, [castLayout]);
  const artHeight = detailArtworkHeight(width, height, roomy);
  const artworkOverlap = detailArtworkOverlap(roomy, height);
  const artworkHeight = artHeight + artworkOverlap - 4;
  const toolbar = artworkToolbarMetrics(top, fontScale, gutter, isPad);
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const light = colorScheme !== 'dark';
  const menuHost = useAnchoredMenuHost();
  const cardMenuOpen = useCardMenuOpen();
  const { blurTarget } = menuHost;
  const [chosenSeason, setChosenSeason] = useState<number | undefined>(episode?.season);
  const [selectedEpisode, setSelectedEpisode] = useState<EpisodeCoordinates | undefined>(episode);
  const [railFocus, setRailFocus] = useState<EpisodeCoordinates | undefined>(episode);
  const [streamRequest, setStreamRequest] = useState<{ target: StreamTarget; sequence: number } | undefined>(() => {
    const target = resumePosition && resumePosition > 0 && Number.isFinite(resumePosition) ? detailStreamTarget(type, id, episode) : null;
    return target ? { target, sequence: 1 } : undefined;
  });
  const [streamScreenVisible, setStreamScreenVisible] = useState(false);
  // Full-screen streams and playback own Back while covering the detail route.
  // Android stops drawing the detail page only while the player fully covers it.
  const [playerCovering, setPlayerCovering] = useState(false);
  const [playback, setPlayback] = useState<Extract<StreamPlayback, { kind: 'native' }> & { title: string; metadata: PlayerMetadata; resumePosition?: number; target?: StreamTarget }>();
  useLayoutEffect(() => {
    if (Platform.OS !== 'ios') return;
    // Let overlays own Back. Keep Expo's zoom dismissal callback unset so
    // UIKit can still handle its edge gesture on the detail page.
    navigation.setOptions({
      gestureEnabled: !streamScreenVisible && !playback && !menuHost.isOpen && !cardMenuOpen,
      ...(nativeZoomEnabled ? titleNativeGestureOptions(Platform.Version, nativeGestureReady) : {}),
    });
  }, [navigation, playback, streamScreenVisible, menuHost.isOpen, cardMenuOpen, nativeZoomEnabled, nativeGestureReady]);
  const focused = useIsFocused();
  // While the iOS player route covers this page, keep the hero artwork, so
  // closing the player returns to the same page without a reload.
  const [playerRouteOpen, setPlayerRouteOpen] = useState(false);
  const wasFocused = useRef(focused);
  useEffect(() => {
    if (focused && !wasFocused.current) setPlayerRouteOpen(false);
    wasFocused.current = focused;
  }, [focused]);
  // Prepare the optional stream UI only after the native title transition.
  // The Play and episode actions can still open it before this idle warm-up.
  useEffect(() => {
    if (!secondaryReady || !focused || typeof requestIdleCallback !== 'function') return;
    const handle = requestIdleCallback(() => { require('./stream-selector'); });
    return () => cancelIdleCallback(handle);
  }, [secondaryReady, focused]);
  const rottenTomatoes = useRottenTomatoesRating(type, id);
  const { logo, unavailable: logoUnavailable } = logoState;
  const compactLogo = detailCompactWordmarkLayout(availableWidth, gutter, roomy, logo && logo.image.width / logo.image.height, titleLogoBounds(logo), leadingCompact);
  // Saved progress, as on web: Play says Resume, starts at the saved position
  // and, for a show, picks the saved episode. A Continue Watching card's route
  // position stands in only until the shared Continue Watching list loads.
  const accountQuery = useQuery({ queryKey: accountStatusKey, queryFn: ({ signal }) => mediaSource.hasSession(signal), staleTime: 0, retry: false });
  const resumeQuery = useQuery({ queryKey: continueWatchingKey, queryFn: ({ signal }) => mediaSource.loadContinueWatching(signal), enabled: accountQuery.data === true, staleTime: CONTINUE_WATCHING_STALE_MS, retry: false });
  const resumePending = accountQuery.isPending || (accountQuery.data === true && resumeQuery.isPending);
  const savedResume = useMemo<SavedResume | undefined>(() => {
    if (resumeQuery.data) return titleResume(resumeQuery.data, type, id);
    const target = resumePosition ? detailStreamTarget(type, id, episode) : null;
    return target && resumePosition ? { target, position: resumePosition } : undefined;
  }, [resumeQuery.data, type, id, resumePosition, episode]);
  const savedTarget = savedResume?.target;
  const resumeEpisode = savedTarget?.type === 'series' && item?.seasons?.some(row => row.number === savedTarget.season)
    ? { season: savedTarget.season, number: savedTarget.episode } : undefined;
  const season = chosenSeason ?? resumeEpisode?.season ?? item?.seasons?.find(row => row.number > 0)?.number ?? item?.seasons?.[0]?.number ?? 1;
  const seasonFacts = useEpisodeSeasonFacts(item, season, secondaryReady);
  const episodes = useMemo(() => mergeEpisodeFacts(item?.episodes?.filter(row => row.season === season) ?? [], seasonFacts), [item, season, seasonFacts]);
  const playEpisode = episodeForSeason(episodes, season, selectedEpisode ?? resumeEpisode);
  const streamTarget = detailStreamTarget(type, id, undefined, playEpisode);
  const playResume = resumePositionFor(streamTarget, savedResume);
  const changeSeason = useCallback((next: number) => {
    if (next === season) return;
    setChosenSeason(next);
    setSelectedEpisode(undefined);
    setRailFocus(undefined);
  }, [season]);
  const requestLabel = streamRequest?.target.type === 'series'
    ? episodeCode({ season: streamRequest.target.season, number: streamRequest.target.episode }) : undefined;
  const streamIdentity = streamScreenIdentity(item, streamRequest?.target, episodes, rottenTomatoes);
  const playbackTitle = item && (requestLabel ? `${item.name} · ${requestLabel}` : item.name);
  const playbackMetadata = useMemo(() => buildPlayerMetadata({
    title: item?.name,
    episodeTitle: streamIdentity.episodeTitle,
    episodeCode: requestLabel,
    releaseYear: item?.type === 'movie' ? item.year : undefined,
    artwork: streamIdentity.artwork,
    fallbackArtwork: streamIdentity.fallbackArtwork,
    logo: streamIdentity.titleLogo,
  }), [item?.name, item?.type, item?.year, requestLabel, streamIdentity.artwork, streamIdentity.episodeTitle, streamIdentity.fallbackArtwork, streamIdentity.titleLogo]);
  const playStream = useCallback((selection: StreamPlayback) => {
    if (selection.kind === 'native' && Platform.OS === 'ios') {
      const target = streamRequest?.target;
      setPlayerLaunch({
        title: playbackTitle ?? 'Playback',
        metadata: playbackMetadata,
        source: selection.source,
        resumePosition: resumePositionFor(target, savedResume),
        onProgress: item && target ? (position, duration, ended, closed = false) => {
          void mediaSource.saveResumePosition(item, target, position, duration, ended, closed)
            .then(() => queryClient.invalidateQueries({ queryKey: continueWatchingKey }))
            .catch(() => {});
        } : undefined,
      });
      setPlayerRouteOpen(true);
      // Keep the stream screen until the player modal covers this page.
      return new Promise<void>(resolve => {
        const fallback = setTimeout(done, 1500);
        // The native stack sends this when the modal has covered this screen.
        const unsubscribe = (navigation as unknown as StackTransitionEvents).addListener('transitionEnd', event => {
          if (event.data.closing) done();
        });
        function done() {
          clearTimeout(fallback);
          unsubscribe();
          resolve();
        }
        router.push('/player');
      });
    } else if (selection.kind === 'native') {
      setPlayback({ ...selection, title: playbackTitle ?? 'Playback', metadata: playbackMetadata, target: streamRequest?.target, resumePosition: resumePositionFor(streamRequest?.target, savedResume) });
    } else {
      void Linking.openURL(selection.uri).catch(() => Alert.alert('Could not open the link'));
    }
  }, [playbackMetadata, playbackTitle, savedResume, streamRequest, item, queryClient, router, navigation]);
  const reportProgress = useCallback((position: number, duration: number, ended: boolean, closed = false) => {
    if (!item || !playback?.target) return;
    void mediaSource.saveResumePosition(item, playback.target, position, duration, ended, closed)
      .then(() => queryClient.invalidateQueries({ queryKey: continueWatchingKey }))
      .catch(() => {});
  }, [item, playback?.target, queryClient]);
  const openStreams = useCallback((target: StreamTarget) => {
    // Mount a fresh selector with the exact requested target even if it is the
    // same episode as the last request. Never present a stale ref after setState.
    setStreamRequest(previous => ({ target, sequence: (previous?.sequence ?? 0) + 1 }));
  }, []);
  // A card menu's Play: open the stream list for the same target as the Play
  // button, once the title's episodes are known.
  const autoPlayed = useRef(false);
  useEffect(() => {
    // Wait for saved progress, so Play opens the episode it would resume.
    if (!autoPlay || autoPlayed.current || !streamTarget || resumePending) return;
    autoPlayed.current = true;
    openStreams(streamTarget);
  }, [autoPlay, streamTarget, resumePending, openStreams]);
  const openEpisodeStreams = useCallback((entry: MediaEpisode) => {
    const target = detailStreamTarget('series', id, undefined, entry);
    if (target) {
      setSelectedEpisode({ season: entry.season, number: entry.number });
      setRailFocus(undefined);
      openStreams(target);
    }
  }, [id, openStreams]);
  const shuffleEpisode = useCallback((entry: MediaEpisode) => {
    openEpisodeStreams(entry);
    setRailFocus({ season: entry.season, number: entry.number });
  }, [openEpisodeStreams]);
  const [failedArtwork, setFailedArtwork] = useState<string[]>([]);
  const detailCandidates = detailBackdropCandidates(item, id, metadataSettled, query.artSources);
  const art = detailCandidates.find(uri => !failedArtwork.includes(uri));
  // Reserve the hero while the provider's backdrop is still unknown, so the
  // title does not move up and then back down when the art arrives.
  const artPending = !metadataSettled && !art;
  const artworkIdentity = JSON.stringify([type, id]);
  const [displayedArtwork, setDisplayedArtwork] = useState<{ identity: string; uri: string }>();
  const [expiredArtworkIdentity, setExpiredArtworkIdentity] = useState<string>();
  const displayedArt = displayedArtwork?.identity === artworkIdentity && !failedArtwork.includes(displayedArtwork.uri) ? displayedArtwork.uri : undefined;
  useExhaustedArtworkRetry(artworkIdentity, detailCandidates, failedArtwork, setFailedArtwork, !!art || !!displayedArt || !focused);
  const artPriorityExpired = expiredArtworkIdentity === artworkIdentity;
  const heroArt = displayedArt ?? art;
  const heroSlot = !!heroArt || artPending;
  const artworkLayers = detailArtworkLayers(displayedArt, art);
  // The hero's decoded image stays under the full backdrop through the zoom
  // and the full image's reveal, then releases.
  const [handoffArt] = useState(() => titleArtworkHandoff(`${type}:${id}`));
  const [handoffReleased, setHandoffReleased] = useState(false);
  useEffect(() => {
    if (!handoffArt || !displayedArt || handoffReleased) return;
    const timer = setTimeout(() => setHandoffReleased(true), TITLE_ARTWORK_HANDOFF_RETAIN);
    return () => clearTimeout(timer);
  }, [handoffArt, displayedArt, handoffReleased]);
  useEffect(() => {
    if (!secondaryReady || !art || displayedArt || artPriorityExpired) return;
    const timer = setTimeout(() => setExpiredArtworkIdentity(artworkIdentity), 1500);
    return () => clearTimeout(timer);
  }, [secondaryReady, art, displayedArt, artPriorityExpired, artworkIdentity]);
  const glassActive = focused && !streamScreenVisible && !playback && (!!displayedArt || (!art && !artPending) || artPriorityExpired);
  useEpisodeGlassPrefetch(episodes, item?.background, availableWidth, fontScale, artworkReady && focused && !streamScreenVisible && !playback);
  useEpisodeArtworkPrefetch(episodes, item?.background, glassActive && secondaryReady);
  const { style: statusStyle, onScroll, scrollY } = useArtworkStatusBar(heroArt, light, focused && !playback && !streamScreenVisible, top, artworkHeight, false);
  const header = useCollapsibleHeader({ scrollY, toolbarHeight: toolbar.toolbarHeight, enabled: !!item,
    initialTitleBounds: { top: Math.max(0, artHeight - 130 - detailIdentityGap(roomy)), height: 130 } });
  const android = Platform.OS === 'android';
  const reducedMotion = useReducedMotion();
  // Match the Home backdrop stretch. On iOS the scale follows only the native
  // negative scroll offset, so it stays at rest whenever UIKit's zoom
  // dismissal owns a pull instead of the scroll view.
  const edgeActive = focused && !!heroArt && !streamScreenVisible && !playback && !menuHost.isOpen && !cardMenuOpen;
  const { scrollGesture, edgeStretch, onEdgeScroll, onScrollLayout, onContentSizeChange } = useHeroEdgeZoom(scrollY, edgeActive, artworkHeight);
  const measuredArtworkHeight = useSharedValue(artworkHeight);
  const onArtworkLayout = useCallback((event: LayoutChangeEvent) => measuredArtworkHeight.set(event.nativeEvent.layout.height), [measuredArtworkHeight]);
  const contentMotion = useAnimatedStyle(() => ({
    transform: [{ translateY: heroEdgeContentTranslation(edgeStretch.get(), android && edgeActive && !reducedMotion) }],
  }));
  const artworkScale = useDerivedValue(() => edgeActive && !reducedMotion ? heroEdgeZoomScale(scrollY.get(), edgeStretch.get(), measuredArtworkHeight.get(), android) : 1);
  const artworkMotion = useAnimatedStyle(() => ({ transform: [{ scale: artworkScale.get() }] }));
  const scrollHandler = useComposedEventHandler([onScroll, onEdgeScroll]);
  const goBack = () => { if (router.canGoBack()) router.back(); else router.replace('/'); };
  const aggregateCast = useSeriesCast(item, secondaryReady && focused);
  const credits = useMemo(() => mergeCastCredits(aggregateCast, item?.castMembers, item?.cast), [aggregateCast, item?.castMembers, item?.cast]);
  const castArtwork = useCallback((person: MediaCastMember) => artworkCandidates([person.image], 'portrait')[0], []);
  const castReadAhead = useRailArtworkReadAhead(credits ?? [], castArtwork);
  // As on iOS, a scroll closes an open Android season menu instead of
  // moving the page out from under it.
  const dismissMenuOnScroll = menuHost.isOpen ? () => { menuHost.dismiss(); } : undefined;
  const detailScroll = (
      <Animated.ScrollView testID="title-detail-scroll" contentContainerStyle={{ paddingBottom: bottom + 24 }} style={{ flex: 1, backgroundColor: theme.background }}
        showsVerticalScrollIndicator={false} scrollEnabled={!cardMenuOpen} onScroll={scrollHandler} onScrollBeginDrag={dismissMenuOnScroll} onLayout={onScrollLayout} onContentSizeChange={onContentSizeChange} scrollEventThrottle={16}
        contentInsetAdjustmentBehavior="never" overScrollMode={heroSlot ? 'never' : 'auto'} alwaysBounceVertical={heroSlot && !nativeZoomEnabled}>
        <Animated.View testID="title-detail-scroll-content" collapsable={false} style={contentMotion}>
        {item ? <>
          <View className="relative justify-end" style={{ minHeight: heroSlot ? artHeight : top + 112, paddingTop: top + 48, paddingBottom: detailIdentityGap(roomy) }}>
            {heroSlot && <Animated.View pointerEvents="none" onLayout={onArtworkLayout} style={[{ position: 'absolute', top: 0, start: 0, end: 0, bottom: 4 - artworkOverlap, overflow: 'hidden', transformOrigin: 'center bottom' }, artworkMotion]}>
              {handoffArt && !handoffReleased && <Image source={handoffArt} style={StyleSheet.absoluteFill} contentFit="cover"
                contentPosition={{ top: '38%', left: '50%' }} cachePolicy="memory-disk" transition={0} priority="high" />}
              {artworkReady && artworkLayers.map(uri => <ProgressiveArtwork key={uri} uri={uri} backgroundColor={theme.background} light={light} contentPosition={{ top: '38%', left: '50%' }}
                transparentWhileLoading revealArrival={!displayedArt} holdOnBlur={playerRouteOpen}
                revealImmediately={!!displayedArt && uri !== displayedArt}
                onDisplayed={() => { if (uri === art) setDisplayedArtwork({ identity: artworkIdentity, uri }); }}
                onError={() => setFailedArtwork(previous => previous.includes(uri) ? previous : [...previous, uri])} />)}
              {!light && <LinearGradient style={StyleSheet.absoluteFill} colors={['rgba(0,0,0,0.44)', 'transparent', 'transparent', theme.background, theme.background]} locations={[0, 0.32, 0.62, 0.96, 1]} />}
            </Animated.View>}
            {heroSlot && <View pointerEvents="none" style={{ position: 'absolute', start: 0, end: 0, bottom: -artworkOverlap, height: 5, backgroundColor: theme.background }} />}
            <TitleIdentity item={item} logo={logo} logoUnavailable={logoUnavailable} light={light} width={bodyWidth} roomy={roomy} left={left + gutter} right={right + gutter}
              hidden={header.visibility.title} animatedStyle={header.largeTitleStyle} onLayout={header.onTitleLayout} />
          </View>
          {artworkReady && <Animated.View entering={android ? FadeIn.duration(120).reduceMotion(ReduceMotion.System) : undefined} style={{ paddingLeft: left + gutter, paddingRight: right + gutter }}>
            {/* Flex width, as above: a stale JS width centers an oversized
                column off screen for a few frames after rotation. */}
            <View style={{ width: '100%', gap: roomy ? 32 : 20 }}>
              <View testID="title-detail-content" style={{ width: '100%', gap: 20, maxWidth: roomy ? 680 : undefined, alignSelf: roomy ? 'flex-start' : 'center' }}>
                  <TitleMetadataBadges item={item} rottenTomatoes={rottenTomatoes} centered={!roomy} />
                  <View style={{ width: '100%', maxWidth: roomy ? 460 : undefined, alignSelf: roomy ? 'flex-start' : 'center' }}>
                    <DetailActions item={item} episode={playEpisode} resumePosition={playResume} episodes={episodes} onShuffle={shuffleEpisode} missing={libraryMissing}
                      onPlay={streamTarget ? () => openStreams(streamTarget) : undefined} />
                  </View>
                  {!item.description && query.isFetching
                    ? <ActivityIndicator color={theme.mutedForeground} accessibilityLabel="Loading title details" />
                    : <Synopsis key={item.id} description={item.description || 'No description is available.'} />}
                  {!!(item.genres?.length || item.director?.length || item.writer?.length) && <TitleCredits item={item} fontScale={fontScale} width={roomy ? Math.min(bodyWidth, 680) : bodyWidth} />}
              </View>
              {secondaryReady && !!item.seasons?.length && <EpisodeRail item={item} season={season} onSeason={changeSeason} episodes={episodes} focusEpisode={railFocus} onPressEpisode={openEpisodeStreams} loading={query.isFetching && !episodes.length} artworkActive={glassActive}
                overlayHost={menuHost} bleed={railBleed} />}
              {secondaryReady && !!credits?.length && <View className="gap-3">
                <Text role="heading" className="text-xl font-nav-semibold">Cast</Text>
                <FlatList horizontal scrollEnabled={!cardMenuOpen} showsHorizontalScrollIndicator={false} data={credits} keyExtractor={person => person.id}
                  style={{ height: castLayout.height, marginLeft: -railBleed.left, marginRight: -railBleed.right }} {...castReadAhead} {...railRenderPolicy('cast', credits.length, width, castLayout.itemExtent, Platform.OS)}
                  contentContainerStyle={{ gap: castLayout.itemGap, alignItems: 'flex-start', paddingLeft: railBleed.left, paddingRight: railBleed.right }}
                  getItemLayout={(_, index) => ({ length: castLayout.itemExtent, offset: railBleed.left + castLayout.itemExtent * index, index })}
                  renderItem={renderCast} />
              </View>}
              {secondaryReady && <RelatedTitleSections item={item} enabled={focused} bleed={railBleed} />}
              {secondaryReady && item.type === 'series' && <NetworkCredits networks={item.networks} bleed={railBleed} />}
              {query.isError && cached && <Text variant="muted">Showing cached title information.</Text>}
            </View>
          </Animated.View>}
        </> : <View className="items-center justify-center gap-4 px-6" style={{ paddingTop: top + 120 }}>
          {query.isPending && validMediaId(id) ? <ActivityIndicator color={theme.foreground} accessibilityLabel="Loading title details" /> : <><Text className="text-xl font-nav-semibold">Title unavailable</Text>{validMediaId(id) && <Button onPress={() => void query.refetch()}><Text>Try again</Text></Button>}<Button variant="secondary" onPress={goBack}><Text>Go back</Text></Button></>}
        </View>}
        </Animated.View>
      </Animated.ScrollView>
  );
  return (
    // Keep sheet portals in this native stack screen's accessibility tree.
    <BottomSheetModalProvider>
    {focused && !playback && !streamScreenVisible && <StatusBar style={header.visibility.surface ? (light ? 'dark' : 'light') : statusStyle} />}
    <View ref={menuHost.root} collapsable={false} testID="title-detail-page" className="flex-1 bg-background">
      {/* On Android opacity zero still traverses the covered artwork render tree.
          Native display:none skips that work without unmounting the detail page. */}
      <BlurTargetView ref={blurTarget} style={{ flex: 1, display: android && playback && playerCovering ? 'none' : 'flex' }} pointerEvents={streamScreenVisible || playback ? 'none' : 'auto'} accessibilityElementsHidden={streamScreenVisible || !!playback} importantForAccessibility={menuHost.isOpen || streamScreenVisible || playback ? 'no-hide-descendants' : 'auto'}>
      {android ? <GestureDetector gesture={scrollGesture}>{detailScroll}</GestureDetector> : detailScroll}
      </BlurTargetView>
      <View pointerEvents={streamScreenVisible || playback ? 'none' : 'box-none'} accessibilityElementsHidden={streamScreenVisible || !!playback}
        importantForAccessibility={menuHost.isOpen || streamScreenVisible || playback ? 'no-hide-descendants' : 'auto'}
        style={{ position: 'absolute', top: 0, left: 0, right: 0, height: toolbar.toolbarHeight, display: android && playback && playerCovering ? 'none' : 'flex' }}>
        <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, { backgroundColor: theme.background }, header.surfaceStyle]} />
        <View pointerEvents="box-none" style={{ position: 'absolute', ...(leadingCompact && I18nManager.isRTL ? { right: right + toolbar.backGutter } : { left: left + toolbar.backGutter }), top: toolbar.toolbarPaddingTop }}>
          <BackControl testID="title-detail-back" onBack={goBack} collapsed={header.visibility.surface} collapsedSurfaceStyle={header.surfaceStyle} />
        </View>
        {item && <Animated.View testID="title-detail-compact-name" pointerEvents="none" accessible={header.visibility.title} accessibilityLabel={item.name}
          accessibilityElementsHidden={!header.visibility.title} importantForAccessibility={header.visibility.title ? 'auto' : 'no-hide-descendants'}
          style={[{ position: 'absolute', top: toolbar.toolbarPaddingTop, bottom: toolbar.toolbarPaddingBottom,
            left: left + compactLogo.inset, right: right + compactLogo.inset, alignItems: leadingCompact ? 'flex-start' : 'center', justifyContent: 'center' }, header.compactTitleStyle]}>
          {logo ? <TitleWordmark logo={logo} uri={logo.uri ?? item.logo} light={light} reveal={false} slot={{ width: compactLogo.width, height: compactLogo.height }} alignment={{ x: leadingCompact ? I18nManager.isRTL ? 1 : 0 : 0.5, y: 0.5 }} />
            : logoUnavailable && <Text role="heading" className="text-base leading-5 font-nav-semibold" style={{ textAlign: leadingCompact ? I18nManager.isRTL ? 'right' : 'left' : 'center' }} numberOfLines={2}>{item.name}</Text>}
        </Animated.View>}
      </View>
      <PortalHost name={menuHost.name} />
      {artworkReady && streamRequest && <StreamSelector key={streamRequest.sequence} target={streamRequest.target}
        episodeLabel={requestLabel} identity={streamIdentity} onScreenVisibilityChange={setStreamScreenVisible} onSelect={playStream} animateEntrance={secondaryReady} blurTarget={blurTarget} />}
      {playback && <ActiveCatalogPlayer title={playback.title} metadata={playback.metadata} source={playback.source} resumePosition={playback.resumePosition} onProgress={reportProgress} onCoveredChange={setPlayerCovering} onClose={() => { setPlayback(undefined); setPlayerCovering(false); }} />}
    </View>
    </BottomSheetModalProvider>
  );
}
