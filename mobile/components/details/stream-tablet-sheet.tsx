import { SignInDialogCard } from './sign-in-dialog';
import { GlassSurface } from '@/components/effects/glass-surface';
import { streamSideSheetLayout } from '@/lib/stream-sheet';
import { THEME } from '@/lib/theme';
import { useColorScheme } from 'nativewind';
import { useEffect, useState, type ReactNode } from 'react';
import { I18nManager, KeyboardAvoidingView, Modal, Pressable, StyleSheet, View } from 'react-native';
import Animated, { Easing, useAnimatedStyle, useReducedMotion, useSharedValue, withTiming } from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { scheduleOnRN } from 'react-native-worklets';

const drawerEase = Easing.bezier(0.32, 0.72, 0, 1);

export function StreamTabletSheet({ visible, closing, side, width, onClose, onDismiss, children }: {
  visible: boolean;
  closing: boolean;
  side?: boolean;
  width: number;
  onClose: () => void;
  onDismiss: () => void;
  children: ReactNode;
}) {
  const insets = useSafeAreaInsets();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const layout = streamSideSheetLayout(width, insets);
  const reduceMotion = useReducedMotion();
  const [shown, setShown] = useState(false);
  const [hidden, setHidden] = useState(false);
  const progress = useSharedValue(0);

  useEffect(() => {
    if (!shown) return;
    // The native fade closes the dialog. See the Modal below.
    if (!side && closing) {
      setHidden(true);
      return;
    }
    progress.set(withTiming(closing ? 0 : 1, {
      duration: reduceMotion ? 0 : closing ? 180 : 260,
      easing: drawerEase,
    }, finished => {
      if (finished && closing) scheduleOnRN(setHidden, true);
    }));
  }, [closing, progress, reduceMotion, shown, side]);

  const slideDistance = layout.width + layout.right;
  // Liquid Glass does not draw under a parent that fades in from zero opacity,
  // so the native Modal fades the dialog. Only the side sheet animates here.
  const backdropStyle = useAnimatedStyle(() => ({ opacity: side ? progress.get() : 1 }));
  const slideStyle = useAnimatedStyle(() => reduceMotion
    ? { opacity: progress.get() }
    : { transform: [{ translateX: (1 - progress.get()) * slideDistance }] });

  return (
    // Use one native modal if an expired session swaps Streams for sign-in.
    <Modal visible={visible && !hidden} transparent animationType={side ? 'none' : 'fade'} presentationStyle="overFullScreen"
      supportedOrientations={['portrait', 'portrait-upside-down', 'landscape']}
      onShow={() => setShown(true)} onRequestClose={onClose} onDismiss={onDismiss}>
      <Animated.View style={[StyleSheet.absoluteFill, backdropStyle]}>
        <Pressable accessibilityRole="button" accessibilityLabel={side ? 'Dismiss streams' : 'Dismiss sign-in'}
          onPress={onClose} disabled={closing} style={[StyleSheet.absoluteFill, styles.backdrop]} />
      </Animated.View>
      <KeyboardAvoidingView pointerEvents={closing ? 'none' : 'box-none'} behavior="padding" style={styles.root}>
        {side ? (
          <Animated.View testID="stream-side-sheet" style={[styles.panel, slideStyle, {
            width: layout.width, marginRight: layout.right, marginTop: layout.top, marginBottom: layout.bottom,
            direction: I18nManager.isRTL ? 'rtl' : 'ltr',
          }]}>
            <GlassSurface pointerEvents="none" style={styles.material} fallbackStyle={{ backgroundColor: theme.card }} />
            {children}
          </Animated.View>
        ) : (
          <View pointerEvents="box-none" style={[styles.center, {
            paddingLeft: insets.left + 24, paddingRight: insets.right + 24,
            paddingTop: insets.top + 24, paddingBottom: insets.bottom + 24,
          }]}>
            <SignInDialogCard onClose={onClose}>{children}</SignInDialogCard>
          </View>
        )}
      </KeyboardAvoidingView>
    </Modal>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, direction: 'ltr' },
  backdrop: { backgroundColor: '#00000042' },
  center: { flex: 1, alignItems: 'center', justifyContent: 'center' },
  panel: { flex: 1, alignSelf: 'flex-end', borderRadius: 28, borderCurve: 'continuous', overflow: 'hidden', paddingTop: 8 },
  material: { ...StyleSheet.absoluteFill, borderRadius: 28, borderCurve: 'continuous', padding: 0 },
});
