import { useRailArtworkReadAhead } from '@/lib/rail-artwork-read-ahead';
import { railRenderPolicy } from '@/lib/list-render-policy';
import { continueWatchingKey } from '@/lib/continue-watching';
import { stremioStreams } from '@/lib/stream-session';
import { DetailActions } from './detail-actions';
import { BackControl } from './back-control';
import { EpisodeRail, episodeCode } from './episode-rail';
import { DetailChip } from './detail-chip';
import { NetworkCredits } from './network-credits';
import { TitleMetadataBadges } from './title-metadata-badges';
import { StreamSelector } from './stream-selector';
import { streamScreenIdentity } from '@/lib/stream-screen';
import { ProgressiveArtwork } from '@/components/effects/progressive-artwork';
import type { CatalogPlayerProps } from '@/components/playback/player-types';
import { buildPlayerMetadata, type PlayerMetadata } from '@/lib/player-presentation';
import { Button } from '@/components/ui/button';
import { useAnchoredMenuHost } from '@/components/ui/anchored-menu';
import { Icon } from '@/components/ui/icon';
import { TitleWordmark } from '@/components/media/title-wordmark';
import { RevealingImage } from '@/components/media/revealing-image';
import { Text } from '@/components/ui/text';
import { validMediaId, type MediaCastMember, type MediaEpisode, type MediaItem, type MediaType } from '@/lib/home-catalog';
import { artworkCandidates, heroLogoFallback } from '@/lib/artwork-quality';
import { useExhaustedArtworkRetry } from '@/lib/use-exhausted-artwork-retry';
import { creditLabelWidth, detailArtworkHeight, detailArtworkLayers, detailArtworkOverlap, detailCompactWordmarkLayout, detailIdentityGap, detailWordmarkSize, mergeTitleDetails } from '@/lib/detail-presentation';
import { mergeEpisodeFacts } from '@/lib/episode-card';
import { castRailLayout, castRoleLineLimit, mergeCastCredits } from '@/lib/cast-credits';
import { useEpisodeArtworkPrefetch } from '@/lib/episode-artwork-prefetch';
import { waitForDetailTransition } from '@/lib/detail-navigation';
import { THEME } from '@/lib/theme';
import { detailStreamTarget, type StreamPlayback, type StreamTarget } from '@/lib/stream-selection';
import { titleLogoBounds, titleSummaryKey, useEpisodeSeasonFacts, useRottenTomatoesRating, useSeriesCast, useTitleLogo, useTitleQuery, type TitleLogo } from '@/lib/title-cache';
import { useArtworkStatusBar } from '@/lib/use-artwork-status-bar';
import { artworkToolbarMetrics } from '@/lib/collapsible-header';
import { useCollapsibleHeader } from '@/lib/use-collapsible-header';
import { useHeroEdgeZoom } from '@/components/home/use-hero-edge-zoom';
import { heroEdgeContentTranslation, heroEdgeZoomScale } from '@/lib/hero-presentation';
import { useQueryClient } from '@tanstack/react-query';
import { BottomSheetModalProvider } from '@gorhom/bottom-sheet';
import { PortalHost } from '@rn-primitives/portal';
import { LinearGradient } from 'expo-linear-gradient';
import { useIsFocused, useNavigation, useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { ChevronDown, ChevronUp } from 'lucide-react-native';
import { BlurTargetView } from 'expo-blur';
import { useColorScheme } from 'nativewind';
import { memo, useCallback, useEffect, useLayoutEffect, useMemo, useState } from 'react';
import { ActivityIndicator, Alert, FlatList, I18nManager, Linking, Platform, Pressable, StyleSheet, View, useWindowDimensions, type LayoutChangeEvent } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { GestureDetector } from 'react-native-gesture-handler';
import Animated, { FadeIn, FadeOut, ReduceMotion, useAnimatedStyle, useComposedEventHandler, useDerivedValue, useReducedMotion, useSharedValue } from 'react-native-reanimated';

/** Playback is optional while browsing. Do not initialize its native modules,
 * gesture handlers and overlay code when a title route is first evaluated. */
function ActiveCatalogPlayer(props: CatalogPlayerProps) {
  const { CatalogPlayer } = require('@/components/playback/catalog-player') as typeof import('@/components/playback/catalog-player');
  return <CatalogPlayer {...props} />;
}

function useSecondaryDetailReady() {
  // Native Stack and Android ExperimentalStack share this event contract.
  const navigation = useNavigation<{
    canGoBack(): boolean;
    addListener(name: 'transitionEnd', listener: (event: { data: { closing: boolean } }) => void): () => void;
  }>();
  const reducedMotion = useReducedMotion();
  const [ready, setReady] = useState(() => Platform.OS === 'web' || reducedMotion || !navigation.canGoBack());
  useLayoutEffect(() => {
    if (ready) return;
    return waitForDetailTransition(
      listener => navigation.addListener('transitionEnd', listener),
      callback => {
        const timer = setTimeout(callback, 500);
        return () => clearTimeout(timer);
      },
      () => setReady(true),
    );
  }, [navigation, ready]);
  return ready;
}

function TitleIdentity({ item, logo, width, roomy, left, right, light, hidden, animatedStyle, onLayout }: {
  item: MediaItem; logo?: TitleLogo; width: number; roomy: boolean; left: number; right: number; light: boolean;
  hidden: boolean; animatedStyle: ReturnType<typeof useCollapsibleHeader>['largeTitleStyle']; onLayout: (event: LayoutChangeEvent) => void;
}) {
  const size = detailWordmarkSize(width, roomy, logo && logo.image.width / logo.image.height, titleLogoBounds(logo));
  const [displayedLogo, setDisplayedLogo] = useState<string>();
  const logoUri = logo?.uri ?? item.logo;
  const logoVisible = !!logo && displayedLogo === logoUri;
  const [showFallback, setShowFallback] = useState(false);
  // A cached logo often decodes before this grace period. Only show text
  // when the artwork actually takes time to arrive; dissolve it out once
  // the native logo starts its own cold-image transition.
  useEffect(() => {
    if (logoVisible) { setShowFallback(false); return; }
    const timer = setTimeout(() => setShowFallback(true), 220);
    return () => clearTimeout(timer);
  }, [item.id, logoVisible]);
  const titleFallback = <Animated.View entering={FadeIn.duration(160).reduceMotion(ReduceMotion.System)}
    exiting={FadeOut.duration(160).reduceMotion(ReduceMotion.System)} style={[StyleSheet.absoluteFill, { justifyContent: 'flex-end' }]}>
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
      style={[{ width, alignSelf: 'center', alignItems: roomy ? 'flex-start' : 'center', justifyContent: 'flex-end', marginLeft: left, marginRight: right }, animatedStyle]}>
      <View style={logo ? size : { width: Math.min(width, size.width), minHeight: size.height }}>
        {showFallback && !logoVisible && titleFallback}
        {logo && <TitleWordmark logo={logo} uri={logoUri} light={light} slot={size} canvasWidth={Math.min(width * 0.96, roomy ? 520 : width)}
          alignment={{ x: roomy ? I18nManager.isRTL ? 1 : 0 : 0.5, y: 1 }} reveal="new" onDisplayed={() => setDisplayedLogo(logoUri)} />}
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

function Synopsis({ description }: { description: string }) {
  const [expanded, setExpanded] = useState(false);
  const [clamped, setClamped] = useState(false);
  return (
    <View className="gap-1">
      <Text className="absolute left-0 right-0 opacity-0 text-[15px] leading-[23px]" accessible={false} importantForAccessibility="no-hide-descendants" onTextLayout={event => { setClamped(event.nativeEvent.lines.length > 3); }}>{description}</Text>
      <Text className="text-[15px] leading-[23px]" numberOfLines={expanded ? undefined : 3}>{description}</Text>
      {clamped && <Pressable accessibilityRole="button" accessibilityState={{ expanded }} onPress={() => setExpanded(value => !value)} hitSlop={8} className="self-start min-h-9 flex-row items-center gap-1.5"><Text className="text-sm font-nav-medium text-muted-foreground">{expanded ? 'Read less' : 'Read more'}</Text><Icon as={expanded ? ChevronUp : ChevronDown} className="text-muted-foreground" size={14} /></Pressable>}
    </View>
  );
}

export function MediaDetailScreen({ type, id, episode, resumePosition }: { type: MediaType; id: string; resumePosition?: number; episode?: { season: number; number: number } }) {
  const router = useRouter();
  const navigation = useNavigation();
  const secondaryReady = useSecondaryDetailReady();
  const queryClient = useQueryClient();
  const { top, bottom, left, right } = useSafeAreaInsets();
  const { width, height, fontScale } = useWindowDimensions();
  const availableWidth = width - left - right;
  const roomy = availableWidth >= 720;
  const isPad = Platform.OS === 'ios' && Platform.isPad;
  const leadingCompact = isPad && roomy;
  const gutter = roomy ? 32 : 16;
  const bodyWidth = Math.max(1, availableWidth - 2 * gutter);
  const castLayout = useMemo(() => castRailLayout(fontScale, roomy), [fontScale, roomy]);
  const renderCast = useCallback(({ item: person }: { item: MediaCastMember }) => <CastCreditCard person={person} layout={castLayout} />, [castLayout]);
  const artHeight = detailArtworkHeight(width, height, roomy, !!episode);
  const artworkOverlap = detailArtworkOverlap(roomy, height);
  const artworkHeight = artHeight + artworkOverlap - 4;
  const toolbar = artworkToolbarMetrics(top, fontScale, gutter, isPad);
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const light = colorScheme !== 'dark';
  const menuHost = useAnchoredMenuHost();
  const { blurTarget } = menuHost;
  const [chosenSeason, setChosenSeason] = useState<number | undefined>(episode?.season);
  const [streamRequest, setStreamRequest] = useState<{ target: StreamTarget; sequence: number } | undefined>(() => {
    const target = resumePosition && resumePosition > 0 && Number.isFinite(resumePosition) ? detailStreamTarget(type, id, episode) : null;
    return target ? { target, sequence: 1 } : undefined;
  });
  const [streamScreenVisible, setStreamScreenVisible] = useState(false);
  // Full-screen streams and playback own Back while covering the detail route.
  const [playback, setPlayback] = useState<Extract<StreamPlayback, { kind: 'native' }> & { title: string; metadata: PlayerMetadata; resumePosition?: number; target?: StreamTarget }>();
  useLayoutEffect(() => {
    if (Platform.OS === 'ios') navigation.setOptions({ gestureEnabled: !streamScreenVisible && !playback });
  }, [navigation, playback, streamScreenVisible]);
  const focused = useIsFocused();
  const cached = queryClient.getQueryData<MediaItem>(titleSummaryKey(type, id));
  const query = useTitleQuery(type, id, cached);
  const rottenTomatoes = useRottenTomatoesRating(type, id);
  const item = useMemo(() => mergeTitleDetails(cached, query.data), [cached, query.data]);
  const logo = useTitleLogo(item?.logo, item ? heroLogoFallback(item.id) : undefined);
  const compactLogo = detailCompactWordmarkLayout(availableWidth, gutter, roomy, logo && logo.image.width / logo.image.height, titleLogoBounds(logo), leadingCompact);
  const season = chosenSeason ?? item?.seasons?.find(row => row.number > 0)?.number ?? item?.seasons?.[0]?.number ?? 1;
  const seasonFacts = useEpisodeSeasonFacts(item, season, secondaryReady);
  const episodes = useMemo(() => mergeEpisodeFacts(item?.episodes?.filter(row => row.season === season) ?? [], seasonFacts), [item, season, seasonFacts]);
  const firstEpisode = episodes[0];
  const playEpisode = episode ?? firstEpisode;
  // An episode card is a direct playback action, not a new page or a persistent selection.
  const currentEpisode = episode ? (episode.season === season ? episodes : item?.episodes)?.find(row => row.season === episode.season && row.number === episode.number) : undefined;
  const streamTarget = detailStreamTarget(type, id, episode, firstEpisode);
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
    if (selection.kind === 'native') {
      setPlayback({ ...selection, title: playbackTitle ?? 'Playback', metadata: playbackMetadata, target: streamRequest?.target, resumePosition: Number.isFinite(resumePosition) && resumePosition! > 0 && (streamRequest?.target.type === 'movie' || (streamRequest?.target.type === 'series' && streamRequest.target.season === episode?.season && streamRequest.target.episode === episode?.number)) ? resumePosition : undefined });
    } else {
      void Linking.openURL(selection.uri).catch(() => Alert.alert('Could not open the link'));
    }
  }, [playbackMetadata, playbackTitle, resumePosition, streamRequest, episode]);
  const reportProgress = useCallback((position: number, duration: number, ended: boolean) => {
    if (!item || !playback?.target) return;
    void stremioStreams.saveResumePosition(item, playback.target, position, duration, ended)
      .then(() => queryClient.invalidateQueries({ queryKey: continueWatchingKey }))
      .catch(() => {});
  }, [item, playback?.target, queryClient]);
  const openStreams = useCallback((target: StreamTarget) => {
    // Mount a fresh selector with the exact requested target even if it is the
    // same episode as the last request. Never present a stale ref after setState.
    setStreamRequest(previous => ({ target, sequence: (previous?.sequence ?? 0) + 1 }));
  }, []);
  const openEpisodeStreams = useCallback((entry: MediaEpisode) => {
    const target = detailStreamTarget('series', id, undefined, entry);
    if (target) openStreams(target);
  }, [id, openStreams]);
  const [failedArtwork, setFailedArtwork] = useState<string[]>([]);
  const canonicalBackdrop = validMediaId(id) ? `https://images.metahub.space/background/medium/${id}/img` : undefined;
  const detailCandidates = artworkCandidates([currentEpisode?.thumbnail, item?.background, canonicalBackdrop, item?.poster], 'full');
  const art = detailCandidates.find(uri => !failedArtwork.includes(uri));
  const artworkIdentity = JSON.stringify([type, id, episode?.season, episode?.number]);
  const [displayedArtwork, setDisplayedArtwork] = useState<{ identity: string; uri: string }>();
  const [expiredArtworkIdentity, setExpiredArtworkIdentity] = useState<string>();
  const displayedArt = displayedArtwork?.identity === artworkIdentity && !failedArtwork.includes(displayedArtwork.uri) ? displayedArtwork.uri : undefined;
  useExhaustedArtworkRetry(artworkIdentity, detailCandidates, failedArtwork, setFailedArtwork, !!art || !!displayedArt || !focused);
  const artPriorityExpired = expiredArtworkIdentity === artworkIdentity;
  const heroArt = displayedArt ?? art;
  const artworkLayers = detailArtworkLayers(displayedArt, art);
  useEffect(() => {
    if (!secondaryReady || !art || displayedArt || artPriorityExpired) return;
    const timer = setTimeout(() => setExpiredArtworkIdentity(artworkIdentity), 1500);
    return () => clearTimeout(timer);
  }, [secondaryReady, art, displayedArt, artPriorityExpired, artworkIdentity]);
  const glassActive = focused && !streamScreenVisible && !playback && (!!displayedArt || !art || artPriorityExpired);
  useEpisodeArtworkPrefetch(episodes, item?.background, glassActive && secondaryReady);
  const { style: statusStyle, onScroll, scrollY } = useArtworkStatusBar(heroArt, light, focused && !playback && !streamScreenVisible, top, artworkHeight, false);
  const header = useCollapsibleHeader({ scrollY, toolbarHeight: toolbar.toolbarHeight, enabled: !!item,
    initialTitleBounds: { top: Math.max(0, artHeight - 130 - detailIdentityGap(roomy)), height: 130 } });
  const android = Platform.OS === 'android';
  const reducedMotion = useReducedMotion();
  const edgeActive = focused && !!heroArt && !streamScreenVisible && !playback && !menuHost.isOpen;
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
  const detailScroll = (
      <Animated.ScrollView testID="title-detail-scroll" contentContainerStyle={{ paddingBottom: bottom + 24 }} style={{ flex: 1, backgroundColor: theme.background }}
        showsVerticalScrollIndicator={false} onScroll={scrollHandler} onLayout={onScrollLayout} onContentSizeChange={onContentSizeChange} scrollEventThrottle={16}
        contentInsetAdjustmentBehavior="never" overScrollMode={heroArt ? 'never' : 'auto'} alwaysBounceVertical={!!heroArt}>
        <Animated.View testID="title-detail-scroll-content" collapsable={false} style={contentMotion}>
        {item ? <>
          <View className="relative justify-end" style={{ minHeight: heroArt ? artHeight : top + 112, paddingTop: top + 48, paddingBottom: detailIdentityGap(roomy) }}>
            {heroArt && <Animated.View pointerEvents="none" onLayout={onArtworkLayout} style={[{ position: 'absolute', top: 0, start: 0, end: 0, bottom: 4 - artworkOverlap, overflow: 'hidden', transformOrigin: 'center bottom' }, artworkMotion]}>
              {artworkLayers.map(uri => <ProgressiveArtwork key={uri} uri={uri} backgroundColor={theme.background} light={light} contentPosition={{ top: '38%', left: '50%' }}
                transparentWhileLoading
                revealImmediately={!!displayedArt && uri !== displayedArt}
                onDisplayed={() => { if (uri === art) setDisplayedArtwork({ identity: artworkIdentity, uri }); }}
                onError={() => setFailedArtwork(previous => previous.includes(uri) ? previous : [...previous, uri])} />)}
              {!light && <LinearGradient style={StyleSheet.absoluteFill} colors={['rgba(0,0,0,0.44)', 'transparent', 'transparent', theme.background, theme.background]} locations={[0, 0.32, 0.62, 0.96, 1]} />}
            </Animated.View>}
            {heroArt && <View pointerEvents="none" style={{ position: 'absolute', start: 0, end: 0, bottom: -artworkOverlap, height: 5, backgroundColor: theme.background }} />}
            <TitleIdentity item={item} logo={logo} light={light} width={bodyWidth} roomy={roomy} left={left} right={right}
              hidden={header.visibility.title} animatedStyle={header.largeTitleStyle} onLayout={header.onTitleLayout} />
          </View>
          <View style={{ paddingLeft: left, paddingRight: right }}>
            <View className="self-center" style={{ width: bodyWidth, gap: roomy ? 32 : 20 }}>
              <View testID="title-detail-content" style={{ width: '100%', gap: 20, maxWidth: roomy ? 680 : undefined, alignSelf: roomy ? 'flex-start' : 'center' }}>
                  {currentEpisode && <Text testID="episode-detail-name" className="text-xl font-nav-semibold" style={{ textAlign: roomy ? 'auto' : 'center' }}>{episodeCode(currentEpisode)} · {currentEpisode.name}</Text>}
                  <TitleMetadataBadges item={item} episode={currentEpisode} isEpisode={!!episode} rottenTomatoes={rottenTomatoes} centered={!roomy} />
                  <View style={{ width: '100%', maxWidth: roomy ? 460 : undefined, alignSelf: roomy ? 'flex-start' : 'center' }}>
                    <DetailActions item={item} episode={playEpisode} episodes={episodes} onShuffle={openEpisodeStreams}
                      onPlay={streamTarget ? () => openStreams(streamTarget) : undefined} />
                  </View>
                  <Synopsis key={currentEpisode?.id ?? item.id} description={currentEpisode?.description || item.description || 'No description is available.'} />
                  {!!(item.genres?.length || item.director?.length || item.writer?.length) && <TitleCredits item={item} fontScale={fontScale} width={roomy ? Math.min(bodyWidth, 680) : bodyWidth} />}
              </View>
              {secondaryReady && !!item.seasons?.length && <EpisodeRail item={item} season={season} onSeason={setChosenSeason} episodes={episodes} onPressEpisode={openEpisodeStreams} loading={query.isFetching && !episodes.length} artworkActive={glassActive}
                overlayHost={menuHost} />}
              {secondaryReady && !!credits?.length && <View className="gap-3">
                <Text role="heading" className="text-xl font-nav-semibold">Cast</Text>
                <FlatList horizontal showsHorizontalScrollIndicator={false} data={credits} keyExtractor={person => person.id}
                  style={{ height: castLayout.height }} {...castReadAhead} {...railRenderPolicy('cast', credits.length, bodyWidth, castLayout.itemExtent, Platform.OS)}
                  contentContainerStyle={{ gap: castLayout.itemGap, alignItems: 'flex-start' }}
                  getItemLayout={(_, index) => ({ length: castLayout.itemExtent, offset: castLayout.itemExtent * index, index })}
                  renderItem={renderCast} />
              </View>}
              {secondaryReady && item.type === 'series' && <NetworkCredits networks={item.networks} />}
              {query.isError && cached && <Text variant="muted">Showing cached title information.</Text>}
            </View>
          </View>
        </> : <View className="items-center justify-center gap-4 px-6" style={{ paddingTop: top + 120 }}>
          {query.isPending && validMediaId(id) ? <ActivityIndicator color={theme.foreground} /> : <><Text className="text-xl font-nav-semibold">Title unavailable</Text><Button onPress={goBack}><Text>Go home</Text></Button></>}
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
      <BlurTargetView ref={blurTarget} style={{ flex: 1, display: android && playback ? 'none' : 'flex' }} pointerEvents={playback ? 'none' : 'auto'} accessibilityElementsHidden={streamScreenVisible || !!playback} importantForAccessibility={menuHost.isOpen || streamScreenVisible || playback ? 'no-hide-descendants' : 'auto'}>
      {android ? <GestureDetector gesture={scrollGesture}>{detailScroll}</GestureDetector> : detailScroll}
      </BlurTargetView>
      <View pointerEvents={playback ? 'none' : 'box-none'} accessibilityElementsHidden={streamScreenVisible || !!playback}
        importantForAccessibility={menuHost.isOpen || streamScreenVisible || playback ? 'no-hide-descendants' : 'auto'}
        style={{ position: 'absolute', top: 0, left: 0, right: 0, height: toolbar.toolbarHeight, display: android && playback ? 'none' : 'flex' }}>
        <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, { backgroundColor: theme.background }, header.surfaceStyle]} />
        <View pointerEvents="box-none" style={{ position: 'absolute', ...(leadingCompact && I18nManager.isRTL ? { right: right + toolbar.backGutter } : { left: left + toolbar.backGutter }), top: toolbar.toolbarPaddingTop }}>
          <BackControl testID="title-detail-back" onBack={goBack} collapsed={header.visibility.surface} collapsedSurfaceStyle={header.surfaceStyle} />
        </View>
        {item && <Animated.View testID="title-detail-compact-name" pointerEvents="none" accessible={header.visibility.title} accessibilityLabel={item.name}
          accessibilityElementsHidden={!header.visibility.title} importantForAccessibility={header.visibility.title ? 'auto' : 'no-hide-descendants'}
          style={[{ position: 'absolute', top: toolbar.toolbarPaddingTop, bottom: toolbar.toolbarPaddingBottom,
            left: left + compactLogo.inset, right: right + compactLogo.inset, alignItems: leadingCompact ? 'flex-start' : 'center', justifyContent: 'center' }, header.compactTitleStyle]}>
          {logo ? <TitleWordmark logo={logo} uri={logo.uri ?? item.logo} light={light} reveal={false} slot={{ width: compactLogo.width, height: compactLogo.height }} alignment={{ x: leadingCompact ? I18nManager.isRTL ? 1 : 0 : 0.5, y: 0.5 }} />
            : <Text role="heading" className="text-base leading-5 font-nav-semibold" style={{ textAlign: leadingCompact ? I18nManager.isRTL ? 'right' : 'left' : 'center' }} numberOfLines={2}>{item.name}</Text>}
        </Animated.View>}
      </View>
      <PortalHost name={menuHost.name} />
      {item && streamRequest && <StreamSelector key={streamRequest.sequence} target={streamRequest.target}
        episodeLabel={requestLabel} identity={streamIdentity} onScreenVisibilityChange={setStreamScreenVisible} onSelect={playStream} />}
      {playback && <ActiveCatalogPlayer title={playback.title} metadata={playback.metadata} source={playback.source} resumePosition={playback.resumePosition} onProgress={reportProgress} onClose={() => setPlayback(undefined)} />}
    </View>
    </BottomSheetModalProvider>
  );
}
