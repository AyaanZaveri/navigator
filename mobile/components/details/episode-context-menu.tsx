import { requireOptionalNativeModule } from 'expo';
import { useColorScheme } from 'nativewind';
import type { ReactElement } from 'react';
import { Platform } from 'react-native';

// Use a native action-only menu rather than a Link. The episode's tap and
// menu action open streams within the current detail route.
const swiftUI = Platform.OS === 'ios' && requireOptionalNativeModule('ExpoUI')
  ? require('@expo/ui/swift-ui') as typeof import('@expo/ui/swift-ui') : undefined;

export function EpisodeContextMenu({ children, onPlay }: { children: ReactElement; onPlay: () => void }) {
  const { colorScheme } = useColorScheme();
  // Android uses the shared lift. Older iOS development clients without Expo
  // UI retain the regular episode tap, just as they do for the season picker.
  if (!swiftUI) return children;
  const { Host, RNHostView, ContextMenu, Button } = swiftUI;
  // RNHostView takes its exact bounds from the React Native card. SwiftUI
  // lifts that artwork and metadata as its default native preview.
  return <Host matchContents ignoreSafeArea="all" colorScheme={colorScheme ?? 'light'}>
    <ContextMenu>
      <ContextMenu.Trigger><RNHostView matchContents>{children}</RNHostView></ContextMenu.Trigger>
      <ContextMenu.Items><Button label="Play" systemImage="play.fill" onPress={onPlay} /></ContextMenu.Items>
    </ContextMenu>
  </Host>;
}
