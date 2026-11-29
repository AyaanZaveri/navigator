import { GlassSurface, useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { Icon } from '@/components/ui/icon';
import { triggerHaptic } from '@/lib/haptics';
import { THEME } from '@/lib/theme';
import { Check } from 'lucide-react-native';
import { useEffect } from 'react';
import { I18nManager, Pressable, StyleSheet } from 'react-native';
import Animated, { Easing, ReduceMotion, useAnimatedStyle, useReducedMotion, useSharedValue, withTiming } from 'react-native-reanimated';
import { hasStreamFormatLogo, StreamFormatLogo } from './stream-format-logo';

const checkSize = 16;
// Match the web filter's checkSlot and motionTokens.ease.out. The extra six
// points in the slot are the spacing between the checkmark and label.
const checkSlotWidth = 22;
const selectionEase = Easing.bezier(0.23, 1, 0.32, 1);

export function StreamFilterChip({ option, label, selected, dark, glass = false, onToggle }: {
  option: string;
  label: string;
  selected: boolean;
  dark: boolean;
  glass?: boolean;
  onToggle: (option: string) => void;
}) {
  const theme = dark ? THEME.dark : THEME.light;
  const glassAvailable = useLiquidGlassSurfaceAvailable();
  const nativeGlass = glass && glassAvailable;
  const reducedMotion = useReducedMotion();
  const direction = I18nManager.isRTL ? -1 : 1;
  const color = selected ? theme.background : theme.foreground;
  const hasLogo = hasStreamFormatLogo(option);
  const transition = { transitionDuration: reducedMotion ? '0ms' : '200ms', transitionTimingFunction: 'ease-in-out' } as const;
  const slotWidth = useSharedValue(selected ? checkSlotWidth : 0);
  const checkProgress = useSharedValue(selected ? 1 : 0);
  useEffect(() => {
    // A real width transition lets adjacent options reflow just like web.
    // Keep the small selection animation on the UI runtime.
    slotWidth.set(withTiming(selected ? checkSlotWidth : 0, {
      duration: reducedMotion ? 0 : 240, easing: selectionEase, reduceMotion: ReduceMotion.System,
    }));
    checkProgress.set(withTiming(selected ? 1 : 0, {
      duration: reducedMotion ? 0 : 180, easing: selectionEase, reduceMotion: ReduceMotion.System,
    }));
  }, [selected, reducedMotion, slotWidth, checkProgress]);
  const slotStyle = useAnimatedStyle(() => ({ width: slotWidth.get() }));
  const checkStyle = useAnimatedStyle(() => ({
    opacity: checkProgress.get(),
    transform: [{ translateX: reducedMotion ? 0 : -4 * direction * (1 - checkProgress.get()) }],
  }));

  const control = (
    <Pressable testID={`stream-filter-${option}`} accessibilityRole="togglebutton" accessibilityLabel={label}
      accessibilityState={{ checked: selected }} style={styles.target}
      onPress={() => { triggerHaptic('selection'); onToggle(option); }}>
      {({ pressed }) => (
        <Animated.View style={[styles.chip, transition, {
          backgroundColor: nativeGlass ? 'transparent' : selected ? theme.foreground : theme.muted,
          borderColor: glass ? 'transparent' : selected ? theme.foreground : theme.border,
          borderWidth: glass ? 0 : 1,
          transform: nativeGlass ? undefined : [{ scale: pressed && !reducedMotion ? 0.97 : 1 }],
          transitionProperty: nativeGlass ? ['backgroundColor', 'borderColor'] : ['backgroundColor', 'borderColor', 'transform'],
        }]}>
          <Animated.View accessible={false} style={[styles.checkSlot, slotStyle]}>
            <Animated.View style={[styles.checkIcon, checkStyle]}>
              <Icon as={Check} size={checkSize} color={color} strokeWidth={2.5} />
            </Animated.View>
          </Animated.View>
          <Animated.View style={styles.label}>
            {hasLogo ? (
              <StreamFormatLogo format={option} color={color} lightInk={dark !== selected} />
            ) : (
              <Animated.Text numberOfLines={1} style={[styles.text, transition, { color, transitionProperty: 'color' }]}>{label}</Animated.Text>
            )}
          </Animated.View>
        </Animated.View>
      )}
    </Pressable>
  );
  return nativeGlass
    ? <GlassSurface isInteractive style={styles.glass}
        appearance={selected ? (dark ? 'light' : 'dark') : (dark ? 'dark' : 'light')}
        tintColor={selected ? theme.foreground : undefined}
        fallbackStyle={{ backgroundColor: selected ? theme.foreground : theme.muted, borderWidth: 0 }}>{control}</GlassSurface>
    : control;
}

const styles = StyleSheet.create({
  target: { maxWidth: '100%' },
  chip: {
    minHeight: 48, minWidth: 48, borderRadius: 999, flexDirection: 'row', alignItems: 'center', justifyContent: 'center',
    paddingHorizontal: 16, paddingVertical: 8,
  },
  glass: { maxWidth: '100%', padding: 0, borderRadius: 999 },
  checkSlot: { flexShrink: 0, overflow: 'hidden', alignItems: 'flex-start', justifyContent: 'center' },
  checkIcon: { width: checkSize, height: checkSize, flexShrink: 0 },
  label: { flexShrink: 1, minWidth: 0 },
  text: { fontFamily: 'SunghyunSans-SemiBold', fontSize: 14, lineHeight: 20 },
});
