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
 * Wait for the native display event, even for predecoded and cached images. */
export function RevealingImage({ style, imageStyle, reveal = true, source, onDisplayed, ...props }: Props) {
  const opacity = useSharedValue(reveal === false ? 1 : 0);
  const displayed = useRef(false);
  const animatedStyle = useAnimatedStyle(() => ({ opacity: opacity.get() }));

  return <Animated.View collapsable={false} style={[style, animatedStyle]}>
    <Image {...props} source={source} style={imageStyle ?? StyleSheet.absoluteFill} transition={0}
      onDisplay={() => {
        if (displayed.current) return;
        displayed.current = true;
        const unseen = typeof source !== 'string' || rememberDisplayed(source);
        const animate = reveal === true || (reveal === 'new' && unseen);
        opacity.set(animate ? withTiming(1, ARTWORK_REVEAL_TIMING) : 1);
        onDisplayed?.();
      }} />
  </Animated.View>;
}
