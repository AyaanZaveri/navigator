import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { useAndroidBackPreviewBlocked } from '@/lib/android-predictive-back';
import { CARD_LIFT_PADDING, CARD_LIFT_RADIUS, CARD_MENU_PADDING, CARD_MENU_SEPARATOR, CARD_MENU_SYMBOLS, CARD_PREVIEW_DETAIL, CARD_PREVIEW_PADDING, CARD_PREVIEW_TITLE, cardMenuLayout, cardMenuMetrics, cardPreviewSize, hostInsets, separatedBefore, type CardMenuAction, type CardMenuActionId, type CardMenuRect } from '@/lib/card-menu';
import { triggerHaptic } from '@/lib/haptics';
import { androidButtonRipple } from '@/lib/interaction-policy';
import { THEME } from '@/lib/theme';
import { BlurTargetView, BlurView } from 'expo-blur';
import { Link, type Href } from 'expo-router';
import { CircleMinus, Info, Play, Share2, type LucideIcon } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { Fragment, createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactElement, type ReactNode, type RefObject } from 'react';
import { BackHandler, I18nManager, Platform, Pressable, ScrollView, Share, StyleSheet, View, useWindowDimensions } from 'react-native';
import Animated, { Easing, type SharedValue, useAnimatedStyle, useReducedMotion, useSharedValue, withSpring, withTiming } from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { scheduleOnRN } from 'react-native-worklets';

const closeEase = Easing.bezier(0.4, 0, 0.2, 1);
// Damping ratio 0.72 at stiffness 420: damping = 2 * 0.72 * sqrt(420).
const liftSpring = { mass: 1, stiffness: 420, damping: 29.5 };
const ROW_RADIUS = 14;
const AnimatedPressable = Animated.createAnimatedComponent(Pressable);
const ICONS: Record<CardMenuActionId, LucideIcon> = { resume: Play, details: Info, share: Share2, remove: CircleMinus };

export type BoundCardMenuAction = CardMenuAction & { run: () => void };

/** Open the system share sheet. A dismissed sheet is not an error. */
export function shareTitle(name: string, url: string) {
  void Share.share(Platform.OS === 'ios' ? { url, title: name } : { message: url, title: name }, { dialogTitle: name }).catch(() => {});
}

export type CardPreview = { artworkWidth: number; artworkHeight: number; artwork: ReactNode; title: string; detail?: string };

/** On iOS, attach the native UIKit context menu to the card. UIKit lifts the
 * real card into a rich preview panel, lays the menu out beside or below it,
 * and owns the haptic and dismissal. Tapping the panel opens the title after
 * the menu closes; `onPreviewCommit` prepares the same state as a tap. */
export function CardLink({ href, actions, preview, onPreviewCommit, children }: {
  href: Href; actions: readonly BoundCardMenuAction[]; preview?: CardPreview; onPreviewCommit?: () => void; children: ReactElement;
}) {
  const { fontScale } = useWindowDimensions();
  if (Platform.OS !== 'ios' || !actions.length) return <Link href={href} push asChild>{children}</Link>;
  // Added by scripts/patch-expo-router-custom-preview.cjs.
  const commit = { unstable_onPreviewCommit: onPreviewCommit } as object;
  const size = preview && cardPreviewSize(preview.artworkWidth, preview.artworkHeight, fontScale);
  // Expo Router finds Link.Trigger, Link.Preview and Link.Menu by element type,
  // so they must be direct children of Link.
  return <Link href={href} push asChild {...commit}>
    <Link.Trigger>{children}</Link.Trigger>
    {preview && size && <Link.Preview style={size}><CardPreviewPanel preview={preview} size={size} /></Link.Preview>}
    <Link.Menu>
      {actions.map(action => <Link.MenuAction key={action.id} icon={CARD_MENU_SYMBOLS[action.id]} destructive={action.destructive}
        subtitle={action.subtitle} onPress={action.run}>{action.label}</Link.MenuAction>)}
    </Link.Menu>
  </Link>;
}

/** UIKit may give the preview less room than its preferred size (an iPad
 * card near the screen edge), and Expo Router then resizes the content to
 * those bounds. Cap the panel at its container and let the artwork shrink,
 * so the panel keeps its padding instead of being cut off. */
function CardPreviewPanel({ preview, size }: { preview: CardPreview; size: { width: number; height: number } }) {
  const { colorScheme } = useColorScheme();
  const appearance = colorScheme ?? 'light';
  const theme = THEME[appearance];
  return <View style={[size, styles.previewPanel, { backgroundColor: appearance === 'dark' ? theme.secondary : theme.card }]}>
    <View style={[styles.previewArtwork, { height: Math.round(preview.artworkHeight) }]}>{preview.artwork}</View>
    <Text numberOfLines={1} className="font-nav-semibold" style={[CARD_PREVIEW_TITLE, styles.previewTitle]}>{preview.title}</Text>
    {!!preview.detail && <Text numberOfLines={1} style={[CARD_PREVIEW_DETAIL, { color: theme.mutedForeground }]}>{preview.detail}</Text>}
  </View>;
}

/** Android: how long a hold takes to open the menu, and when the lifted copy
 * starts to mount. Mounting it early lets its artwork and native blur finish
 * before it appears, so it does not blink in. */
export const CARD_MENU_HOLD = 350;
const CARD_MENU_PREPARE = 150;

type CardMenuContent = {
  actions: readonly BoundCardMenuAction[];
  /** A static copy of the card, lifted onto a plate above the blurred page. */
  preview: ReactNode;
  label: string;
};
type CardMenuRequest = CardMenuContent & {
  /** The visible card. Measure it, not the touch point. */
  anchor: RefObject<View | null>;
  /** The card's press scale. Measuring includes it, so divide it out. */
  scale?: SharedValue<number>;
};
type CardMenuController = { prepare: (request: CardMenuRequest) => number; open: (id: number) => void; cancel: (id: number) => void };
const CardMenuContext = createContext<CardMenuController | null>(null);
const CardMenuOpenContext = createContext(false);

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
 * without cards menus) they pass the press motion through unchanged. */
export function useCardMenuPress({ anchor, scale, content, onPressIn, onPressOut }: {
  anchor: RefObject<View | null>; scale?: SharedValue<number>; content: () => CardMenuContent; onPressIn?: () => void; onPressOut?: () => void;
}) {
  const host = useContext(CardMenuContext);
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined);
  const prepared = useRef(0);
  const opened = useRef(false);
  useEffect(() => () => clearTimeout(timer.current), []);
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
type Placement = { anchor: CardMenuRect; startScale: number; frame: { width: number; height: number }; insets: Insets };
type MenuState = { id: number; request: CardMenuRequest; placement?: Placement };

function AndroidCardMenuHost({ children }: { children: ReactNode }) {
  const root = useRef<View>(null);
  const blurTarget = useRef<View>(null);
  const sequence = useRef(0);
  const [menu, setMenu] = useState<MenuState | null>(null);
  const current = useRef<MenuState | null>(null);
  current.current = menu;
  const { width, height } = useWindowDimensions();
  const safeArea = useSafeAreaInsets();
  // A rotated or resized window invalidates the measured card.
  useEffect(() => setMenu(null), [width, height]);
  const menuOpen = !!menu?.placement;
  const controller = useMemo<CardMenuController>(() => ({
    prepare: request => {
      const id = ++sequence.current;
      setMenu({ id, request });
      return id;
    },
    cancel: id => setMenu(state => state?.id === id && !state.placement ? null : state),
    open: id => {
      const state = current.current;
      if (state?.id !== id) return;
      const { anchor, scale } = state.request;
      anchor.current?.measure((_x, _y, cardWidth, cardHeight, pageX, pageY) => {
        root.current?.measure((_rootX, _rootY, rootWidth, rootHeight, rootPageX, rootPageY) => {
          if (cardWidth <= 0 || cardHeight <= 0 || rootWidth <= 0 || rootHeight <= 0) { setMenu(null); return; }
          // The card shrinks about its center while held; recover its real size.
          const startScale = Math.min(1, Math.max(0.5, scale?.get() ?? 1));
          const naturalWidth = cardWidth / startScale;
          const naturalHeight = cardHeight / startScale;
          const placement: Placement = { startScale, frame: { width: rootWidth, height: rootHeight },
            insets: hostInsets(safeArea, { width, height }, { x: rootPageX, y: rootPageY, width: rootWidth, height: rootHeight }),
            anchor: { x: pageX - rootPageX - (naturalWidth - cardWidth) / 2, y: pageY - rootPageY - (naturalHeight - cardHeight) / 2, width: naturalWidth, height: naturalHeight } };
          triggerHaptic('impact');
          setMenu(state => state?.id === id ? { ...state, placement } : state);
        });
      });
    },
  }), [safeArea, width, height]);
  const closed = useCallback(() => setMenu(null), []);
  return <CardMenuContext.Provider value={controller}>
    <CardMenuOpenContext.Provider value={menuOpen}>
      <View ref={root} collapsable={false} style={styles.host}>
        <BlurTargetView ref={blurTarget} style={styles.host} importantForAccessibility={menuOpen ? 'no-hide-descendants' : 'auto'}>{children}</BlurTargetView>
        {menu && <AndroidCardMenu key={menu.id} request={menu.request} placement={menu.placement} blurTarget={blurTarget} onClosed={closed} />}
      </View>
    </CardMenuOpenContext.Provider>
  </CardMenuContext.Provider>;
}

/** Mounted, invisible, while the card is still held, then placed and shown
 * when the hold completes. Keep the element tree the same in both phases, so
 * the lifted copy is not mounted a second time. */
function AndroidCardMenu({ request, placement, blurTarget, onClosed }: { request: CardMenuRequest; placement?: Placement; blurTarget: RefObject<View | null>; onClosed: () => void }) {
  const { colorScheme } = useColorScheme();
  const appearance = colorScheme ?? 'light';
  const theme = THEME[appearance];
  const dark = appearance === 'dark';
  const { fontScale } = useWindowDimensions();
  const reduceMotion = useReducedMotion();
  const canBlur = Number(Platform.Version) >= 31;
  const progress = useSharedValue(0);
  const closing = useRef(false);
  const metrics = cardMenuMetrics(request.actions, fontScale);
  const layout = placement && cardMenuLayout({ frame: placement.frame, insets: placement.insets, anchor: placement.anchor, menuWidth: metrics.width, menuHeight: metrics.height });
  const shown = !!layout;
  const from = layout?.from ?? { x: 0, y: 0 };
  const scale = layout?.scale ?? 1;
  // The copy starts at the held card's anticipation scale and springs up from it.
  const start = placement?.startScale ?? 1;
  const primary = request.actions[0];
  // Plain white or black at half strength, so the blurred page shows through
  // as frost. Without a blur behind, firm the plate up to stay legible.
  const plate = dark ? `rgba(0, 0, 0, ${canBlur ? 0.5 : 0.85})` : `rgba(255, 255, 255, ${canBlur ? 0.5 : 0.85})`;
  const hairline = dark ? 'rgba(255, 255, 255, 0.10)' : 'rgba(0, 0, 0, 0.06)';
  // The scrim does less when the blur pushes the page back, more when it is alone.
  const scrim = canBlur ? (dark ? 'rgba(0, 0, 0, 0.30)' : 'rgba(0, 0, 0, 0.10)') : (dark ? 'rgba(0, 0, 0, 0.62)' : 'rgba(0, 0, 0, 0.36)');
  useAndroidBackPreviewBlocked(shown);
  useEffect(() => {
    if (!shown) return;
    // Under-damped on purpose: the small overshoot is the card coming off the page.
    progress.set(reduceMotion ? withTiming(1, { duration: 140, easing: Easing.linear }) : withSpring(1, liftSpring));
  }, [shown, reduceMotion, progress]);
  const close = useCallback(() => {
    if (closing.current) return false;
    closing.current = true;
    progress.set(withTiming(0, { duration: reduceMotion ? 110 : 230, easing: closeEase }, finished => { if (finished) scheduleOnRN(onClosed); }));
    return true;
  }, [onClosed, reduceMotion, progress]);
  useEffect(() => {
    if (!shown) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => { close(); return true; });
    return () => subscription.remove();
  }, [shown, close]);
  // Fade the blurred page in with one opacity rather than animating the blur radius.
  const backdropStyle = useAnimatedStyle(() => ({ opacity: Math.min(1, Math.max(0, progress.get())) }));
  const plateStyle = useAnimatedStyle(() => {
    const p = progress.get();
    if (reduceMotion) return { opacity: Math.min(1, Math.max(0, p)), transform: [{ scale }] };
    // Quick, because it starts over the very card it copies: only the plate arrives.
    return { opacity: Math.min(1, Math.max(0, p * 3)), transform: [{ translateX: from.x * (1 - p) }, { translateY: from.y * (1 - p) }, { scale: start + (scale - start) * p }] };
  });
  const menuStyle = useAnimatedStyle(() => {
    const p = progress.get();
    const opacity = Math.min(1, Math.max(0, (p - 0.1) / 0.9));
    if (reduceMotion) return { opacity };
    // Grows out of the corner nearest the card and travels with it.
    return { opacity, transform: [{ translateX: from.x * (1 - p) }, { translateY: from.y * (1 - p) }, { scale: 0.55 + 0.45 * p }] };
  });
  return <View style={styles.overlay} pointerEvents={shown ? 'auto' : 'none'} importantForAccessibility={shown ? 'auto' : 'no-hide-descendants'}>
    <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, backdropStyle]}>
      {shown && canBlur && <BlurView blurTarget={blurTarget} blurMethod="dimezisBlurViewSdk31Plus" tint={dark ? 'systemUltraThinMaterialDark' : 'systemUltraThinMaterial'} intensity={100} style={StyleSheet.absoluteFill} />}
      <View style={[StyleSheet.absoluteFill, { backgroundColor: scrim }]} />
    </Animated.View>
    {shown && <Pressable accessibilityRole="button" accessibilityLabel="Dismiss actions" onPress={close} style={StyleSheet.absoluteFill} />}
    <AnimatedPressable accessibilityRole="button" accessibilityLabel={primary ? `${primary.label}, ${request.label}` : request.label}
      disabled={!primary} onPress={() => { if (close()) primary?.run(); }}
      style={[styles.plate, layout ? { left: layout.plate.x, top: layout.plate.y, width: layout.plate.width, height: layout.plate.height } : styles.preparing, { backgroundColor: plate, borderColor: hairline }, plateStyle]}>
      <View pointerEvents="none" importantForAccessibility="no-hide-descendants" style={[styles.picture, placement && { width: placement.anchor.width, height: placement.anchor.height }]}>{request.preview}</View>
    </AnimatedPressable>
    {layout && <Animated.View accessibilityViewIsModal accessibilityLabel={`Actions for ${request.label}`} onAccessibilityEscape={close}
      style={[styles.menu, { left: layout.menuLeft, top: layout.menuTop, width: layout.menuWidth, maxHeight: layout.maxHeight, backgroundColor: plate, borderColor: hairline,
        // The string form rejects fractional pixels, so pass numbers.
        transformOrigin: [layout.alignEnd ? '100%' : 0, layout.opensBelow ? 0 : '100%', 0] }, menuStyle]}>
      <ScrollView bounces={false} style={{ maxHeight: layout.maxHeight }} contentContainerStyle={{ padding: CARD_MENU_PADDING }}
        showsVerticalScrollIndicator={metrics.height > layout.maxHeight}>
        {request.actions.map((action, index) => {
          const color = action.destructive ? theme.destructive : theme.foreground;
          return <Fragment key={action.id}>
            {separatedBefore(request.actions, index) && <View style={styles.separator}><View style={[styles.rule, { backgroundColor: hairline }]} /></View>}
            <Pressable accessibilityRole="button" accessibilityLabel={action.subtitle ? `${action.label}, ${action.subtitle}` : action.label}
              android_ripple={androidButtonRipple(Platform.OS, dark)} onPress={() => { if (!close()) return; action.run(); }}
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
    </Animated.View>}
  </View>;
}

const styles = StyleSheet.create({
  host: { flex: 1 },
  overlay: { ...StyleSheet.absoluteFill, zIndex: 30, direction: 'ltr' },
  // While the card is still held: mounted at the corner, fully transparent.
  preparing: { left: 0, top: 0 },
  plate: { position: 'absolute', padding: CARD_LIFT_PADDING, borderRadius: CARD_LIFT_RADIUS, borderCurve: 'continuous', borderWidth: StyleSheet.hairlineWidth, boxShadow: '0 10px 30px rgba(0, 0, 0, 0.32)' },
  // Corners parallel to the plate's.
  picture: { borderRadius: CARD_LIFT_RADIUS - CARD_LIFT_PADDING, borderCurve: 'continuous', overflow: 'hidden' },
  menu: { position: 'absolute', borderRadius: CARD_LIFT_RADIUS, borderCurve: 'continuous', borderWidth: StyleSheet.hairlineWidth, boxShadow: '0 12px 32px rgba(0, 0, 0, 0.30)', direction: I18nManager.isRTL ? 'rtl' : 'ltr' },
  row: { flexDirection: 'row', alignItems: 'center', gap: 12, paddingHorizontal: 12, paddingVertical: 8, borderRadius: ROW_RADIUS, overflow: 'hidden' },
  rowText: { flex: 1, gap: 2 },
  label: { fontSize: 15, lineHeight: 20 },
  subtitle: { fontSize: 13, lineHeight: 18 },
  separator: { height: CARD_MENU_SEPARATOR, justifyContent: 'center', paddingHorizontal: 12 },
  rule: { height: StyleSheet.hairlineWidth },
  previewPanel: { padding: CARD_PREVIEW_PADDING, maxWidth: '100%', maxHeight: '100%' },
  previewArtwork: { alignSelf: 'stretch', flexShrink: 1, minHeight: 0, borderRadius: 10, borderCurve: 'continuous', overflow: 'hidden', marginBottom: 10 },
  previewTitle: { marginBottom: 2 },
});
