import { requireOptionalNativeModule } from 'expo';
import { useEffect, useId } from 'react';
import { Platform } from 'react-native';

// SDK 56's generated Android inline provider registers the Kotlin class
// name, which takes precedence over the Name() in ModuleDefinition.
const predictiveBack = Platform.OS === 'android' && Number(Platform.Version) >= 34
  ? requireOptionalNativeModule<{
    start(): Promise<void>;
    setSheetOpen(id: string, open: boolean): Promise<void>;
  }>('NavigatorPredictiveBackModule')
  : null;

export function useAndroidPredictiveBack() {
  useEffect(() => {
    if (Platform.OS === 'android' && Number(Platform.Version) >= 34 && !predictiveBack) {
      // Expo Go and older development packages cannot load our inline module.
      if (__DEV__) console.info('Navigator predictive back requires a current Android development build');
      return;
    }
    void predictiveBack?.start().catch(error => console.warn('Could not start Android predictive back', error));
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
