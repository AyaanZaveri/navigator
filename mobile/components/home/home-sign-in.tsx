import { JellyfinSignIn } from '@/components/details/jellyfin-sign-in';
import { SignInDialog } from '@/components/details/sign-in-dialog';
import { TabScreensBlurTarget } from '@/components/effects/android-blur-material';
import { FloatingSheet } from '@/components/ui/floating-sheet';
import { signInPresentation, signInSheetLayout } from '@/lib/stream-sheet';
import { useViewport } from '@/lib/viewport';
import type { BottomSheetModal } from '@gorhom/bottom-sheet';
import AsyncStorage from '@react-native-async-storage/async-storage';
import { useContext, useEffect, useRef } from 'react';
import { BackHandler } from 'react-native';

const OFFERED_KEY = 'navigator.jellyfin-sign-in-offered';

/** Opens the sign-in drawer by itself once per install, the first time a
 * signed-out person reaches Home. After that, only Play and Settings open it,
 * so it never nags. */
export function useFirstLaunchSignIn(signedOut: boolean, focused: boolean, open: () => void) {
  const checked = useRef(false);
  useEffect(() => {
    if (!signedOut || !focused || checked.current) return;
    checked.current = true;
    let cancelled = false;
    void AsyncStorage.getItem(OFFERED_KEY).then(offered => {
      if (cancelled || offered) return;
      void AsyncStorage.setItem(OFFERED_KEY, '1');
      open();
    }).catch(() => {});
    // If Home loses focus before the read returns, try again on the next visit.
    return () => { cancelled = true; checked.current = false; };
  }, [signedOut, focused, open]);
}

/** The same Jellyfin form as Play: a drawer on phones, a dialog in wide windows. */
export function HomeSignInSheet({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { width, height, insets } = useViewport();
  const sheet = useRef<BottomSheetModal>(null);
  // The Android tab screens, blurred behind the drawer. iOS has no target.
  const blurTarget = useContext(TabScreensBlurTarget) ?? undefined;
  const dialog = signInPresentation(width, insets) === 'dialog';
  useEffect(() => {
    if (open && !dialog) sheet.current?.present();
  }, [open, dialog]);
  useEffect(() => {
    if (!open) return;
    const sub = BackHandler.addEventListener('hardwareBackPress', () => { close(); return true; });
    return () => sub.remove();
  });
  const close = () => {
    if (dialog) onClose();
    else sheet.current?.dismiss();
  };
  if (!open) return null;
  const form = <JellyfinSignIn onClose={close} onSuccess={close} presentation={dialog ? 'dialog' : 'sheet'} />;
  if (dialog) return <SignInDialog visible onClose={onClose}>{form}</SignInDialog>;
  return <FloatingSheet ref={sheet} layout={signInSheetLayout(width, height, insets)} onDismiss={onClose}
    contentSized blurTarget={blurTarget} legibleGlass keyboardClearance={8}
    keyboardBehavior="interactive" keyboardBlurBehavior="restore" enableBlurKeyboardOnGesture>
    {form}
  </FloatingSheet>;
}
