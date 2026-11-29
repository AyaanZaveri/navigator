import { Button } from '@/components/ui/button';
import { GlassButton } from '@/components/ui/glass-button';
import { Icon } from '@/components/ui/icon';
import { androidButtonRipple } from '@/lib/interaction-policy';
import { THEME } from '@/lib/theme';
import type { useCollapsibleHeader } from '@/lib/use-collapsible-header';
import { BlurView } from 'expo-blur';
import { ChevronLeft } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import type { RefObject } from 'react';
import { Platform, StyleSheet, View } from 'react-native';
import Animated from 'react-native-reanimated';
import { AndroidBackOutline } from './android-back-outline';

/** Shared Back control for artwork-led navigation headers. */
export function BackControl({ testID, accessibilityLabel = 'Go back', onBack, blurTarget, collapsed = false, collapsedSurfaceStyle }: {
  testID: string;
  accessibilityLabel?: string;
  onBack: () => void;
  blurTarget: RefObject<View | null>;
  collapsed?: boolean;
  collapsedSurfaceStyle?: ReturnType<typeof useCollapsibleHeader>['surfaceStyle'];
}) {
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  if (Platform.OS === 'ios') return <GlassButton testID={testID} size="icon-compact" androidVariant="ghost" accessibilityLabel={accessibilityLabel} className="rounded-full" haptic="selection" onPress={onBack}>
    <Icon as={ChevronLeft} size={21} color={theme.foreground} />
  </GlassButton>;
  const collapsedFill = colorScheme === 'dark' ? '#303030' : theme.muted;
  return <Button testID={testID} size="icon-compact" variant="ghost" accessibilityLabel={accessibilityLabel} className="rounded-full" style={{ borderWidth: 0 }}
    android_ripple={androidButtonRipple(Platform.OS, !collapsed || colorScheme === 'dark')} haptic="selection" onPress={onBack}
    surface={<View pointerEvents="none" style={[StyleSheet.absoluteFill, styles.androidBackSurface]}>
      {(!collapsed || collapsedSurfaceStyle) && <>
        <BlurView blurTarget={blurTarget} blurMethod="dimezisBlurViewSdk31Plus" tint="dark" intensity={65} style={StyleSheet.absoluteFill} />
        <View style={[StyleSheet.absoluteFill, { backgroundColor: '#28282855' }]} />
      </>}
      {(collapsed || collapsedSurfaceStyle) && <Animated.View style={[StyleSheet.absoluteFill, { backgroundColor: collapsedFill }, collapsedSurfaceStyle]} />}
      <AndroidBackOutline lightSurface={collapsed && colorScheme !== 'dark'} />
    </View>}>
    <Icon as={ChevronLeft} size={21} color={!collapsed ? '#fff' : theme.foreground} />
  </Button>;
}

const styles = StyleSheet.create({
  androidBackSurface: { borderRadius: 20, overflow: 'hidden', backgroundColor: '#28282844' },
});
