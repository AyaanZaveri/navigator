import { SignInDialog } from './sign-in-dialog';
import { StreamSignIn } from './stream-sign-in';
import { StreamTabletSheet } from './stream-tablet-sheet';
import { StreamResultsScreen } from './stream-results-screen';
import type { StreamIdentity } from '@/lib/stream-screen';
import { Button } from '@/components/ui/button';
import { FloatingSheet } from '@/components/ui/floating-sheet';
import { Text } from '@/components/ui/text';
import { useAndroidBackPreviewBlocked } from '@/lib/android-predictive-back';
import { emptyStreamSnapshot } from '@/lib/stream-api';
import { stremioStreams } from '@/lib/stream-session';
import type { StreamPlayback, StreamTarget } from '@/lib/stream-selection';
import { signInPresentation, signInSheetLayout } from '@/lib/stream-sheet';
import { THEME } from '@/lib/theme';
import { BottomSheetModal, BottomSheetScrollView } from '@gorhom/bottom-sheet';
import { useColorScheme } from 'nativewind';
import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { ActivityIndicator, BackHandler, Keyboard, Platform, ScrollView, StyleSheet, useWindowDimensions } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

type StreamSelectorProps = {
  target: StreamTarget;
  episodeLabel?: string;
  identity: StreamIdentity;
  onScreenVisibilityChange: (visible: boolean) => void;
  onSelect: (playback: StreamPlayback) => void;
};

/** Mount only on a playback request. Each request owns its immutable target
 * and the selector's account/discovery lifecycle, including repeated taps. */
export function StreamSelector({ target, episodeLabel, identity, onScreenVisibilityChange, onSelect }: StreamSelectorProps) {
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const { width, height } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const sheet = useRef<BottomSheetModal>(null);
  const discoveryRequest = useRef<AbortController | null>(null);
  const authRequest = useRef<AbortController | null>(null);
  const visible = useRef(false);
  const [open, setOpen] = useState(true);
  const preferredPresentation = signInPresentation(width, insets);
  const [accountPresentation, setAccountPresentation] = useState<'sheet' | 'dialog'>(preferredPresentation);
  const [tabletClosing, setTabletClosing] = useState(false);
  const [snapshot, setSnapshot] = useState(emptyStreamSnapshot);
  const [retry, setRetry] = useState(0);
  const pendingPlayback = useRef<StreamPlayback | null>(null);
  const [authError, setAuthError] = useState<string | null>(null);
  const [authPending, setAuthPending] = useState(false);
  const targetId = target.id;
  const targetType = target.type;
  const targetSeason = target.type === 'series' ? target.season : undefined;
  const targetEpisode = target.type === 'series' ? target.episode : undefined;
  const tabletSheet = Platform.OS === 'ios' && Platform.isPad && accountPresentation === 'dialog';
  const accountDialog = accountPresentation === 'dialog' && snapshot.signedIn !== true && !visible.current;
  const ready = snapshot.signedIn !== null || snapshot.complete;
  const screenVisible = open && snapshot.signedIn === true;
  useAndroidBackPreviewBlocked(open && !screenVisible);
  useLayoutEffect(() => {
    onScreenVisibilityChange(screenVisible);
    return () => onScreenVisibilityChange(false);
  }, [screenVisible, onScreenVisibilityChange]);

  const reload = useCallback(() => {
    discoveryRequest.current?.abort();
    setSnapshot(previous => ({ ...emptyStreamSnapshot(), signedIn: previous.signedIn }));
    setRetry(value => value + 1);
  }, []);
  const cancelRequests = useCallback(() => {
    discoveryRequest.current?.abort();
    authRequest.current?.abort();
    authRequest.current = null;
  }, []);
  const dismissed = useCallback(() => {
    visible.current = false;
    cancelRequests();
    Keyboard.dismiss();
    setOpen(false);
    setAccountPresentation('sheet');
    setTabletClosing(false);
    setAuthPending(false);
    setAuthError(null);
    setSnapshot(emptyStreamSnapshot());
    const playback = pendingPlayback.current;
    pendingPlayback.current = null;
    if (playback) onSelect(playback);
  }, [cancelRequests, onSelect]);
  const close = useCallback(() => {
    cancelRequests();
    Keyboard.dismiss();
    if (screenVisible) dismissed();
    else if (tabletSheet && open && ready) setTabletClosing(true);
    else if (visible.current) sheet.current?.dismiss();
    else dismissed();
  }, [cancelRequests, dismissed, open, ready, tabletSheet, screenVisible]);

  useEffect(() => {
    if (!open) return;
    const controller = new AbortController();
    discoveryRequest.current = controller;
    const requestTarget: StreamTarget = targetType === 'series'
      ? { id: targetId, type: targetType, season: targetSeason!, episode: targetEpisode! }
      : { id: targetId, type: targetType };
    void stremioStreams.loadStreamSnapshot(requestTarget, controller.signal,
      result => { if (!controller.signal.aborted) setSnapshot(result); }).catch(() => {
      if (!controller.signal.aborted) setSnapshot({ ...emptyStreamSnapshot(), complete: true, error: 'Could not load streams. Try again.' });
    });
    return () => {
      controller.abort();
      if (discoveryRequest.current === controller) discoveryRequest.current = null;
    };
  }, [open, retry, targetId, targetType, targetSeason, targetEpisode]);
  useEffect(() => {
    // Resolve the local account state before showing the account form or stream screen. A guest
    // never sees the stream header while SecureStore is loading.
    if (screenVisible) { visible.current = false; return; }
    if (!open || !ready || tabletSheet || accountDialog || visible.current || !sheet.current) return;
    visible.current = true;
    sheet.current.present();
  }, [open, ready, tabletSheet, accountDialog, screenVisible]);
  useEffect(() => cancelRequests, [cancelRequests]);
  useEffect(() => {
    if (!open || screenVisible) return;
    const sub = BackHandler.addEventListener('hardwareBackPress', () => {
      close();
      return true;
    });
    return () => sub.remove();
  }, [open, screenVisible, close]);

  const signOut = async () => {
    if (authRequest.current) return;
    const controller = new AbortController();
    authRequest.current = controller;
    setAuthPending(true);
    setAuthError(null);
    Keyboard.dismiss();
    try {
      await stremioStreams.signOut(controller.signal);
      if (!controller.signal.aborted) close();
    } catch (error) {
      if (!controller.signal.aborted) setAuthError(error instanceof Error ? error.message : 'Could not update your account. Try again.');
    } finally {
      if (authRequest.current === controller) {
        authRequest.current = null;
        setAuthPending(false);
      }
    }
  };

  const select = (playback: StreamPlayback) => {
    if (pendingPlayback.current || !open) return;
    pendingPlayback.current = playback;
    close();
  };
  const tabletProps = { visible: open && ready, closing: tabletClosing, width, onClose: close, onDismiss: dismissed };

  if (!open) return null;
  if (snapshot.signedIn !== true) {
    const AccountScrollView = accountDialog ? ScrollView : BottomSheetScrollView;
    const account = snapshot.signedIn === false ? <StreamSignIn onClose={close} onSuccess={close} presentation={accountDialog ? 'dialog' : 'sheet'} /> : (
      <AccountScrollView accessibilityViewIsModal accessible={false} onAccessibilityEscape={close} contentContainerStyle={styles.body}>
        {snapshot.complete ? <>
          <Text accessibilityRole="alert" variant="muted">{snapshot.error ?? 'Could not open sign-in. Try again.'}</Text>
          <Button variant="secondary" onPress={reload}><Text>Try again</Text></Button>
        </> : <ActivityIndicator color={theme.mutedForeground} accessibilityLabel="Checking account" />}
      </AccountScrollView>
    );
    if (tabletSheet) return <StreamTabletSheet {...tabletProps}>{account}</StreamTabletSheet>;
    if (accountDialog) return <SignInDialog visible={open && ready} onClose={close}>{account}</SignInDialog>;
    // The edge-to-edge Android portal keeps its full height. Let Gorhom lift
    // the compact form above the IME rather than assuming the portal resized.
    return <FloatingSheet ref={sheet} layout={signInSheetLayout(width, height, insets)}
      onDismiss={dismissed} contentSized solidSurface keyboardClearance={8}
      keyboardBehavior="interactive" keyboardBlurBehavior="restore" android_keyboardInputMode="adjustPan" enableBlurKeyboardOnGesture>
      {account}
    </FloatingSheet>;
  }

  return <StreamResultsScreen identity={identity} episodeLabel={episodeLabel} snapshot={snapshot}
    onClose={close} onSelect={select} onRetry={reload} onSignOut={() => void signOut()}
    authPending={authPending} authError={authError} />;
}

const styles = StyleSheet.create({
  body: { paddingHorizontal: 16, paddingBottom: 16, gap: 8 },
});
