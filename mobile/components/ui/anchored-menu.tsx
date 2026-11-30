import { useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { useAndroidBackPreviewBlocked } from '@/lib/android-predictive-back';
import { triggerHaptic } from '@/lib/haptics';
import { androidButtonRipple } from '@/lib/interaction-policy';
import { anchoredMenuAnchorInOverlay, anchoredMenuLayout, type AnchoredMenuAnchor, type AnchoredMenuVariant } from '@/lib/anchored-menu';
import { THEME } from '@/lib/theme';
import { Portal } from '@rn-primitives/portal';
import { BlurView } from 'expo-blur';
import { GlassView } from 'expo-glass-effect';
import { Check, ChevronsUpDown } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { useCallback, useEffect, useId, useMemo, useRef, useState, type ReactNode, type RefObject } from 'react';
import { BackHandler, I18nManager, Modal, Platform, Pressable, ScrollView, StyleSheet, View, useWindowDimensions, type GestureResponderEvent } from 'react-native';
import Animated, { Easing, useAnimatedStyle, useReducedMotion, useSharedValue, withTiming } from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { scheduleOnRN } from 'react-native-worklets';

const menuEase = Easing.bezier(0.23, 1, 0.32, 1);
const androidMenuRadius = 20;
const androidRowRadius = 14;

export type AnchoredMenuOverlayHost = {
  name: string;
  root: RefObject<View | null>;
  blurTarget: RefObject<View | null>;
  onVisibilityChange: (open: boolean) => void;
  registerDismiss?: (close: () => boolean) => () => void;
};

/** One screen-local host for any anchored menu, also usable as a drawer blur target. */
export function useAnchoredMenuHost() {
  const name = useId();
  const root = useRef<View>(null);
  const blurTarget = useRef<View>(null);
  const [isOpen, onVisibilityChange] = useState(false);
  const dismissMenu = useRef<(() => boolean) | null>(null);
  const registerDismiss = useCallback((close: () => boolean) => {
    dismissMenu.current = close;
    return () => {
      if (dismissMenu.current === close) dismissMenu.current = null;
    };
  }, []);
  // A containing native Modal may receive Back instead of BackHandler.
  const dismiss = useCallback(() => {
    if (!dismissMenu.current) return false;
    dismissMenu.current();
    return true;
  }, []);
  return useMemo(() => ({ name, root, blurTarget, onVisibilityChange, isOpen, registerDismiss, dismiss }), [name, isOpen, registerDismiss, dismiss]);
}

export type AnchoredMenuOption<Value extends string | number> = { value: Value; label: string };

export type AnchoredMenuTriggerRenderProps = {
  ref: RefObject<View | null>;
  onPress: (event: GestureResponderEvent) => void;
  open: boolean;
  label: string;
  accessibilityLabel: string;
  testID?: string;
};

/** Adaptive, single-choice heading dropdown. Options and selection are owned by the caller. */
export function AnchoredMenu<Value extends string | number>({ options, value, onValueChange, overlayHost, triggerLabel, accessibilityLabel = 'Choose option', dismissLabel = 'Dismiss options', staticWhenSingle = false, appearanceOverride, variant = 'standard', blurEnabled = true, renderTrigger, testIDs }: {
  options: readonly AnchoredMenuOption<Value>[];
  value: Value;
  onValueChange: (value: Value) => void;
  overlayHost: AnchoredMenuOverlayHost;
  triggerLabel?: string;
  accessibilityLabel?: string;
  dismissLabel?: string;
  staticWhenSingle?: boolean;
  appearanceOverride?: 'light' | 'dark';
  variant?: AnchoredMenuVariant;
  blurEnabled?: boolean;
  renderTrigger?: (props: AnchoredMenuTriggerRenderProps) => ReactNode;
  testIDs?: { trigger?: string; heading?: string; menu?: string; option?: (value: Value) => string };
}) {
  const { colorScheme } = useColorScheme();
  const appearance = appearanceOverride ?? colorScheme ?? 'light';
  const theme = THEME[appearance];
  const android = Platform.OS === 'android';
  const compact = variant === 'compact';
  const androidSelectedFill = appearance === 'dark' ? '#ffffff1a' : '#0000000f';
  const glassAvailable = useLiquidGlassSurfaceAvailable();
  const { width, height, fontScale } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const trigger = useRef<View>(null);
  const portalName = useId();
  const [anchor, setAnchor] = useState<AnchoredMenuAnchor | null>(null);
  const [screenFrame, setScreenFrame] = useState<AnchoredMenuAnchor | null>(null);
  const [glassAtOpen, setGlassAtOpen] = useState(false);
  const [glassShown, setGlassShown] = useState(false);
  const closing = useRef(false);
  const openingStarted = useRef(false);
  const reduceMotion = useReducedMotion();
  const reveal = useSharedValue(0);
  const name = triggerLabel ?? options.find(row => row.value === value)?.label ?? String(value);
  const canChoose = options.length > (staticWhenSingle ? 1 : 0);
  const open = canChoose && anchor !== null;
  const nativeGlass = glassAtOpen && glassAvailable;
  const canBlur = blurEnabled && android && Number(Platform.Version) >= 31;
  useAndroidBackPreviewBlocked(open);
  // A rotated or resized window needs a fresh trigger measurement.
  useEffect(() => {
    setAnchor(null);
    setScreenFrame(null);
    setGlassShown(false);
    closing.current = false;
    openingStarted.current = false;
    reveal.set(0);
  }, [width, height, canChoose, reveal]);
  const finishClose = useCallback(() => setAnchor(null), []);
  const close = useCallback(() => {
    if (closing.current) return false;
    closing.current = true;
    setGlassShown(false);
    if (reduceMotion) {
      finishClose();
    } else {
      reveal.set(withTiming(0, { duration: 130, easing: menuEase }, finished => {
        if (finished) scheduleOnRN(finishClose);
      }));
    }
    return true;
  }, [finishClose, reduceMotion, reveal]);
  const { onVisibilityChange, registerDismiss } = overlayHost;
  useEffect(() => {
    if (!android || !open) return;
    onVisibilityChange(true);
    const unregisterDismiss = registerDismiss?.(close);
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      close();
      return true;
    });
    return () => {
      subscription.remove();
      unregisterDismiss?.();
      onVisibilityChange(false);
    };
  }, [android, close, onVisibilityChange, open, registerDismiss]);
  const show = (event: GestureResponderEvent) => {
    const present = (localAnchor: AnchoredMenuAnchor, frame: AnchoredMenuAnchor | null) => {
      if (localAnchor.width <= 0 || localAnchor.height <= 0) return;
      triggerHaptic('selection');
      closing.current = false;
      openingStarted.current = false;
      // Do not replace a visible solid surface with a newly resolved glass view.
      setGlassAtOpen(glassAvailable);
      setGlassShown(reduceMotion);
      setScreenFrame(frame);
      reveal.set(reduceMotion ? 1 : 0);
      setAnchor(localAnchor);
    };
    if (android) {
      const { pageX, pageY, locationX, locationY } = event.nativeEvent;
      const touch = { pageX, pageY, locationX, locationY };
      // Touch and measure() coordinates are both relative to the React surface, not a dialog window.
      trigger.current?.measure((_x, _y, measuredWidth, measuredHeight, x, y) => {
        overlayHost.root.current?.measure((_rootX, _rootY, rootWidth, rootHeight, rootX, rootY) => {
          if (rootWidth <= 0 || rootHeight <= 0) return;
          const frame = { x: rootX, y: rootY, width: rootWidth, height: rootHeight };
          // Compact menus use a nested, smaller visual button inside a fixed
          // touch slot. A touch's local coordinates are not relative to that
          // slot, so use its measured rectangle rather than the touch origin.
          present(anchoredMenuAnchorInOverlay({ x, y, width: measuredWidth, height: measuredHeight }, frame, compact ? undefined : touch), frame);
        });
      });
    } else {
      trigger.current?.measureInWindow((x, y, measuredWidth, measuredHeight) => present({ x, y, width: measuredWidth, height: measuredHeight }, null));
    }
  };
  const animateOpen = () => {
    if (closing.current || openingStarted.current) return;
    openingStarted.current = true;
    setGlassShown(true);
    reveal.set(reduceMotion ? 1 : withTiming(1, { duration: 190, easing: menuEase }));
  };
  const menuAnimation = useAnimatedStyle(() => {
    const progress = reveal.get();
    return { opacity: progress, transform: [{ scale: reduceMotion ? 1 : 0.94 + 0.06 * progress }] };
  });
  const layout = anchor && anchoredMenuLayout(
    screenFrame?.width ?? width, screenFrame?.height ?? height, insets, anchor,
    options.length, fontScale, I18nManager.isRTL, android ? 'android' : 'ios', variant,
  );

  if (!canChoose) return <View style={styles.heading}>
    <Text testID={testIDs?.heading} role="heading" className="text-xl font-nav-semibold">{name}</Text>
  </View>;

  const menuContent = <View key={portalName} style={android ? [styles.root, styles.overlay, compact && styles.compactOverlay] : styles.root} onLayout={android ? animateOpen : undefined}>
        <Pressable accessibilityRole="button" accessibilityLabel={dismissLabel} onPress={close} style={StyleSheet.absoluteFill} />
        {layout && <View testID={testIDs?.menu} accessibilityViewIsModal onAccessibilityEscape={close}
          style={[styles.menu, { left: layout.left, top: layout.top, width: layout.width, maxHeight: layout.maxHeight }]}>
          {/* UIKit owns the glass transition. Never scale or fade its visual-effect view or an ancestor. */}
          {nativeGlass && <GlassView pointerEvents="none" style={styles.material} colorScheme={appearance}
            tintColor={appearance === 'dark' ? 'rgba(23, 23, 23, 0.24)' : 'rgba(255, 255, 255, 0.24)'}
            glassEffectStyle={{ style: glassShown ? 'regular' : 'none', animate: !reduceMotion, animationDuration: glassShown ? 0.19 : 0.13 }} />}
          <Animated.View style={[styles.content, !nativeGlass && [styles.solidMaterial, { backgroundColor: canBlur ? 'transparent' : theme.popover }], android && styles.androidMaterial, menuAnimation,
            { maxHeight: layout.maxHeight, transformOrigin: `${compact ? `${layout.anchorCenterX}px` : I18nManager.isRTL ? 'right' : 'left'} ${layout.opensBelow ? 'top' : 'bottom'}` }]}>
            {canBlur && <View pointerEvents="none" style={styles.androidBlur}>
              <BlurView blurTarget={overlayHost.blurTarget} blurMethod="dimezisBlurViewSdk31Plus" tint={appearance} intensity={45} style={StyleSheet.absoluteFill} />
              <View style={[StyleSheet.absoluteFill, { backgroundColor: appearance === 'dark' ? '#171717cc' : '#ffffffcc' }]} />
            </View>}
            <ScrollView bounces={false} style={{ maxHeight: layout.maxHeight }} contentContainerStyle={{ padding: layout.padding }}
              showsVerticalScrollIndicator={(!android || compact) && layout.scrollable}
              persistentScrollbar={android && compact && layout.scrollable}>
              {options.map(row => <Pressable key={`${typeof row.value}:${row.value}`} testID={testIDs?.option?.(row.value)}
                accessibilityRole="radio" accessibilityState={{ checked: row.value === value }}
                accessibilityLabel={row.label} onPress={() => { if (!close()) return; triggerHaptic('selection'); if (row.value !== value) onValueChange(row.value); }}
                android_ripple={androidButtonRipple(Platform.OS, appearance === 'dark')}
                className={android ? undefined : 'active:bg-secondary'}
                style={[styles.row, android && styles.androidRow, { minHeight: layout.rowHeight }, android && row.value === value && { backgroundColor: androidSelectedFill }, compact && styles.compactRow]}>
                <Text className="flex-1" style={[android ? styles.androidLabel : undefined, appearanceOverride === 'dark' && styles.forcedDarkText, compact && styles.compactLabel]}>{row.label}</Text>
                <View style={styles.check}>{row.value === value && <Icon as={Check} size={android ? 16 : 18} color={appearanceOverride === 'dark' ? '#ffffff' : undefined} />}</View>
              </Pressable>)}
            </ScrollView>
            {!nativeGlass && !compact && <View pointerEvents="none" style={[styles.solidOutline, { borderColor: theme.border, borderRadius: android ? androidMenuRadius : 28 }]} />}
          </Animated.View>
        </View>}
      </View>;
  return <>
    {renderTrigger ? renderTrigger({
      ref: trigger,
      onPress: show,
      open,
      label: name,
      accessibilityLabel: `${accessibilityLabel}, ${name}`,
      testID: testIDs?.trigger,
    }) : (
      <Pressable ref={trigger} testID={testIDs?.trigger} accessibilityRole="button"
        accessibilityLabel={`${accessibilityLabel}, ${name}`} accessibilityState={{ expanded: open }}
        className="active:opacity-70" style={styles.heading} onPress={show}>
        <View pointerEvents="none" style={styles.headingContent}>
          <Text className="text-xl font-nav-semibold shrink">{name}</Text>
          <Icon as={ChevronsUpDown} size={20} strokeWidth={2.25} className="text-muted-foreground" />
        </View>
      </Pressable>
    )}
    {android ? (open && <Portal hostName={overlayHost.name} name={portalName}>{menuContent}</Portal>) :
      <Modal visible={open} transparent animationType="none" presentationStyle="overFullScreen"
        supportedOrientations={['portrait', 'portrait-upside-down', 'landscape']}
        statusBarTranslucent navigationBarTranslucent onShow={animateOpen} onRequestClose={close}>
        {menuContent}
      </Modal>}
  </>;
}

const styles = StyleSheet.create({
  heading: { minHeight: 48, maxWidth: '100%', alignSelf: 'flex-start', flexDirection: 'row', alignItems: 'center', gap: 4 },
  headingContent: { maxWidth: '100%', flexDirection: 'row', alignItems: 'center', gap: 4 },
  root: { flex: 1, direction: 'ltr' },
  overlay: { ...StyleSheet.absoluteFill, zIndex: 20 },
  compactOverlay: { zIndex: 50 },
  menu: { position: 'absolute', direction: I18nManager.isRTL ? 'rtl' : 'ltr' },
  material: { ...StyleSheet.absoluteFill, borderRadius: 28, borderCurve: 'continuous', padding: 0 },
  content: { borderRadius: 28, borderCurve: 'continuous' },
  solidMaterial: { boxShadow: '0 8px 24px rgba(0, 0, 0, 0.22)' },
  solidOutline: { ...StyleSheet.absoluteFill, borderWidth: StyleSheet.hairlineWidth, borderCurve: 'continuous' },
  androidMaterial: { borderRadius: androidMenuRadius, boxShadow: '0 6px 20px rgba(0, 0, 0, 0.24)' },
  androidBlur: { ...StyleSheet.absoluteFill, borderRadius: androidMenuRadius, overflow: 'hidden' },
  row: { flexDirection: 'row', alignItems: 'center', gap: 12, paddingHorizontal: 16, paddingVertical: 14, borderRadius: 18, borderCurve: 'continuous' },
  androidRow: { paddingHorizontal: 12, paddingVertical: 8, borderRadius: androidRowRadius, overflow: 'hidden' },
  compactRow: { paddingHorizontal: 12, paddingVertical: 8 },
  androidLabel: { fontSize: 15, lineHeight: 20 },
  compactLabel: { fontSize: 15, lineHeight: 20, fontVariant: ['tabular-nums'] },
  forcedDarkText: { color: '#ffffff' },
  check: { width: 18, flexShrink: 0, alignItems: 'center' },
});
