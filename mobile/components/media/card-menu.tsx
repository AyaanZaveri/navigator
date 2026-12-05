import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { useAndroidBackPreviewBlocked } from '@/lib/android-predictive-back';
import { CARD_MENU_PADDING, CARD_MENU_SYMBOLS, CARD_PREVIEW_DETAIL, CARD_PREVIEW_PADDING, CARD_PREVIEW_TITLE, cardMenuLayout, cardMenuMetrics, cardPreviewSize, hostInsets, type CardMenuAction, type CardMenuActionId, type CardMenuRect } from '@/lib/card-menu';
import { triggerHaptic } from '@/lib/haptics';
import { androidButtonRipple } from '@/lib/interaction-policy';
import { THEME } from '@/lib/theme';
import { BlurTargetView, BlurView } from 'expo-blur';
import { Link, type Href } from 'expo-router';
import { CircleMinus, Info, Play, Share2, type LucideIcon } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactElement, type ReactNode, type RefObject } from 'react';
import { BackHandler, I18nManager, Platform, Pressable, ScrollView, Share, StyleSheet, View, useWindowDimensions } from 'react-native';
import Animated, { Easing, useAnimatedStyle, useReducedMotion, useSharedValue, withTiming } from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { scheduleOnRN } from 'react-native-worklets';

const menuEase = Easing.bezier(0.23, 1, 0.32, 1);
const MENU_RADIUS = 20;
const ROW_RADIUS = 14;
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

function CardPreviewPanel({ preview, size }: { preview: CardPreview; size: { width: number; height: number } }) {
  const { colorScheme } = useColorScheme();
  const appearance = colorScheme ?? 'light';
  const theme = THEME[appearance];
  return <View style={[size, styles.previewPanel, { backgroundColor: appearance === 'dark' ? theme.secondary : theme.card }]}>
    <View style={[styles.previewArtwork, { width: Math.round(preview.artworkWidth), height: Math.round(preview.artworkHeight) }]}>{preview.artwork}</View>
    <Text numberOfLines={1} className="font-nav-semibold" style={[CARD_PREVIEW_TITLE, styles.previewTitle]}>{preview.title}</Text>
    {!!preview.detail && <Text numberOfLines={1} style={[CARD_PREVIEW_DETAIL, { color: theme.mutedForeground }]}>{preview.detail}</Text>}
  </View>;
}

type CardMenuRequest = {
  /** The visible card. Measure it, not the touch point. */
  anchor: RefObject<View | null>;
  actions: readonly BoundCardMenuAction[];
  /** A static copy of the card, drawn above the dimmed page. */
  preview: ReactNode;
  label: string;
};
const CardMenuContext = createContext<((request: CardMenuRequest) => void) | null>(null);
const CardMenuOpenContext = createContext(false);

/** Android only: open the screen's card menu, or null when no host is present. */
export function useCardMenu() {
  return useContext(CardMenuContext);
}

/** Android only: true while a card menu is open. Rails stop scrolling, because
 * the finger that opened the menu is still down and would scroll the page. */
export function useCardMenuOpen() {
  return useContext(CardMenuOpenContext);
}

/** Wrap a screen that shows title cards. The Android menu surface blurs the
 * page, so the page must render inside this host's blur target. A screen whose
 * own scroll view is outside the host can lock it with `onOpenChange`. */
export function CardMenuHost({ children, onOpenChange }: { children: ReactNode; onOpenChange?: (open: boolean) => void }) {
  if (Platform.OS !== 'android') return children;
  return <AndroidCardMenuHost onOpenChange={onOpenChange}>{children}</AndroidCardMenuHost>;
}

type Insets = { top: number; bottom: number; left: number; right: number };
type OpenMenu = { request: CardMenuRequest; anchor: CardMenuRect; frame: { width: number; height: number }; insets: Insets; sequence: number };

function AndroidCardMenuHost({ children, onOpenChange }: { children: ReactNode; onOpenChange?: (open: boolean) => void }) {
  const root = useRef<View>(null);
  const blurTarget = useRef<View>(null);
  const sequence = useRef(0);
  const [menu, setMenu] = useState<OpenMenu | null>(null);
  const { width, height } = useWindowDimensions();
  const safeArea = useSafeAreaInsets();
  // A rotated or resized window invalidates the measured card.
  useEffect(() => setMenu(null), [width, height]);
  const menuOpen = !!menu;
  useEffect(() => { onOpenChange?.(menuOpen); }, [onOpenChange, menuOpen]);
  const open = useCallback((request: CardMenuRequest) => {
    request.anchor.current?.measure((_x, _y, cardWidth, cardHeight, pageX, pageY) => {
      root.current?.measure((_rootX, _rootY, rootWidth, rootHeight, rootPageX, rootPageY) => {
        if (cardWidth <= 0 || cardHeight <= 0 || rootWidth <= 0 || rootHeight <= 0) return;
        triggerHaptic('impact');
        setMenu({ request, sequence: ++sequence.current, frame: { width: rootWidth, height: rootHeight },
          insets: hostInsets(safeArea, { width, height }, { x: rootPageX, y: rootPageY, width: rootWidth, height: rootHeight }),
          anchor: { x: pageX - rootPageX, y: pageY - rootPageY, width: cardWidth, height: cardHeight } });
      });
    });
  }, [safeArea, width, height]);
  const closed = useCallback(() => setMenu(null), []);
  return <CardMenuContext.Provider value={open}>
    <CardMenuOpenContext.Provider value={menuOpen}>
      <View ref={root} collapsable={false} style={styles.host}>
        <BlurTargetView ref={blurTarget} style={styles.host} importantForAccessibility={menu ? 'no-hide-descendants' : 'auto'}>{children}</BlurTargetView>
        {menu && <AndroidCardMenu key={menu.sequence} {...menu} blurTarget={blurTarget} onClosed={closed} />}
      </View>
    </CardMenuOpenContext.Provider>
  </CardMenuContext.Provider>;
}

function AndroidCardMenu({ request, anchor, frame, insets, blurTarget, onClosed }: OpenMenu & { blurTarget: RefObject<View | null>; onClosed: () => void }) {
  const { colorScheme } = useColorScheme();
  const appearance = colorScheme ?? 'light';
  const theme = THEME[appearance];
  const dark = appearance === 'dark';
  const { fontScale } = useWindowDimensions();
  const reduceMotion = useReducedMotion();
  const canBlur = Number(Platform.Version) >= 31;
  const reveal = useSharedValue(0);
  const closing = useRef(false);
  const metrics = cardMenuMetrics(request.actions, fontScale);
  const layout = cardMenuLayout({ frame, insets, anchor, menuWidth: metrics.width, menuHeight: metrics.height, rtl: I18nManager.isRTL });
  const lift = layout.previewY - anchor.y;
  useAndroidBackPreviewBlocked(true);
  useEffect(() => {
    reveal.set(reduceMotion ? 1 : withTiming(1, { duration: 190, easing: menuEase }));
  }, [reduceMotion, reveal]);
  const close = useCallback(() => {
    if (closing.current) return false;
    closing.current = true;
    if (reduceMotion) onClosed();
    else reveal.set(withTiming(0, { duration: 130, easing: menuEase }, finished => { if (finished) scheduleOnRN(onClosed); }));
    return true;
  }, [onClosed, reduceMotion, reveal]);
  useEffect(() => {
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => { close(); return true; });
    return () => subscription.remove();
  }, [close]);
  const backdropStyle = useAnimatedStyle(() => ({ opacity: reveal.get() }));
  const previewStyle = useAnimatedStyle(() => {
    const progress = reveal.get();
    return { transform: [{ translateY: lift * progress }, { scale: reduceMotion ? 1 : 1 + 0.03 * progress }] };
  });
  const menuStyle = useAnimatedStyle(() => {
    const progress = reveal.get();
    return { opacity: progress, transform: [{ scale: reduceMotion ? 1 : 0.94 + 0.06 * progress }] };
  });
  const originX = Math.min(Math.max(anchor.x + anchor.width / 2 - layout.menuLeft, 0), layout.menuWidth);
  return <View style={styles.overlay}>
    {/* Dim the page like iOS rather than blur it. The menu surface keeps its frosted material. */}
    <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, { backgroundColor: dark ? '#0000008c' : '#00000059' }, backdropStyle]} />
    <Pressable accessibilityRole="button" accessibilityLabel="Dismiss actions" onPress={close} style={StyleSheet.absoluteFill} />
    <Animated.View pointerEvents="none" importantForAccessibility="no-hide-descendants"
      style={[styles.preview, { left: anchor.x, top: anchor.y, width: anchor.width, height: anchor.height }, previewStyle]}>
      {request.preview}
    </Animated.View>
    <Animated.View accessibilityViewIsModal accessibilityLabel={`Actions for ${request.label}`} onAccessibilityEscape={close}
      style={[styles.menu, { left: layout.menuLeft, top: layout.menuTop, width: layout.menuWidth, maxHeight: layout.maxHeight,
        // The string form rejects fractional pixels, so pass numbers.
        transformOrigin: [originX, layout.opensBelow ? 0 : '100%', 0] }, !canBlur && { backgroundColor: theme.popover }, menuStyle]}>
      {canBlur && <View pointerEvents="none" style={styles.blur}>
        <BlurView blurTarget={blurTarget} blurMethod="dimezisBlurViewSdk31Plus" tint={appearance} intensity={45} style={StyleSheet.absoluteFill} />
        <View style={[StyleSheet.absoluteFill, { backgroundColor: dark ? '#171717cc' : '#ffffffcc' }]} />
      </View>}
      <ScrollView bounces={false} style={{ maxHeight: layout.maxHeight }} contentContainerStyle={{ padding: CARD_MENU_PADDING }}
        showsVerticalScrollIndicator={metrics.height > layout.maxHeight}>
        {request.actions.map(action => {
          const color = action.destructive ? theme.destructive : theme.foreground;
          return <Pressable key={action.id} accessibilityRole="button" accessibilityLabel={action.subtitle ? `${action.label}, ${action.subtitle}` : action.label}
            android_ripple={androidButtonRipple(Platform.OS, dark)} onPress={() => { if (!close()) return; action.run(); }}
            style={[styles.row, { minHeight: metrics.rowHeight(action) }]}>
            <Icon as={ICONS[action.id]} size={20} color={color} />
            <View style={styles.rowText}>
              <Text style={[styles.label, { color }]}>{action.label}</Text>
              {!!action.subtitle && <Text style={[styles.subtitle, { color: theme.mutedForeground }]}>{action.subtitle}</Text>}
            </View>
          </Pressable>;
        })}
      </ScrollView>
      <View pointerEvents="none" style={[styles.outline, { borderColor: theme.border }]} />
    </Animated.View>
  </View>;
}

const styles = StyleSheet.create({
  host: { flex: 1 },
  overlay: { ...StyleSheet.absoluteFill, zIndex: 30, direction: 'ltr' },
  preview: { position: 'absolute', transformOrigin: 'center' },
  menu: { position: 'absolute', borderRadius: MENU_RADIUS, boxShadow: '0 6px 20px rgba(0, 0, 0, 0.24)', direction: I18nManager.isRTL ? 'rtl' : 'ltr' },
  blur: { ...StyleSheet.absoluteFill, borderRadius: MENU_RADIUS, overflow: 'hidden' },
  row: { flexDirection: 'row', alignItems: 'center', gap: 12, paddingHorizontal: 12, paddingVertical: 8, borderRadius: ROW_RADIUS, overflow: 'hidden' },
  rowText: { flex: 1, gap: 2 },
  label: { fontSize: 15, lineHeight: 20 },
  subtitle: { fontSize: 13, lineHeight: 18 },
  outline: { ...StyleSheet.absoluteFill, borderRadius: MENU_RADIUS, borderWidth: StyleSheet.hairlineWidth },
  previewPanel: { padding: CARD_PREVIEW_PADDING },
  previewArtwork: { borderRadius: 10, borderCurve: 'continuous', overflow: 'hidden', marginBottom: 10 },
  previewTitle: { marginBottom: 2 },
});
