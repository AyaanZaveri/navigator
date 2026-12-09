import { GlassSurface, useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { Button, type ButtonProps } from '@/components/ui/button';
import { THEME } from '@/lib/theme';
import { cn } from '@/lib/utils';
import { useColorScheme } from 'nativewind';
import { Platform, StyleSheet, type StyleProp, type ViewStyle } from 'react-native';

/** Reuse the same native iOS glass material for locally owned action buttons. */
export function GlassButton({ surfaceStyle, glassAppearance, glassTintColor, androidVariant = 'secondary', className, ...props }: ButtonProps & {
  surfaceStyle?: StyleProp<ViewStyle>;
  glassAppearance?: 'light' | 'dark';
  glassTintColor?: string;
  androidVariant?: ButtonProps['variant'];
}) {
  const { colorScheme } = useColorScheme();
  const nativeGlass = useLiquidGlassSurfaceAvailable();
  const theme = THEME[glassAppearance ?? colorScheme ?? 'light'];
  if (Platform.OS !== 'ios') return <Button {...props} variant={androidVariant} className={className} />;
  // Native glass owns the pressed state. A caller's solid active tint or
  // opacity would cover the effect (or fade its ancestor in compact buttons).
  const materialClassName = nativeGlass ? className?.split(/\s+/).filter(token => !token.includes('active:')).join(' ') : className;
  if (props.size === 'compact' || props.size === 'icon-compact') {
    // Keep the 40-point material inside the shared 48-point touch target.
    // The icon and label must be children of the native effect view so UIKit
    // enlarges them with the glass, rather than leaving stationary siblings.
    // Remove the Button variant's px/py utilities rather than overriding
    // padding shorthand: NativeWind can emit individual edge properties.
    return <Button {...props} variant="ghost" nativePressFeedback={nativeGlass} className={cn(materialClassName, 'p-0')}
      style={[{ backgroundColor: 'transparent', borderWidth: 0 }, props.style]}
      wrapContent={content => <GlassSurface pointerEvents={nativeGlass ? "auto" : "none"} accessible={false} isInteractive={!props.disabled && !props.loading}
        appearance={glassAppearance} tintColor={glassTintColor}
        style={[styles.compactSurface, props.size === 'icon-compact' ? styles.compactIcon : styles.compactPill, surfaceStyle]}
        fallbackStyle={{ backgroundColor: glassTintColor ?? theme.secondary, borderWidth: 0 }}>{content}</GlassSurface>} />;
  }
  // Button skips its disabled opacity under native glass. Here the label is a
  // child of the glass, so fade only the label, as Android fades the button.
  const inert = props.disabled || props.loading;
  return <GlassSurface isInteractive={!inert} appearance={glassAppearance} tintColor={glassTintColor} style={[{ borderRadius: 999, padding: 0 }, surfaceStyle]}
    fallbackStyle={{ backgroundColor: glassTintColor ?? theme.secondary, borderWidth: 0 }}>
    <Button {...props} variant="ghost" nativePressFeedback={nativeGlass} className={cn(materialClassName, nativeGlass && inert && 'opacity-50')} style={[{ backgroundColor: 'transparent', borderWidth: 0 }, props.style]} />
  </GlassSurface>;
}

const styles = StyleSheet.create({
  compactSurface: { minHeight: 40, flexGrow: 1, alignSelf: 'stretch', flexDirection: 'row', alignItems: 'center', justifyContent: 'center', borderRadius: 999, padding: 0 },
  compactIcon: { width: 40, height: 40 },
  compactPill: { paddingHorizontal: 12, paddingVertical: 8, gap: 6 },
});
