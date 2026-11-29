import { Platform, StyleSheet, View } from 'react-native';

/** Draw above the blur and collapsed fill without changing the button bounds. */
export function AndroidBackOutline({ lightSurface }: { lightSurface: boolean }) {
  if (Platform.OS !== 'android') return null;
  return <View pointerEvents="none" accessible={false} style={[styles.outline, { borderColor: lightSurface ? '#0000000d' : '#ffffff1a' }]} />;
}

const styles = StyleSheet.create({
  outline: { ...StyleSheet.absoluteFill, borderRadius: 20, borderWidth: 1 },
});
