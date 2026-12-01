import { fitWordmarkInSlot, wordmarkOutlineOpacity } from '@/lib/detail-presentation';
import { titleLogoBounds, type TitleLogo } from '@/lib/title-cache';
import { ARTWORK_REVEAL_TIMING, RevealingImage, type ArtworkReveal } from '@/components/media/revealing-image';
import Animated, { useAnimatedStyle, useReducedMotion, useSharedValue, withTiming } from 'react-native-reanimated';
import { Platform, StyleSheet, type ViewStyle } from 'react-native';

type TitleWordmarkProps = {
  logo: TitleLogo;
  uri?: string;
  light: boolean;
  slot: { width: number; height: number };
  alignment?: { x: number; y: number };
  canvasWidth?: number;
  accessibilityLabel?: string;
  reveal?: ArtworkReveal;
  onDisplayed?: () => void;
  onError?: () => void;
  /** Add legibility over sharp photographic artwork without tinting the mark. */
  artworkShadow?: boolean;
  /** Fade a logo that arrives after the title slot, even on a disk hit. */
  revealArrival?: boolean;
};

/** Fit the visible mark, not the transparent image canvas. Keep the original pixels. */
export function TitleWordmark({ logo, uri, light, slot, alignment, canvasWidth, accessibilityLabel, reveal = 'new', revealArrival = false, onDisplayed, onError, artworkShadow = false }: TitleWordmarkProps) {
  const reducedMotion = useReducedMotion();
  const fadeArrival = revealArrival && !reducedMotion;
  const arrivalOpacity = useSharedValue(fadeArrival ? 0.001 : 1);
  const arrivalStyle = useAnimatedStyle(() => ({ opacity: arrivalOpacity.get() }));
  const frame = fitWordmarkInSlot(slot.width, slot.height, logo.image.width / logo.image.height, titleLogoBounds(logo), alignment, canvasWidth);
  const opacity = artworkShadow ? 0.65 : wordmarkOutlineOpacity(logo.thumbhash, light);
  const shadowRadius = artworkShadow ? 3 : 1.4;
  const outline: ViewStyle | undefined = opacity > 0
    ? Platform.OS === 'ios'
      ? { shadowColor: '#171717', shadowOffset: { width: 0, height: 0 }, shadowRadius, shadowOpacity: opacity }
      : Platform.OS === 'android' && Platform.Version >= 31
        ? { filter: [{ dropShadow: { offsetX: 0, offsetY: 0, standardDeviation: shadowRadius, color: `rgba(23, 23, 23, ${opacity})` } }] }
        : undefined
    : undefined;
  const effectFrame = outline ? { left: frame.left - 5, top: frame.top - 5, width: frame.width + 10, height: frame.height + 10 } : frame;

  return (
    <Animated.View style={[slot, arrivalStyle]}>
      {/* Transparent margins can extend vertically beyond the optical slot.
          Constrain the entire image horizontally to the reserved content area. */}
      <RevealingImage
        key={uri}
        source={Platform.OS === 'ios' ? uri : logo.image}
        cachePolicy="memory-disk"
        reveal={fadeArrival ? false : reveal}
        transitionKey={uri}
        cachedAtLoad={logo.cachedAtLoad}
        onDisplayed={() => {
          if (fadeArrival) arrivalOpacity.set(withTiming(1, ARTWORK_REVEAL_TIMING));
          onDisplayed?.();
        }}
        onError={onError}
        accessibilityLabel={accessibilityLabel}
        style={[styles.imageFrame, effectFrame, outline]}
        imageStyle={outline ? styles.insetImage : StyleSheet.absoluteFill}
        contentFit="contain"
        contentPosition="center"
      />
    </Animated.View>
  );
}

const styles = StyleSheet.create({
  imageFrame: { position: 'absolute' },
  insetImage: { position: 'absolute', top: 5, bottom: 5, left: 5, right: 5 },
});
