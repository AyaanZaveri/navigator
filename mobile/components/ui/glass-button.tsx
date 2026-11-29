import { GlassSurface, useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { Button, type ButtonProps } from '@/components/ui/button';
import { THEME } from '@/lib/theme';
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
  if (props.size === 'compact' || props.size === 'icon-compact') {
    // Keep the 40-point material inside the shared 48-point touch target.
    return <Button {...props} variant="ghost" nativePressFeedback={nativeGlass} className={className}
      style={[{ backgroundColor: 'transparent', borderWidth: 0 }, props.style]}
      surface={<GlassSurface pointerEvents={nativeGlass ? "auto" : "none"} accessible={false} isInteractive={!props.disabled && !props.loading}
        appearance={glassAppearance} tintColor={glassTintColor}
        style={[StyleSheet.absoluteFill, { borderRadius: 999, padding: 0 }, surfaceStyle]}
        fallbackStyle={{ backgroundColor: glassTintColor ?? theme.secondary, borderWidth: 0 }} />} />;
  }
  return <GlassSurface isInteractive={!props.disabled && !props.loading} appearance={glassAppearance} tintColor={glassTintColor} style={[{ borderRadius: 999, padding: 0 }, surfaceStyle]}
    fallbackStyle={{ backgroundColor: theme.secondary, borderWidth: 0 }}>
    <Button {...props} variant="ghost" nativePressFeedback={nativeGlass} className={className} style={[{ backgroundColor: 'transparent', borderWidth: 0 }, props.style]} />
  </GlassSurface>;
}
