import { Button } from '@/components/ui/button';
import { Text } from '@/components/ui/text';
import { continueWatchingKey } from '@/lib/continue-watching';
import { jellyfinSessionKey } from '@/lib/jellyfin-queries';
import { jellyfinSource } from '@/lib/jellyfin-session';
import { accountStatusKey } from '@/lib/media-source';
import { THEME } from '@/lib/theme';
import { BottomSheetScrollView, BottomSheetTextInput } from '@gorhom/bottom-sheet';
import { useQueryClient } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { useColorScheme } from 'nativewind';
import { useEffect, useRef, useState, type ComponentProps, type RefObject } from 'react';
import { AccessibilityInfo, Keyboard, ScrollView, StyleSheet, TextInput, View } from 'react-native';

// Official icon from github.com/jellyfin/jellyfin-ux, CC BY-SA 4.0.
const jellyfinLogo = require('@/assets/images/jellyfin.svg');

type Presentation = 'sheet' | 'dialog' | 'page';

/** Signs in to a Jellyfin server with an address, a username and a password. */
export function JellyfinSignIn({ onClose, onSuccess, presentation, showHeader = presentation !== 'page' }: { onClose?: () => void; onSuccess?: () => void; presentation: Presentation; showHeader?: boolean }) {
  const queryClient = useQueryClient();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const serverInput = useRef<TextInput>(null);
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

  // A translucent fill reads on Liquid Glass, the Android blur and solid pages alike.
  const fieldFill = colorScheme === 'dark' ? 'rgba(255,255,255,0.1)' : 'rgba(0,0,0,0.06)';
  const FieldInput = presentation === 'sheet' ? BottomSheetTextInput : TextInput;
  // As in the iOS 27 Apple Account sheet, each field is its own capsule and
  // its placeholder names it.
  const fields: (ComponentProps<typeof TextInput> & { inputRef: RefObject<TextInput | null> })[] = [{
    inputRef: serverInput, testID: 'jellyfin-server', placeholder: 'Server address', autoCapitalize: 'none', autoCorrect: false,
    keyboardType: 'url', textContentType: 'URL', returnKeyType: 'next', submitBehavior: 'submit', clearButtonMode: 'while-editing',
    onSubmitEditing: () => usernameInput.current?.focus(), value: server, maxLength: 2048,
    onChangeText: value => { setServer(value); setError(null); },
  }, {
    inputRef: usernameInput, testID: 'jellyfin-username', placeholder: 'Username', autoCapitalize: 'none', autoCorrect: false,
    autoComplete: 'username', textContentType: 'username', returnKeyType: 'next', submitBehavior: 'submit', clearButtonMode: 'while-editing',
    onSubmitEditing: () => passwordInput.current?.focus(), value: username, maxLength: 256,
    onChangeText: value => { setUsername(value); setError(null); },
  }, {
    // Jellyfin allows an empty password, so the field is optional.
    inputRef: passwordInput, testID: 'jellyfin-password', placeholder: 'Password', secureTextEntry: true,
    autoComplete: 'current-password', textContentType: 'password', returnKeyType: 'go', value: password, maxLength: 4096,
    onSubmitEditing: () => void signIn(), onChangeText: value => { setPassword(value); setError(null); },
  }];

  const body = <>
    {showHeader && <View className="gap-4">
      <Image source={jellyfinLogo} style={styles.logo} contentFit="contain" accessible={false} />
      <View className="gap-1">
        <Text role="heading" className="text-[22px] leading-7 font-nav-semibold">Sign in to Jellyfin</Text>
        <Text className="text-[15px] leading-5 text-muted-foreground">Play movies and shows from your Jellyfin server.</Text>
      </View>
    </View>}
    <View className="gap-3">
      {fields.map(({ inputRef, ...input }) => <FieldInput key={input.testID} ref={(field: unknown) => { inputRef.current = field as TextInput | null; }}
        {...input} accessibilityLabel={input.placeholder} editable={!pending}
        style={[styles.input, { backgroundColor: fieldFill, color: theme.foreground }]}
        placeholderTextColor={theme.mutedForeground} selectionColor={theme.primary} />)}
    </View>
    {error && <Text accessibilityRole="alert" selectable className="text-sm text-destructive">{error}</Text>}
    <Button testID="jellyfin-sign-in" accessibilityLabel="Sign in" loading={pending} disabled={pending || !ready}
      className="rounded-full" haptic="impact" onPress={() => void signIn()}>
      <Text className="text-[17px] font-nav-semibold">Sign in</Text>
    </Button>
  </>;

  if (presentation === 'page') return <View style={[styles.page, showHeader && styles.pageWithHeader]}>{body}</View>;
  // A bottom sheet needs its own scroll view and inputs to track the keyboard.
  const FormScrollView = presentation === 'sheet' ? BottomSheetScrollView : ScrollView;
  return <FormScrollView accessibilityViewIsModal accessible={false} onAccessibilityEscape={close} keyboardShouldPersistTaps="handled"
    style={presentation === 'dialog' ? styles.dialogScroll : undefined}
    contentContainerStyle={presentation === 'dialog' ? [styles.content, styles.dialogContent] : styles.content}>
    {body}
  </FormScrollView>;
}

const styles = StyleSheet.create({
  content: { paddingTop: 12, paddingHorizontal: 20, paddingBottom: 20, gap: 24 },
  dialogScroll: { flexGrow: 0 },
  dialogContent: { paddingTop: 24, paddingHorizontal: 24, paddingBottom: 20, gap: 24 },
  page: { gap: 16 },
  pageWithHeader: { gap: 24 },
  logo: { width: 44, height: 44 },
  input: { minHeight: 50, borderRadius: 25, paddingHorizontal: 20, paddingVertical: 12, fontSize: 17, fontFamily: 'SunghyunSans-Regular' },
});
