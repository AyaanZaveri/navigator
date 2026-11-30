import { Link } from 'expo-router';
import type { ReactElement } from 'react';
import { Platform } from 'react-native';
import { useReducedMotion } from 'react-native-reanimated';

/** Use the system's interactive zoom on supported iOS devices, not a JS animation. */
export function MediaZoomSource({ children }: { children: ReactElement }) {
  const reduceMotion = useReducedMotion();
  const supportsZoom = Platform.OS === 'ios' && Number.parseInt(String(Platform.Version), 10) >= 18;
  if (!supportsZoom || reduceMotion) {
    return children;
  }
  return <Link.AppleZoom>{children}</Link.AppleZoom>;
}
