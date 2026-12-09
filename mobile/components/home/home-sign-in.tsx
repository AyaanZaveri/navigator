import { JellyfinMark } from '@/components/details/jellyfin-mark';
import { JellyfinSignIn } from '@/components/details/jellyfin-sign-in';
import { SignInDialog } from '@/components/details/sign-in-dialog';
import { Button } from '@/components/ui/button';
import { FloatingSheet } from '@/components/ui/floating-sheet';
import { Text } from '@/components/ui/text';
import { signInPresentation, signInSheetLayout } from '@/lib/stream-sheet';
import { THEME } from '@/lib/theme';
import { useViewport } from '@/lib/viewport';
import type { BottomSheetModal } from '@gorhom/bottom-sheet';
import AsyncStorage from '@react-native-async-storage/async-storage';
import { useColorScheme } from 'nativewind';
import { useEffect, useRef } from 'react';
import { BackHandler, View } from 'react-native';

const OFFERED_KEY = 'navigator.jellyfin-sign-in-offered';

/** Opens the sign-in drawer by itself once per install, the first time a
 * signed-out person reaches Home. After that, only the Home card and Play
 * open it, so it never nags. */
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

/** Sits where Continue Watching appears once signed in. */
export function HomeSignInCard({ onSignIn }: { onSignIn: () => void }) {
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  return <View testID="home-sign-in-card" className="mx-4 flex-row items-center gap-3 rounded-[20px] bg-card py-3 pe-3 ps-4" style={{ borderCurve: 'continuous' }}>
    <JellyfinMark size={28} color={theme.foreground} />
    <Text className="min-w-0 flex-1 text-[17px] leading-[22px] font-nav-semibold">Watch from Jellyfin</Text>
    <Button testID="home-sign-in" className="rounded-full" size="compact" haptic="selection" onPress={onSignIn}>
      <Text className="text-[15px] font-nav-semibold">Sign in</Text>
    </Button>
  </View>;
}

/** The same Jellyfin form as Play: a drawer on phones, a dialog in wide windows. */
export function HomeSignInSheet({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { width, height, insets } = useViewport();
  const sheet = useRef<BottomSheetModal>(null);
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
    contentSized legibleGlass keyboardClearance={8}
    keyboardBehavior="interactive" keyboardBlurBehavior="restore" android_keyboardInputMode="adjustPan" enableBlurKeyboardOnGesture>
    {form}
  </FloatingSheet>;
}
