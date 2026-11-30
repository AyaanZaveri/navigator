import { artworkBlurLayers, croppedArtworkMask, createArtworkRevealSequence, EPISODE_MATERIAL_WAIT_MS, episodeArtworkDiffusionMask, episodeArtworkFade, episodeBlurMask, lightArtworkFade, reduceEpisodeArtworkMaterial, selectEpisodeArtworkMaterial, type ArtworkQuality, type EpisodeBlurPlacement } from '@/lib/progressive-artwork';
import { EPISODE_ARTWORK_REVEAL_CURVE, EPISODE_ARTWORK_REVEAL_MS } from '@/lib/artwork-reveal';
import MaskedView from '@react-native-masked-view/masked-view';
import { ARTWORK_REVEAL_TIMING } from '@/components/media/revealing-image';
import { Image, type ImageProps } from 'expo-image';
import { LinearGradient } from 'expo-linear-gradient';
import { useEffect, useReducer, useRef, useState, type ReactNode } from 'react';
import { Platform, StyleSheet, View } from 'react-native';
import { useIsFocused } from 'expo-router';
import Animated, { Easing, useAnimatedStyle, useSharedValue, withTiming } from 'react-native-reanimated';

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
  onError?: () => void;
  episodeContentStart?: number;
  episodeBlurPlacement?: EpisodeBlurPlacement;
  episodeImageHeight?: number;
  episodeImageEnd?: number;
  episodeBrightness?: readonly (readonly number[])[] | null;
  episodeDiffusionUri?: string;
  episodeMaterialPending?: boolean;
}

function ArtworkComposite({
  uri, backgroundColor, light = false, prominentLightScrim = false,
  quality = 'full', contentPosition = 'center', onReady, onError, episodeContentStart = 0.48, episodeBlurPlacement = 'standard', episodeImageHeight, episodeImageEnd, episodeBrightness, episodeDiffusionUri, episodeMaterialPending = false, focused,
}: ProgressiveArtworkProps & { focused: boolean }) {
  const layers = focused || quality === 'carousel' ? artworkBlurLayers(quality, Platform.OS, episodeContentStart, episodeImageEnd ?? (episodeBlurPlacement === 'lower' ? 1 : episodeContentStart + 0.18), episodeBlurPlacement) : [];
  // Episode cards keep the uncropped 16:9 still at the top and extend below it
  // with an un-toned edge-clamped blur. Continue Watching uses the full-bleed
  // backdrop directly with no diffusion wash.
  const episodeFrame = quality === 'episode' && episodeImageHeight
    ? { position: 'absolute' as const, top: 0, left: 0, right: 0, height: episodeImageHeight }
    : StyleSheet.absoluteFill;
  const wash = quality === 'episode' && episodeBlurPlacement !== 'lower'
    ? episodeArtworkDiffusionMask(episodeImageEnd ?? episodeContentStart + 0.18, episodeBlurPlacement)
    : null;
  const trackLoad = useRef(createArtworkRevealSequence(layers.length + 1, !!wash));
  const [baseReady, setBaseReady] = useState(false);
  const reveal = useSharedValue(0);
  const opacity = useAnimatedStyle(() => ({ opacity: reveal.get() }));
  const revealComposite = () => {
    // All layers are ready. Only the complete artwork group animates.
    // The parent carousel controls its own slide fade.
    const timing = quality === 'episode' ? EPISODE_ARTWORK_REVEAL_TIMING : ARTWORK_REVEAL_TIMING;
    reveal.set(onReady ? 1 : withTiming(1, timing));
    onReady?.();
  };
  const settle = (part: number) => {
    const ready = trackLoad.current.settle(part);
    if (wash && trackLoad.current.baseReady) setBaseReady(true);
    if (ready) revealComposite();
  };
  return (
    <View pointerEvents="none" accessible={false} style={[StyleSheet.absoluteFill, { backgroundColor }]}>
      <Animated.View needsOffscreenAlphaCompositing={quality !== 'carousel'} style={[StyleSheet.absoluteFill, opacity]}>
        <Image source={uri}
          style={episodeFrame}
          contentFit="cover" contentPosition={contentPosition} cachePolicy="memory-disk"
          transition={0} onDisplay={() => settle(0)} onError={() => { settle(0); onError?.(); }} />
        {layers.map(({ radius, start, end }, index) => (
          <ArtworkMask key={radius} start={start} end={end} soft={quality === 'episode'} cropTransparentTop={quality === 'carousel' && Platform.OS === 'android'}>
            {/* On a failed blur request, the masked theme color remains as a
                safe fallback instead of revealing a sharp image behind it. */}
            <View style={[StyleSheet.absoluteFill, { backgroundColor }]}>
              <Image source={uri} style={episodeFrame} contentFit="cover"
                contentPosition={contentPosition} cachePolicy={quality === 'carousel' && Platform.OS === 'android' ? 'memory-disk' : 'disk'} blurRadius={radius}
                transition={0} onDisplay={() => settle(index + 1)} onError={() => settle(index + 1)} />
            </View>
          </ArtworkMask>
        ))}
        {wash
          ? <EpisodeArtworkMaterial backgroundColor={backgroundColor} wash={wash} contentStart={episodeContentStart}
              imageEnd={episodeImageEnd} placement={episodeBlurPlacement} brightness={episodeBrightness} diffusionUri={episodeDiffusionUri}
              pending={episodeMaterialPending} baseReady={baseReady}
              onSettled={() => { if (trackLoad.current.materialSettled()) revealComposite(); }} />
          : quality === 'episode'
            ? <LinearGradient style={StyleSheet.absoluteFill} {...episodeArtworkFade(episodeContentStart, episodeBrightness, episodeImageEnd ?? 1, episodeBlurPlacement)} />
            : <ArtworkScrim light={light} prominentLightScrim={prominentLightScrim} />}
      </Animated.View>
    </View>
  );
}

function EpisodeArtworkMaterial({ backgroundColor, wash, contentStart, imageEnd, placement, brightness, diffusionUri, pending, baseReady, onSettled }: {
  backgroundColor: string;
  wash: ReturnType<typeof episodeArtworkDiffusionMask>;
  contentStart: number;
  imageEnd?: number;
  placement: EpisodeBlurPlacement;
  brightness?: readonly (readonly number[])[] | null;
  diffusionUri?: string;
  pending: boolean;
  baseReady: boolean;
  onSettled: () => void;
}) {
  const [material, dispatch] = useReducer(reduceEpisodeArtworkMaterial, { pending, uri: diffusionUri, brightness }, selectEpisodeArtworkMaterial);
  const settled = material.status === 'ready' || material.status === 'fallback';
  useEffect(() => {
    dispatch({ type: 'sample', pending, uri: diffusionUri, brightness });
  }, [pending, diffusionUri, brightness]);
  useEffect(() => {
    if (!baseReady || settled) return;
    const timer = setTimeout(() => dispatch({ type: 'unavailable' }), EPISODE_MATERIAL_WAIT_MS);
    return () => clearTimeout(timer);
  }, [baseReady, settled]);
  // Notify after the chosen material and glass veil commit, including the
  // stable fallback on error or timeout. No individual layer animates.
  useEffect(() => { if (settled) onSettled(); }, [settled, onSettled]);
  const selected = material.status === 'loading' || material.status === 'ready' ? material : undefined;
  return <>
    <ArtworkMask start={wash.start} end={wash.end} soft>
      <View style={[StyleSheet.absoluteFill, { backgroundColor }]}>
        {selected && <Image source={{ uri: selected.uri }}
            style={[StyleSheet.absoluteFill, { top: `${wash.start * 100}%` }]} contentFit="fill" cachePolicy="memory" transition={0}
            onDisplay={() => dispatch({ type: 'displayed', uri: selected.uri })}
            onError={() => dispatch({ type: 'unavailable' })} />}
      </View>
    </ArtworkMask>
    <LinearGradient style={StyleSheet.absoluteFill} {...episodeArtworkFade(contentStart, selected?.brightness, imageEnd, placement)} />
  </>;
}

export function ArtworkMask({ start, end, children, soft = false, cropTransparentTop = false }: { start: number; end: number; children: ReactNode; soft?: boolean; cropTransparentTop?: boolean }) {
  if (cropTransparentTop) {
    // Android MaskedView allocates a bitmap at its native view size. Avoid
    // allocating the completely transparent upper portion for every slide.
    // Keep the full image frame inside so the sharp and blurred crops align.
    const frame = croppedArtworkMask(start, end);
    return <MaskedView style={[StyleSheet.absoluteFill, { top: `${frame.top * 100}%`, overflow: 'hidden' }]}
      maskElement={<LinearGradient style={StyleSheet.absoluteFill} colors={['transparent', '#000', '#000']} locations={[0, frame.rampEnd, 1]} />}>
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

export function ProgressiveArtwork(props: ProgressiveArtworkProps) {
  const focused = useIsFocused();
  // Carousel layers are not promoted or rebuilt when a slide becomes active.
  // Detail routes retain the existing offscreen memory optimization.
  const blurMounted = focused || props.quality === 'carousel';
  return <ArtworkComposite key={props.uri + ':' + blurMounted} {...props} focused={focused} />;
}
