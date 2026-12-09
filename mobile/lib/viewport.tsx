import { orientationOf, pairSafeArea, PREDICTED_INSETS_MS, SAFE_AREA_SETTLE_MS, type LearnedInsets, type SafeAreaGeometry, type SafeAreaPairing } from '@/lib/safe-area-pairing';
import { createContext, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Dimensions, PixelRatio, Platform } from 'react-native';
import { useSafeAreaFrame, useSafeAreaInsets } from 'react-native-safe-area-context';

export type Viewport = {
  width: number;
  height: number;
  insets: SafeAreaGeometry['insets'];
  fontScale: number;
};

const ViewportContext = createContext<Viewport | null>(null);

// An iPad has the same safe area insets in both orientations.
const FIXED_INSETS = Platform.OS === 'ios' && Platform.isPad;

/** The window size and safe area insets that the app lays out against.
 *
 * During a rotation, React Native reports the new window size first. The safe
 * area insets arrive in a separate event up to a second later, and on iOS the
 * safe area frame can also turn one event before its insets. A layout that
 * reads the window size and the insets separately renders an intermediate
 * layout that is wrong for both orientations, then renders again. Each
 * render resizes every card and redraws the artwork.
 *
 * Present the safe area frame and insets only as a matching pair, from one
 * provider, so every screen changes once per rotation and in the same
 * commit. When the insets of the new orientation are known, present the pair
 * at once instead of waiting for iOS to report them. See `pairSafeArea`. */
export function ViewportProvider({ children }: { children: ReactNode }) {
  const safeAreaFrame = useSafeAreaFrame();
  const windowSize = useWindowSize();
  // On iPad, take the frame from the window. The window reports its new size
  // as UIKit starts the rotation; the safe area frame follows about 300 ms
  // later, after React Native resizes its native views, which moved the
  // layout past the end of the rotation animation.
  const frame = FIXED_INSETS ? windowSize : safeAreaFrame;
  const insets = useSafeAreaInsets();
  const next = { frame, insets };
  const learned = useRef<LearnedInsets>({});
  const [pairing, setPairing] = useState<SafeAreaPairing>(() => ({ presented: next }));
  const { pairing: paired, wait } = pairSafeArea(pairing, next, learned.current, FIXED_INSETS);
  // Apply a pair in this render, so the viewport changes in the same commit
  // as any component that reads the insets directly.
  if (paired !== pairing) setPairing(paired);
  const { presented, stale } = paired;
  useEffect(() => {
    // With no known insets for the new orientation, wait for iOS to report
    // them. A display whose insets never change applies the frame after a delay.
    if (wait) {
      const timer = setTimeout(() => setPairing({ presented: { frame, insets } }), SAFE_AREA_SETTLE_MS);
      return () => clearTimeout(timer);
    }
    // A prediction that iOS never confirms gives way to the reported insets.
    if (stale) {
      const timer = setTimeout(() => setPairing({ presented: { frame, insets } }), PREDICTED_INSETS_MS);
      return () => clearTimeout(timer);
    }
  }, [wait, stale, frame, insets]);
  useEffect(() => {
    // Only reported insets teach the next prediction.
    if (!stale) learned.current[orientationOf(presented.frame)] = presented.insets;
  }, [presented, stale]);
  const fontScale = useFontScale();
  const value = useMemo<Viewport>(() => ({
    width: presented.frame.width,
    height: presented.frame.height,
    insets: presented.insets,
    fontScale,
  }), [presented, fontScale]);
  return <ViewportContext.Provider value={value}>{children}</ViewportContext.Provider>;
}

export function useViewport(): Viewport {
  const viewport = useContext(ViewportContext);
  if (!viewport) throw new Error('useViewport must be used inside ViewportProvider');
  return viewport;
}

/** The window size, from the event that iOS sends as a resize starts. */
function useWindowSize() {
  const [size, setSize] = useState(() => {
    const { width, height } = Dimensions.get('window');
    return { width, height };
  });
  useEffect(() => {
    if (!FIXED_INSETS) return;
    const subscription = Dimensions.addEventListener('change', ({ window }) => {
      setSize(current => current.width === window.width && current.height === window.height ? current : { width: window.width, height: window.height });
    });
    return () => subscription.remove();
  }, []);
  return size;
}

/** The text size setting. A window size change sets the same value again,
 * so React does not render. */
function useFontScale() {
  const [fontScale, setFontScale] = useState(() => PixelRatio.getFontScale());
  useEffect(() => {
    const subscription = Dimensions.addEventListener('change', ({ window }) => setFontScale(window.fontScale));
    return () => subscription.remove();
  }, []);
  return fontScale;
}
