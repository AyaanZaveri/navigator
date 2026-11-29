import { useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { triggerHaptic, type HapticFeedback } from '@/lib/haptics';
import { androidButtonRipple } from '@/lib/interaction-policy';
import { BlurView } from 'expo-blur';
import { GlassContainer, GlassView } from 'expo-glass-effect';
import { useEffect, type ReactNode, type RefObject } from 'react';
import {
  Platform,
  Pressable,
  StyleSheet,
  View,
  type AccessibilityState,
  type GestureResponderEvent,
  type StyleProp,
  type ViewStyle,
} from 'react-native';
import Animated, { Easing, ReduceMotion, useAnimatedStyle, useReducedMotion, useSharedValue, withTiming } from 'react-native-reanimated';

const CHROME_EASE = Easing.bezier(0.23, 1, 0.32, 1);

export function PlayerGlassGroup({ children, spacing = 8, style }: {
  children: ReactNode;
  spacing?: number;
  style?: StyleProp<ViewStyle>;
}) {
  const nativeGlass = useLiquidGlassSurfaceAvailable();
  if (nativeGlass) {
    return (
      <GlassContainer spacing={spacing} style={[styles.group, style]}>
        {children}
      </GlassContainer>
    );
  }
  return <View style={[styles.group, style]}>{children}</View>;
}

export function PlayerChromeButton({
  testID,
  accessibilityLabel,
  accessibilityHint,
  accessibilityState,
  onPress,
  disabled = false,
  visible = true,
  active = false,
  prominent = false,
  bare = false,
  size,
  shape = 'circle',
  haptic = 'selection',
  blurTarget,
  blurActive = false,
  style,
  children,
}: {
  testID?: string;
  accessibilityLabel: string;
  accessibilityHint?: string;
  accessibilityState?: AccessibilityState;
  onPress?: (event: GestureResponderEvent) => void;
  disabled?: boolean;
  visible?: boolean;
  active?: boolean;
  prominent?: boolean;
  bare?: boolean;
  size?: number;
  shape?: 'circle' | 'pill';
  haptic?: HapticFeedback;
  blurTarget?: RefObject<View | null>;
  blurActive?: boolean;
  style?: StyleProp<ViewStyle>;
  children: ReactNode;
}) {
  const nativeGlass = useLiquidGlassSurfaceAvailable();
  const reduceMotion = useReducedMotion();
  const android = Platform.OS === 'android';
  const canAndroidBlur = android && !bare && Number(Platform.Version) >= 31 && !!blurTarget && blurActive;

  const contentOpacity = useSharedValue(visible ? 1 : 0);
  const pressScale = useSharedValue(1);

  useEffect(() => {
    const duration = reduceMotion ? 0 : visible ? 200 : 160;
    contentOpacity.set(withTiming(visible ? 1 : 0, { duration, easing: CHROME_EASE, reduceMotion: ReduceMotion.System }));
  }, [contentOpacity, reduceMotion, visible]);

  const fadeStyle = useAnimatedStyle(() => ({ opacity: contentOpacity.get() }));
  const scaleStyle = useAnimatedStyle(() => ({ transform: [{ scale: pressScale.get() }] }));

  const circleSize = size ?? (prominent ? 44 : 40);
  const targetSize = Math.max(48, circleSize);
  const surfaceRadius = shape === 'circle' ? circleSize / 2 : 999;
  const inert = disabled || !visible;
  const handlePress = (event: GestureResponderEvent) => {
    if (inert || !onPress) return;
    triggerHaptic(haptic);
    onPress(event);
  };

  if (nativeGlass) {
    // iOS 26+: UIKit owns the Liquid Glass transition and interactive press bulge.
    // Never animate opacity on GlassView or any ancestor, and keep overflow visible.
    const glassSizeStyle = shape === 'circle'
      ? { width: circleSize, height: circleSize, borderRadius: surfaceRadius }
      : styles.glassPill;
    const tintColor = active
      ? 'rgba(255, 255, 255, 0.24)'
      : prominent
        ? 'rgba(255, 255, 255, 0.08)'
        : undefined;

    return (
      <View pointerEvents={visible ? 'box-none' : 'none'} style={[styles.target, { minWidth: targetSize, minHeight: targetSize }, style]}>
        <GlassView
          colorScheme="dark"
          isInteractive={!inert}
          tintColor={tintColor}
          glassEffectStyle={{
            style: visible ? 'clear' : 'none',
            animate: !reduceMotion,
            animationDuration: visible ? 0.2 : 0.16,
          }}
          style={[styles.glassSurface, glassSizeStyle]}
        >
          <Pressable
            testID={testID}
            disabled={inert}
            hitSlop={shape === 'circle' ? Math.max(4, Math.ceil((targetSize - circleSize) / 2)) : 4}
            accessibilityRole="button"
            accessibilityLabel={accessibilityLabel}
            accessibilityHint={accessibilityHint}
            accessibilityState={{ ...accessibilityState, disabled: !!disabled }}
            accessibilityElementsHidden={!visible}
            importantForAccessibility={visible ? 'auto' : 'no-hide-descendants'}
            onPress={handlePress}
            style={[styles.glassPressable, shape === 'pill' && styles.pillInner]}
          >
            <Animated.View style={[styles.iconCenter, disabled && styles.disabledContent, fadeStyle]}>
              {children}
            </Animated.View>
          </Pressable>
        </GlassView>
      </View>
    );
  }

  const fallbackFill = bare
    ? 'transparent'
    : canAndroidBlur
      ? 'transparent'
      : android
        ? active
          ? 'rgba(255, 255, 255, 0.24)'
          : 'rgba(28, 28, 32, 0.72)'
        : active
          ? 'rgba(255, 255, 255, 0.24)'
          : 'rgba(26, 26, 30, 0.80)';

  const fallbackSizeStyle = shape === 'circle'
    ? { width: circleSize, height: circleSize, borderRadius: surfaceRadius }
    : styles.fallbackPill;

  return (
    <Animated.View pointerEvents={visible ? 'box-none' : 'none'} style={[styles.target, { minWidth: targetSize, minHeight: targetSize }, fadeStyle, !android && scaleStyle, style]}>
      <Pressable
        testID={testID}
        disabled={inert}
        hitSlop={shape === 'circle' ? Math.max(4, Math.ceil((targetSize - circleSize) / 2)) : 4}
        android_ripple={android ? androidButtonRipple(Platform.OS, true) : undefined}
        accessibilityRole="button"
        accessibilityLabel={accessibilityLabel}
        accessibilityHint={accessibilityHint}
        accessibilityState={{ ...accessibilityState, disabled: !!disabled }}
        accessibilityElementsHidden={!visible}
        importantForAccessibility={visible ? 'auto' : 'no-hide-descendants'}
        onPressIn={() => {
          if (!android && !reduceMotion && !inert) {
            pressScale.set(withTiming(0.94, { duration: 100, easing: CHROME_EASE, reduceMotion: ReduceMotion.System }));
          }
        }}
        onPressOut={() => {
          if (!android && !reduceMotion) {
            pressScale.set(withTiming(1, { duration: 150, easing: CHROME_EASE, reduceMotion: ReduceMotion.System }));
          }
        }}
        onPress={handlePress}
        style={[
          styles.fallbackSurface,
          fallbackSizeStyle,
          { backgroundColor: fallbackFill },
          disabled && styles.disabledContent,
        ]}
      >
        {canAndroidBlur && (
          <View pointerEvents="none" style={[StyleSheet.absoluteFill, styles.androidBlurSurface, { borderRadius: surfaceRadius }]}>
            <BlurView
              blurTarget={blurTarget}
              blurMethod="dimezisBlurViewSdk31Plus"
              tint="dark"
              intensity={65}
              style={StyleSheet.absoluteFill}
            />
            <View
              style={[
                StyleSheet.absoluteFill,
                { backgroundColor: active ? 'rgba(255, 255, 255, 0.22)' : 'rgba(28, 28, 32, 0.42)' },
              ]}
            />
          </View>
        )}
        {children}
      </Pressable>
    </Animated.View>
  );
}

export function PlayerStatusPill({ visible = true, blurTarget, blurActive = false, children, style }: {
  visible?: boolean;
  blurTarget?: RefObject<View | null>;
  blurActive?: boolean;
  children: ReactNode;
  style?: StyleProp<ViewStyle>;
}) {
  const nativeGlass = useLiquidGlassSurfaceAvailable();
  const reduceMotion = useReducedMotion();
  const android = Platform.OS === 'android';
  const canAndroidBlur = android && Number(Platform.Version) >= 31 && !!blurTarget && blurActive;
  const opacity = useSharedValue(visible ? 1 : 0);

  useEffect(() => {
    const duration = reduceMotion ? 0 : visible ? 140 : 120;
    opacity.set(withTiming(visible ? 1 : 0, { duration, easing: CHROME_EASE, reduceMotion: ReduceMotion.System }));
  }, [opacity, reduceMotion, visible]);

  const fadeStyle = useAnimatedStyle(() => ({ opacity: opacity.get() }));

  if (nativeGlass) {
    return (
      <GlassView
        pointerEvents="none"
        colorScheme="dark"
        glassEffectStyle={{
          style: visible ? 'clear' : 'none',
          animate: !reduceMotion,
          animationDuration: visible ? 0.14 : 0.12,
        }}
        style={[styles.statusPill, style]}
      >
        <Animated.View style={[styles.statusInner, fadeStyle]}>{children}</Animated.View>
      </GlassView>
    );
  }

  return (
    <Animated.View
      pointerEvents="none"
      style={[styles.statusPill, !canAndroidBlur && styles.statusFallback, canAndroidBlur && styles.statusBlurClip, fadeStyle, style]}
    >
      {canAndroidBlur && (
        <View pointerEvents="none" style={[StyleSheet.absoluteFill, styles.androidBlurSurface, { borderRadius: 999 }]}>
          <BlurView blurTarget={blurTarget} blurMethod="dimezisBlurViewSdk31Plus" tint="dark" intensity={60} style={StyleSheet.absoluteFill} />
          <View style={[StyleSheet.absoluteFill, { backgroundColor: 'rgba(20, 20, 24, 0.48)' }]} />
        </View>
      )}
      <View style={styles.statusInner}>{children}</View>
    </Animated.View>
  );
}

const styles = StyleSheet.create({
  group: { flexDirection: 'row', alignItems: 'center', gap: 2, overflow: 'visible' },
  target: { minWidth: 48, minHeight: 48, alignItems: 'center', justifyContent: 'center', overflow: 'visible' },
  glassSurface: { alignItems: 'center', justifyContent: 'center', overflow: 'visible' },
  glassPill: { minHeight: 40, borderRadius: 999 },
  glassPressable: { flex: 1, width: '100%', alignItems: 'center', justifyContent: 'center' },
  pillInner: { flexDirection: 'row', alignItems: 'center', gap: 6, paddingHorizontal: 14 },
  iconCenter: { flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 6 },
  disabledContent: { opacity: 0.45 },
  fallbackSurface: { alignItems: 'center', justifyContent: 'center', overflow: 'hidden', borderWidth: 0 },
  fallbackPill: { minHeight: 40, borderRadius: 999, paddingHorizontal: 14, flexDirection: 'row', gap: 6 },
  androidBlurSurface: { overflow: 'hidden' },
  statusPill: { borderRadius: 999, paddingHorizontal: 12, paddingVertical: 6, overflow: 'visible' },
  statusBlurClip: { overflow: 'hidden' },
  statusFallback: { backgroundColor: 'rgba(18, 18, 22, 0.84)' },
  statusInner: { flexDirection: 'row', alignItems: 'center', gap: 6 },
});
