import { GlassSurface, useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { THEME } from '@/lib/theme';
import { useColorScheme } from 'nativewind';
import type { ReactNode } from 'react';
import { KeyboardAvoidingView, Modal, Platform, Pressable, StyleSheet, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

/** The wide-window form surface. It uses the compact drawer's material:
 * Liquid Glass with a 40% theme tint on iOS, a solid card elsewhere. */
export function SignInDialogCard({ onClose, children }: { onClose: () => void; children: ReactNode }) {
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const glass = useLiquidGlassSurfaceAvailable();
  return <View testID="sign-in-dialog" accessibilityViewIsModal accessible={false} onAccessibilityEscape={onClose}
    style={[styles.card, !glass && { backgroundColor: theme.card, borderColor: theme.border, borderWidth: StyleSheet.hairlineWidth }]}>
    {glass && <GlassSurface pointerEvents="none" style={styles.material}
      tintColor={colorScheme === 'dark' ? 'rgba(23,23,23,0.4)' : 'rgba(255,255,255,0.4)'} />}
    {children}
  </View>;
}

/** A centered, content-sized form for roomy windows. It is not a new page. */
export function SignInDialog({ visible, onClose, children }: { visible: boolean; onClose: () => void; children: ReactNode }) {
  const insets = useSafeAreaInsets();

  return <Modal visible={visible} transparent animationType="fade" presentationStyle="overFullScreen"
    statusBarTranslucent navigationBarTranslucent onRequestClose={onClose}>
    <View style={styles.root}>
      <Pressable accessibilityRole="button" accessibilityLabel="Dismiss sign-in" onPress={onClose}
        style={[StyleSheet.absoluteFill, styles.backdrop]} />
      <KeyboardAvoidingView pointerEvents="box-none" behavior={Platform.OS === 'ios' ? 'padding' : 'height'}
        style={[styles.position, {
          paddingLeft: insets.left + 24,
          paddingRight: insets.right + 24,
          paddingTop: insets.top + 24,
          paddingBottom: insets.bottom + 24,
        }]}>
        <SignInDialogCard onClose={onClose}>{children}</SignInDialogCard>
      </KeyboardAvoidingView>
    </View>
  </Modal>;
}

const styles = StyleSheet.create({
  root: { flex: 1 },
  // The same dim as the compact drawer's backdrop.
  backdrop: { backgroundColor: '#00000042' },
  position: { flex: 1, justifyContent: 'center', alignItems: 'center' },
  card: { width: '100%', maxWidth: 520, maxHeight: '100%', borderRadius: 28, borderCurve: 'continuous', overflow: 'hidden' },
  material: { ...StyleSheet.absoluteFill, borderRadius: 28, borderCurve: 'continuous', padding: 0 },
});
