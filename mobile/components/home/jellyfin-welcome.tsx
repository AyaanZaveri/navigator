import { JellyfinSignIn } from '@/components/details/jellyfin-sign-in';
import { PosterWall } from '@/components/home/poster-wall';
import { useTabBarClearance } from '@/components/navigation/floating-tab-bar';
import { THEME } from '@/lib/theme';
import { useViewport } from '@/lib/viewport';
import { LinearGradient } from 'expo-linear-gradient';
import { useColorScheme } from 'nativewind';
import { Platform, ScrollView, StyleSheet, View } from 'react-native';

/** Home on a signed-out store build. The app plays only from a Jellyfin
 * server, so Home asks for one instead of showing titles that cannot play.
 * A slow wall of posters fills the space above the form. */
export function JellyfinWelcome({ posters, active }: { posters: string[]; active: boolean }) {
  const { insets, height } = useViewport();
  const tabBarClearance = useTabBarClearance();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const wallHeight = Math.round(height * 0.58);
  return <View testID="home-jellyfin-welcome" style={{ flex: 1, backgroundColor: theme.background }}>
    <View style={[styles.wall, { height: wallHeight }]} pointerEvents="none">
      <PosterWall posters={posters} active={active} height={wallHeight} />
      {/* Fade the wall into the page, so the form sits on a calm surface. */}
      <LinearGradient style={StyleSheet.absoluteFill} locations={[0, 0.18, 0.5, 0.8]}
        colors={[theme.background, withAlpha(theme.background, 0.3), withAlpha(theme.background, 0.75), theme.background]} />
    </View>
    <ScrollView style={{ flex: 1 }} keyboardShouldPersistTaps="handled" keyboardDismissMode="interactive" automaticallyAdjustKeyboardInsets
      contentInsetAdjustmentBehavior="never"
      contentContainerStyle={{
        flexGrow: 1, justifyContent: 'flex-end', paddingHorizontal: 20, paddingTop: insets.top + 24,
        paddingBottom: Platform.OS === 'ios' ? Math.max(insets.bottom, 90) + 16 : tabBarClearance + 16,
      }}>
      <View style={{ width: '100%', maxWidth: 440, alignSelf: 'center' }}>
        <JellyfinSignIn presentation="page" showHeader />
      </View>
    </ScrollView>
  </View>;
}

// THEME colors are hsl() strings; LinearGradient needs the same color with alpha.
function withAlpha(color: string, alpha: number) {
  return color.startsWith('hsl(') ? color.replace('hsl(', 'hsla(').replace(')', `, ${alpha})`) : color;
}

const styles = StyleSheet.create({
  wall: { position: 'absolute', top: 0, left: 0, right: 0 },
});
