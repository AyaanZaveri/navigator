import { ArtworkScrim, ProgressiveArtwork } from '@/components/effects/progressive-artwork';
import { offerTitleArtworkHandoff } from '@/lib/title-artwork-handoff';
import { GlassSurface, useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { useMediaZoomEnabled } from '@/components/media/media-zoom-source';
import { useMediaZoomLayer } from '@/components/media/media-zoom-layer';
import { GlassButton } from '@/components/ui/glass-button';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { HERO_DOT_STEP, HERO_RAIL_PADDING, useHeroCarousel } from './use-hero-carousel';
import { artworkOpacity, copyOpacity, railProgress } from '@/lib/hero-carousel';
import { heroEdgeZoomScale, heroLayout, heroMetadataParts } from '@/lib/hero-presentation';
import { mergeTitleDetails } from '@/lib/detail-presentation';
import { mediaKey, type MediaItem } from '@/lib/home-catalog';
import { heroArtworkCandidates, heroLogoFallback, retryExhaustedArtwork } from '@/lib/artwork-quality';
import { useTitleLogoState, useTitlePrefetch, useTitleQuery, type TitleLogo } from '@/lib/title-cache';
import { THEME } from '@/lib/theme';
import { TitleWordmark } from '@/components/media/title-wordmark';
import { rememberDisplayedArtwork, skipCachedArtworkReveal } from '@/lib/artwork-reveal';
import { ARTWORK_REVEAL_TIMING } from '@/components/media/revealing-image';
import { LinearGradient } from 'expo-linear-gradient';
import { Image } from 'expo-image';
import { Link } from 'expo-router';
import { ArrowRight } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { Fragment, memo, useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactElement } from 'react';
import { I18nManager, PixelRatio, Platform, Pressable, StyleSheet, Text as NativeText, View, useWindowDimensions, type GestureResponderEvent, type LayoutChangeEvent } from 'react-native';
import { Gesture, GestureDetector } from 'react-native-gesture-handler';
import Animated, { interpolateColor, useAnimatedStyle, useDerivedValue, useReducedMotion, useSharedValue, withTiming, type SharedValue } from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

type SlideWeights = SharedValue<number[]>;
const leading = I18nManager.isRTL ? 'right' : 'left';

type HeroLayout = ReturnType<typeof heroLayout>;

function Wordmark({ item, light, layout }: { item: MediaItem; light: boolean; layout: HeroLayout }) {
  // Keep the first usable decoded mark for this mounted title. A background
  // provider refresh must not repaint an already-visible wordmark.
  const [presentedLogo, setPresentedLogo] = useState<TitleLogo>();
  const { logo: decodedLogo, unavailable } = useTitleLogoState(presentedLogo?.uri ?? item.logo, heroLogoFallback(item.id));
  useLayoutEffect(() => {
    if (decodedLogo && !presentedLogo) setPresentedLogo(decodedLogo);
  }, [decodedLogo, presentedLogo]);
  const logo = presentedLogo ?? decodedLogo;
  const { roomy, wordmarkHeight, wordmarkWidth } = layout;
  const lateArrival = useRef(!logo).current;
  const reducedMotion = useReducedMotion();
  const textOpacity = useSharedValue(!logo && unavailable ? 1 : 0);
  const fallbackStyle = useAnimatedStyle(() => ({ opacity: textOpacity.get() }));
  useEffect(() => {
    textOpacity.set(reducedMotion ? Number(!logo && unavailable) : withTiming(Number(!logo && unavailable), ARTWORK_REVEAL_TIMING));
  }, [logo, unavailable, reducedMotion, textOpacity]);
  const fallback = <Text className="text-3xl font-nav-bold tracking-tight" role="heading" style={{ color: light ? '#0a0a0a' : '#ffffff', textAlign: roomy ? leading : 'center' }}>{item.name}</Text>;
  // Keep the same title slot while a cold logo decodes. The shared ImageRef
  // cache lets the detail route reuse this image without a second decode.
  return <View style={[styles.wordmark, { minHeight: wordmarkHeight, maxWidth: wordmarkWidth, alignItems: roomy ? 'flex-start' : 'center' }]}>
    <Animated.View pointerEvents="none" importantForAccessibility={!unavailable || logo ? 'no-hide-descendants' : 'auto'} style={[StyleSheet.absoluteFill, { justifyContent: 'flex-end' }, fallbackStyle]}>{fallback}</Animated.View>
    {logo && <TitleWordmark logo={logo} uri={logo.uri ?? item.logo} light={light} revealArrival={lateArrival} accessibilityLabel={item.name} slot={{ width: wordmarkWidth, height: wordmarkHeight * 0.92 }} canvasWidth={layout.copyWidth} alignment={{ y: 1, x: roomy ? I18nManager.isRTL ? 1 : 0 : 0.5 }} />}
  </View>;
}

function HeroMetadata({ item, light, roomy }: { item: MediaItem; light: boolean; roomy: boolean }) {
  const parts = heroMetadataParts(item);
  const fontSize = roomy ? 15 : 14;
  return (
    <Text className="font-nav-medium" accessibilityLabel={parts.join(', ')} style={{ fontSize, lineHeight: 20, color: light ? '#333333' : '#ffffffd9', textAlign: roomy ? leading : 'center', maxWidth: '100%' }}>
      {parts.map((part, index) => <Fragment key={index}>
        {index > 0 && <NativeText style={{ fontSize: fontSize + 1, fontFamily: 'SunghyunSans-Bold', color: light ? '#666666' : '#ffffffa6' }}>{'\u2004·\u2004'}</NativeText>}
        {part}
      </Fragment>)}
    </Text>
  );
}

const ArtworkLayer = memo(function ArtworkLayer({ background, index, current, light, weights, cacheComposite, onArtworkReady, onArtworkError }: {
  background: string | undefined; index: number; current: boolean; light: boolean; weights: SlideWeights; cacheComposite: boolean;
  onArtworkReady: (index: number, ready: boolean) => void;
  onArtworkError: (uri: string) => void;
}) {
  const theme = THEME[light ? 'light' : 'dark'];
  const reveal = useSharedValue(0);
  const reducedMotion = useReducedMotion();
  const basePresented = useRef(false);
  // Fade only the opening hero composition when its pixels arrive late.
  // Rail handoffs still require fully opaque, ready artwork.
  const launchReveal = useRef(current && index === 0 && !!background && !rememberDisplayedArtwork.has(`hero-launch:${background}`)).current;
  const onReady = useCallback(() => {
    // The complete selected composition must be opaque before the preview
    // fades; do not replay its reveal when the sharp base already displayed.
    if (!basePresented.current) reveal.set(1);
    onArtworkReady(index, true);
  }, [index, onArtworkReady, reveal]);
  // The currently selected slide has no outgoing artwork to preserve on
  // launch. Show its sharp backdrop and scrim as soon as it displays, while
  // the native derivative catches up. Other slides retain full-ready gating.
  const onBaseDisplayed = useCallback((cacheHit = false) => {
    if (!background || !current || basePresented.current) return;
    basePresented.current = true;
    const cached = skipCachedArtworkReveal(background, cacheHit);
    rememberDisplayedArtwork(`hero-launch:${background}`);
    reveal.set((cached && !launchReveal) || reducedMotion ? 1 : withTiming(1, ARTWORK_REVEAL_TIMING));
  }, [background, current, launchReveal, reveal, reducedMotion]);
  const onBaseCacheHit = useCallback(() => {
    if (basePresented.current && !launchReveal) reveal.set(1);
  }, [launchReveal, reveal]);
  useLayoutEffect(() => {
    if (!background) {
      reveal.set(1);
      onArtworkReady(index, true);
    }
    return () => onArtworkReady(index, false);
  }, [background, index, onArtworkReady, reveal]);
  const opacity = useDerivedValue(() => reveal.get() * artworkOpacity(index, weights.get()));
  const animated = useAnimatedStyle(() => ({ opacity: opacity.get() }));
  return (
    <Animated.View pointerEvents="none" collapsable={false} renderToHardwareTextureAndroid={cacheComposite} needsOffscreenAlphaCompositing={cacheComposite} style={[StyleSheet.absoluteFill, { backgroundColor: theme.background }, animated]}>
      {background && <ProgressiveArtwork uri={background} backgroundColor={theme.background} light={light} prominentLightScrim quality="carousel" showBaseWhileComposing={current} onBaseDisplayed={onBaseDisplayed} onBaseCacheHit={onBaseCacheHit} onReady={onReady} onError={() => onArtworkError(background)} />}
    </Animated.View>
  );
});

/** One cached bitmap per title during Android rail scrubbing. A single
 * shared scrim protects the wordmarks; full progressive masks return after
 * the selected composition is ready. No MaskedView or hardware layer here. */
const RailPreviewLayer = memo(function RailPreviewLayer({ background, index, weights, onReady, onError }: {
  background: string | undefined; index: number; weights: SlideWeights;
  onReady: (index: number, ready: boolean) => void; onError: (uri: string) => void;
}) {
  const opacity = useDerivedValue(() => artworkOpacity(index, weights.get()));
  const animated = useAnimatedStyle(() => ({ opacity: opacity.get() }));
  useLayoutEffect(() => {
    if (!background) onReady(index, true);
    return () => onReady(index, false);
  }, [background, index, onReady]);
  return <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, animated]}>
    {background && <Image source={background} style={StyleSheet.absoluteFill} contentFit="cover" cachePolicy="memory-disk" transition={0}
        onDisplay={() => onReady(index, true)} onError={() => onError(background)} />}
  </Animated.View>;
});

const CopyLayer = memo(function CopyLayer({ summary, index, current, light, weights, offsets, layout, onHeight }: {
  summary: MediaItem; index: number; current: boolean; light: boolean; weights: SlideWeights; offsets: SharedValue<number[]>; layout: HeroLayout;
  onHeight: (index: number, height: number) => void;
}) {
  const { roomy } = layout;
  const detail = useTitleQuery(summary.type, summary.id, summary, current);
  const item = mergeTitleDetails(summary, detail.data) ?? summary;
  const opacity = useDerivedValue(() => copyOpacity(weights.get()[index] ?? 0));
  const translateX = useDerivedValue(() => opacity.get() > 0 ? offsets.get()[index] ?? 0 : 0);
  // Scalar derived values keep hidden wordmarks from receiving a new Fabric
  // transform object on every frame of somebody else's slide transition.
  const animated = useAnimatedStyle(() => ({ opacity: opacity.get(), transform: [{ translateX: translateX.get() }] }));
  return <Animated.View testID={current ? `hero-current-${index}` : undefined} pointerEvents="none" importantForAccessibility={current ? 'auto' : 'no-hide-descendants'} accessibilityElementsHidden={!current}
    onLayout={event => onHeight(index, event.nativeEvent.layout.height)}
    style={[styles.copyPanel, roomy && styles.roomyCopyPanel, animated]}>
    <Wordmark key={mediaKey(item)} item={item} light={light} layout={layout} />
    <View style={{ marginTop: layout.identityGap, width: '100%' }}><HeroMetadata item={item} light={light} roomy={roomy} /></View>
    {roomy && <View style={[styles.roomyDescription, { marginTop: layout.descriptionGap }]}>
      {!!item.description && <Text numberOfLines={2} className="text-[16px] leading-[22px]" style={{ color: light ? '#202020' : '#ffffffe0', textAlign: leading }}>{item.description}</Text>}
    </View>}
  </Animated.View>;
});

function SlideDot({ index, light, weights }: {
  index: number; light: boolean; weights: SlideWeights;
}) {
  const diameter = PixelRatio.roundToNearestPixel(6);
  const capsule = PixelRatio.roundToNearestPixel(16);
  const inactive = light ? '#00000042' : '#ffffff70';
  const active = light ? '#202020' : '#ffffff';
  const weight = useDerivedValue(() => weights.get()[index] ?? 0);
  const animated = useAnimatedStyle(() => {
    const fraction = weight.get();
    return {
      width: diameter + (capsule - diameter) * fraction,
      backgroundColor: interpolateColor(fraction, [0, 1], [inactive, active]),
    };
  });
  return <View style={styles.dotButton}>
    <Animated.View style={[{ position: 'absolute', height: diameter, borderRadius: diameter / 2 }, animated]} />
  </View>;
}

/** The featured View button triggers the link, but UIKit zooms the whole
 * stable hero rectangle rather than the small button. The pan and rail keep
 * their own gesture ownership, outside the link's actual hit target. */
function HeroZoomTrigger({ children, onPress }: {
  children: (onPress?: (event: GestureResponderEvent) => void) => ReactElement;
  onPress?: (event: GestureResponderEvent) => void;
}) {
  return <Link.AppleZoom>{children(onPress)}</Link.AppleZoom>;
}

export const HomeHero = memo(function HomeHero({ focused, items, onOpen, onPrepare, onArtworkChange, scrollY, edgeStretch }: { focused: boolean; items: MediaItem[]; onOpen: (item: MediaItem) => void; onPrepare: (item: MediaItem) => void; onArtworkChange: (uri?: string) => void; scrollY: SharedValue<number>; edgeStretch: SharedValue<number> }) {
  const { width, height } = useWindowDimensions();
  const { top, left, right } = useSafeAreaInsets();
  const zoomEnabled = useMediaZoomEnabled();
  const zoomLayer = useMediaZoomLayer(zoomEnabled);
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const light = colorScheme !== 'dark';
  const { selection, artworkWeights, fullArtworkWeights, copyWeights, previewVisibility, previewHandoff, previewMounted, onRailPreviewReady, dotWeights, copyOffsets, nearby, warmRail, extraArtwork, choose, pan, railPan, railScale, onArtworkReady } = useHeroCarousel(items.length, width, focused, scrollY);
  const railMotion = useAnimatedStyle(() => ({ transform: [{ scale: railScale.get() }] }));
  // Native interactive glass owns the press scale and stretch, so it must
  // receive the touches. The dot buttons let them through and a tap gesture
  // on the rail chooses the dot under the finger instead.
  const glassRail = useLiquidGlassSurfaceAvailable();
  const railTap = useMemo(() => Gesture.Tap()
    .enabled(focused && items.length > 1)
    .runOnJS(true)
    .onEnd((event, success) => {
      if (success) choose(Math.round(railProgress(event.x, HERO_RAIL_PADDING, HERO_DOT_STEP, items.length, I18nManager.isRTL)));
    }), [choose, focused, items.length]);
  const railGesture = useMemo(() => glassRail ? Gesture.Race(railPan, railTap) : railPan, [glassRail, railPan, railTap]);
  const fullArtworkVisibility = useDerivedValue(() => previewVisibility.get() >= 1 && !previewHandoff.get() ? 0 : 1);
  const fullArtworkStyle = useAnimatedStyle(() => ({ opacity: fullArtworkVisibility.get() }));
  const previewStyle = useAnimatedStyle(() => ({ opacity: previewVisibility.get() }));
  const entry = items[selection % Math.max(1, items.length)];
  const [failedArtwork, setFailedArtwork] = useState<string[]>([]);
  const [failedPreview, setFailedPreview] = useState<string[]>([]);
  const retries = useRef(new Map<string, number>());
  const onArtworkError = useCallback((uri: string) => setFailedArtwork(previous => previous.includes(uri) ? previous : [...previous, uri]), []);
  // A failed preview must not evict an already displayed full composition.
  const onPreviewError = useCallback((uri: string) => setFailedPreview(previous => previous.includes(uri) ? previous : [...previous, uri]), []);
  const android = Platform.OS === 'android';
  const activeCandidates = useMemo(() => heroArtworkCandidates(entry, android), [entry, android]);
  const activeArtwork = activeCandidates.find(uri => !failedArtwork.includes(uri));
  useEffect(() => { if (focused) retries.current.clear(); }, [focused]);
  useEffect(() => {
    if (!focused || activeArtwork || !activeCandidates.length || !entry) return;
    const key = mediaKey(entry);
    const attempts = retries.current.get(key) ?? 0;
    if (attempts >= 2) return;
    const timer = setTimeout(() => {
      retries.current.set(key, attempts + 1);
      setFailedArtwork(previous => retryExhaustedArtwork(activeCandidates, previous));
      setFailedPreview(previous => previous.filter(uri => !activeCandidates.includes(uri)));
    }, attempts === 0 ? 2000 : 6000);
    return () => clearTimeout(timer);
  }, [focused, activeArtwork, activeCandidates, entry]);
  useLayoutEffect(() => { onArtworkChange(activeArtwork); }, [activeArtwork, onArtworkChange]);
  useTitlePrefetch(focused ? items : [], items.length, 'carousel');
  const [copyHeights, setCopyHeights] = useState<Record<number, number>>({});
  const onCopyHeight = useCallback((index: number, height: number) => {
    setCopyHeights(previous => previous[index] === height ? previous : { ...previous, [index]: height });
  }, []);
  const layout = useMemo(() => heroLayout(width, height, left, right), [width, height, left, right]);
  const artworkHeight = useSharedValue(layout.height - 4);
  const reducedMotion = useReducedMotion();
  const onArtworkLayout = useCallback((event: LayoutChangeEvent) => artworkHeight.set(event.nativeEvent.layout.height), [artworkHeight]);
  const artworkScale = useDerivedValue(() => reducedMotion || !focused ? 1 : heroEdgeZoomScale(scrollY.get(), edgeStretch.get(), artworkHeight.get(), android));
  const artworkMotion = useAnimatedStyle(() => ({ transform: [{ scale: artworkScale.get() }] }));
  if (!entry) return null;
  const minimumCopyHeight = layout.wordmarkHeight + layout.identityGap + 20 + (layout.roomy ? layout.descriptionGap + 44 : 0);
  const copyHeight = Math.max(minimumCopyHeight, ...items.map((_, index) => copyHeights[index] ?? 0));
  const slides = items.flatMap((item, index) => {
    if (index !== selection && !(focused && ((!android && warmRail) || nearby.includes(index) || extraArtwork.includes(index)))) return [];
    const uri = heroArtworkCandidates(item, android).find(uri => !failedArtwork.includes(uri));
    return [{ key: mediaKey(item) + ':' + (uri ?? ''), index, uri }];
  });
  const fullArtwork = slides.map(({ key, index, uri }) => <ArtworkLayer key={'full:' + key} background={uri} index={index} current={index === selection} light={light} weights={fullArtworkWeights} cacheComposite={android && focused} onArtworkReady={onArtworkReady} onArtworkError={onArtworkError} />);
  const renderHero = (onPress?: (event: GestureResponderEvent) => void) => (
    <View collapsable={false} testID="home-hero" style={{ minHeight: layout.height, paddingTop: top + 24, paddingBottom: layout.bottomGap, backgroundColor: theme.background, zIndex: Platform.OS === 'ios' ? (zoomLayer.raised ? 10 : 1) : undefined }} className="relative justify-end">
      {/* Clip only the artwork. Native glass shadows must fall naturally
          beyond the hero so they do not end in a visible horizontal seam. */}
      <Animated.View pointerEvents="none" onLayout={onArtworkLayout} style={[styles.artworkStage, artworkMotion]}>
        {/* Keep the masks inside each slide's opacity group. Android must not
            animate individual image planes inside a live shared mask. */}
        {android ? <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, fullArtworkStyle]}>{fullArtwork}</Animated.View> : fullArtwork}
        {android && focused && previewMounted && <Animated.View pointerEvents="none" needsOffscreenAlphaCompositing style={[StyleSheet.absoluteFill, { backgroundColor: theme.background }, previewStyle]}>
          {items.map((item, index) => {
            const uri = heroArtworkCandidates(item, true).find(value => !failedArtwork.includes(value) && !failedPreview.includes(value));
            return <RailPreviewLayer key={'preview:' + mediaKey(item) + ':' + (uri ?? '')} background={uri} index={index} weights={artworkWeights} onReady={onRailPreviewReady} onError={onPreviewError} />;
          })}
          <ArtworkScrim light={light} prominentLightScrim />
        </Animated.View>}
        {layout.roomy && <LinearGradient style={[StyleSheet.absoluteFill, { zIndex: 2 }]} start={{ x: I18nManager.isRTL ? 1 : 0, y: 0.7 }} end={{ x: I18nManager.isRTL ? 0.2 : 0.8, y: 0.15 }}
          colors={light ? ['rgba(255,255,255,0.38)', 'rgba(255,255,255,0.14)', 'rgba(255,255,255,0)'] : ['rgba(10,10,10,0.44)', 'rgba(10,10,10,0.16)', 'rgba(10,10,10,0)']}
          locations={[0, 0.42, 1]} />}
        {!light && <LinearGradient style={[StyleSheet.absoluteFill, { zIndex: 2 }]} colors={['transparent', 'transparent', 'rgba(10,10,10,0.16)', theme.background, theme.background]} locations={[0, 0.74, 0.89, 0.96, 1]} />}
      </Animated.View>
      <View pointerEvents="none" style={[styles.artworkEnd, { backgroundColor: theme.background }]} />
      {/* The swipe receiver is a sibling of the interactive controls. Touches
          that begin on View or the rail never enter the hero pan recognizer. */}
      <GestureDetector gesture={pan}>
        <View collapsable={false} accessible={false} importantForAccessibility="no" testID="hero-swipe-surface" style={StyleSheet.absoluteFill} />
      </GestureDetector>
      <View pointerEvents="box-none" className="justify-end" style={{ width: '100%', alignItems: layout.roomy ? 'flex-start' : 'center', paddingLeft: layout.leadingPadding, paddingRight: layout.trailingPadding }}>
        <View pointerEvents="none" style={{ width: '100%', maxWidth: layout.roomy ? layout.copyWidth : undefined, minHeight: copyHeight }}>
          {items.map((item, index) => <CopyLayer key={mediaKey(item)} summary={item} index={index} current={index === selection} light={light} weights={copyWeights} offsets={copyOffsets} layout={layout} onHeight={onCopyHeight} />)}
        </View>
        <View style={{ marginTop: layout.actionGap }}>
          <GlassButton testID="hero-primary" size="default" androidVariant="default" glassAppearance={light ? 'dark' : 'light'} glassTintColor={light ? '#0a0a0a' : '#ffffff'} haptic="impact"
            onPress={onPress} accessibilityLabel={`View ${entry.name}`} className="rounded-full min-h-12 min-w-[128px] px-6">
            <Text className="text-[17px] font-nav-semibold" style={{ color: theme.background }}>View</Text><Icon as={ArrowRight} color={theme.background} size={20} strokeWidth={2.25} />
          </GlassButton>
        </View>
        {items.length > 1 && <GestureDetector gesture={railGesture}>
          <View collapsable={false} style={[styles.carouselControls, { marginTop: layout.controlsGap }]} accessibilityLabel="Featured titles">
            {glassRail
              // The dots are children of the effect view so UIKit scales and
              // stretches them with the glass. The rail gestures sit on the
              // parent, so their touch and scrub coordinates stay unscaled.
              ? <GlassSurface isInteractive accessible={false} accessibilityElementsHidden importantForAccessibility="no-hide-descendants" style={[styles.carouselPill, styles.glassRail]}>
                {items.map((entry, index) => <SlideDot key={mediaKey(entry)} index={index} light={light} weights={dotWeights} />)}
              </GlassSurface>
              // Scale only the visual rail, not the touch or scrub coordinates.
              : <Animated.View pointerEvents="none" accessibilityElementsHidden importantForAccessibility="no-hide-descendants" style={[styles.railVisuals, railMotion]}>
                {Platform.OS === 'ios'
                  ? <GlassSurface pointerEvents="none" style={[styles.carouselPill, { padding: 0 }]} fallbackStyle={{ borderWidth: 0, backgroundColor: theme.secondary }} />
                  : <View pointerEvents="none" style={[styles.carouselPill, { backgroundColor: light ? '#0000000d' : '#ffffff0d' }]} />}
                {items.map((entry, index) => <SlideDot key={mediaKey(entry)} index={index} light={light} weights={dotWeights} />)}
              </Animated.View>}
            {items.map((entry, index) => <Pressable key={mediaKey(entry)} accessibilityLabel={`Featured title ${index + 1}: ${entry.name}`} accessibilityState={{ selected: index === selection }} role="button" testID={`hero-slide-${index}`} onPress={() => choose(index)}
              pointerEvents={glassRail ? 'none' : 'auto'} accessibilityActions={glassRail ? [{ name: 'activate' }] : undefined} onAccessibilityAction={glassRail ? () => choose(index) : undefined} style={styles.dotButton} />)}
          </View>
        </GestureDetector>}
      </View>
    </View>
  );
  if (!zoomEnabled) return renderHero(() => { offerTitleArtworkHandoff(mediaKey(entry), activeArtwork); onOpen(entry); });
  return <Link href={{ pathname: entry.type === 'movie' ? '/movie/[id]' : '/series/[id]', params: { id: entry.id } }} push asChild
    onPress={() => { offerTitleArtworkHandoff(mediaKey(entry), activeArtwork); zoomLayer.activate(); onPrepare(entry); }}>
    <HeroZoomTrigger>{renderHero}</HeroZoomTrigger>
  </Link>;
});

const styles = StyleSheet.create({
  wordmark: { width: '100%', justifyContent: 'flex-end' },
  artworkStage: { position: 'absolute', top: 0, start: 0, end: 0, bottom: 4, overflow: 'hidden', transformOrigin: 'center bottom' },
  artworkEnd: { position: 'absolute', start: 0, end: 0, bottom: 0, height: 5 },
  copyPanel: { position: 'absolute', bottom: 0, start: 0, end: 0, alignItems: 'center', justifyContent: 'flex-end' },
  roomyDescription: { minHeight: 44, width: '100%' },
  roomyCopyPanel: { alignItems: 'flex-start' },
  carouselControls: { minHeight: 44, alignSelf: 'center', flexDirection: 'row', alignItems: 'center', paddingHorizontal: HERO_RAIL_PADDING },
  railVisuals: { ...StyleSheet.absoluteFill, flexDirection: 'row', alignItems: 'center', paddingHorizontal: HERO_RAIL_PADDING },
  carouselPill: { position: 'absolute', start: 0, end: 0, top: 6, bottom: 6, borderRadius: 999 },
  glassRail: { padding: 0, paddingHorizontal: HERO_RAIL_PADDING, flexDirection: 'row', alignItems: 'center' },
  dotButton: { width: HERO_DOT_STEP, minHeight: 44, alignItems: 'center', justifyContent: 'center' },
});
