import { fitWordmarkInSlot, wordmarkOutlineOpacity } from '@/lib/detail-presentation';
import { titleLogoBounds, type TitleLogo } from '@/lib/title-cache';
import { RevealingImage, type ArtworkReveal } from '@/components/media/revealing-image';
import { Platform, StyleSheet, View, type ViewStyle } from 'react-native';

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
};

/** Fit the visible mark, not the transparent image canvas. Keep the original pixels. */
export function TitleWordmark({ logo, uri, light, slot, alignment, canvasWidth, accessibilityLabel, reveal = 'new', onDisplayed }: TitleWordmarkProps) {
  const frame = fitWordmarkInSlot(slot.width, slot.height, logo.image.width / logo.image.height, titleLogoBounds(logo), alignment, canvasWidth);
  const opacity = wordmarkOutlineOpacity(logo.thumbhash, light);
  const outline: ViewStyle | undefined = opacity > 0
    ? Platform.OS === 'ios'
      ? { shadowColor: '#171717', shadowOffset: { width: 0, height: 0 }, shadowRadius: 1.4, shadowOpacity: opacity }
      : Platform.OS === 'android' && Platform.Version >= 31
        ? { filter: [{ dropShadow: { offsetX: 0, offsetY: 0, standardDeviation: 1.4, color: `rgba(23, 23, 23, ${opacity})` } }] }
        : undefined
    : undefined;
  const effectFrame = outline ? { left: frame.left - 5, top: frame.top - 5, width: frame.width + 10, height: frame.height + 10 } : frame;

  return (
    <View style={slot}>
      {/* Transparent margins can extend vertically beyond the optical slot.
          Constrain the entire image horizontally to the reserved content area. */}
      <RevealingImage
        key={uri}
        source={Platform.OS === 'ios' ? uri : logo.image}
        cachePolicy="memory-disk"
        reveal={reveal}
        transitionKey={uri}
        cachedAtLoad={logo.cachedAtLoad}
        onDisplayed={onDisplayed}
        accessibilityLabel={accessibilityLabel}
        style={[styles.imageFrame, effectFrame, outline]}
        imageStyle={outline ? styles.insetImage : StyleSheet.absoluteFill}
        contentFit="contain"
        contentPosition="center"
      />
    </View>
  );
}

const styles = StyleSheet.create({
  imageFrame: { position: 'absolute' },
  insetImage: { position: 'absolute', top: 5, bottom: 5, left: 5, right: 5 },
});
