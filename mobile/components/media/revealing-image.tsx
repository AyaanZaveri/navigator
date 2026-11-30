import { ARTWORK_REVEAL_CURVE, ARTWORK_REVEAL_MS, rememberDisplayedArtwork } from '@/lib/artwork-reveal';
import { Image, type ImageProps } from 'expo-image';
import { useEffect, useRef, useState } from 'react';
import { StyleSheet, View, type StyleProp, type ViewStyle } from 'react-native';
import { Easing, ReduceMotion, useReducedMotion } from 'react-native-reanimated';

export const ARTWORK_REVEAL_TIMING = {
  duration: ARTWORK_REVEAL_MS,
  easing: Easing.bezier(...ARTWORK_REVEAL_CURVE),
  reduceMotion: ReduceMotion.System,
};

export type ArtworkReveal = boolean | 'new';
type Props = Omit<ImageProps, 'style' | 'transition' | 'onDisplay'> & {
  style: StyleProp<ViewStyle>;
  imageStyle?: ImageProps['style'];
  reveal?: ArtworkReveal;
  /** Native SharedRefs do not expose the source URI. Preserve that identity
   * and whether the underlying image was cached when it was decoded. */
  transitionKey?: string;
  cachedAtLoad?: boolean;
  onDisplayed?: () => void;
};

const coldTransition = { duration: ARTWORK_REVEAL_MS, effect: 'cross-dissolve', timing: 'ease-out' } as const;
const pendingProbes = new Map<string, Promise<boolean>>();
function probeCache(key: string) {
  let probe = pendingProbes.get(key);
  if (!probe) {
    probe = Image.getCachePathAsync(key).then(path => !!path, () => false);
    pendingProbes.set(key, probe);
    void probe.finally(() => { pendingProbes.delete(key); });
  }
  return probe;
}

/** Keep the native image exposed while loading. The native transition starts
 * after pixels arrive, rather than waiting for display events from a hidden
 * animated parent (which can stall on clipped Android list cells). A cache
 * probe does not block the mount; only confirmed cold images animate. */
export function RevealingImage({ style, imageStyle, reveal = 'new', source, transitionKey, cachedAtLoad, onDisplayed, onLoad, ...props }: Props) {
  const key = transitionKey ?? (typeof source === 'string' ? source : undefined);
  const reduceMotion = useReducedMotion();
  const displayed = useRef(false);
  const [probe, setProbe] = useState<{ key: string; cached: boolean }>();
  const seen = !!key && rememberDisplayedArtwork.has(key);
  const cached = cachedAtLoad ?? (probe?.key === key ? probe?.cached : undefined);
  const shouldFade = reveal !== false && !reduceMotion && !seen && cached === false;

  useEffect(() => {
    if (reveal === false || reduceMotion || !key || seen || cachedAtLoad !== undefined) return;
    let active = true;
    void probeCache(key).then(hit => {
      if (active && !displayed.current) setProbe({ key, cached: hit });
    });
    return () => { active = false; };
  }, [key, reveal, reduceMotion, seen, cachedAtLoad]);

  return <View collapsable={false} style={style}>
    <Image {...props} source={source} style={imageStyle ?? StyleSheet.absoluteFill} transition={shouldFade ? coldTransition : 0}
      onLoad={event => {
        if (event.cacheType === 'memory' || event.cacheType === 'disk') {
          if (key && !displayed.current) setProbe({ key, cached: true });
        }
        onLoad?.(event);
      }}
      onDisplay={() => {
        if (displayed.current) return;
        displayed.current = true;
        if (key) rememberDisplayedArtwork(key);
        onDisplayed?.();
      }} />
  </View>;
}
