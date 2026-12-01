import { titleBackdropGrabLayout } from '@/lib/title-backdrop-grab';
import { useState } from 'react';
import { StyleSheet, View } from 'react-native';
import { useAnimatedReaction, type SharedValue } from 'react-native-reanimated';
import { scheduleOnRN } from 'react-native-worklets';

/** UIKit's native zoom gesture must be able to hit the screen directly. A
 * UIScrollView underneath the artwork can otherwise win touch arbitration.
 * These real, transparent native siblings reserve the artwork perimeter
 * while keeping the center and all controls on their normal hit paths. */
export function TitleBackdropGrabZones({ enabled, scrollY, width, artworkHeight, topInset }: {
  enabled: boolean; scrollY: SharedValue<number>; width: number; artworkHeight: number; topInset: number;
}) {
  const [atStart, setAtStart] = useState(true);
  useAnimatedReaction(() => scrollY.get() <= 4, (next, previous) => {
    if (next !== previous) scheduleOnRN(setAtStart, next);
  });
  if (!enabled || !atStart) return null;
  const zones = titleBackdropGrabLayout(width, artworkHeight, topInset);
  if (zones.top.height <= 0) return null;
  return <View pointerEvents="box-none" collapsable={false} accessibilityElementsHidden importantForAccessibility="no-hide-descendants" style={StyleSheet.absoluteFill}>
    {Object.entries(zones).map(([edge, frame]) => <View key={edge} testID={`title-grab-${edge}`} collapsable={false}
      pointerEvents="auto" accessible={false} style={[styles.zone, frame]} />)}
  </View>;
}

const styles = StyleSheet.create({ zone: { position: 'absolute', backgroundColor: 'transparent' } });
