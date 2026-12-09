import { useCardMenuPrepared } from '@/components/media/card-menu';
import { TabScreensBlurTarget } from '@/components/effects/android-blur-material';
import { BlurTargetView, BlurView } from 'expo-blur';
import { TabList, TabSlot, TabTrigger, Tabs, type TabTriggerSlotProps } from 'expo-router/ui';
import { House, Search, Settings, type LucideIcon } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { useEffect, useRef, useState, type Ref, type RefObject } from 'react';
import { I18nManager, Keyboard, Platform, Pressable, StyleSheet, Text, View } from 'react-native';
import Animated, { ReduceMotion, useAnimatedStyle, useSharedValue, withSpring, type SharedValue } from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { FLOATING_TAB_BAR, floatingTabBarClearance, floatingTabBarOffset } from '@/lib/floating-tab-bar';
import { triggerHaptic } from '@/lib/haptics';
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
  // One indicator glides between tabs, like the Search type filter.
  // -1 hides it until the focused tab places it without animation.
  const position = useSharedValue(-1);
  // The tab the indicator is gliding to, or null before it is placed.
  const target = useRef<number | null>(null);
  const tab = { position, target, dark };
  return (
    <Tabs style={{ flex: 1, backgroundColor: theme.background }}>
      {/* Drawers opened from a tab blur the same screens as the bar. */}
      <TabScreensBlurTarget.Provider value={blurTarget}>
        <BlurTargetView ref={blurTarget} style={styles.screens}>
          <TabSlot />
        </BlurTargetView>
      </TabScreensBlurTarget.Provider>
      <TabList role="tablist" style={[styles.bar, {
        bottom: floatingTabBarOffset(bottom),
        borderColor: dark ? 'rgba(255, 255, 255, 0.12)' : 'rgba(0, 0, 0, 0.08)',
        display: keyboardVisible ? 'none' : 'flex',
      }]}>
        <FloatingTabBlur blurTarget={blurTarget} dark={dark} canBlur={canBlur} />
        {!canBlur && <View pointerEvents="none" style={[StyleSheet.absoluteFill, { backgroundColor: dark ? 'rgba(23, 23, 23, 0.94)' : 'rgba(255, 255, 255, 0.94)' }]} />}
        <FloatingTabIndicator position={position} dark={dark} />
        <TabTrigger name="index" href="/" testID="tab-home" asChild>
          <FloatingTabButton icon={House} label="Home" index={0} {...tab} />
        </TabTrigger>
        <TabTrigger name="search" href="/search" testID="tab-search" asChild>
          <FloatingTabButton icon={Search} label="Search" index={1} {...tab} />
        </TabTrigger>
        <TabTrigger name="settings" href="/settings" testID="tab-settings" asChild>
          <FloatingTabButton icon={Settings} label="Settings" index={2} {...tab} />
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

/** The Search type filter's spring, so both selection controls move alike. */
const GLIDE = { duration: 240, dampingRatio: 1, reduceMotion: ReduceMotion.System } as const;
const STEP = FLOATING_TAB_BAR.itemWidth + FLOATING_TAB_BAR.gap;

/** Separate from the buttons, so rapid taps retarget the spring without layout changes. */
function FloatingTabIndicator({ position, dark }: { position: SharedValue<number>; dark: boolean }) {
  const direction = I18nManager.isRTL ? -1 : 1;
  const style = useAnimatedStyle(() => {
    const index = position.get();
    return { opacity: index < 0 ? 0 : 1, transform: [{ translateX: Math.max(0, index) * STEP * direction }] };
  });
  return <Animated.View pointerEvents="none" style={[styles.indicator, { backgroundColor: dark ? 'rgba(255, 255, 255, 0.14)' : 'rgba(0, 0, 0, 0.07)' }, style]} />;
}

type FloatingTabButtonProps = Omit<TabTriggerSlotProps, 'children'> & {
  icon: LucideIcon;
  label: string;
  index: number;
  position: SharedValue<number>;
  target: RefObject<number | null>;
  dark: boolean;
  ref?: Ref<View>;
};

function FloatingTabButton({ icon: Icon, label, index, position, target, dark, isFocused = false, style: _style, href: _href, onPress, onLongPress, ...props }: FloatingTabButtonProps) {
  const theme = THEME[dark ? 'dark' : 'light'];
  const [pressed, setPressed] = useState(false);
  const glide = () => {
    if (target.current === index) return;
    if (target.current === null) position.set(index);
    else position.set(withSpring(index, GLIDE));
    target.current = index;
  };
  // Start the glide and haptic on the press, before the tab switch. Mounting
  // a heavy tab costs frames, and a spring started after that commit skips
  // its first half.
  const select = () => {
    if (isFocused) return;
    triggerHaptic('selection');
    glide();
  };
  // Also follow focus changes that do not come from the bar, such as Browse
  // titles in Search, and place the indicator on first render.
  useEffect(() => { if (isFocused) glide(); });
  const color = isFocused ? theme.foreground : theme.mutedForeground;
  return (
    // No ripple: it filled the item like a second indicator. The glide is the
    // selection feedback, with the Search filter's pressed opacity.
    <Pressable {...props} role="tab" aria-selected={isFocused} accessibilityLabel={label}
      onPress={event => { select(); onPress?.(event); }}
      onLongPress={event => { select(); onLongPress?.(event); }}
      // NativeWind's Pressable drops function styles, so track the press here.
      onPressIn={() => setPressed(true)} onPressOut={() => setPressed(false)}
      style={[styles.item, pressed && !isFocused && styles.pressed]}>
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
  pressed: {
    opacity: 0.7,
  },
  indicator: {
    position: 'absolute',
    start: FLOATING_TAB_BAR.padding,
    top: FLOATING_TAB_BAR.padding,
    width: FLOATING_TAB_BAR.itemWidth,
    height: itemHeight,
    borderRadius: itemHeight / 2,
  },
  label: {
    fontFamily: 'SunghyunSans-Medium',
    fontSize: 12,
    lineHeight: 16,
  },
});
