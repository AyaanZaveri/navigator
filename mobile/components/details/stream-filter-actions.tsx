import { GlassButton } from '@/components/ui/glass-button';
import { useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { Text } from '@/components/ui/text';
import { streamFilterActionLayout } from '@/lib/stream-screen';
import { THEME } from '@/lib/theme';
import { useColorScheme } from 'nativewind';
import { useLayoutEffect, useState } from 'react';
import { StyleSheet, View } from 'react-native';
import Animated, { cancelAnimation, Easing, ReduceMotion, useAnimatedStyle, useSharedValue, withTiming } from 'react-native-reanimated';

const ease = Easing.bezier(0.23, 1, 0.32, 1);
const gap = 8;

export function StreamFilterActions({ count, active, contentWidth, fontScale, onApply, onClear }: {
  count: number;
  active: boolean;
  contentWidth: number;
  fontScale: number;
  onApply: () => void;
  onClear: () => void;
}) {
  const { colorScheme } = useColorScheme();
  const dark = colorScheme === 'dark';
  const theme = THEME[dark ? 'dark' : 'light'];
  const nativeGlass = useLiquidGlassSurfaceAvailable();
  const { inline, clearWidth } = streamFilterActionLayout(contentWidth, fontScale);
  const [clearHeight, setClearHeight] = useState(48);
  // Keep the secondary action mounted. Like a filter chip's check slot, its
  // real layout width (or height when stacked) grows on every animation frame.
  const extent = useSharedValue(active ? 1 : 0);
  const visibility = useSharedValue(active ? 1 : 0);
  useLayoutEffect(() => {
    extent.set(withTiming(active ? 1 : 0, { duration: 240, easing: ease, reduceMotion: ReduceMotion.System }));
    if (!nativeGlass) {
      visibility.set(withTiming(active ? 1 : 0, { duration: active ? 180 : 120, easing: ease, reduceMotion: ReduceMotion.System }));
    } else {
      visibility.set(active ? 1 : 0);
    }
    return () => { cancelAnimation(extent); cancelAnimation(visibility); };
  }, [active, extent, nativeGlass, visibility]);
  const slotStyle = useAnimatedStyle(() => ({
    width: inline ? (clearWidth + gap) * extent.get() : undefined,
    height: inline ? clearHeight : (clearHeight + gap) * extent.get(),
    // Clip the reveal, not the native press effect after the reveal completes.
    overflow: nativeGlass && extent.get() >= 1 ? 'visible' : 'hidden',
  }));
  // Clip/reflow the native glass at full opacity; only solid surfaces fade.
  const appearance = useAnimatedStyle(() => ({ opacity: nativeGlass ? 1 : visibility.get() }));
  return <View style={[styles.actions, inline && styles.inline]}>
    <View style={inline ? styles.primary : undefined}>
      <GlassButton testID="stream-show-results" className="rounded-full min-h-12" androidVariant="default"
        glassAppearance={dark ? 'light' : 'dark'} glassTintColor={dark ? '#ffffff' : '#0a0a0a'} haptic="selection" onPress={onApply}>
        <Text className="shrink text-[17px] font-nav-semibold text-center" style={{ color: theme.background }}>Show {count} stream{count === 1 ? '' : 's'}</Text>
      </GlassButton>
    </View>
    <Animated.View style={[styles.slot, inline ? styles.inlineSlot : styles.stackedSlot, slotStyle]}
      pointerEvents={active ? 'auto' : 'none'} accessibilityElementsHidden={!active}
      importantForAccessibility={active ? 'auto' : 'no-hide-descendants'}>
      <Animated.View style={[styles.clear, inline ? { width: clearWidth, end: 0, top: 0 } : { start: 0, end: 0, top: gap }, appearance]}
        onLayout={event => setClearHeight(Math.max(48, event.nativeEvent.layout.height))}>
        <GlassButton testID="stream-clear-filters" accessibilityLabel="Clear filters" androidVariant="secondary" className="rounded-full" haptic="selection" onPress={onClear}>
          <Text className="shrink text-[15px] font-nav-semibold text-center" style={{ color: theme.foreground }}>Clear</Text>
        </GlassButton>
      </Animated.View>
    </Animated.View>
  </View>;
}

const styles = StyleSheet.create({
  actions: { marginTop: 'auto', paddingTop: 4 },
  inline: { flexDirection: 'row', alignItems: 'center' },
  primary: { flex: 1, minWidth: 0 },
  slot: { flexShrink: 0 },
  inlineSlot: { width: 0 },
  stackedSlot: { alignSelf: 'stretch', height: 0 },
  clear: { position: 'absolute' },
});
