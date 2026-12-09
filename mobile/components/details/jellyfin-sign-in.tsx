import { JellyfinMark } from '@/components/details/jellyfin-mark';
import { GlassSurface, useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { GlassButton } from '@/components/ui/glass-button';
import { Text } from '@/components/ui/text';
import { continueWatchingKey } from '@/lib/continue-watching';
import { jellyfinSessionKey } from '@/lib/jellyfin-queries';
import { jellyfinSource } from '@/lib/jellyfin-session';
import { accountStatusKey } from '@/lib/media-source';
import { THEME } from '@/lib/theme';
import { BottomSheetScrollView, BottomSheetTextInput } from '@gorhom/bottom-sheet';
import { useQueryClient } from '@tanstack/react-query';
import { Lock, Server, User, type LucideIcon } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { useEffect, useRef, useState, type ComponentProps, type ReactNode, type RefObject } from 'react';
import { AccessibilityInfo, Keyboard, ScrollView, StyleSheet, TextInput, View } from 'react-native';
import Animated, { Easing, useAnimatedStyle, useReducedMotion, useSharedValue, withSequence, withTiming } from 'react-native-reanimated';

type Presentation = 'sheet' | 'dialog' | 'page';
type FieldName = 'server' | 'username' | 'password';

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
  const [focused, setFocused] = useState<FieldName | null>(null);
  // An empty required field turns red and shakes once; the count replays the shake.
  const [missing, setMissing] = useState<{ field: FieldName; count: number } | null>(null);

  useEffect(() => {
    if (presentation !== 'page') AccessibilityInfo.announceForAccessibility('Sign in to Jellyfin');
    return () => { request.current?.abort(); };
  }, [presentation]);

  const close = () => { request.current?.abort(); onClose?.(); };
  const flagMissing = (field: FieldName, input: RefObject<TextInput | null>, message: string) => {
    setError(null);
    setMissing(current => ({ field, count: (current?.count ?? 0) + 1 }));
    input.current?.focus();
    AccessibilityInfo.announceForAccessibility(message);
  };
  const signIn = async () => {
    if (request.current) return;
    if (!server.trim()) return flagMissing('server', serverInput, 'Enter your server address');
    if (!username.trim()) return flagMissing('username', usernameInput, 'Enter your username');
    const controller = new AbortController();
    request.current = controller;
    setPending(true);
    setError(null);
    setMissing(null);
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

  const edit = (field: FieldName, set: (value: string) => void) => (value: string) => {
    set(value);
    setError(null);
    setMissing(current => current?.field === field ? null : current);
  };
  const FieldInput = presentation === 'sheet' ? BottomSheetTextInput : TextInput;
  // As in the iOS 27 Apple Account sheet, each field is its own capsule and
  // its placeholder names it.
  const fields: (ComponentProps<typeof TextInput> & { name: FieldName; inputRef: RefObject<TextInput | null>; icon: LucideIcon })[] = [{
    name: 'server', inputRef: serverInput, icon: Server, testID: 'jellyfin-server', placeholder: 'Server address', autoCapitalize: 'none', autoCorrect: false,
    keyboardType: 'url', textContentType: 'URL', returnKeyType: 'next', submitBehavior: 'submit', clearButtonMode: 'while-editing',
    onSubmitEditing: () => usernameInput.current?.focus(), value: server, maxLength: 2048, onChangeText: edit('server', setServer),
  }, {
    name: 'username', inputRef: usernameInput, icon: User, testID: 'jellyfin-username', placeholder: 'Username', autoCapitalize: 'none', autoCorrect: false,
    autoComplete: 'username', textContentType: 'username', returnKeyType: 'next', submitBehavior: 'submit', clearButtonMode: 'while-editing',
    onSubmitEditing: () => passwordInput.current?.focus(), value: username, maxLength: 256, onChangeText: edit('username', setUsername),
  }, {
    // Jellyfin allows an empty password, so the field is optional.
    name: 'password', inputRef: passwordInput, icon: Lock, testID: 'jellyfin-password', placeholder: 'Password', secureTextEntry: true,
    autoComplete: 'current-password', textContentType: 'password', returnKeyType: 'go', value: password, maxLength: 4096,
    onSubmitEditing: () => void signIn(), onChangeText: edit('password', setPassword),
  }];

  const page = presentation === 'page';
  const dark = colorScheme === 'dark';
  const body = <>
    {showHeader && <View style={styles.header}>
      <JellyfinMark size={page ? 52 : 44} color={theme.foreground} />
      {/* The heading says it all; a supporting sentence only repeated it. */}
      <Text role="heading" className={page ? 'text-center text-[28px] leading-[34px] font-nav-semibold' : 'text-center text-[22px] leading-7 font-nav-semibold'}>Sign in to Jellyfin</Text>
    </View>}
    <View className="gap-3">
      {fields.map(({ name, inputRef, icon: FieldIcon, ...input }) => {
        const invalid = missing?.field === name;
        return <FieldShell key={name} invalid={invalid} shake={invalid ? missing.count : 0}>
          <FieldIcon size={18} strokeWidth={2} color={invalid ? theme.destructive : focused === name ? theme.foreground : theme.mutedForeground} />
          <FieldInput ref={(field: unknown) => { inputRef.current = field as TextInput | null; }}
            {...input} accessibilityLabel={input.placeholder} aria-invalid={invalid} editable={!pending}
            onFocus={() => setFocused(name)} onBlur={() => setFocused(current => current === name ? null : current)}
            style={[styles.input, { color: theme.foreground }]}
            placeholderTextColor={invalid ? theme.destructive : theme.mutedForeground} selectionColor={theme.foreground} cursorColor={theme.foreground} />
        </FieldShell>;
      })}
    </View>
    {error && <Text accessibilityRole="alert" selectable className="text-center text-[15px] leading-5 text-destructive">{error}</Text>}
    {/* The hero's View button: tinted native glass, white in dark mode and
        black in light mode. Android gets the solid foreground fill. */}
    <GlassButton testID="jellyfin-sign-in" accessibilityLabel="Sign in" loading={pending} disabled={pending}
      androidVariant="default" glassAppearance={dark ? 'light' : 'dark'} glassTintColor={dark ? '#ffffff' : '#0a0a0a'}
      className="rounded-full min-h-[52px]" haptic="impact" onPress={() => void signIn()}>
      <Text className="text-[17px] font-nav-semibold" style={{ color: theme.background }}>Sign in</Text>
    </GlassButton>
  </>;

  if (page) return <View style={[styles.page, showHeader && styles.pageWithHeader]}>{body}</View>;
  // A bottom sheet needs its own scroll view and inputs to track the keyboard.
  const FormScrollView = presentation === 'sheet' ? BottomSheetScrollView : ScrollView;
  // The drawer sizes itself to the form and rises above the keyboard, so the
  // form scrolls only when it truly overflows (very large text). It never bounces.
  return <FormScrollView accessibilityViewIsModal accessible={false} onAccessibilityEscape={close} keyboardShouldPersistTaps="handled"
    alwaysBounceVertical={false} bounces={false} overScrollMode="never"
    style={presentation === 'dialog' ? styles.dialogScroll : undefined}
    contentContainerStyle={presentation === 'dialog' ? [styles.content, styles.dialogContent] : styles.content}>
    {body}
  </FormScrollView>;
}

/** The capsule behind one field: interactive Liquid Glass on iOS 26 and
 * later, a translucent fill elsewhere. A missing value tints it red. */
function FieldShell({ invalid, shake, children }: { invalid: boolean; shake: number; children: ReactNode }) {
  const glass = useLiquidGlassSurfaceAvailable();
  const { colorScheme } = useColorScheme();
  const dark = colorScheme === 'dark';
  const reducedMotion = useReducedMotion();
  const offset = useSharedValue(0);
  useEffect(() => {
    if (!shake || reducedMotion) return;
    // A short, damped shake: the iOS cue for a field that needs input.
    const step = (x: number) => withTiming(x, { duration: 55, easing: Easing.bezier(0.77, 0, 0.175, 1) });
    offset.set(withSequence(step(-8), step(7), step(-5), step(3), step(0)));
  }, [shake, reducedMotion, offset]);
  const motion = useAnimatedStyle(() => ({ transform: [{ translateX: offset.get() }] }));
  const fill = invalid ? dark ? 'rgba(255,69,58,0.16)' : 'rgba(255,59,48,0.1)' : dark ? 'rgba(255,255,255,0.08)' : 'rgba(0,0,0,0.05)';
  const edge = invalid ? dark ? 'rgba(255,69,58,0.5)' : 'rgba(255,59,48,0.45)' : dark ? 'rgba(255,255,255,0.1)' : 'rgba(0,0,0,0.06)';
  return <Animated.View style={motion}>
    {glass
      ? <GlassSurface isInteractive tintColor={invalid ? dark ? 'rgba(255,69,58,0.22)' : 'rgba(255,59,48,0.16)' : undefined} style={styles.field}>{children}</GlassSurface>
      : <View style={[styles.field, styles.fieldEdge, { backgroundColor: fill, borderColor: edge }]}>{children}</View>}
  </Animated.View>;
}

const styles = StyleSheet.create({
  content: { paddingTop: 12, paddingHorizontal: 20, paddingBottom: 20, gap: 24 },
  dialogScroll: { flexGrow: 0 },
  dialogContent: { paddingTop: 24, paddingHorizontal: 24, paddingBottom: 20, gap: 24 },
  page: { gap: 16 },
  pageWithHeader: { gap: 28 },
  header: { alignItems: 'center', gap: 16 },
  field: { minHeight: 52, borderRadius: 26, borderCurve: 'continuous', flexDirection: 'row', alignItems: 'center', paddingVertical: 0, paddingStart: 18, paddingEnd: 12, gap: 12 },
  fieldEdge: { borderWidth: StyleSheet.hairlineWidth * 2 },
  input: { flex: 1, minWidth: 0, alignSelf: 'stretch', paddingEnd: 6, paddingVertical: 12, fontSize: 17, fontFamily: 'SunghyunSans-Regular' },
});
