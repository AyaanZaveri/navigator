import { Button } from '@/components/ui/button';
import { Text } from '@/components/ui/text';
import { continueWatchingKey } from '@/lib/continue-watching';
import { jellyfinSessionKey } from '@/lib/jellyfin-queries';
import { jellyfinSource } from '@/lib/jellyfin-session';
import { accountStatusKey } from '@/lib/media-source';
import { THEME } from '@/lib/theme';
import { BottomSheetScrollView, BottomSheetTextInput } from '@gorhom/bottom-sheet';
import { useQueryClient } from '@tanstack/react-query';
import { JellyfinMark } from '@/components/details/jellyfin-mark';
import { Lock, Server, User, type LucideIcon } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { useEffect, useRef, useState, type ComponentProps, type RefObject } from 'react';
import { AccessibilityInfo, Keyboard, ScrollView, StyleSheet, TextInput, View } from 'react-native';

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
  const [focused, setFocused] = useState<string | null>(null);

  useEffect(() => {
    if (presentation !== 'page') AccessibilityInfo.announceForAccessibility('Sign in to Jellyfin');
    return () => { request.current?.abort(); };
  }, [presentation]);

  const close = () => { request.current?.abort(); onClose?.(); };
  const signIn = async () => {
    if (request.current) return;
    // The button stays enabled, so a press says what is missing instead of doing nothing.
    if (!server.trim()) { setError('Enter your server address.'); serverInput.current?.focus(); return; }
    if (!username.trim()) { setError('Enter your username.'); usernameInput.current?.focus(); return; }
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
  const dark = colorScheme === 'dark';
  const fieldFill = dark ? 'rgba(255,255,255,0.08)' : 'rgba(0,0,0,0.05)';
  // A hairline gives each capsule an edge on busy backgrounds; it turns emerald on focus.
  const fieldEdge = dark ? 'rgba(255,255,255,0.1)' : 'rgba(0,0,0,0.06)';
  const FieldInput = presentation === 'sheet' ? BottomSheetTextInput : TextInput;
  // As in the iOS 27 Apple Account sheet, each field is its own capsule and
  // its placeholder names it.
  const fields: (ComponentProps<typeof TextInput> & { inputRef: RefObject<TextInput | null>; icon: LucideIcon })[] = [{
    inputRef: serverInput, icon: Server, testID: 'jellyfin-server', placeholder: 'Server address', autoCapitalize: 'none', autoCorrect: false,
    keyboardType: 'url', textContentType: 'URL', returnKeyType: 'next', submitBehavior: 'submit', clearButtonMode: 'while-editing',
    onSubmitEditing: () => usernameInput.current?.focus(), value: server, maxLength: 2048,
    onChangeText: value => { setServer(value); setError(null); },
  }, {
    inputRef: usernameInput, icon: User, testID: 'jellyfin-username', placeholder: 'Username', autoCapitalize: 'none', autoCorrect: false,
    autoComplete: 'username', textContentType: 'username', returnKeyType: 'next', submitBehavior: 'submit', clearButtonMode: 'while-editing',
    onSubmitEditing: () => passwordInput.current?.focus(), value: username, maxLength: 256,
    onChangeText: value => { setUsername(value); setError(null); },
  }, {
    // Jellyfin allows an empty password, so the field is optional.
    inputRef: passwordInput, icon: Lock, testID: 'jellyfin-password', placeholder: 'Password', secureTextEntry: true,
    autoComplete: 'current-password', textContentType: 'password', returnKeyType: 'go', value: password, maxLength: 4096,
    onSubmitEditing: () => void signIn(), onChangeText: value => { setPassword(value); setError(null); },
  }];

  const body = <>
    {showHeader && <View className="gap-4">
      <JellyfinMark size={presentation === 'page' ? 48 : 40} color={theme.foreground} />
      <View className="gap-1.5">
        <Text role="heading" className={presentation === 'page' ? 'text-[28px] leading-[34px] font-nav-semibold' : 'text-[22px] leading-7 font-nav-semibold'}>Sign in to Jellyfin</Text>
        <Text className="text-[15px] leading-5 text-muted-foreground">Play movies and shows from your Jellyfin server.</Text>
      </View>
    </View>}
    <View className="gap-3">
      {fields.map(({ inputRef, icon: FieldIcon, ...input }) => {
        const active = focused === input.testID;
        return <View key={input.testID} style={[styles.field, { backgroundColor: fieldFill, borderColor: active ? theme.primary : fieldEdge }]}>
          <FieldIcon size={18} strokeWidth={2} color={active ? theme.primary : theme.mutedForeground} />
          <FieldInput ref={(field: unknown) => { inputRef.current = field as TextInput | null; }}
            {...input} accessibilityLabel={input.placeholder} editable={!pending}
            onFocus={() => setFocused(input.testID ?? null)} onBlur={() => setFocused(current => current === input.testID ? null : current)}
            style={[styles.input, { color: theme.foreground }]}
            placeholderTextColor={theme.mutedForeground} selectionColor={theme.primary} cursorColor={theme.primary} />
        </View>;
      })}
    </View>
    {error && <Text accessibilityRole="alert" selectable className="text-sm text-destructive">{error}</Text>}
    <Button testID="jellyfin-sign-in" accessibilityLabel="Sign in" loading={pending} disabled={pending}
      className="rounded-full bg-primary" size="lg" haptic="impact" onPress={() => void signIn()}>
      <Text className="text-[17px] font-nav-semibold text-primary-foreground">Sign in</Text>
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
  field: { minHeight: 52, borderRadius: 26, borderCurve: 'continuous', borderWidth: StyleSheet.hairlineWidth * 2, flexDirection: 'row', alignItems: 'center', paddingStart: 18, gap: 12 },
  input: { flex: 1, minWidth: 0, alignSelf: 'stretch', paddingEnd: 18, paddingVertical: 12, fontSize: 17, fontFamily: 'SunghyunSans-Regular' },
});
