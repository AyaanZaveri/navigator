import { ProgressiveArtwork } from '@/components/effects/progressive-artwork';
import { GlassSurface } from '@/components/effects/glass-surface';
import { GlassButton } from '@/components/ui/glass-button';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { HERO_DOT_STEP, HERO_RAIL_PADDING, useHeroCarousel } from './use-hero-carousel';
import { artworkOpacity, copyOpacity } from '@/lib/hero-carousel';
import { heroEdgeZoomScale, heroLayout, heroMetadataParts } from '@/lib/hero-presentation';
import { mergeTitleDetails } from '@/lib/detail-presentation';
import { mediaKey, type MediaItem } from '@/lib/home-catalog';
import { carouselArtworkCandidates } from '@/lib/artwork-quality';
import { useTitleLogo, useTitlePrefetch, useTitleQuery } from '@/lib/title-cache';
import { THEME } from '@/lib/theme';
import { TitleWordmark } from '@/components/media/title-wordmark';
import { LinearGradient } from 'expo-linear-gradient';
import { useIsFocused } from 'expo-router';
import { ArrowRight } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { Fragment, memo, useCallback, useLayoutEffect, useMemo, useState } from 'react';
import { I18nManager, PixelRatio, Platform, Pressable, StyleSheet, Text as NativeText, View, useWindowDimensions, type LayoutChangeEvent } from 'react-native';
import { GestureDetector } from 'react-native-gesture-handler';
import Animated, { interpolateColor, processColor, ReduceMotion, useAnimatedProps, useAnimatedStyle, useDerivedValue, useReducedMotion, useSharedValue, withTiming, type SharedValue } from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import Svg, { Rect, type RectProps } from 'react-native-svg';

type SlideWeights = SharedValue<number[]>;
const EMPTY: MediaItem[] = [];
const leading = I18nManager.isRTL ? 'right' : 'left';

type HeroLayout = ReturnType<typeof heroLayout>;

function Wordmark({ item, light, layout }: { item: MediaItem; light: boolean; layout: HeroLayout }) {
  const logo = useTitleLogo(item.logo);
  const { roomy, wordmarkHeight, wordmarkWidth } = layout;
  const fallback = <Text className="text-3xl font-nav-bold tracking-tight" role="heading" style={{ color: light ? '#0a0a0a' : '#ffffff', textAlign: roomy ? leading : 'center' }}>{item.name}</Text>;
  // Keep the same title slot while a cold logo decodes. The shared ImageRef
  // cache lets the detail route reuse this image without a second decode.
  return <View style={[styles.wordmark, { minHeight: wordmarkHeight, maxWidth: wordmarkWidth, alignItems: roomy ? 'flex-start' : 'center' }]}>
    {logo ? <TitleWordmark logo={logo} uri={item.logo} light={light} accessibilityLabel={item.name} slot={{ width: wordmarkWidth, height: wordmarkHeight * 0.92 }} canvasWidth={layout.copyWidth} alignment={{ y: 1, x: roomy ? I18nManager.isRTL ? 1 : 0 : 0.5 }} /> : fallback}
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
  const onReady = useCallback(() => {
    reveal.set(current ? withTiming(1, { duration: 300, reduceMotion: ReduceMotion.System }) : 1);
    onArtworkReady(index, true);
  }, [current, index, onArtworkReady, reveal]);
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
      {background && <ProgressiveArtwork uri={background} backgroundColor={theme.background} light={light} prominentLightScrim quality="carousel" onReady={onReady} onError={() => onArtworkError(background)} />}
    </Animated.View>
  );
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
    <Wordmark key={mediaKey(item) + (item.logo ?? '')} item={item} light={light} layout={layout} />
    <View style={{ marginTop: layout.identityGap, width: '100%' }}><HeroMetadata item={item} light={light} roomy={roomy} /></View>
    {roomy && <View style={[styles.roomyDescription, { marginTop: layout.descriptionGap }]}>
      {!!item.description && <Text numberOfLines={2} className="text-[16px] leading-[22px]" style={{ color: light ? '#202020' : '#ffffffe0', textAlign: leading }}>{item.description}</Text>}
    </View>}
  </Animated.View>;
});

type SlideDotProps = { index: number; light: boolean; weights: SlideWeights };

const AnimatedRect = Animated.createAnimatedComponent(Rect);

function adaptDotFill(props: Record<string, unknown>) {
  'worklet';
  if ('fill' in props) props.fill = { type: 0, payload: processColor(props.fill as string) };
}

// A fixed-size SVG canvas changes only its native drawing geometry, never
// Yoga layout, while the Android indicator preserves its circular end caps.
function AndroidSlideDot({ index, light, weights }: SlideDotProps) {
  const diameter = PixelRatio.roundToNearestPixel(6);
  const capsule = PixelRatio.roundToNearestPixel(16);
  const inactive = light ? '#00000042' : '#ffffff70';
  const active = light ? '#202020' : '#ffffff';
  const weight = useDerivedValue(() => weights.get()[index] ?? 0);
  const animatedProps = useAnimatedProps<RectProps>(() => {
    const fraction = weight.get();
    const width = diameter + (capsule - diameter) * fraction;
    return { x: (capsule - width) / 2, width, fill: interpolateColor(fraction, [0, 1], [inactive, active]) };
  }, undefined, adaptDotFill);
  return <View style={styles.dotButton}>
    <Svg width={capsule} height={diameter}>
      <AnimatedRect y={0} height={diameter} rx={diameter / 2} animatedProps={animatedProps} />
    </Svg>
  </View>;
}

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

export const HomeHero = memo(function HomeHero({ items, onOpen, onArtworkChange, scrollY }: { items: MediaItem[]; onOpen: (item: MediaItem) => void; onArtworkChange: (uri?: string) => void; scrollY: SharedValue<number> }) {
  const { width, height } = useWindowDimensions();
  const { top, left, right } = useSafeAreaInsets();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const light = colorScheme !== 'dark';
  const focused = useIsFocused();
  const { selection, artworkWeights, dotWeights, copyOffsets, nearby, warmRail, extraArtwork, choose, pan, railPan, railScale, onArtworkReady } = useHeroCarousel(items.length, width, focused);
  const railMotion = useAnimatedStyle(() => ({ transform: [{ scale: railScale.get() }] }));
  const entry = items[selection % Math.max(1, items.length)];
  const [failedArtwork, setFailedArtwork] = useState<string[]>([]);
  const onArtworkError = useCallback((uri: string) => setFailedArtwork(previous => previous.includes(uri) ? previous : [...previous, uri]), []);
  const android = Platform.OS === 'android';
  const activeArtwork = carouselArtworkCandidates(entry?.background, android).find(uri => !failedArtwork.includes(uri));
  useLayoutEffect(() => { onArtworkChange(activeArtwork); }, [activeArtwork, onArtworkChange]);
  useTitlePrefetch(focused ? nearby.map(index => items[index]).filter(Boolean) : EMPTY, 3);
  const [copyHeights, setCopyHeights] = useState<Record<number, number>>({});
  const onCopyHeight = useCallback((index: number, height: number) => {
    setCopyHeights(previous => previous[index] === height ? previous : { ...previous, [index]: height });
  }, []);
  const layout = useMemo(() => heroLayout(width, height, left, right), [width, height, left, right]);
  const artworkHeight = useSharedValue(layout.height - 4);
  const reducedMotion = useReducedMotion();
  const onArtworkLayout = useCallback((event: LayoutChangeEvent) => artworkHeight.set(event.nativeEvent.layout.height), [artworkHeight]);
  const artworkScale = useDerivedValue(() => android || reducedMotion || !focused ? 1 : heroEdgeZoomScale(scrollY.get(), 0, artworkHeight.get(), false));
  const artworkMotion = useAnimatedStyle(() => ({ transform: [{ scale: artworkScale.get() }] }));
  if (!entry) return null;
  const minimumCopyHeight = layout.wordmarkHeight + layout.identityGap + 20 + (layout.roomy ? layout.descriptionGap + 44 : 0);
  const copyHeight = Math.max(minimumCopyHeight, ...items.map((_, index) => copyHeights[index] ?? 0));
  const slides = items.flatMap((item, index) => {
    if (index !== selection && !(focused && (warmRail || nearby.includes(index) || extraArtwork.includes(index)))) return [];
    const uri = carouselArtworkCandidates(item.background, android).find(uri => !failedArtwork.includes(uri));
    return [{ key: mediaKey(item) + ':' + (uri ?? ''), index, uri }];
  });
  return (
    <View collapsable={false} testID="home-hero" style={{ minHeight: layout.height, paddingTop: top + 24, paddingBottom: layout.bottomGap, backgroundColor: theme.background, zIndex: Platform.OS === 'ios' ? 1 : undefined }} className="relative justify-end">
      {/* Clip only the artwork. Native glass shadows must fall naturally
          beyond the hero so they do not end in a visible horizontal seam. */}
      <Animated.View pointerEvents="none" onLayout={android ? undefined : onArtworkLayout} style={[styles.artworkStage, !android && artworkMotion]}>
        {/* Keep the masks inside each slide's opacity group. Android must not
            animate individual image planes inside a live shared mask. */}
        {slides.map(({ key, index, uri }) => <ArtworkLayer key={key} background={uri} index={index} current={index === selection} light={light} weights={artworkWeights} cacheComposite={android && focused} onArtworkReady={onArtworkReady} onArtworkError={onArtworkError} />)}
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
          {items.map((item, index) => <CopyLayer key={mediaKey(item)} summary={item} index={index} current={index === selection} light={light} weights={artworkWeights} offsets={copyOffsets} layout={layout} onHeight={onCopyHeight} />)}
        </View>
        <View style={{ marginTop: layout.actionGap }}>
          <GlassButton testID="hero-primary" size="default" androidVariant="default" glassAppearance={light ? 'dark' : 'light'} glassTintColor={light ? '#0a0a0a' : '#ffffff'} haptic="impact" onPress={() => onOpen(entry)} accessibilityLabel={`View ${entry.name}`} className="rounded-full min-h-12 min-w-[128px] px-6">
            <Text className="text-[17px] font-nav-semibold" style={{ color: theme.background }}>View</Text><Icon as={ArrowRight} color={theme.background} size={20} strokeWidth={2.25} />
          </GlassButton>
        </View>
        {items.length > 1 && <GestureDetector gesture={railPan}>
          <View collapsable={false} style={[styles.carouselControls, { marginTop: layout.controlsGap }]} accessibilityLabel="Featured titles">
            {/* Scale only the visual rail, not the touch or scrub coordinates. */}
            <Animated.View pointerEvents="none" accessibilityElementsHidden importantForAccessibility="no-hide-descendants" style={[styles.railVisuals, railMotion]}>
              {Platform.OS === 'ios'
                ? <GlassSurface pointerEvents="none" style={[styles.carouselPill, { padding: 0 }]} fallbackStyle={{ borderWidth: 0, backgroundColor: theme.secondary }} />
                : <View pointerEvents="none" style={[styles.carouselPill, { backgroundColor: light ? '#0000000d' : '#ffffff0d' }]} />}
              {items.map((entry, index) => Platform.OS === 'android'
                ? <AndroidSlideDot key={mediaKey(entry)} index={index} light={light} weights={dotWeights} />
                : <SlideDot key={mediaKey(entry)} index={index} light={light} weights={dotWeights} />)}
            </Animated.View>
            {items.map((entry, index) => <Pressable key={mediaKey(entry)} accessibilityLabel={`Featured title ${index + 1}: ${entry.name}`} accessibilityState={{ selected: index === selection }} role="button" testID={`hero-slide-${index}`} onPress={() => choose(index)} style={styles.dotButton} />)}
          </View>
        </GestureDetector>}
      </View>
    </View>
  );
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
  dotButton: { width: HERO_DOT_STEP, minHeight: 44, alignItems: 'center', justifyContent: 'center' },
});
