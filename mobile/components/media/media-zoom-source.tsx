import { Link } from 'expo-router';
import type { ReactElement } from 'react';
import { Platform, StyleSheet, View } from 'react-native';
import { useReducedMotion } from 'react-native-reanimated';

export function useMediaZoomEnabled() {
  const reduceMotion = useReducedMotion();
  const supportsZoom = Platform.OS === 'ios' && Number.parseInt(String(Platform.Version), 10) >= 18;
  return supportsZoom && !reduceMotion;
}

/** UIKit owns the zoom; its source has stable bounds and no clipping mask.
 * The rounded artwork mask belongs to the child, not the transition host. */
export function MediaZoomSource({ children, enabled, radius }: { children: ReactElement; enabled: boolean; radius: number }) {
  if (!enabled) return children;
  return <Link.AppleZoom>
    <View collapsable={false} style={StyleSheet.flatten([styles.source, { borderRadius: radius }])}>
      {children}
    </View>
  </Link.AppleZoom>;
}

const styles = StyleSheet.create({ source: { overflow: 'visible' } });
