import { SignInDialog } from './sign-in-dialog';
import { useViewport } from '@/lib/viewport';
import { StreamSignIn } from './stream-sign-in';
import { StreamTabletSheet } from './stream-tablet-sheet';
import { StreamPageTransition, type StreamDismissGeometry } from './stream-page-transition';
import { StreamResultsScreen } from './stream-results-screen';
import { presentStreamSnapshot, type StreamIdentity } from '@/lib/stream-screen';
import { Button } from '@/components/ui/button';
import { FloatingSheet } from '@/components/ui/floating-sheet';
import { Text } from '@/components/ui/text';
import { useAndroidBackPreviewBlocked } from '@/lib/android-predictive-back';
import { emptyStreamSnapshot } from '@/lib/stream-api';
import { accountStatusKey, mediaSource } from '@/lib/media-source';
import { isStoreBuild } from '@/lib/distribution';
import { JellyfinSignIn } from '@/components/details/jellyfin-sign-in';
import type { StreamPlayback, StreamSnapshot, StreamTarget } from '@/lib/stream-selection';
import { signInPresentation, signInSheetLayout } from '@/lib/stream-sheet';
import { THEME } from '@/lib/theme';
import { BottomSheetModal, BottomSheetScrollView } from '@gorhom/bottom-sheet';
import { useQueryClient } from '@tanstack/react-query';
import { useColorScheme } from 'nativewind';
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type RefObject } from 'react';
import { ActivityIndicator, BackHandler, Keyboard, Platform, ScrollView, StyleSheet, View } from 'react-native';
import { useAnimatedRef, useSharedValue } from 'react-native-reanimated';

type StreamSelectorProps = {
  target: StreamTarget;
  episodeLabel?: string;
  identity: StreamIdentity;
  onScreenVisibilityChange: (visible: boolean) => void;
  /** Return a promise to keep the stream screen in place until the playback
   * surface covers the page, so the title does not show between them. */
  onSelect: (playback: StreamPlayback) => void | Promise<void>;
  animateEntrance: boolean;
  /** The page behind the sign-in sheet, for the Android blur. */
  blurTarget?: RefObject<View | null>;
};

/** Mount only on a playback request. Each request owns its immutable target
 * and the selector's account/discovery lifecycle, including repeated taps. */
export function StreamSelector({ target, episodeLabel, identity, onScreenVisibilityChange, onSelect, animateEntrance, blurTarget }: StreamSelectorProps) {
  const client = useQueryClient();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const { width, height, insets } = useViewport();
  const dragScrollY = useSharedValue(0);
  const dragIdentityRight = useSharedValue(0);
  const dragFilterPane = useSharedValue(false);
  const providerRail = useAnimatedRef<View>();
  const providerRailOverflows = useSharedValue(false);
  const dismissGeometry: StreamDismissGeometry = { scrollY: dragScrollY, identityRight: dragIdentityRight, filterPane: dragFilterPane, providerRail, providerRailOverflows };
  const sheet = useRef<BottomSheetModal>(null);
  const discoveryRequest = useRef<AbortController | null>(null);
  const refreshBaseline = useRef<StreamSnapshot | undefined>(undefined);
  const visible = useRef(false);
  const [open, setOpen] = useState(true);
  const [screenClosing, setScreenClosing] = useState(false);
  const closingScreen = useRef(false);
  const completedDismissal = useRef(false);
  /** Set when sign-in succeeds. The sign-in sheet closes first, then the streams open. */
  const showStreamsAfterSignIn = useRef(false);
  const preferredPresentation = signInPresentation(width, insets);
  const [accountPresentation, setAccountPresentation] = useState<'sheet' | 'dialog'>(preferredPresentation);
  const [tabletClosing, setTabletClosing] = useState(false);
  // A confirmed cached account can present an empty loading screen immediately.
  // Discovery still reads the current secure session and verifies the account;
  // no previous stream URL, account data or authorization is reused here.
  const [snapshot, setSnapshot] = useState(() => emptyStreamSnapshot(client.getQueryData<boolean>(accountStatusKey) === true));
  const [retry, setRetry] = useState(0);
  const pendingPlayback = useRef<StreamPlayback | null>(null);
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
    refreshBaseline.current = snapshot.signedIn === true && snapshot.streams.length ? snapshot : undefined;
    setSnapshot(previous => ({ ...previous, complete: false, error: undefined }));
    setRetry(value => value + 1);
  }, [snapshot]);
  const cancelRequests = useCallback(() => {
    discoveryRequest.current?.abort();
    refreshBaseline.current = undefined;
  }, []);
  const dismissed = useCallback(() => {
    if (completedDismissal.current) return;
    if (showStreamsAfterSignIn.current) {
      showStreamsAfterSignIn.current = false;
      visible.current = false;
      setTabletClosing(false);
      setSnapshot(emptyStreamSnapshot(true));
      setRetry(value => value + 1);
      return;
    }
    completedDismissal.current = true;
    visible.current = false;
    cancelRequests();
    Keyboard.dismiss();
    const finish = () => {
      setOpen(false);
      setAccountPresentation('sheet');
      setTabletClosing(false);
      setSnapshot(emptyStreamSnapshot());
    };
    const playback = pendingPlayback.current;
    pendingPlayback.current = null;
    const handoff = playback ? onSelect(playback) : undefined;
    if (handoff) void handoff.finally(finish);
    else finish();
  }, [cancelRequests, onSelect]);
  const close = useCallback(() => {
    if (closingScreen.current || completedDismissal.current) return;
    cancelRequests();
    Keyboard.dismiss();
    if (screenVisible) {
      // Playback takes over the whole window. Only returning to the retained
      // title needs the reverse page animation.
      if (pendingPlayback.current) dismissed();
      else {
        closingScreen.current = true;
        setScreenClosing(true);
      }
    }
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
    const publish = (result: StreamSnapshot) => {
      if (controller.signal.aborted) return;
      setSnapshot(presentStreamSnapshot(result, refreshBaseline.current));
      if (result.signedIn !== null && client.getQueryData(accountStatusKey) !== result.signedIn) {
        client.setQueryData(accountStatusKey, result.signedIn);
      }
      if (result.complete) refreshBaseline.current = undefined;
    };
    void mediaSource.loadStreamSnapshot(requestTarget, controller.signal, publish).catch(() => {
      publish({ ...emptyStreamSnapshot(), complete: true, error: 'Could not load streams.' });
    });
    return () => {
      controller.abort();
      if (discoveryRequest.current === controller) discoveryRequest.current = null;
    };
  }, [client, open, retry, targetId, targetType, targetSeason, targetEpisode]);
  useEffect(() => {
    // With an unknown account, resolve the local state before showing the
    // account form or streams. A previously confirmed account can show loading.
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

  const signedIn = useCallback(() => {
    showStreamsAfterSignIn.current = true;
    close();
  }, [close]);

  const select = useCallback((playback: StreamPlayback) => {
    if (pendingPlayback.current || closingScreen.current || completedDismissal.current || !open) return;
    pendingPlayback.current = playback;
    close();
  }, [open, close]);
  const tabletProps = { visible: open && ready, closing: tabletClosing, width, onClose: close, onDismiss: dismissed };

  if (!open) return null;
  if (snapshot.signedIn !== true) {
    const AccountScrollView = accountDialog ? ScrollView : BottomSheetScrollView;
    const account = snapshot.signedIn === false ? (isStoreBuild
      ? <JellyfinSignIn onClose={close} onSuccess={signedIn} presentation={accountDialog ? 'dialog' : 'sheet'} />
      : <StreamSignIn onClose={close} onSuccess={close} presentation={accountDialog ? 'dialog' : 'sheet'} />) : (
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
      onDismiss={dismissed} contentSized blurTarget={blurTarget} solidSurface={!isStoreBuild} legibleGlass keyboardClearance={8}
      keyboardBehavior="interactive" keyboardBlurBehavior="restore" android_keyboardInputMode="adjustPan" enableBlurKeyboardOnGesture>
      {account}
    </FloatingSheet>;
  }

  return <StreamPageTransition animateEntrance={animateEntrance} closing={screenClosing} onDismissed={dismissed} onRequestClose={close} geometry={dismissGeometry}>
    <StreamResultsScreen dismissGeometry={dismissGeometry} identity={identity} episodeLabel={episodeLabel} snapshot={snapshot}
      onClose={close} onSelect={select} onRetry={reload} />
  </StreamPageTransition>;
}

const styles = StyleSheet.create({
  body: { paddingHorizontal: 16, paddingBottom: 16, gap: 8 },
});
