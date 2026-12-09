import { artworkBlurLayers, croppedArtworkMask, createArtworkRevealSequence, episodeArtworkFade, episodePendingScrim, episodeBlurMask, lightArtworkFade, reduceEpisodeArtworkMaterial, selectEpisodeArtworkMaterial, type ArtworkQuality, type EpisodeBlurPlacement } from '@/lib/progressive-artwork';
import { episodeGlassPosition } from '@/lib/episode-glass';
import { EPISODE_ARTWORK_REVEAL_CURVE, EPISODE_ARTWORK_REVEAL_MS, rememberDisplayedArtwork, skipCachedArtworkReveal } from '@/lib/artwork-reveal';
import MaskedView from '@react-native-masked-view/masked-view';
import { ARTWORK_REVEAL_TIMING } from '@/components/media/revealing-image';
import { Image, type ImageProps } from 'expo-image';
import { LinearGradient } from 'expo-linear-gradient';
import { useEffect, useId, useMemo, useReducer, useRef, useState, type ReactNode } from 'react';
import { Platform, StyleSheet, View } from 'react-native';
import { useIsFocused } from 'expo-router';
import { useQuery } from '@tanstack/react-query';
import { nativeArtworkAvailable, nativeArtworkQueryOptions, type NativeArtworkResult } from '@/lib/native-artwork';
import { nativeArtworkCacheKey, nativeArtworkLowerFrame, nativeArtworkOverlay, nativeArtworkSpec, type NativeArtworkSpec } from '@/lib/native-artwork-spec';
import Animated, { Easing, useAnimatedStyle, useReducedMotion, useSharedValue, withTiming } from 'react-native-reanimated';

const DETAIL_ARRIVAL_TIMING = {
  ...ARTWORK_REVEAL_TIMING,
  easing: Easing.bezier(...EPISODE_ARTWORK_REVEAL_CURVE),
};

const EPISODE_ARTWORK_REVEAL_TIMING = {
  ...ARTWORK_REVEAL_TIMING,
  duration: EPISODE_ARTWORK_REVEAL_MS,
  easing: Easing.bezier(...EPISODE_ARTWORK_REVEAL_CURVE),
};

interface ProgressiveArtworkProps {
  uri: string;
  backgroundColor: string;
  light?: boolean;
  prominentLightScrim?: boolean;
  quality?: ArtworkQuality;
  contentPosition?: ImageProps['contentPosition'];
  onReady?: () => void;
  onDisplayed?: () => void;
  onBaseDisplayed?: (cacheHit?: boolean) => void;
  /** Android may report its cache status after the first display event. */
  onBaseCacheHit?: () => void;
  /** Only the selected hero may reveal its sharp image before blur is ready. */
  showBaseWhileComposing?: boolean;
  transparentWhileLoading?: boolean;
  revealImmediately?: boolean;
  /** A visible detail page receives its first backdrop gradually, even on a cache hit. */
  revealArrival?: boolean;
  /** Known geometry lets decoding start on mount, not after a layout roundtrip. */
  renderSize?: { width: number; height: number };
  /** List cells reveal only new, cold artwork, not cache hits or remounts. */
  reveal?: 'new';
  /** Keep the composed artwork mounted on retained Home cards. */
  retainOnBlur?: boolean;
  /** Keep the composed artwork while a temporary surface, such as the
   * player, covers the page. Changing it never remounts the artwork. */
  holdOnBlur?: boolean;
  onError?: () => void;
  episodeContentStart?: number;
  episodeBlurPlacement?: EpisodeBlurPlacement;
  episodeImageHeight?: number;
  episodeImageEnd?: number;
  episodeBrightness?: readonly (readonly number[])[] | null;
  episodeGlassUri?: string;
  episodeMaterialPending?: boolean;
  /** Explicit engines are used only by the deterministic benchmark. */
  renderEngine?: 'native' | 'current';
  onCompositeReady?: () => void;
  onCompositeError?: (reason: string) => void;
  onNativeMetrics?: (result: NativeArtworkResult) => void;
  benchmarkBypassCache?: boolean;
  onNativeFallback?: () => void;
}

function ArtworkComposite({
  uri, backgroundColor, light = false, prominentLightScrim = false,
  quality = 'full', contentPosition = 'center', onReady, onDisplayed, onBaseDisplayed, onBaseCacheHit, showBaseWhileComposing, onCompositeReady, onCompositeError, renderEngine, transparentWhileLoading = false, revealImmediately = false, revealArrival = false, reveal: revealMode = 'new', onError, episodeContentStart = 0.48, episodeBlurPlacement = 'standard', episodeImageHeight, episodeImageEnd, episodeBrightness, episodeGlassUri, episodeMaterialPending = false, focused,
}: ProgressiveArtworkProps & { focused: boolean }) {
  const fadeArrival = useRef(revealArrival).current;
  const episodeGlass = quality === 'episode' && episodeBlurPlacement === 'standard';
  const layers = !episodeGlass && (focused || quality === 'carousel') ? artworkBlurLayers(quality, Platform.OS, episodeContentStart, episodeImageEnd ?? (episodeBlurPlacement === 'lower' ? 1 : episodeContentStart + 0.18), episodeBlurPlacement) : [];
  // Episode cards keep the original sharp still and overlay a precomposed
  // progressive blur of the continuous, edge-extended image.
  const episodeFrame = quality === 'episode' && episodeImageHeight
    ? { position: 'absolute' as const, top: 0, left: 0, right: 0, height: episodeImageHeight }
    : StyleSheet.absoluteFill;
  const trackLoad = useRef(createArtworkRevealSequence(layers.length + 1));
  const baseSucceeded = useRef(false);
  const cacheHit = useRef(false);
  const skipReveal = useRef(false);
  const finished = useRef(false);
  const baseCompositeReady = useRef(false);
  const glassReady = useRef(false);
  const notifyComposite = () => {
    if (!finished.current && baseSucceeded.current && baseCompositeReady.current && (!episodeGlass || glassReady.current)) {
      finished.current = true;
      onCompositeReady?.();
    }
  };
  const reveal = useSharedValue(revealImmediately ? 1 : 0);
  const opacity = useAnimatedStyle(() => ({ opacity: reveal.get() }));
  const revealComposite = () => {
    // All layers are ready. Only the complete artwork group animates.
    // The parent carousel controls its own slide fade.
    const timing = quality === 'episode' ? EPISODE_ARTWORK_REVEAL_TIMING : fadeArrival ? DETAIL_ARRIVAL_TIMING : ARTWORK_REVEAL_TIMING;
    reveal.set(onReady || revealImmediately || (!fadeArrival && skipReveal.current) || renderEngine === 'current' ? 1 : withTiming(1, timing));
    onReady?.();
    if (baseSucceeded.current) onDisplayed?.();
    baseCompositeReady.current = true;
    notifyComposite();
  };
  const settle = (part: number) => {
    const ready = trackLoad.current.settle(part);
    if (ready) revealComposite();
  };
  return (
    <View pointerEvents="none" accessible={false} style={[StyleSheet.absoluteFill, { backgroundColor: transparentWhileLoading ? 'transparent' : backgroundColor }]}>
      <Animated.View needsOffscreenAlphaCompositing={quality !== 'carousel' && !revealImmediately} style={[StyleSheet.absoluteFill, opacity]}>
        <Image source={uri}
          style={episodeFrame}
          contentFit="cover" contentPosition={contentPosition} cachePolicy="memory-disk"
          transition={0} onLoad={event => {
            cacheHit.current = event.cacheType === 'memory' || event.cacheType === 'disk';
            if (cacheHit.current) onBaseCacheHit?.();
            // Android may report display before the cache type. Cancel a
            // pending reveal if the subsequent load event is a cache hit.
            if (revealMode === 'new' && cacheHit.current) {
              skipReveal.current = true;
              if (baseCompositeReady.current && !fadeArrival) reveal.set(1);
            }
          }} onDisplay={() => {
            if (!baseSucceeded.current) {
              onBaseDisplayed?.(cacheHit.current);
              if (revealMode === 'new') skipReveal.current = skipCachedArtworkReveal(uri, cacheHit.current);
            }
            baseSucceeded.current = true;
            if (showBaseWhileComposing) reveal.set(1);
            settle(0);
          }} onError={() => { settle(0); onError?.(); onCompositeError?.('Sharp image failed to display'); }} />
        {layers.map(({ radius, start, end }, index) => (
          <ArtworkMask key={radius} start={start} end={end} soft={quality === 'episode'} cropTransparentTop={quality === 'carousel' && Platform.OS === 'android'}>
            {/* On a failed blur request, the masked theme color remains as a
                safe fallback instead of revealing a sharp image behind it. */}
            <View style={[StyleSheet.absoluteFill, { backgroundColor }]}>
              <Image source={uri} style={episodeFrame} contentFit="cover"
                contentPosition={contentPosition} cachePolicy={quality === 'carousel' && Platform.OS === 'android' ? 'memory-disk' : 'disk'} blurRadius={radius}
                transition={0} onDisplay={() => settle(index + 1)} onError={() => { settle(index + 1); onCompositeError?.('Blur plane failed to display'); }} />
            </View>
          </ArtworkMask>
        ))}
        {episodeGlass
          ? <EpisodeArtworkMaterial imageEnd={episodeImageEnd ?? 0.60} brightness={episodeBrightness} glassUri={episodeGlassUri}
              pending={episodeMaterialPending} immediate={renderEngine === 'current'}
              onGlassReady={() => { glassReady.current = true; notifyComposite(); }}
              onGlassError={() => onCompositeError?.('Current glass image failed to display')} />
          : quality === 'episode'
            ? <LinearGradient style={StyleSheet.absoluteFill} {...episodeArtworkFade(episodeContentStart, episodeBrightness, episodeImageEnd ?? 1, episodeBlurPlacement)} />
            : <ArtworkScrim light={light} prominentLightScrim={prominentLightScrim} />}
      </Animated.View>
    </View>
  );
}

function EpisodeArtworkMaterial({ imageEnd, brightness, glassUri, pending, immediate, onGlassReady, onGlassError }: {
  imageEnd: number;
  brightness?: readonly (readonly number[])[] | null;
  glassUri?: string;
  pending: boolean;
  immediate?: boolean;
  onGlassReady?: () => void;
  onGlassError?: () => void;
}) {
  const [material, dispatch] = useReducer(reduceEpisodeArtworkMaterial, { pending, uri: glassUri, brightness }, selectEpisodeArtworkMaterial);
  // A slow derivative never delays the full-resolution still. Keep the
  // dark feather until the correctly framed glass pixels display.
  useEffect(() => {
    dispatch({ type: 'sample', pending, uri: glassUri, brightness });
  }, [pending, glassUri, brightness]);
  const selected = material.status === 'loading' || material.status === 'ready' ? material : undefined;
  const glassOpacity = useSharedValue(0);
  const glassStyle = useAnimatedStyle(() => ({ opacity: glassOpacity.get() }));
  return <>
    <LinearGradient style={StyleSheet.absoluteFill} {...episodePendingScrim(imageEnd)} />
    {selected && <Animated.View style={[StyleSheet.absoluteFill, glassStyle]}>
      {/* No full-card cover image: both planes use the same 16:9 framing. */}
      <ArtworkMask start={episodeGlassPosition(0.40, imageEnd)} end={episodeGlassPosition(0.44, imageEnd)} soft>
        <Image source={{ uri: selected.uri }} style={StyleSheet.absoluteFill} contentFit="fill" cachePolicy="memory" transition={0}
          onDisplay={() => {
            dispatch({ type: 'displayed', uri: selected.uri });
            glassOpacity.set(immediate ? 1 : withTiming(1, { ...DETAIL_ARRIVAL_TIMING, duration: 180 }));
            onGlassReady?.();
          }}
          onError={() => { dispatch({ type: 'unavailable' }); onGlassError?.(); }} />
      </ArtworkMask>
    </Animated.View>}
  </>;
}

export function ArtworkMask({ start, end, children, soft = false, cropTransparentTop = false }: { start: number; end: number; children: ReactNode; soft?: boolean; cropTransparentTop?: boolean }) {
  if (cropTransparentTop) {
    // Android MaskedView allocates a bitmap at its native view size. Avoid
    // allocating the completely transparent upper portion for every slide.
    // Keep the full image frame inside so the sharp and blurred crops align.
    const frame = croppedArtworkMask(start, end);
    const gradient = soft ? episodeBlurMask(0, frame.rampEnd) : { colors: ['transparent', '#000', '#000'] as const, locations: [0, frame.rampEnd, 1] as const };
    return <MaskedView style={[StyleSheet.absoluteFill, { top: `${frame.top * 100}%`, overflow: 'hidden' }]}
      maskElement={<LinearGradient style={StyleSheet.absoluteFill} {...gradient} />}>
      <View style={{ position: 'absolute', left: 0, right: 0, top: `${frame.imageTop * 100}%`, height: `${frame.imageHeight * 100}%` }}>{children}</View>
    </MaskedView>;
  }
  const gradient = soft ? episodeBlurMask(start, end) : {
    colors: ['transparent', 'transparent', '#000', '#000'] as const, locations: [0, start, end, 1] as const,
  };
  return <MaskedView style={StyleSheet.absoluteFill}
    maskElement={<LinearGradient style={StyleSheet.absoluteFill} {...gradient} />}>
    {children}
  </MaskedView>;
}

export function ArtworkScrim({ light, prominentLightScrim = false }: { light: boolean; prominentLightScrim?: boolean }) {
  const gradient = light ? lightArtworkFade(prominentLightScrim) : {
    colors: ['rgba(6,10,12,0.5)', 'transparent', 'rgba(6,10,12,0.65)', 'rgba(6,10,12,0.85)'] as const,
    locations: [0, 0.26, 0.60, 0.89] as const,
  };
  return <LinearGradient style={StyleSheet.absoluteFill} {...gradient} />;
}

function NativeArtworkComposite({ props, spec, onFailure }: {
  props: ProgressiveArtworkProps; spec: NativeArtworkSpec; onFailure: (reason: string) => void;
}) {
  const { uri, quality = 'full', backgroundColor, light = false, prominentLightScrim = false,
    contentPosition = 'center', episodeImageHeight, episodeContentStart = 0.48,
    episodeBlurPlacement = 'standard', episodeImageEnd, onReady, onDisplayed, onBaseDisplayed, onBaseCacheHit, showBaseWhileComposing, onCompositeReady,
    onNativeMetrics, onError, revealImmediately, revealArrival = false, reveal: revealMode = 'new', transparentWhileLoading } = props;
  const fadeArrival = useRef(revealArrival).current;
  const instance = useId();
  const benchmark = props.benchmarkBypassCache !== undefined;
  const key = nativeArtworkCacheKey(uri, spec);
  const query = useQuery(nativeArtworkQueryOptions(uri, spec, benchmark ? { instance, bypass: props.benchmarkBypassCache ?? false } : undefined));
  const baseReady = useRef(false);
  const baseCacheHit = useRef(false);
  const overlayReady = useRef(false);
  const finished = useRef(false);
  const failed = useRef(false);
  const standardEpisode = spec.episodeTint && !benchmark;
  const resumePlane = quality === 'episode' && episodeBlurPlacement === 'lower' && !benchmark;
  const reducedMotion = useReducedMotion();
  // Fade the first late still using the image loader, rather than gating a
  // clipped list cell behind a transparent full-card compositing layer.
  const resumeBaseKey = `resume-base:${uri}`;
  const resumeBlurKey = `resume-blur:${key}`;
  const resumeBlurSeen = useRef(rememberDisplayedArtwork.has(resumeBlurKey)).current;
  const baseDisplayedAt = useRef(0);
  const revealResumeBase = useRef(resumePlane && !rememberDisplayedArtwork.has(resumeBaseKey)).current;
  const groupOpacity = useSharedValue(revealImmediately ? 1 : 0);
  const overlayOpacity = useSharedValue(revealImmediately && !resumePlane ? 1 : 0);
  const groupStyle = useAnimatedStyle(() => ({ opacity: groupOpacity.get() }));
  const overlayStyle = useAnimatedStyle(() => ({ opacity: overlayOpacity.get() }));
  const overlay = nativeArtworkOverlay(spec);
  // Android's cached native mask can remain stale after a hidden carousel
  // composition is revealed. The derivative already has its own blur ramp.
  // Clip its lower region without a live mask, preserving the sharp upper image.
  const lowerFrame = nativeArtworkLowerFrame(spec, quality, Platform.OS, episodeBlurPlacement);
  const timing = quality === 'episode' ? EPISODE_ARTWORK_REVEAL_TIMING : fadeArrival ? DETAIL_ARRIVAL_TIMING : ARTWORK_REVEAL_TIMING;
  const fail = (reason: string) => {
    if (failed.current || finished.current) return;
    failed.current = true;
    onFailure(reason);
  };
  useEffect(() => {
    if (query.isError) fail(query.error instanceof Error ? query.error.message : 'Native artwork render failed');
  }, [query.isError, query.error]);
  const finish = () => {
    if (finished.current || failed.current || !baseReady.current || !overlayReady.current || !query.data) return;
    finished.current = true;
    if (onReady || benchmark) {
      overlayOpacity.set(showBaseWhileComposing && !benchmark && !query.data.cacheHit
        ? withTiming(1, { ...ARTWORK_REVEAL_TIMING, duration: 180 }) : 1);
      groupOpacity.set(1);
    } else {
      const cached = revealMode === 'new' && skipCachedArtworkReveal(`composite:${key}`, query.data.cacheHit);
      // A retained, already presented derivative can attach immediately if
      // it is ready with the still. A delayed derivative must dissolve even
      // on a disk hit, without fading the sharp image a second time.
      const instantResumeBlur = resumeBlurSeen && Date.now() - baseDisplayedAt.current <= 34;
      if (resumePlane) rememberDisplayedArtwork(resumeBlurKey);
      const instant = resumePlane ? instantResumeBlur
        : standardEpisode ? revealImmediately || (cached && Date.now() - baseDisplayedAt.current <= 34)
          : revealImmediately || (cached && !fadeArrival);
      // Even a cached raster can arrive late. Do not snap it into a visible card.
      const overlayTiming = standardEpisode || fadeArrival ? DETAIL_ARRIVAL_TIMING : ARTWORK_REVEAL_TIMING;
      overlayOpacity.set(instant ? 1 : withTiming(1, { ...overlayTiming, duration: 180 }));
    }
    onNativeMetrics?.(query.data);
    onReady?.();
    onDisplayed?.();
    onCompositeReady?.();
  };
  const frame = spec.episodeTint && episodeImageHeight
    ? { position: 'absolute' as const, top: 0, left: 0, right: 0, height: episodeImageHeight }
    : StyleSheet.absoluteFill;
  const scrim = quality === 'episode'
    ? <LinearGradient style={StyleSheet.absoluteFill} {...(spec.episodeTint ? episodePendingScrim(episodeImageEnd ?? 0.60) : episodeArtworkFade(episodeContentStart, undefined, episodeImageEnd ?? 1, episodeBlurPlacement))} />
    : <ArtworkScrim light={light} prominentLightScrim={prominentLightScrim} />;
  return <View pointerEvents="none" accessible={false} style={[StyleSheet.absoluteFill,
    { backgroundColor: transparentWhileLoading ? 'transparent' : backgroundColor }]}>
    <Animated.View style={[StyleSheet.absoluteFill, groupStyle]} needsOffscreenAlphaCompositing={quality !== 'carousel' && !revealImmediately}>
      <Image source={uri} style={frame} contentFit="cover" contentPosition={contentPosition}
        cachePolicy="memory-disk" transition={revealResumeBase && !reducedMotion ? 180 : 0}
        onLoad={event => {
          baseCacheHit.current = event.cacheType === 'memory' || event.cacheType === 'disk';
          if (baseCacheHit.current) onBaseCacheHit?.();
          if (revealMode === 'new' && baseCacheHit.current && baseReady.current && !onReady && !fadeArrival) groupOpacity.set(1);
        }} onDisplay={() => {
          if (baseReady.current) return;
          baseReady.current = true;
          baseDisplayedAt.current = Date.now();
          if (resumePlane) {
            rememberDisplayedArtwork(resumeBaseKey);
          }
          onBaseDisplayed?.(baseCacheHit.current);
          // A carousel keeps its old fully composed slide visible until ready.
          // Ordinary detail and episode cards need not wait to show the still.
          const cached = revealMode === 'new' && skipCachedArtworkReveal(uri, baseCacheHit.current);
          if (showBaseWhileComposing) groupOpacity.set(1);
          else if (!onReady) groupOpacity.set(revealImmediately || benchmark || (cached && !fadeArrival) ? 1 : withTiming(1, timing));
          finish();
        }} onError={() => { onError?.(); fail('Sharp image failed to display'); }} />
      {spec.episodeTint && scrim}
      {query.data && (lowerFrame
        ? <Animated.View style={[StyleSheet.absoluteFill, { top: `${lowerFrame.top * 100}%`, overflow: 'hidden' }, overlayStyle]}>
          <View style={{ position: 'absolute', left: 0, right: 0, top: `${lowerFrame.imageTop * 100}%`, height: `${lowerFrame.imageHeight * 100}%` }}>
            <Image source={{ uri: query.data.uri }} style={StyleSheet.absoluteFill} contentFit="fill" cachePolicy="memory" transition={0}
              onDisplay={() => { overlayReady.current = true; finish(); }} onError={() => fail('Native artwork bitmap failed to display')} />
          </View>
        </Animated.View> : <Animated.View style={[StyleSheet.absoluteFill, overlayStyle]}><ArtworkMask start={overlay.start} end={overlay.end} soft cropTransparentTop={Platform.OS === 'android' && overlay.start > 0}>
          <Image source={{ uri: query.data.uri }} style={StyleSheet.absoluteFill} contentFit="fill" cachePolicy="memory"
            transition={0} onDisplay={() => { overlayReady.current = true; finish(); }}
            onError={() => fail('Native artwork bitmap failed to display')} />
        </ArtworkMask></Animated.View>)}
      {!spec.episodeTint && scrim}
    </Animated.View>
  </View>;
}

/** A visible surface renders its new size soon after a resize. A hidden
 * carousel slide waits longer, so the visible one renders first. */
const RESIZE_SETTLE_MS = 120;
const HIDDEN_RESIZE_SETTLE_MS = 900;

function NativeArtworkSurface({ props, onFailure }: { props: ProgressiveArtworkProps; onFailure: (reason: string) => void }) {
  const [measuredSize, setSize] = useState<{ width: number; height: number }>();
  const measured = props.renderSize ?? measuredSize;
  // A new size, such as after a rotation, needs a new native composite. It
  // starts transparent. Keep the last ready composite under it until the new
  // one is ready, so the artwork does not disappear while it renders.
  const [ready, setReady] = useState<{ key: string; spec: NativeArtworkSpec }>();
  // During a rotation the native layout resizes the view before the JS
  // layout commits its final size. Render a composite only for a size that
  // has settled, not for each intermediate size.
  const [settled, setSettled] = useState(measured);
  const changed = !!measured && (measured.width !== settled?.width || measured.height !== settled.height);
  const resizing = !!ready && changed;
  const size = ready ? settled ?? measured : measured;
  const delay = props.showBaseWhileComposing === false ? HIDDEN_RESIZE_SETTLE_MS : RESIZE_SETTLE_MS;
  useEffect(() => {
    if (!resizing) return;
    const timer = setTimeout(() => setSettled(measured), delay);
    return () => clearTimeout(timer);
  }, [resizing, measured, delay]);
  // The first composite renders at once.
  if (!ready && changed) setSettled(measured);
  const spec = size && nativeArtworkSpec({ ...size, quality: props.quality ?? 'full', platform: Platform.OS,
    placement: props.episodeBlurPlacement, imageEnd: props.episodeImageEnd, contentPosition: props.contentPosition });
  const key = spec && nativeArtworkCacheKey(props.uri, spec);
  const previous = ready && ready.key !== key ? ready : undefined;
  const onCompositeReady = props.onCompositeReady;
  const retire = useRef<ReturnType<typeof setTimeout>>(undefined);
  useEffect(() => () => clearTimeout(retire.current), []);
  const replacing = !!previous;
  const currentProps = useMemo(() => !spec || !key ? props : {
    ...props,
    // Over the previous composite, stay transparent and show nothing until
    // the new composite is complete. Then replace it in one frame.
    ...replacing && { transparentWhileLoading: true, showBaseWhileComposing: false },
    onCompositeReady: () => {
      // Remove the old composite after the new one has finished its reveal.
      clearTimeout(retire.current);
      retire.current = setTimeout(() => setReady(last => last?.key === key ? last : { key, spec }), EPISODE_ARTWORK_REVEAL_MS);
      onCompositeReady?.();
    },
  }, [props, spec, key, replacing, onCompositeReady]);
  return <View style={StyleSheet.absoluteFill} pointerEvents="none" onLayout={event => {
    const { width, height } = event.nativeEvent.layout;
    if (!props.renderSize && width > 0 && height > 0) setSize(previous => previous?.width === width && previous.height === height ? previous : { width, height });
  }}>
    {/* One keyed list, so the displayed composite keeps its instance when it
        moves under the new one. */}
    {[
      previous && <NativeArtworkComposite key={previous.key} props={props} spec={previous.spec} onFailure={() => setReady(undefined)} />,
      spec && key && <NativeArtworkComposite key={key} props={currentProps} spec={spec} onFailure={onFailure} />,
    ].filter(Boolean)}
  </View>;
}

function ArtworkEngine({ props, focused }: { props: ProgressiveArtworkProps; focused: boolean }) {
  const [failed, setFailed] = useState(false);
  const available = nativeArtworkAvailable();
  const explicitNative = props.renderEngine === 'native';
  const wantsNative = props.renderEngine !== 'current' && (focused || props.quality === 'carousel');
  const useNative = wantsNative && available && !failed;
  useEffect(() => {
    if (explicitNative && !available) props.onCompositeError?.('Native artwork module is unavailable');
  }, [explicitNative, available, props.onCompositeError]);
  if (useNative) return <NativeArtworkSurface props={props} onFailure={reason => {
    if (explicitNative) props.onCompositeError?.(reason);
    else {
      setFailed(true);
      props.onNativeFallback?.();
    }
  }} />;
  if (explicitNative) return <View style={StyleSheet.absoluteFill} />;
  return <ArtworkComposite {...props} focused={focused} />;
}

function renderArtworkEngine(props: ProgressiveArtworkProps, artworkActive: boolean) {
  const blurMounted = artworkActive || props.quality === 'carousel';
  return <ArtworkEngine key={props.uri + ':' + blurMounted + ':' + (props.episodeImageEnd ?? '') + ':' + (props.renderEngine ?? 'auto') + ':glass-v6'} props={props} focused={artworkActive} />;
}

function FocusAwareArtwork(props: ProgressiveArtworkProps) {
  const focused = useIsFocused();
  return renderArtworkEngine(props, focused || !!props.holdOnBlur);
}

export function ProgressiveArtwork(props: ProgressiveArtworkProps) {
  // Carousel and retained Home artwork use the same composition under both
  // focus states. Do not subscribe each of their surfaces to navigation focus.
  if (props.retainOnBlur || props.quality === 'carousel') return renderArtworkEngine(props, true);
  // Ordinary detail artwork preserves its existing offscreen memory policy.
  return <FocusAwareArtwork {...props} />;
}
