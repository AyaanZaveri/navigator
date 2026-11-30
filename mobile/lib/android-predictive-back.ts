import { requireOptionalNativeModule } from 'expo';
import { useCallback, useEffect, useId, useLayoutEffect, useRef } from 'react';
import { findNodeHandle, Platform, View } from 'react-native';
import { usePathname } from 'expo-router';

// SDK 56's generated Android inline provider registers the Kotlin class
// name, which takes precedence over the Name() in ModuleDefinition.
const navigationModule = Platform.OS === 'android'
  ? requireOptionalNativeModule<{
    start(): Promise<void>;
    setSheetOpen(id: string, open: boolean): Promise<void>;
    setRootHome?(eligible: boolean): Promise<void>;
    setOverlayTarget?(id: string, tag: number | null): Promise<void>;
  }>('NavigatorPredictiveBackModule')
  : null;
const predictiveBack = Platform.OS === 'android' && Number(Platform.Version) >= 34 ? navigationModule : null;

export function useAndroidPredictiveBack() {
  const pathname = usePathname();
  useLayoutEffect(() => {
    void predictiveBack?.setRootHome?.(pathname === '/').catch(error => console.warn('Could not update root Android Back handling', error));
  }, [pathname]);
  useEffect(() => {
    if (Platform.OS === 'android' && !navigationModule) {
      // Expo Go and older development packages cannot load our inline module.
      if (__DEV__) console.info('Navigator native navigation transitions require a current Android development build');
      return;
    }
    void navigationModule?.start().catch(error => console.warn('Could not start Android native navigation', error));
  }, []);
}

export function useAndroidBackPreviewBlocked(open: boolean) {
  const id = useId();
  useEffect(() => {
    if (!open || !predictiveBack) return;
    const setOpen = (value: boolean) => {
      void predictiveBack.setSheetOpen(id, value).catch(error => console.warn('Could not update Android back handling', error));
    };
    setOpen(true);
    return () => setOpen(false);
  }, [id, open]);
}

/** Give same-window streams their own native preview instead of popping the title.
 * A filter pane still owns Back, but has no retained destination view to reveal. */
export function useAndroidStreamBackPreview(focused: boolean, filterPane: boolean) {
  const id = useId();
  const ref = useRef<View>(null);
  const setTarget = useCallback((tag: number | null) => {
    if (!predictiveBack) return;
    // Older APKs can still close streams using their ordinary Back handling.
    const operation = predictiveBack.setOverlayTarget
      ? predictiveBack.setOverlayTarget(id, tag)
      : predictiveBack.setSheetOpen(id, tag !== null);
    void operation.catch(error => console.warn('Could not update stream Back handling', error));
  }, [id]);
  useLayoutEffect(() => {
    setTarget(focused ? (filterPane ? 0 : findNodeHandle(ref.current) ?? 0) : null);
  }, [focused, filterPane, setTarget]);
  // Changing panes updates the registration atomically. Only unmount releases it.
  useLayoutEffect(() => () => setTarget(null), [setTarget]);
  return ref;
}
