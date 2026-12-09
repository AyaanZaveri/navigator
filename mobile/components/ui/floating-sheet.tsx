import { AndroidBlurMaterial, androidBlurAvailable } from '@/components/effects/android-blur-material';
import { GlassSurface } from '@/components/effects/glass-surface';
import { THEME } from '@/lib/theme';
import {
  BottomSheetBackdrop, BottomSheetModal, useBottomSheetInternal,
  type BottomSheetBackdropProps, type BottomSheetBackgroundProps, type BottomSheetModalProps,
} from '@gorhom/bottom-sheet';
import { useColorScheme } from 'nativewind';
import { useCallback, useEffect, type ReactNode, type Ref, type RefObject } from 'react';
import { Dimensions, Keyboard, Platform, StyleSheet, View, type KeyboardEvent } from 'react-native';
import { Easing, useAnimatedReaction, useAnimatedStyle, useReducedMotion, useSharedValue, withTiming, type SharedValue } from 'react-native-reanimated';

export type FloatingSheetLayout = {
  marginLeft: number; marginRight: number; topInset: number; bottomInset: number; snapHeight: number;
};

function SheetBackdrop(props: BottomSheetBackdropProps) {
  return <BottomSheetBackdrop {...props} opacity={0.26} appearsOnIndex={0} disappearsOnIndex={-1} pressBehavior="close" />;
}

const keyboardEase = Easing.bezier(0.23, 1, 0.32, 1);

/** The software keyboard's full height from the bottom of the screen, including
 * the navigation bar area that React Native leaves out of `height`. */
function androidKeyboardHeight({ endCoordinates }: KeyboardEvent) {
  const belowKeyboard = Dimensions.get('screen').height - endCoordinates.height - endCoordinates.screenY;
  return endCoordinates.height + Math.max(0, belowKeyboard);
}

/**
 * Lifts the Android drawer so its bottom edge stays `amount` points above the
 * keyboard. Gorhom's own Android handling drops the lift when a keyboard event
 * arrives before the field's focus, during the open animation, or while a
 * touch is still on the sheet, and then waits for the next keyboard change.
 * This reads every show and hide event directly instead.
 */
function useAndroidKeyboardLift(enabled: boolean, amount: number, bottomInset: number, offset: SharedValue<number>) {
  const reduceMotion = useReducedMotion();
  useEffect(() => {
    if (!enabled) return;
    // The drop after the keyboard hides is shorter than the lift.
    const move = (lift: number) => {
      offset.set(reduceMotion ? lift : withTiming(lift, { duration: lift > 0 ? 200 : 150, easing: keyboardEase }));
    };
    const show = (event: KeyboardEvent) => move(Math.max(0, androidKeyboardHeight(event) + amount - bottomInset));
    if (Keyboard.isVisible()) {
      const metrics = Keyboard.metrics();
      if (metrics) show({ endCoordinates: metrics } as KeyboardEvent);
    }
    const showSub = Keyboard.addListener('keyboardDidShow', show);
    const hideSub = Keyboard.addListener('keyboardDidHide', () => move(0));
    return () => {
      showSub.remove();
      hideSub.remove();
    };
  }, [enabled, amount, bottomInset, offset, reduceMotion]);
}

function SheetKeyboardClearance({ amount, offset }: { amount: number; offset: SharedValue<number> }) {
  const { animatedKeyboardState } = useBottomSheetInternal();
  useAnimatedReaction(
    () => animatedKeyboardState.get().heightWithinContainer > 0 ? amount : 0,
    value => { offset.set(value); },
  );
  return null;
}

/** Shared detached drawer material and safe-area geometry for contextual actions. */
export function FloatingSheet({ ref, layout, blurTarget, children, contentSized = false, keyboardClearance = 0, solidSurface = false, legibleGlass = false, android_keyboardInputMode, ...props }: Pick<BottomSheetModalProps, 'onDismiss' | 'keyboardBehavior' | 'keyboardBlurBehavior' | 'android_keyboardInputMode' | 'enableBlurKeyboardOnGesture'> & {
  ref: Ref<BottomSheetModal>;
  layout: FloatingSheetLayout;
  children: ReactNode;
  blurTarget?: RefObject<View | null>;
  contentSized?: boolean;
  keyboardClearance?: number;
  /** Use a solid card instead of iOS Liquid Glass. Android keeps its blur. */
  solidSurface?: boolean;
  /** Tint the glass toward the theme surface, for forms over busy artwork. */
  legibleGlass?: boolean;
}) {
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const keyboardOffset = useSharedValue(0);
  const android = Platform.OS === 'android';
  useAndroidKeyboardLift(android && keyboardClearance > 0, keyboardClearance, layout.bottomInset, keyboardOffset);
  // Move the whole sheet without changing its layout height or its snap point.
  const keyboardMargins = useAnimatedStyle(() => ({ marginTop: -keyboardOffset.get(), marginBottom: keyboardOffset.get() }));
  const SheetBackground = useCallback(({ style, pointerEvents }: BottomSheetBackgroundProps) => {
    const surfaceStyle = [style, styles.background];
    if (Platform.OS === 'ios' && solidSurface) return <View pointerEvents={pointerEvents} style={[surfaceStyle, { backgroundColor: theme.card }]} />;
    if (Platform.OS === 'ios') return <GlassSurface pointerEvents={pointerEvents} style={surfaceStyle}
      tintColor={legibleGlass ? colorScheme === 'dark' ? 'rgba(23,23,23,0.4)' : 'rgba(255,255,255,0.4)' : undefined}
      fallbackStyle={{ backgroundColor: theme.card, borderWidth: 0 }} />;
    // The same material as the Android anchored menus.
    const canBlur = androidBlurAvailable && blurTarget;
    return <View pointerEvents={pointerEvents} style={[surfaceStyle, { backgroundColor: canBlur ? 'transparent' : theme.card }]}>
      {canBlur && <AndroidBlurMaterial blurTarget={blurTarget} appearance={colorScheme === 'dark' ? 'dark' : 'light'} />}
    </View>;
  }, [colorScheme, theme.card, blurTarget, solidSurface, legibleGlass]);
  // In resize mode Gorhom leaves the Android keyboard to the lift above.
  return <BottomSheetModal {...props} ref={ref} accessible={false}
    android_keyboardInputMode={android && keyboardClearance > 0 ? 'adjustResize' : android_keyboardInputMode}
    style={[styles.sheet, { marginLeft: layout.marginLeft, marginRight: layout.marginRight }, keyboardClearance > 0 && keyboardMargins]}
    detached bottomInset={layout.bottomInset} topInset={layout.topInset} snapPoints={contentSized ? undefined : [layout.snapHeight]}
    backdropComponent={SheetBackdrop} enableDynamicSizing={contentSized} maxDynamicContentSize={contentSized ? layout.snapHeight : undefined} backgroundComponent={SheetBackground}
    handleIndicatorStyle={{ backgroundColor: theme.mutedForeground }}>
    {keyboardClearance > 0 && !android && <SheetKeyboardClearance amount={keyboardClearance} offset={keyboardOffset} />}
    {children}
  </BottomSheetModal>;
}

const styles = StyleSheet.create({
  background: { borderRadius: 28, overflow: 'hidden', padding: 0, borderWidth: 0 },
  sheet: { shadowColor: '#000', shadowOpacity: 0.18, shadowRadius: 16, shadowOffset: { width: 0, height: 6 }, elevation: 8 },
});
