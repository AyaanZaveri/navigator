import MaskedView from '@react-native-masked-view/masked-view';
import { LinearGradient } from 'expo-linear-gradient';
import { Platform, StyleSheet, View } from 'react-native';
import Animated, { useReducedMotion } from 'react-native-reanimated';
import { Text } from './text';

const sweep = {
  '0%': { transform: [{ translateX: '-100%' as const }] },
  '80%': { transform: [{ translateX: '200%' as const }] },
  '100%': { transform: [{ translateX: '200%' as const }] },
};

/** Keep a readable, accessible text layer. A small static glyph mask clips
 * only the moving highlight, so the loop never changes text or layout. */
export function ShimmerText({ children, className, color, highlightColor, active = true }: {
  children: string;
  className?: string;
  color: string;
  highlightColor: string;
  active?: boolean;
}) {
  const reducedMotion = useReducedMotion();
  return <View style={styles.label}>
    <Text className={className} style={{ color }} accessibilityLiveRegion="polite">{children}</Text>
    {active && !reducedMotion && Platform.OS !== 'web' && (
      <MaskedView pointerEvents="none" accessible={false} accessibilityElementsHidden
        importantForAccessibility="no-hide-descendants" androidRenderingMode="hardware"
        style={styles.mask} maskElement={<Text className={className} style={{ color: '#000' }}>{children}</Text>}>
        <Animated.View style={[styles.band, {
          animationName: sweep,
          animationDuration: 1800,
          animationTimingFunction: 'linear',
          animationIterationCount: 'infinite',
        }]}>
          <LinearGradient style={StyleSheet.absoluteFill} colors={[color, highlightColor, color]} start={{ x: 0, y: 0.5 }} end={{ x: 1, y: 0.5 }} />
        </Animated.View>
      </MaskedView>
    )}
  </View>;
}

const styles = StyleSheet.create({
  label: { alignSelf: 'flex-start', flexShrink: 1, maxWidth: '100%' },
  mask: { ...StyleSheet.absoluteFill, overflow: 'hidden' },
  band: { position: 'absolute', top: 0, bottom: 0, width: '50%' },
});
