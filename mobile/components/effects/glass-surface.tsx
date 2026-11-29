import { THEME } from '@/lib/theme';
import { GlassView, isGlassEffectAPIAvailable, isLiquidGlassAvailable } from 'expo-glass-effect';
import { useColorScheme } from 'nativewind';
import { createContext, useContext, useEffect, useState, type ReactNode } from 'react';
import { AccessibilityInfo, Platform, StyleSheet, View, type StyleProp, type ViewProps, type ViewStyle } from 'react-native';

type GlassSurfaceProps = ViewProps & {
  isInteractive?: boolean;
  tintColor?: string;
  appearance?: 'light' | 'dark';
  fallbackStyle?: StyleProp<ViewStyle>;
};

const GlassAvailabilityContext = createContext<boolean | undefined>(undefined);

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
  if (available) {
    return <GlassView {...props} glassEffectStyle="regular" isInteractive={isInteractive} tintColor={tintColor} colorScheme={surfaceAppearance} style={[styles.surface, style, isInteractive && styles.interactive]}>{children}</GlassView>;
  }
  return <View {...props} style={[styles.surface, { backgroundColor: theme.card, borderColor: theme.border, borderWidth: StyleSheet.hairlineWidth }, style, fallbackStyle]}>{children}</View>;
}

const styles = StyleSheet.create({
  surface: { borderRadius: 16, padding: 12 },
  // UIKit enlarges interactive glass beyond its layout bounds during a press.
  interactive: { overflow: 'visible' },
});
