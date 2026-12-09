import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Text } from '@/components/ui/text';
import { continueWatchingKey } from '@/lib/continue-watching';
import { jellyfinSessionKey } from '@/lib/jellyfin-queries';
import { jellyfinSource } from '@/lib/jellyfin-session';
import { accountStatusKey } from '@/lib/media-source';
import { THEME } from '@/lib/theme';
import { BottomSheetScrollView, BottomSheetTextInput } from '@gorhom/bottom-sheet';
import { useQueryClient } from '@tanstack/react-query';
import { useColorScheme } from 'nativewind';
import { useEffect, useRef, useState } from 'react';
import { AccessibilityInfo, Keyboard, ScrollView, StyleSheet, TextInput, View } from 'react-native';

type Presentation = 'sheet' | 'dialog' | 'page';

/** Signs in to a Jellyfin server with an address, a username and a password. */
export function JellyfinSignIn({ onClose, onSuccess, presentation }: { onClose?: () => void; onSuccess?: () => void; presentation: Presentation }) {
  const queryClient = useQueryClient();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const usernameInput = useRef<TextInput>(null);
  const passwordInput = useRef<TextInput>(null);
  const request = useRef<AbortController | null>(null);
  const [server, setServer] = useState('');
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (presentation !== 'page') AccessibilityInfo.announceForAccessibility('Sign in to Jellyfin');
    return () => { request.current?.abort(); };
  }, [presentation]);

  const close = () => { request.current?.abort(); onClose?.(); };
  const ready = !!server.trim() && !!username.trim();

  const signIn = async () => {
    if (request.current || !ready) return;
    const controller = new AbortController();
    request.current = controller;
    setPending(true);
    setError(null);
    Keyboard.dismiss();
    try {
      await jellyfinSource.signIn(server, username.trim(), password, controller.signal);
      if (controller.signal.aborted) return;
      queryClient.setQueryData(accountStatusKey, true);
      await queryClient.invalidateQueries({ queryKey: jellyfinSessionKey });
      void queryClient.invalidateQueries({ queryKey: continueWatchingKey });
      setPassword('');
      onSuccess?.();
    } catch (error) {
      if (!controller.signal.aborted) setError(error instanceof Error ? error.message : 'Could not sign in. Try again.');
    } finally {
      if (request.current === controller) {
        request.current = null;
        setPending(false);
      }
    }
  };

  const sheetInput = presentation === 'sheet';
  const field = (props: React.ComponentProps<typeof TextInput> & { inputRef?: React.RefObject<TextInput | null> }) => {
    const { inputRef, ...rest } = props;
    return sheetInput
      ? <BottomSheetTextInput ref={(input: unknown) => { if (inputRef) inputRef.current = input as TextInput | null; }} {...rest}
        style={[styles.sheetInput, { backgroundColor: theme.muted, color: theme.foreground }]} placeholderTextColor={theme.mutedForeground} />
      : <Input ref={inputRef} {...rest} />;
  };

  const body = <>
    {presentation !== 'page' && <View className="gap-1">
      <Text role="heading" className="text-xl font-nav-semibold">Sign in to Jellyfin</Text>
      <Text variant="muted">Play titles from your own Jellyfin server.</Text>
    </View>}
    <View className="gap-1.5">
      <Text className="text-sm font-nav-medium">Server address</Text>
      {field({
        testID: 'jellyfin-server', accessibilityLabel: 'Server address', autoCapitalize: 'none', autoCorrect: false,
        keyboardType: 'url', textContentType: 'URL', returnKeyType: 'next', submitBehavior: 'submit',
        onSubmitEditing: () => usernameInput.current?.focus(), value: server, editable: !pending, maxLength: 2048,
        onChangeText: value => { setServer(value); setError(null); }, placeholder: 'https://jellyfin.example.com',
      })}
      <Text variant="muted">Use the address you open Jellyfin with in a browser.</Text>
    </View>
    <View className="gap-1.5">
      <Text className="text-sm font-nav-medium">Username</Text>
      {field({
        testID: 'jellyfin-username', inputRef: usernameInput, accessibilityLabel: 'Username', autoCapitalize: 'none', autoCorrect: false,
        autoComplete: 'username', textContentType: 'username', returnKeyType: 'next', submitBehavior: 'submit',
        onSubmitEditing: () => passwordInput.current?.focus(), value: username, editable: !pending, maxLength: 256,
        onChangeText: value => { setUsername(value); setError(null); },
      })}
    </View>
    <View className="gap-1.5">
      <Text className="text-sm font-nav-medium">Password</Text>
      {field({
        testID: 'jellyfin-password', inputRef: passwordInput, accessibilityLabel: 'Password', secureTextEntry: true,
        autoComplete: 'current-password', textContentType: 'password', returnKeyType: 'go', value: password, editable: !pending,
        maxLength: 4096, onSubmitEditing: () => void signIn(), onChangeText: value => { setPassword(value); setError(null); },
      })}
    </View>
    {error && <Text accessibilityRole="alert" className="text-sm text-destructive">{error}</Text>}
    <Button testID="jellyfin-sign-in" accessibilityLabel="Sign in" loading={pending} disabled={pending || !ready}
      className="rounded-full" haptic="impact" onPress={() => void signIn()}>
      <Text className="text-[17px] font-nav-semibold">Sign in</Text>
    </Button>
  </>;

  if (presentation === 'page') return <View style={styles.page}>{body}</View>;
  // A bottom sheet needs its own scroll view and inputs to track the keyboard.
  const FormScrollView = presentation === 'sheet' ? BottomSheetScrollView : ScrollView;
  return <FormScrollView accessibilityViewIsModal accessible={false} onAccessibilityEscape={close} keyboardShouldPersistTaps="handled"
    style={presentation === 'dialog' ? styles.dialogScroll : undefined}
    contentContainerStyle={presentation === 'dialog' ? [styles.content, styles.dialogContent] : styles.content}>
    {body}
  </FormScrollView>;
}

const styles = StyleSheet.create({
  content: { paddingTop: 6, paddingHorizontal: 16, paddingBottom: 16, gap: 12 },
  dialogScroll: { flexGrow: 0 },
  dialogContent: { paddingTop: 24, paddingHorizontal: 24, paddingBottom: 16, gap: 12 },
  page: { gap: 12 },
  sheetInput: { minHeight: 48, borderRadius: 12, paddingHorizontal: 12, paddingVertical: 8, fontSize: 16 },
});
