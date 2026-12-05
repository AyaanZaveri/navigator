import { useCardMenuPrepared } from '@/components/media/card-menu';
import { BlurTargetView, BlurView } from 'expo-blur';
import { TabList, TabSlot, TabTrigger, Tabs, type TabTriggerSlotProps } from 'expo-router/ui';
import { House, Search, Settings, type LucideIcon } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { useEffect, useRef, useState, type Ref, type RefObject } from 'react';
import { Keyboard, Platform, Pressable, StyleSheet, Text, View } from 'react-native';
import Animated, { Easing, useAnimatedStyle, useReducedMotion, withTiming } from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { FLOATING_TAB_BAR, floatingTabBarClearance, floatingTabBarOffset } from '@/lib/floating-tab-bar';
import { androidButtonRipple } from '@/lib/interaction-policy';
import { THEME } from '@/lib/theme';

/** Bottom space a tab screen reserves so its last row can scroll clear of the
 * floating Android bar. Other platforms use the native tab bar insets. */
export function useTabBarClearance() {
  const { bottom } = useSafeAreaInsets();
  return Platform.OS === 'android' ? floatingTabBarClearance(bottom) : 0;
}

function useKeyboardVisible() {
  const [visible, setVisible] = useState(false);
  useEffect(() => {
    const show = Keyboard.addListener('keyboardDidShow', () => setVisible(true));
    const hide = Keyboard.addListener('keyboardDidHide', () => setVisible(false));
    return () => { show.remove(); hide.remove(); };
  }, []);
  return visible;
}

/** Android tab navigator with a floating, pill-shaped bar over the content.
 * The Material bottom navigation view cannot float, so the bar is drawn here
 * with Expo Router's headless tabs. The bar frosts the page behind it. Its
 * BlurView must sit outside its own blur target, so the target wraps only the
 * tab screens. */
export function FloatingTabs() {
  const { colorScheme } = useColorScheme();
  const dark = colorScheme === 'dark';
  const theme = THEME[dark ? 'dark' : 'light'];
  const { bottom } = useSafeAreaInsets();
  // The bar would ride up on the keyboard. Search needs that room for results.
  const keyboardVisible = useKeyboardVisible();
  const blurTarget = useRef<View>(null);
  // The blur tint is the only veil, so the page reads through it. Below
  // Android 12 there is no blur, so a near-opaque plate keeps labels legible.
  const canBlur = Number(Platform.Version) >= 31;
  return (
    <Tabs style={{ flex: 1, backgroundColor: theme.background }}>
      <BlurTargetView ref={blurTarget} style={styles.screens}>
        <TabSlot />
      </BlurTargetView>
      <TabList role="tablist" style={[styles.bar, {
        bottom: floatingTabBarOffset(bottom),
        borderColor: dark ? 'rgba(255, 255, 255, 0.12)' : 'rgba(0, 0, 0, 0.08)',
        display: keyboardVisible ? 'none' : 'flex',
      }]}>
        <FloatingTabBlur blurTarget={blurTarget} dark={dark} canBlur={canBlur} />
        {!canBlur && <View pointerEvents="none" style={[StyleSheet.absoluteFill, { backgroundColor: dark ? 'rgba(23, 23, 23, 0.94)' : 'rgba(255, 255, 255, 0.94)' }]} />}
        <TabTrigger name="index" href="/" testID="tab-home" asChild>
          <FloatingTabButton icon={House} label="Home" dark={dark} />
        </TabTrigger>
        <TabTrigger name="search" href="/search" testID="tab-search" asChild>
          <FloatingTabButton icon={Search} label="Search" dark={dark} />
        </TabTrigger>
        <TabTrigger name="settings" href="/settings" testID="tab-settings" asChild>
          <FloatingTabButton icon={Settings} label="Settings" dark={dark} />
        </TabTrigger>
      </TabList>
    </Tabs>
  );
}

/** Subscribe only the blur layer, not the navigator or its screens. */
function FloatingTabBlur({ blurTarget, dark, canBlur }: { blurTarget: RefObject<View | null>; dark: boolean; canBlur: boolean }) {
  const menuPrepared = useCardMenuPrepared();
  // The card menu blurs the entire navigator, including this pill. A nested
  // Dimezis blur makes the outer blur's RenderThread sync miss frame deadlines.
  // Use its tint during preparation and until the outer blur is unmounted.
  const liveBlur = canBlur && !menuPrepared;
  return <BlurView pointerEvents="none" blurTarget={blurTarget} blurMethod={liveBlur ? 'dimezisBlurViewSdk31Plus' : 'none'}
    tint={dark ? 'systemUltraThinMaterialDark' : 'systemChromeMaterial'} intensity={70} style={StyleSheet.absoluteFill} />;
}

type FloatingTabButtonProps = Omit<TabTriggerSlotProps, 'children'> & {
  icon: LucideIcon;
  label: string;
  dark: boolean;
  ref?: Ref<View>;
};

function FloatingTabButton({ icon: Icon, label, dark, isFocused = false, style: _style, href: _href, ...props }: FloatingTabButtonProps) {
  const theme = THEME[dark ? 'dark' : 'light'];
  const reduceMotion = useReducedMotion();
  // Material's active indicator: the pill grows out from the center.
  const indicator = useAnimatedStyle(() => {
    const timing = { duration: reduceMotion ? 0 : 200, easing: Easing.out(Easing.cubic) };
    return {
      opacity: withTiming(isFocused ? 1 : 0, timing),
      transform: [{ scaleX: withTiming(isFocused ? 1 : 0.6, timing) }],
    };
  }, [isFocused, reduceMotion]);
  const color = isFocused ? theme.foreground : theme.mutedForeground;
  return (
    <Pressable {...props} role="tab" aria-selected={isFocused} accessibilityLabel={label}
      android_ripple={androidButtonRipple(Platform.OS, dark)} style={styles.item}>
      <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, styles.indicator, { backgroundColor: dark ? 'rgba(255, 255, 255, 0.14)' : 'rgba(0, 0, 0, 0.07)' }, indicator]} />
      <Icon size={20} color={color} strokeWidth={2} />
      <Text numberOfLines={1} maxFontSizeMultiplier={1.2} style={[styles.label, { color }]}>{label}</Text>
    </Pressable>
  );
}

const itemHeight = FLOATING_TAB_BAR.height - FLOATING_TAB_BAR.padding * 2;

const styles = StyleSheet.create({
  screens: {
    flex: 1,
  },
  bar: {
    position: 'absolute',
    alignSelf: 'center',
    height: FLOATING_TAB_BAR.height,
    padding: FLOATING_TAB_BAR.padding,
    gap: FLOATING_TAB_BAR.gap,
    borderRadius: FLOATING_TAB_BAR.height / 2,
    borderWidth: StyleSheet.hairlineWidth,
    // Clips the blur to the pill. No elevation: its shadow would show
    // through the translucent surface.
    overflow: 'hidden',
    justifyContent: 'center',
  },
  item: {
    width: FLOATING_TAB_BAR.itemWidth,
    height: itemHeight,
    borderRadius: itemHeight / 2,
    overflow: 'hidden',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 3,
  },
  indicator: {
    borderRadius: itemHeight / 2,
  },
  label: {
    fontFamily: 'SunghyunSans-Medium',
    fontSize: 12,
    lineHeight: 16,
  },
});
