import { JellyfinSignIn } from '@/components/details/jellyfin-sign-in';
import { useTabBarClearance } from '@/components/navigation/floating-tab-bar';
import { THEME } from '@/lib/theme';
import { useViewport } from '@/lib/viewport';
import { useColorScheme } from 'nativewind';
import { Platform, ScrollView, View } from 'react-native';

/** Home on a signed-out store build. The app plays only from a Jellyfin
 * server, so Home asks for one instead of showing titles that cannot play. */
export function JellyfinWelcome() {
  const { insets } = useViewport();
  const tabBarClearance = useTabBarClearance();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  return <ScrollView testID="home-jellyfin-welcome" style={{ flex: 1, backgroundColor: theme.background }}
    keyboardShouldPersistTaps="handled" keyboardDismissMode="interactive" automaticallyAdjustKeyboardInsets
    contentInsetAdjustmentBehavior="never"
    contentContainerStyle={{
      flexGrow: 1, justifyContent: 'center', paddingHorizontal: 20, paddingTop: insets.top + 24,
      paddingBottom: Platform.OS === 'ios' ? Math.max(insets.bottom, 90) + 16 : tabBarClearance + 16,
    }}>
    <View style={{ width: '100%', maxWidth: 440, alignSelf: 'center' }}>
      <JellyfinSignIn presentation="page" showHeader />
    </View>
  </ScrollView>;
}
