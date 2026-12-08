import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { useAndroidBackPreviewBlocked } from '@/lib/android-predictive-back';
import { CARD_LIFT_PADDING, CARD_LIFT_RADIUS, CARD_MENU_PADDING, CARD_MENU_SEPARATOR, CARD_MENU_SYMBOLS, cardMenuAlphas, cardMenuLayout, cardMenuMetrics, cardMenuPose, cardMenuSurfacePose, cardPreviewFit, cardPreviewSize, hostInsets, separatedBefore, type CardMenuAction, type CardMenuActionId, type CardMenuRect } from '@/lib/card-menu';
import { triggerHaptic } from '@/lib/haptics';
import { androidButtonRipple } from '@/lib/interaction-policy';
import { THEME } from '@/lib/theme';
import { BlurTargetView, BlurView } from 'expo-blur';
import { Link, type Href } from 'expo-router';
import { CircleMinus, Info, Play, type LucideIcon } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { Fragment, createContext, useCallback, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore, type ReactElement, type ReactNode, type RefObject } from 'react';
import { BackHandler, I18nManager, Platform, Pressable, ScrollView, StyleSheet, View, useWindowDimensions, type LayoutChangeEvent } from 'react-native';
import Animated, { cancelAnimation, Easing, type SharedValue, useAnimatedStyle, useReducedMotion, useSharedValue, withSpring, withTiming } from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { scheduleOnRN, scheduleOnUI } from 'react-native-worklets';

const closeEase = Easing.bezier(0.4, 0, 0.2, 1);
// Damping ratio 0.72 at stiffness 420: damping = 2 * 0.72 * sqrt(420).
const liftSpring = { mass: 1, stiffness: 420, damping: 29.5 };
const ROW_RADIUS = 14;
// An exact zero alpha can cause Android to skip drawing the hardware layer.
// One alpha step warms it during the hold without a perceptible preview.
const PREPARE_ALPHA = 1 / 255;
const AnimatedPressable = Animated.createAnimatedComponent(Pressable);
const ICONS: Record<CardMenuActionId, LucideIcon> = { resume: Play, play: Play, details: Info, remove: CircleMinus };

export type BoundCardMenuAction = CardMenuAction & { run: () => void };

type CardSize = { width: number; height: number };

/** The measured card size, kept outside React state. A rotation or a font
 * change measures every card again. Only the native preview reads the size,
 * so a new measurement must not render the whole card a second time. */
export type CardPreviewLayout = {
  onLayout?: (event: LayoutChangeEvent) => void;
  subscribe: (notify: () => void) => () => void;
  getSize: () => CardSize | undefined;
};

export type CardPreview = { layout: CardPreviewLayout; content: ReactNode };

/** Measure the real, untransformed card, including any wrapped metadata or
 * larger accessibility text. Only iOS needs a native preview size. */
export function useCardPreviewLayout(): CardPreviewLayout {
  const [layout] = useState<CardPreviewLayout>(() => {
    let size: CardSize | undefined;
    const listeners = new Set<() => void>();
    return {
      onLayout: Platform.OS === 'ios' ? ({ nativeEvent: { layout: { width, height } } }: LayoutChangeEvent) => {
        if (width <= 0 || height <= 0 || (size?.width === width && size.height === height)) return;
        size = { width, height };
        listeners.forEach(notify => notify());
      } : undefined,
      subscribe: notify => {
        listeners.add(notify);
        return () => { listeners.delete(notify); };
      },
      getSize: () => size,
    };
  });
  return layout;
}

const noPreviewSubscription = () => () => {};
const noPreviewSize = () => undefined;

/** On iOS, attach the native UIKit context menu to the card. UIKit owns the
 * placement, haptic and dismissal. Tapping the preview opens the title. */
export function CardLink({ href, actions, preview, onPreviewCommit, children }: {
  href: Href; actions: readonly BoundCardMenuAction[]; preview?: CardPreview; onPreviewCommit?: () => void; children: ReactElement;
}) {
  if (Platform.OS !== 'ios' || !actions.length) return <Link href={href} push asChild>{children}</Link>;
  return <NativeCardLink href={href} actions={actions} preview={preview} onPreviewCommit={onPreviewCommit}>{children}</NativeCardLink>;
}

function NativeCardLink({ href, actions, preview, onPreviewCommit, children }: {
  href: Href; actions: readonly BoundCardMenuAction[]; preview?: CardPreview; onPreviewCommit?: () => void; children: ReactElement;
}) {
  // A new measurement renders only this link. The card element in children
  // is unchanged, so React does not render the card again.
  const measured = useSyncExternalStore(preview?.layout.subscribe ?? noPreviewSubscription, preview?.layout.getSize ?? noPreviewSize);
  // Added by scripts/patch-expo-router-custom-preview.cjs.
  const commit = { unstable_onPreviewCommit: onPreviewCommit } as object;
  const size = measured && cardPreviewSize(measured);
  // Expo Router finds Link.Trigger, Link.Preview and Link.Menu by element type,
  // so they must be direct children of Link.
  return <Link href={href} push asChild {...commit}>
    <Link.Trigger>{children}</Link.Trigger>
    {preview && measured && size && <Link.Preview style={size}><CardPreviewPanel preview={{ ...measured, content: preview.content }} size={size} /></Link.Preview>}
    <Link.Menu>
      {actions.map(action => <Link.MenuAction key={action.id} icon={CARD_MENU_SYMBOLS[action.id]} destructive={action.destructive}
        subtitle={action.subtitle} onPress={action.run}>{action.label}</Link.MenuAction>)}
    </Link.Menu>
  </Link>;
}

/** Expo Router updates the preview's native layout bounds after UIKit
 * presents it. Fit the whole card in those bounds without changing its
 * internal layout or allowing the native mask to crop its bottom edge. */
function CardPreviewPanel({ preview, size }: { preview: CardSize & { content: ReactNode }; size: CardSize }) {
  const { colorScheme } = useColorScheme();
  const appearance = colorScheme ?? 'light';
  const theme = THEME[appearance];
  const [bounds, setBounds] = useState(size);
  const fit = cardPreviewFit(preview, bounds);
  return <View style={[StyleSheet.absoluteFill, { backgroundColor: appearance === 'dark' ? theme.secondary : theme.card }]}
    onLayout={({ nativeEvent: { layout: { width, height } } }) => {
      if (width > 0 && height > 0) setBounds(previous => previous.width === width && previous.height === height ? previous : { width, height });
    }}>
    <View style={[styles.nativePreviewCard, { width: preview.width, height: preview.height, left: fit.left, top: fit.top, transform: [{ scale: fit.scale }] }]}>
      {preview.content}
    </View>
  </View>;
}

/** Android: how long a hold takes to open the menu, and when the lifted copy
 * is measured and mounted. The copy, its menu and the blur are ready, hidden,
 * before the hold completes. Commit the scroll lock before starting the
 * animation, so the page's layout work does not compete with the lift. */
export const CARD_MENU_HOLD = 350;
const CARD_MENU_PREPARE = 120;

type CardMenuContent = {
  actions: readonly BoundCardMenuAction[];
  /** A static copy of the card, lifted onto a plate above the blurred page. */
  preview: ReactNode;
  /** Extra space below a poster caption. Other cards use even padding. */
  bottomPadding?: number;
  label: string;
};
type CardMenuRequest = CardMenuContent & {
  /** An untransformed view around the card. The press scale sits inside it,
   * so measuring this view gives the card's real size. */
  anchor: RefObject<View | null>;
  /** The card's press scale, read on the UI thread when the lift starts. */
  scale?: SharedValue<number>;
};
type CardMenuController = { prepare: (request: CardMenuRequest) => number; open: (id: number) => void; cancel: (id: number) => void };
const CardMenuContext = createContext<CardMenuController | null>(null);
const CardMenuOpenContext = createContext(false);
const CardMenuPreparedContext = createContext(false);

/** The full-page blur must never sample another live blur. Pause the
 * floating tab bar as soon as this menu's backdrop mounts, even while hidden. */
export function useCardMenuPrepared() {
  return useContext(CardMenuPreparedContext);
}

/** Android only: true when a card menu host is present. */
export function useHasCardMenu() {
  return !!useContext(CardMenuContext);
}

/** Android only: true while a card menu is open. Rails stop scrolling, because
 * the finger that opened the menu is still down and would scroll the page. */
export function useCardMenuOpen() {
  return useContext(CardMenuOpenContext);
}

/** Press handlers for a card with a menu. Without a host (iOS, or a screen
 * without card menus) they pass the press motion through unchanged. */
export function useCardMenuPress({ anchor, scale, content, onPressIn, onPressOut }: {
  anchor: RefObject<View | null>; scale?: SharedValue<number>; content: () => CardMenuContent; onPressIn?: () => void; onPressOut?: () => void;
}) {
  const host = useContext(CardMenuContext);
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined);
  const prepared = useRef(0);
  const opened = useRef(false);
  useEffect(() => () => {
    clearTimeout(timer.current);
    // Virtualization can unmount a held card during a cancelled scroll.
    // Release the prepared backdrop and restore the tab bar in that case.
    if (prepared.current && !opened.current) host?.cancel(prepared.current);
  }, [host]);
  if (!host) return { onPressIn, onPressOut };
  const prepare = () => { if (!prepared.current) prepared.current = host.prepare({ anchor, scale, ...content() }); };
  return {
    onPressIn: () => {
      onPressIn?.();
      opened.current = false;
      clearTimeout(timer.current);
      timer.current = setTimeout(prepare, CARD_MENU_PREPARE);
    },
    onPressOut: () => {
      onPressOut?.();
      clearTimeout(timer.current);
      if (prepared.current && !opened.current) host.cancel(prepared.current);
      prepared.current = 0;
    },
    delayLongPress: CARD_MENU_HOLD,
    onLongPress: () => {
      clearTimeout(timer.current);
      prepare();
      opened.current = true;
      host.open(prepared.current);
    },
  };
}

/** Wrap the screens that show title cards. The Android menu blurs everything
 * under it, so the host wraps the tab navigator: the tab bar blurs with the page. */
export function CardMenuHost({ children }: { children: ReactNode }) {
  if (Platform.OS !== 'android') return children;
  return <AndroidCardMenuHost>{children}</AndroidCardMenuHost>;
}

type Insets = { top: number; bottom: number; left: number; right: number };
type Placement = { anchor: CardMenuRect; frame: { width: number; height: number }; insets: Insets };
type MenuState = { id: number; request: CardMenuRequest; placement: Placement };
type MenuHandle = { id: number; show: () => void };

function AndroidCardMenuHost({ children }: { children: ReactNode }) {
  const root = useRef<View>(null);
  const blurTarget = useRef<View>(null);
  const sequence = useRef(0);
  const handle = useRef<MenuHandle | null>(null);
  const pendingOpen = useRef(0);
  const shownId = useRef(0);
  const [menu, setMenu] = useState<MenuState | null>(null);
  const [menuOpen, setMenuOpen] = useState(false);
  const { width, height } = useWindowDimensions();
  const safeArea = useSafeAreaInsets();
  const windowInfo = useRef({ safeArea, width, height });
  windowInfo.current = { safeArea, width, height };
  // A rotated or resized window invalidates the measured card and pending measurements.
  useEffect(() => {
    sequence.current++;
    pendingOpen.current = 0;
    shownId.current = 0;
    setMenu(null);
    setMenuOpen(false);
  }, [width, height]);
  const show = useCallback((id: number) => {
    if (handle.current?.id !== id || shownId.current === id) return;
    shownId.current = id;
    pendingOpen.current = 0;
    // The hold is committed. Lock the page before the first animated frame,
    // not in parallel with the spring (which can drop frames on large rails).
    setMenuOpen(true);
  }, []);
  useLayoutEffect(() => {
    if (!menuOpen) return;
    const id = shownId.current;
    let frame = requestAnimationFrame(() => {
      // Let the native scrollEnabled and accessibility updates reach the
      // rendered layer before starting the UI-thread animation.
      frame = requestAnimationFrame(() => {
        if (shownId.current !== id || handle.current?.id !== id) return;
        handle.current.show();
        triggerHaptic('impact');
      });
    });
    return () => cancelAnimationFrame(frame);
  }, [menuOpen]);
  const controller = useMemo<CardMenuController>(() => ({
    prepare: request => {
      const id = ++sequence.current;
      request.anchor.current?.measure((_x, _y, cardWidth, cardHeight, pageX, pageY) => {
        root.current?.measure((_rootX, _rootY, rootWidth, rootHeight, rootPageX, rootPageY) => {
          if (sequence.current !== id || cardWidth <= 0 || cardHeight <= 0 || rootWidth <= 0 || rootHeight <= 0) return;
          const { safeArea, width, height } = windowInfo.current;
          setMenu({ id, request, placement: { frame: { width: rootWidth, height: rootHeight },
            insets: hostInsets(safeArea, { width, height }, { x: rootPageX, y: rootPageY, width: rootWidth, height: rootHeight }),
            anchor: { x: pageX - rootPageX, y: pageY - rootPageY, width: cardWidth, height: cardHeight } } });
        });
      });
      return id;
    },
    cancel: id => {
      if (shownId.current === id) return;
      if (pendingOpen.current === id) pendingOpen.current = 0;
      if (sequence.current === id) sequence.current++;
      setMenu(state => state?.id === id ? null : state);
    },
    open: id => {
      if (handle.current?.id === id) show(id);
      else pendingOpen.current = id;
    },
  }), [show]);
  const ready = useCallback((menuHandle: MenuHandle | null) => {
    handle.current = menuHandle;
    if (menuHandle && pendingOpen.current === menuHandle.id) show(menuHandle.id);
  }, [show]);
  const closed = useCallback(() => { shownId.current = 0; setMenu(null); setMenuOpen(false); }, []);
  return <CardMenuContext.Provider value={controller}>
    <CardMenuOpenContext.Provider value={menuOpen}>
      <CardMenuPreparedContext.Provider value={menu !== null}>
        <View ref={root} collapsable={false} style={styles.host}>
          <BlurTargetView ref={blurTarget} style={styles.host} importantForAccessibility={menuOpen ? 'no-hide-descendants' : 'auto'}>{children}</BlurTargetView>
          {menu && <AndroidCardMenu key={menu.id} id={menu.id} request={menu.request} placement={menu.placement} blurTarget={blurTarget} onReady={ready} onClosed={closed} />}
        </View>
      </CardMenuPreparedContext.Provider>
    </CardMenuOpenContext.Provider>
  </CardMenuContext.Provider>;
}

/** Laid out at near-zero alpha during the hold, with warm card and menu
 * hardware layers. `show`
 * starts the lift on the UI thread from the card's live press scale, so the
 * copy begins exactly where and as large as the held card is. */
function AndroidCardMenu({ id, request, placement, blurTarget, onReady, onClosed }: {
  id: number; request: CardMenuRequest; placement: Placement; blurTarget: RefObject<View | null>; onReady: (handle: MenuHandle | null) => void; onClosed: () => void;
}) {
  const { colorScheme } = useColorScheme();
  const appearance = colorScheme ?? 'light';
  const theme = THEME[appearance];
  const dark = appearance === 'dark';
  const { fontScale } = useWindowDimensions();
  const reduceMotion = useReducedMotion();
  const canBlur = Number(Platform.Version) >= 31;
  const progress = useSharedValue(0);
  const start = useSharedValue(1);
  const dismissal = useSharedValue(0);
  const handoff = useSharedValue(0);
  const [shown, setShown] = useState(false);
  const [measuredMenuHeight, setMeasuredMenuHeight] = useState<number>();
  const closing = useRef(false);
  const pendingAction = useRef<(() => void) | undefined>(undefined);
  const metrics = cardMenuMetrics(request.actions, fontScale);
  const layout = cardMenuLayout({ frame: placement.frame, insets: placement.insets, anchor: placement.anchor, menuWidth: metrics.width, menuHeight: measuredMenuHeight ?? metrics.height, bottomPadding: request.bottomPadding });
  const { scale, menuHeight } = layout;
  // Grow out of the corner nearest the card: scale about that corner.
  const originX = (layout.alignEnd ? layout.menuWidth : 0) - layout.menuWidth / 2;
  const originY = (layout.opensBelow ? 0 : menuHeight) - menuHeight / 2;
  const primary = request.actions[0];
  // Plain white or black at half strength, so the blurred page shows through
  // as frost. Without a blur behind, firm the plate up to stay legible.
  const plate = dark ? `rgba(0, 0, 0, ${canBlur ? 0.5 : 0.85})` : `rgba(255, 255, 255, ${canBlur ? 0.5 : 0.85})`;
  const hairline = dark ? 'rgba(255, 255, 255, 0.10)' : 'rgba(0, 0, 0, 0.06)';
  // The scrim does less when the blur pushes the page back, more when it is alone.
  const scrim = canBlur ? (dark ? 'rgba(0, 0, 0, 0.30)' : 'rgba(0, 0, 0, 0.10)') : (dark ? 'rgba(0, 0, 0, 0.62)' : 'rgba(0, 0, 0, 0.36)');
  const cardScale = request.scale;
  const show = useCallback(() => {
    scheduleOnUI(() => {
      'worklet';
      start.set(reduceMotion || !cardScale ? 1 : Math.min(1, Math.max(0.5, cardScale.get())));
      // Under-damped on purpose: the small overshoot is the card coming off the page.
      progress.set(reduceMotion ? withTiming(1, { duration: 140, easing: Easing.linear }) : withSpring(1, liftSpring));
    });
    setShown(true);
  }, [cardScale, progress, reduceMotion, start]);
  useLayoutEffect(() => {
    // The actual menu can grow when subtitles or destructive labels wrap.
    // Do not start a lift using the estimated height.
    if (measuredMenuHeight === undefined) return;
    onReady({ id, show });
    return () => onReady(null);
  }, [id, onReady, show, measuredMenuHeight]);
  useAndroidBackPreviewBlocked(shown);
  const finishClose = useCallback(() => {
    const action = pendingAction.current;
    pendingAction.current = undefined;
    onClosed();
    // A stream sheet, route push or removal must not change the page beneath
    // the artwork while its dismissal is still returning to the source.
    action?.();
  }, [onClosed]);
  const close = useCallback((action?: () => void) => {
    if (closing.current) return false;
    closing.current = true;
    pendingAction.current = action;
    scheduleOnUI(() => {
      'worklet';
      // Freeze the live lift pose. Changing its start scale mid-flight jumps
      // the copy if the user dismisses before the entrance has settled.
      cancelAnimation(progress);
      if (cardScale) cardScale.set(1);
      // Return on the same spring as the lift, so the card bounces back into
      // its slot the way it came off the page.
      const settle = (finished?: boolean) => {
        if (!finished) return;
        if (reduceMotion) scheduleOnRN(finishClose);
        else {
          // The backdrop is now clear and the opaque copy is exactly over
          // the full-size source. Only now crossfade the artwork itself.
          handoff.set(withTiming(1, { duration: 40, easing: Easing.linear }, done => {
            if (done) scheduleOnRN(finishClose);
          }));
        }
      };
      dismissal.set(reduceMotion ? withTiming(1, { duration: 110, easing: closeEase }, settle) : withSpring(1, liftSpring, settle));
    });
    return true;
  }, [finishClose, reduceMotion, progress, cardScale, dismissal, handoff]);
  useEffect(() => {
    if (!shown) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => { close(); return true; });
    return () => subscription.remove();
  }, [shown, close]);
  // Keep material and artwork opacity independent. A whole-plate fade
  // exposes the blurred source before the sharp copy finishes returning.
  const backdropStyle = useAnimatedStyle(() => ({
    opacity: progress.get() === 0 && dismissal.get() === 0 ? PREPARE_ALPHA : cardMenuAlphas(progress.get(), dismissal.get(), handoff.get(), reduceMotion).backdrop,
  }));
  const chromeStyle = useAnimatedStyle(() => ({ opacity: cardMenuAlphas(progress.get(), dismissal.get(), handoff.get(), reduceMotion).chrome }));
  const previewStyle = useAnimatedStyle(() => ({
    opacity: progress.get() === 0 && dismissal.get() === 0 ? PREPARE_ALPHA : cardMenuAlphas(progress.get(), dismissal.get(), handoff.get(), reduceMotion).preview,
  }));
  const plateStyle = useAnimatedStyle(() => {
    if (reduceMotion) return { transform: [{ scale }] };
    const pose = cardMenuPose(layout, start.get(), progress.get(), dismissal.get());
    return { transform: [{ translateX: pose.x }, { translateY: pose.y }, { scale: pose.scale }] };
  });
  const menuStyle = useAnimatedStyle(() => {
    const p = progress.get() * (1 - dismissal.get());
    const opacity = progress.get() === 0 && dismissal.get() === 0 ? PREPARE_ALPHA : Math.min(1, Math.max(0, (p - 0.1) / 0.9));
    if (reduceMotion) return { opacity };
    // Pin the menu to the card's live edge, not just its translation.
    const pose = cardMenuPose(layout, start.get(), progress.get(), dismissal.get());
    const menuPose = cardMenuSurfacePose(layout, pose, progress.get(), dismissal.get());
    return { opacity, transform: [{ translateX: menuPose.x }, { translateY: menuPose.y },
      { translateX: originX }, { translateY: originY }, { scale: menuPose.scale }, { translateX: -originX }, { translateY: -originY }] };
  });
  return <View style={styles.overlay} pointerEvents={shown ? 'auto' : 'none'} importantForAccessibility={shown ? 'auto' : 'no-hide-descendants'}>
    <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, backdropStyle]}>
      {canBlur && <BlurView blurTarget={blurTarget} blurMethod="dimezisBlurViewSdk31Plus" tint={dark ? 'systemUltraThinMaterialDark' : 'systemUltraThinMaterial'} intensity={100} style={StyleSheet.absoluteFill} />}
      <View style={[StyleSheet.absoluteFill, { backgroundColor: scrim }]} />
    </Animated.View>
    <Pressable accessibilityRole="button" accessibilityLabel="Dismiss actions" onPress={() => close()} style={StyleSheet.absoluteFill} />
    <AnimatedPressable accessibilityRole="button" accessibilityLabel={primary ? `${primary.label}, ${request.label}` : request.label}
      disabled={!primary || !shown} onPress={() => close(primary?.run)}
      style={[styles.plate, { left: layout.plate.x, top: layout.plate.y, width: layout.plate.width, height: layout.plate.height }, plateStyle]}>
      <Animated.View pointerEvents="none" style={[styles.plateChrome, { backgroundColor: plate, borderColor: hairline }, chromeStyle]} />
      {/* Keep the border outside artwork layout, and do not clip the caption. */}
      <Animated.View pointerEvents="none" importantForAccessibility="no-hide-descendants" needsOffscreenAlphaCompositing renderToHardwareTextureAndroid
        style={[styles.previewCopy, { width: placement.anchor.width, height: placement.anchor.height }, previewStyle]}>{request.preview}</Animated.View>
    </AnimatedPressable>
    <Animated.View accessibilityViewIsModal={shown} accessibilityLabel={`Actions for ${request.label}`} onAccessibilityEscape={() => close()}
      renderToHardwareTextureAndroid
      onLayout={({ nativeEvent: { layout: { height } } }) => {
        if (height > 0) setMeasuredMenuHeight(previous => previous === height ? previous : height);
      }}
      style={[styles.menu, { left: layout.menuLeft, top: layout.menuTop, width: layout.menuWidth, maxHeight: layout.maxHeight, backgroundColor: plate, borderColor: hairline }, menuStyle]}>
      <ScrollView bounces={false} style={{ maxHeight: Math.max(0, layout.maxHeight - StyleSheet.hairlineWidth * 2) }} contentContainerStyle={{ paddingVertical: CARD_MENU_PADDING }}
        showsVerticalScrollIndicator>
        {request.actions.map((action, index) => {
          const color = action.destructive ? theme.destructive : theme.foreground;
          return <Fragment key={action.id}>
            {separatedBefore(request.actions, index) && <View style={styles.separator}><View style={[styles.rule, { backgroundColor: hairline }]} /></View>}
            <Pressable accessibilityRole="button" accessibilityLabel={action.subtitle ? `${action.label}, ${action.subtitle}` : action.label}
              android_ripple={androidButtonRipple(Platform.OS, dark)} onPress={() => close(action.run)}
              style={[styles.row, { minHeight: metrics.rowHeight(action) }]}>
              <Icon as={ICONS[action.id]} size={20} color={color} />
              <View style={styles.rowText}>
                <Text style={[styles.label, { color }]}>{action.label}</Text>
                {!!action.subtitle && <Text style={[styles.subtitle, { color: theme.mutedForeground }]}>{action.subtitle}</Text>}
              </View>
            </Pressable>
          </Fragment>;
        })}
      </ScrollView>
    </Animated.View>
  </View>;
}

const styles = StyleSheet.create({
  host: { flex: 1 },
  overlay: { ...StyleSheet.absoluteFill, zIndex: 30, direction: 'ltr' },
  plate: { position: 'absolute' },
  previewCopy: { position: 'absolute', left: CARD_LIFT_PADDING, top: CARD_LIFT_PADDING },
  plateChrome: { ...StyleSheet.absoluteFill, borderRadius: CARD_LIFT_RADIUS, borderCurve: 'continuous', borderWidth: StyleSheet.hairlineWidth, boxShadow: '0 10px 30px rgba(0, 0, 0, 0.32)' },
  menu: { position: 'absolute', borderRadius: CARD_LIFT_RADIUS, borderCurve: 'continuous', borderWidth: StyleSheet.hairlineWidth, boxShadow: '0 12px 32px rgba(0, 0, 0, 0.30)', direction: I18nManager.isRTL ? 'rtl' : 'ltr' },
  row: { marginHorizontal: CARD_MENU_PADDING, flexDirection: 'row', alignItems: 'center', gap: 12, paddingHorizontal: 12, paddingVertical: 8, borderRadius: ROW_RADIUS, overflow: 'hidden' },
  rowText: { flex: 1, gap: 2 },
  label: { fontSize: 15, lineHeight: 20 },
  subtitle: { fontSize: 13, lineHeight: 18 },
  separator: { height: CARD_MENU_SEPARATOR, justifyContent: 'center' },
  rule: { height: StyleSheet.hairlineWidth },
  nativePreviewCard: { position: 'absolute' },
});
