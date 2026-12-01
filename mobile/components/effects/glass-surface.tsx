import { glassStyleForOpacity } from '@/lib/glass-opacity';
import { THEME } from '@/lib/theme';
import { GlassView, isGlassEffectAPIAvailable, isLiquidGlassAvailable, type GlassViewProps } from 'expo-glass-effect';
import { useColorScheme } from 'nativewind';
import { createContext, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { AccessibilityInfo, Platform, StyleSheet, View, type StyleProp, type ViewProps, type ViewStyle } from 'react-native';
import Animated, { useAnimatedProps, useDerivedValue, type SharedValue } from 'react-native-reanimated';

type GlassSurfaceProps = ViewProps & {
  isInteractive?: boolean;
  tintColor?: string;
  appearance?: 'light' | 'dark';
  fallbackStyle?: StyleProp<ViewStyle>;
};

const GlassAvailabilityContext = createContext<boolean | undefined>(undefined);
const GlassOpacityContext = createContext<{
  opacity: SharedValue<number>;
  style: SharedValue<ReturnType<typeof glassStyleForOpacity>>;
} | undefined>(undefined);
const AnimatedGlassView = Animated.createAnimatedComponent(GlassView);

/** Expo's opacity workaround: detach the material when its ancestor is
 * transparent, and reattach it as the same surface becomes visible. */
export function GlassOpacityProvider({ opacity, children }: { opacity: SharedValue<number>; children: ReactNode }) {
  const parentOpacity = useContext(GlassOpacityContext)?.opacity;
  const effectiveOpacity = useDerivedValue(() => (parentOpacity?.get() ?? 1) * opacity.get());
  // One shared style threshold per fading region. Native props change only
  // when crossing the threshold, not on each frame for every stream card.
  const style = useDerivedValue(() => glassStyleForOpacity(effectiveOpacity.get()));
  const value = useMemo(() => ({ opacity: effectiveOpacity, style }), [effectiveOpacity, style]);
  return <GlassOpacityContext.Provider value={value}>{children}</GlassOpacityContext.Provider>;
}

function FadingGlassView({ material, ...props }: GlassViewProps & { material: SharedValue<ReturnType<typeof glassStyleForOpacity>> }) {
  const animatedProps = useAnimatedProps<GlassViewProps>(() => ({
    glassEffectStyle: material.get(),
  }));
  return <AnimatedGlassView {...props} animatedProps={animatedProps} />;
}

/** Resolve the transparency preference before presenting transient glass surfaces. */
export function useLiquidGlassSurfaceAvailable() {
  const inherited = useContext(GlassAvailabilityContext);
  const [reduceTransparency, setReduceTransparency] = useState(true);
  useEffect(() => {
    if (Platform.OS !== 'ios' || inherited !== undefined) return;
    let active = true;
    let updated = false;
    const sub = AccessibilityInfo.addEventListener('reduceTransparencyChanged', (value) => {
      updated = true;
      setReduceTransparency(value);
    });
    void AccessibilityInfo.isReduceTransparencyEnabled().then((value) => {
      if (active && !updated) setReduceTransparency(value);
    }).catch(() => {});
    return () => { active = false; sub.remove(); };
  }, [inherited]);
  return inherited ?? (Platform.OS === 'ios' && !reduceTransparency && isGlassEffectAPIAvailable() && isLiquidGlassAvailable());
}

/** Share one transparency preference subscription across a screen of glass surfaces. */
export function GlassAvailabilityProvider({ children }: { children: ReactNode }) {
  const available = useLiquidGlassSurfaceAvailable();
  return <GlassAvailabilityContext.Provider value={available}>{children}</GlassAvailabilityContext.Provider>;
}

/** Native glass for controls, with a legible solid surface on other devices. */
export function GlassSurface({ children, style, isInteractive, tintColor, appearance, fallbackStyle, ...props }: GlassSurfaceProps) {
  const { colorScheme } = useColorScheme();
  const surfaceAppearance = appearance ?? colorScheme ?? 'light';
  const theme = THEME[surfaceAppearance];
  const available = useLiquidGlassSurfaceAvailable();
  const transitionMaterial = useContext(GlassOpacityContext)?.style;
  if (available) {
    const glassProps = { ...props, isInteractive, tintColor, colorScheme: surfaceAppearance, style: [styles.surface, style, styles.nativeSurface] };
    if (transitionMaterial) return <FadingGlassView {...glassProps} material={transitionMaterial}>{children}</FadingGlassView>;
    return <GlassView {...glassProps} glassEffectStyle="regular">{children}</GlassView>;
  }
  return <View {...props} style={[styles.surface, { backgroundColor: theme.card, borderColor: theme.border, borderWidth: StyleSheet.hairlineWidth }, style, fallbackStyle]}>{children}</View>;
}

const styles = StyleSheet.create({
  surface: { borderRadius: 16, padding: 12 },
  // UIKit draws its rim and interactive press bulge outside the layout bounds.
  nativeSurface: { overflow: 'visible' },
});
