import { SAFE_AREA_SETTLE_MS, safeAreaUpdate, type SafeAreaGeometry } from '@/lib/safe-area-pairing';
import { createContext, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { Dimensions, PixelRatio } from 'react-native';
import { useSafeAreaFrame, useSafeAreaInsets } from 'react-native-safe-area-context';

export type Viewport = {
  width: number;
  height: number;
  insets: SafeAreaGeometry['insets'];
  fontScale: number;
};

const ViewportContext = createContext<Viewport | null>(null);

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
 * commit. The early window size event no longer renders anything. */
export function ViewportProvider({ children }: { children: ReactNode }) {
  const frame = useSafeAreaFrame();
  const insets = useSafeAreaInsets();
  const next = { frame, insets };
  const [presented, setPresented] = useState<SafeAreaGeometry>(next);
  const update = safeAreaUpdate(presented, next);
  // Apply a matching pair in this render, so the viewport changes in the
  // same commit as any component that reads the insets directly.
  if (update === 'apply') setPresented(next);
  useEffect(() => {
    if (update !== 'wait') return;
    const timer = setTimeout(() => setPresented({ frame, insets }), SAFE_AREA_SETTLE_MS);
    return () => clearTimeout(timer);
  }, [update, frame, insets]);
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
