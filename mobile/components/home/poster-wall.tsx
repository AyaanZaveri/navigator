import { displayArtworkUrl } from '@/lib/artwork-quality';
import { Image } from 'expo-image';
import { useEffect } from 'react';
import { PixelRatio, StyleSheet, View } from 'react-native';
import Animated, { cancelAnimation, Easing, useAnimatedStyle, useReducedMotion, useSharedValue, withRepeat, withTiming } from 'react-native-reanimated';

const POSTER_WIDTH = 96;
const POSTER_HEIGHT = 144;
const GAP = 10;
const PER_ROW = 8;
// About 12 points a second: slow enough to read as ambient, not as content.
const SECONDS_PER_ROW = (PER_ROW * (POSTER_WIDTH + GAP)) / 12;

function PosterRow({ posters, reverse, moving }: { posters: string[]; reverse: boolean; moving: boolean }) {
  const span = posters.length * (POSTER_WIDTH + GAP);
  const progress = useSharedValue(0);
  useEffect(() => {
    if (!moving) { cancelAnimation(progress); return; }
    // Continue from the current offset, so a pause and resume do not jump.
    const start = progress.get();
    progress.set(withTiming(1, { duration: (1 - start) * SECONDS_PER_ROW * 1000, easing: Easing.linear }, finished => {
      if (!finished) return;
      progress.set(0);
      progress.set(withRepeat(withTiming(1, { duration: SECONDS_PER_ROW * 1000, easing: Easing.linear }), -1, false));
    }));
    return () => cancelAnimation(progress);
  }, [moving, progress]);
  const style = useAnimatedStyle(() => ({
    transform: [{ translateX: reverse ? -span + progress.get() * span : -progress.get() * span }],
  }));
  // Two copies, so the row loops without a seam.
  return <Animated.View style={[styles.row, style]}>
    {[...posters, ...posters].map((uri, index) => <Image key={index} source={uri} recyclingKey={uri} style={styles.poster}
      contentFit="cover" cachePolicy="memory-disk" transition={300} accessible={false} />)}
  </Animated.View>;
}

/** A slow wall of posters behind the first sign-in. Decorative only: hidden
 * from accessibility and touch, still when Reduce Motion is on or Home is
 * not on screen. */
export function PosterWall({ posters, active, height }: { posters: string[]; active: boolean; height: number }) {
  const reducedMotion = useReducedMotion();
  const pixelWidth = Math.round(POSTER_WIDTH * PixelRatio.get());
  const sources = posters.map(uri => displayArtworkUrl(uri, 'poster', pixelWidth)).filter((uri): uri is string => !!uri);
  if (sources.length < 6) return <View style={{ height }} />;
  const rows = [0, 1, 2].map(row => Array.from({ length: PER_ROW }, (_, index) => sources[(row * PER_ROW + index) % sources.length]!));
  return <View pointerEvents="none" accessibilityElementsHidden importantForAccessibility="no-hide-descendants" style={[styles.wall, { height }]}>
    <View style={styles.rows}>
      {rows.map((row, index) => <PosterRow key={index} posters={row} reverse={index % 2 === 1} moving={active && !reducedMotion} />)}
    </View>
  </View>;
}

const styles = StyleSheet.create({
  wall: { overflow: 'hidden', justifyContent: 'flex-end' },
  rows: { gap: GAP, transform: [{ rotate: '-8deg' }, { scale: 1.15 }], marginBottom: -24 },
  row: { flexDirection: 'row', gap: GAP },
  poster: { width: POSTER_WIDTH, height: POSTER_HEIGHT, borderRadius: 12, borderCurve: 'continuous', backgroundColor: 'rgba(128,128,128,0.15)' },
});
