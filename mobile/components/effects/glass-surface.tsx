import { createLiquidGlassPreference } from '@/lib/liquid-glass-preference';
import { THEME } from '@/lib/theme';
import { GlassView, isGlassEffectAPIAvailable, isLiquidGlassAvailable } from 'expo-glass-effect';
import { useColorScheme } from 'nativewind';
import { createContext, useContext, useSyncExternalStore, type ReactNode } from 'react';
import { AccessibilityInfo, Platform, StyleSheet, View, type StyleProp, type ViewProps, type ViewStyle } from 'react-native';

type GlassSurfaceProps = ViewProps & {
  isInteractive?: boolean;
  tintColor?: string;
  appearance?: 'light' | 'dark';
  fallbackStyle?: StyleProp<ViewStyle>;
};

function nativeGlassSupported() {
  try {
    return Platform.OS === 'ios' && isGlassEffectAPIAvailable() && isLiquidGlassAvailable();
  } catch {
    // Older development clients may not contain the native module.
    return false;
  }
}

const glassPreference = createLiquidGlassPreference({
  supported: nativeGlassSupported(),
  read: () => AccessibilityInfo.isReduceTransparencyEnabled(),
  // This subscription lasts for the app runtime, not a navigation screen.
  listen: onChange => { AccessibilityInfo.addEventListener('reduceTransparencyChanged', onChange); },
});
const GlassAvailabilityContext = createContext<boolean | undefined>(undefined);
const noSubscription = () => () => {};

/** Await this before revealing the initial navigation tree. */
export const initializeLiquidGlassPreference = glassPreference.initialize;

/** A shared, resolved system preference, stable across navigation. */
export function useLiquidGlassSurfaceAvailable() {
  const inherited = useContext(GlassAvailabilityContext);
  const available = useSyncExternalStore(
    inherited === undefined ? glassPreference.subscribe : noSubscription,
    glassPreference.getSnapshot,
    glassPreference.getSnapshot,
  );
  return inherited ?? available;
}

/** Group repeated consumer subscriptions without re-reading the preference. */
export function GlassAvailabilityProvider({ children }: { children: ReactNode }) {
  const available = useLiquidGlassSurfaceAvailable();
  return <GlassAvailabilityContext.Provider value={available}>{children}</GlassAvailabilityContext.Provider>;
}

/** Mount a native glass effect immediately on compatible Apple devices.
 * The patched native module handles actual window visibility and recycling.
 * Keep this host stable during page motion; never swap it with a fake material
 * or change its effect to none just because its route is moving.
 */
export function GlassSurface({ children, style, isInteractive, tintColor, appearance, fallbackStyle, ...props }: GlassSurfaceProps) {
  const { colorScheme } = useColorScheme();
  const surfaceAppearance = appearance ?? colorScheme ?? 'light';
  const theme = THEME[surfaceAppearance];
  const available = useLiquidGlassSurfaceAvailable();
  if (available) {
    return <GlassView {...props} isInteractive={isInteractive} tintColor={tintColor}
      colorScheme={surfaceAppearance} style={[styles.surface, style, styles.nativeSurface]}
      glassEffectStyle="regular">{children}</GlassView>;
  }
  return <View {...props} style={[styles.surface, { backgroundColor: theme.card, borderColor: theme.border, borderWidth: StyleSheet.hairlineWidth }, style, fallbackStyle]}>{children}</View>;
}

const styles = StyleSheet.create({
  surface: { borderRadius: 16, padding: 12 },
  // UIKit draws its rim and interactive press bulge outside the layout bounds.
  nativeSurface: { overflow: 'visible' },
});
