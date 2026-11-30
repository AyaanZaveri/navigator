import { ARTWORK_REVEAL_CURVE, ARTWORK_REVEAL_MS, createArtworkRevealHistory } from '@/lib/artwork-reveal';
import { Image, type ImageProps } from 'expo-image';
import { useRef } from 'react';
import { StyleSheet, type StyleProp, type ViewStyle } from 'react-native';
import Animated, { Easing, ReduceMotion, useAnimatedStyle, useSharedValue, withTiming } from 'react-native-reanimated';

export const ARTWORK_REVEAL_TIMING = {
  duration: ARTWORK_REVEAL_MS,
  easing: Easing.bezier(...ARTWORK_REVEAL_CURVE),
  reduceMotion: ReduceMotion.System,
};

const rememberDisplayed = createArtworkRevealHistory();

export type ArtworkReveal = boolean | 'new';
type Props = Omit<ImageProps, 'style' | 'transition' | 'onDisplay'> & {
  style: StyleProp<ViewStyle>;
  imageStyle?: ImageProps['style'];
  reveal?: ArtworkReveal;
  onDisplayed?: () => void;
};

/** Key this component by source so a recycled view cannot expose old pixels.
 * Cold artwork waits for native display. Previously displayed or cached
 * artwork on virtualized lists is never hidden for a redundant reveal. */
export function RevealingImage({ style, imageStyle, reveal = true, source, onDisplayed, onLoad, ...props }: Props) {
  const alreadyDisplayed = typeof source === 'string' && rememberDisplayed.has(source);
  const opacity = useSharedValue(reveal === false || (reveal === 'new' && alreadyDisplayed) ? 1 : 0);
  const cacheHit = useRef(false);
  const displayed = useRef(false);
  const animatedStyle = useAnimatedStyle(() => ({ opacity: opacity.get() }));

  return <Animated.View collapsable={false} style={[style, animatedStyle]}>
    <Image {...props} source={source} style={imageStyle ?? StyleSheet.absoluteFill} transition={0}
      onLoad={event => {
        cacheHit.current = event.cacheType === 'memory' || event.cacheType === 'disk';
        if (reveal === 'new' && cacheHit.current) opacity.set(1);
        onLoad?.(event);
      }}
      onDisplay={() => {
        if (displayed.current) return;
        displayed.current = true;
        const unseen = typeof source !== 'string' || rememberDisplayed(source);
        const animate = reveal === true || (reveal === 'new' && unseen && !cacheHit.current);
        opacity.set(animate ? withTiming(1, ARTWORK_REVEAL_TIMING) : 1);
        onDisplayed?.();
      }} />
  </Animated.View>;
}
