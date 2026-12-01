import { glassSurfacePhase } from '@/lib/glass-opacity';
import { THEME } from '@/lib/theme';
import { GlassView, isGlassEffectAPIAvailable, isLiquidGlassAvailable, type GlassViewProps } from 'expo-glass-effect';
import { useColorScheme } from 'nativewind';
import { createContext, useContext, useEffect, useLayoutEffect, useState, type ReactNode } from 'react';
import { AccessibilityInfo, Platform, StyleSheet, View, type StyleProp, type ViewProps, type ViewStyle } from 'react-native';

type GlassSurfaceProps = ViewProps & {
  isInteractive?: boolean;
  tintColor?: string;
  appearance?: 'light' | 'dark';
  fallbackStyle?: StyleProp<ViewStyle>;
};

const GlassAvailabilityContext = createContext<boolean | undefined>(undefined);
const GlassMaterialContext = createContext<boolean | undefined>(undefined);

/** Keep live UIVisualEffectView materials out of animated opacity groups.
 * A nested surface can only activate once all its ancestor transitions settle. */
export function GlassMaterialProvider({ ready, children }: { ready: boolean; children: ReactNode }) {
  const parentReady = useContext(GlassMaterialContext) ?? true;
  return <GlassMaterialContext.Provider value={parentReady && ready}>{children}</GlassMaterialContext.Provider>;
}

function TransitionGlassView({ ready, fallback, style, children, ...props }: GlassViewProps & {
  ready: boolean;
  fallback: StyleProp<ViewStyle>;
}) {
  const [mounted, setMounted] = useState(ready);
  useLayoutEffect(() => {
    if (ready) setMounted(true);
  }, [ready]);
  // Never install an effect into an invisible native view. After it has
  // rendered, explicitly release the material before its ancestor fades.
  // Keep the native host until dismissal so its children can finish the exit.
  const phase = glassSurfacePhase(ready, mounted);
  if (phase === 'fallback') {
    const { isInteractive, tintColor, colorScheme, glassEffectStyle, ...viewProps } = props;
    return <View {...viewProps} style={fallback}>{children}</View>;
  }
  return <GlassView {...props} style={ready ? style : fallback}
    glassEffectStyle={ready ? 'regular' : 'none'}>{children}</GlassView>;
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
  const materialReady = useContext(GlassMaterialContext);
  const fallback = [styles.surface, { backgroundColor: theme.card, borderColor: theme.border, borderWidth: StyleSheet.hairlineWidth }, style, fallbackStyle];
  if (available) {
    const glassProps = { ...props, isInteractive, tintColor, colorScheme: surfaceAppearance, style: [styles.surface, style, styles.nativeSurface] };
    if (materialReady !== undefined) {
      // Approximate the resting material during a page fade. Keep explicit
      // primary/selected button tints solid for contrast. Reduce Transparency
      // still uses the regular (fully solid) fallback outside this branch.
      const transitionFallback = [...fallback, {
        backgroundColor: tintColor ?? (surfaceAppearance === 'dark' ? '#252525cc' : '#ffffffd9'),
      }];
      return <TransitionGlassView {...glassProps} ready={materialReady} fallback={transitionFallback}>{children}</TransitionGlassView>;
    }
    return <GlassView {...glassProps} glassEffectStyle="regular">{children}</GlassView>;
  }
  return <View {...props} style={fallback}>{children}</View>;
}

const styles = StyleSheet.create({
  surface: { borderRadius: 16, padding: 12 },
  // UIKit draws its rim and interactive press bulge outside the layout bounds.
  nativeSurface: { overflow: 'visible' },
});
