import { titleBackdropGrabLayout } from '@/lib/title-backdrop-grab';
import { useState } from 'react';
import { I18nManager, StyleSheet, View } from 'react-native';
import { useAnimatedReaction, type SharedValue } from 'react-native-reanimated';
import { scheduleOnRN } from 'react-native-worklets';

/** Give UIKit direct native hit targets, outside the UIScrollView. The
 * upper-leading artwork region is broad, while the body gutter stays clear
 * of buttons and rails. The artwork targets disappear once content scrolls. */
export function TitleBackdropGrabZones({ enabled, scrollY, width, height, artworkHeight, topInset, bottomInset, leadingGutter }: {
  enabled: boolean; scrollY: SharedValue<number>; width: number; height: number; artworkHeight: number;
  topInset: number; bottomInset: number; leadingGutter: number;
}) {
  const [atStart, setAtStart] = useState(true);
  useAnimatedReaction(() => scrollY.get() <= 4, (next, previous) => {
    if (next !== previous) scheduleOnRN(setAtStart, next);
  });
  if (!enabled) return null;
  const zones = titleBackdropGrabLayout(width, height, artworkHeight, topInset, bottomInset, leadingGutter, I18nManager.isRTL);
  return <View pointerEvents="box-none" collapsable={false} accessibilityElementsHidden importantForAccessibility="no-hide-descendants" style={StyleSheet.absoluteFill}>
    {Object.entries(zones).filter(([edge, frame]) => (atStart || edge === 'leadingBody') && frame.height > 0 && frame.width > 0)
      .map(([edge, frame]) => <View key={edge} testID={`title-grab-${edge}`} collapsable={false}
        pointerEvents="auto" accessible={false} style={[styles.zone, frame]} />)}
  </View>;
}

const styles = StyleSheet.create({ zone: { position: 'absolute', backgroundColor: 'transparent' } });
