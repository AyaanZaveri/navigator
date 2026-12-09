import { BlurView } from 'expo-blur';
import { createContext, type RefObject } from 'react';
import { Platform, StyleSheet, View, type StyleProp, type ViewStyle } from 'react-native';

/** Android 12 (API 31) and later can blur a BlurTargetView with the public API. */
export const androidBlurAvailable = Platform.OS === 'android' && Number(Platform.Version) >= 31;

/** The Android tab screens' blur target, for drawers presented over a tab. */
export const TabScreensBlurTarget = createContext<RefObject<View | null> | null>(null);

/**
 * The one Android material for layered surfaces over app content: anchored
 * menus, drawers and similar overlays. It blurs the screen's BlurTargetView
 * and adds an 80% theme tint so text stays legible over busy artwork. The
 * caller clips it to the surface radius and keeps it outside its own target.
 */
export function AndroidBlurMaterial({ blurTarget, appearance, style }: {
  blurTarget: RefObject<View | null>;
  appearance: 'light' | 'dark';
  style?: StyleProp<ViewStyle>;
}) {
  return <View pointerEvents="none" style={style ?? StyleSheet.absoluteFill}>
    <BlurView blurTarget={blurTarget} blurMethod="dimezisBlurViewSdk31Plus" tint={appearance} intensity={45} style={StyleSheet.absoluteFill} />
    <View style={[StyleSheet.absoluteFill, { backgroundColor: appearance === 'dark' ? '#171717cc' : '#ffffffcc' }]} />
  </View>;
}
