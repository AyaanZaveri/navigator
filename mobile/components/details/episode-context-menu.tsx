import { CARD_MENU_PREVIEW_INSET } from '@/lib/card-menu';
import { requireOptionalNativeModule } from 'expo';
import { useColorScheme } from 'nativewind';
import type { ReactElement } from 'react';
import { Platform, StyleSheet, View } from 'react-native';

// Use a native action-only menu rather than a Link. The episode's tap and
// menu action open streams within the current detail route.
const swiftUI = Platform.OS === 'ios' && requireOptionalNativeModule('ExpoUI')
  ? require('@expo/ui/swift-ui') as typeof import('@expo/ui/swift-ui') : undefined;

export function EpisodeContextMenu({ children, onPlay, width }: { children: ReactElement; onPlay: () => void; width: number }) {
  const { colorScheme } = useColorScheme();
  // Android uses the shared lift. Older iOS development clients without Expo
  // UI retain the regular episode tap, just as they do for the season picker.
  if (!swiftUI) return children;
  const { Host, RNHostView, ContextMenu, Button } = swiftUI;
  // SwiftUI lifts the trigger's native bounds. Keep a clear inset around the
  // card inside those bounds, and cancel it outside the host so the original
  // card footprint, rail stride and spacing do not change.
  // The card width is known here, so SwiftUI reports only the height. A size
  // report can be lost while a full-screen modal covers the page, and a lost
  // width collapsed every cell to zero, so the cards drew on top of each other.
  return <Host matchContents={{ vertical: true }} ignoreSafeArea="all" colorScheme={colorScheme ?? 'light'}
    style={[styles.host, { width: width + 2 * CARD_MENU_PREVIEW_INSET }]}>
    <ContextMenu>
      <ContextMenu.Trigger><RNHostView matchContents><View style={styles.trigger}>{children}</View></RNHostView></ContextMenu.Trigger>
      <ContextMenu.Items><Button label="Play" systemImage="play.fill" onPress={onPlay} /></ContextMenu.Items>
    </ContextMenu>
  </Host>;
}

const styles = StyleSheet.create({
  host: { margin: -CARD_MENU_PREVIEW_INSET, overflow: 'visible' },
  trigger: { padding: CARD_MENU_PREVIEW_INSET },
});
