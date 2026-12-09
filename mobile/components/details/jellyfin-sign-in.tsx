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
import { Fragment, useEffect, useRef, useState, type ComponentProps, type RefObject } from 'react';
import { AccessibilityInfo, Keyboard, Pressable, ScrollView, StyleSheet, TextInput, View } from 'react-native';

// Official icon from github.com/jellyfin/jellyfin-ux, CC BY-SA 4.0.
const jellyfinLogo = require('@/assets/images/jellyfin.svg');

type Presentation = 'sheet' | 'dialog' | 'page';

/** Signs in to a Jellyfin server with an address, a username and a password. */
export function JellyfinSignIn({ onClose, onSuccess, presentation }: { onClose?: () => void; onSuccess?: () => void; presentation: Presentation }) {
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

  const dark = colorScheme === 'dark';
  // Translucent fills read on Liquid Glass, the Android blur and solid pages alike.
  const groupFill = dark ? 'rgba(255,255,255,0.08)' : 'rgba(0,0,0,0.05)';
  const separator = dark ? 'rgba(255,255,255,0.12)' : 'rgba(0,0,0,0.1)';
  const FieldInput = presentation === 'sheet' ? BottomSheetTextInput : TextInput;
  type FieldProps = ComponentProps<typeof TextInput> & { label: string; inputRef: RefObject<TextInput | null> };
  const fields: FieldProps[] = [{
    label: 'Server', inputRef: serverInput, testID: 'jellyfin-server', accessibilityLabel: 'Server address', autoCapitalize: 'none', autoCorrect: false,
    keyboardType: 'url', textContentType: 'URL', returnKeyType: 'next', submitBehavior: 'submit', clearButtonMode: 'while-editing',
    onSubmitEditing: () => usernameInput.current?.focus(), value: server, maxLength: 2048,
    onChangeText: value => { setServer(value); setError(null); }, placeholder: 'demo.jellyfin.org/stable',
  }, {
    label: 'Username', inputRef: usernameInput, testID: 'jellyfin-username', accessibilityLabel: 'Username', autoCapitalize: 'none', autoCorrect: false,
    autoComplete: 'username', textContentType: 'username', returnKeyType: 'next', submitBehavior: 'submit', clearButtonMode: 'while-editing',
    onSubmitEditing: () => passwordInput.current?.focus(), value: username, maxLength: 256,
    onChangeText: value => { setUsername(value); setError(null); }, placeholder: 'mark.scout',
  }, {
    // Jellyfin allows an empty password, so the field is optional.
    label: 'Password', inputRef: passwordInput, testID: 'jellyfin-password', accessibilityLabel: 'Password', secureTextEntry: true,
    autoComplete: 'current-password', textContentType: 'password', returnKeyType: 'go', value: password, maxLength: 4096,
    onSubmitEditing: () => void signIn(), onChangeText: value => { setPassword(value); setError(null); }, placeholder: '••••••••',
  }];

  const body = <>
    {presentation !== 'page' && <View className="items-center gap-3">
      <Image source={jellyfinLogo} style={styles.logo} contentFit="contain" accessible={false} />
      <View className="items-center gap-1">
        <Text role="heading" className="text-center text-xl font-nav-semibold">Sign in to Jellyfin</Text>
        <Text variant="muted" className="text-center text-[15px]">Play movies and shows from your Jellyfin server.</Text>
      </View>
    </View>}
    <View style={[styles.group, { backgroundColor: groupFill }]}>
      {fields.map(({ label, inputRef, ...input }, index) => <Fragment key={label}>
        {index > 0 && <View style={[styles.separator, { backgroundColor: separator }]} />}
        {/* A tap anywhere on the row focuses its field, as in iOS forms. */}
        <Pressable accessible={false} onPress={() => inputRef.current?.focus()} style={styles.row}>
          <Text className="text-base font-nav-medium" style={styles.label} accessibilityElementsHidden importantForAccessibility="no">{label}</Text>
          <FieldInput ref={(field: unknown) => { inputRef.current = field as TextInput | null; }} {...input} editable={!pending}
            style={[styles.input, { color: theme.foreground }]} placeholderTextColor={theme.mutedForeground} selectionColor={theme.primary} />
        </Pressable>
      </Fragment>)}
    </View>
    {error && <Text accessibilityRole="alert" selectable className="text-sm text-destructive">{error}</Text>}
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
  content: { paddingTop: 8, paddingHorizontal: 16, paddingBottom: 16, gap: 20 },
  dialogScroll: { flexGrow: 0 },
  dialogContent: { paddingTop: 24, paddingHorizontal: 24, paddingBottom: 16, gap: 20 },
  page: { gap: 16 },
  logo: { width: 48, height: 48 },
  group: { borderRadius: 16, borderCurve: 'continuous', overflow: 'hidden' },
  separator: { height: StyleSheet.hairlineWidth, marginStart: 16 },
  // Wrap the field under its label when large text leaves no room beside it.
  row: { minHeight: 48, flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', columnGap: 12, paddingHorizontal: 16 },
  label: { minWidth: 84, flexShrink: 0 },
  input: { flexGrow: 1, flexBasis: 160, minHeight: 48, paddingVertical: 12, fontSize: 16, fontFamily: 'SunghyunSans-Regular' },
});
