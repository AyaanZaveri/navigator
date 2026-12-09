import { JellyfinSignIn } from '@/components/details/jellyfin-sign-in';
import { PosterWall } from '@/components/home/poster-wall';
import { useTabBarClearance } from '@/components/navigation/floating-tab-bar';
import { THEME } from '@/lib/theme';
import { useViewport } from '@/lib/viewport';
import MaskedView from '@react-native-masked-view/masked-view';
import { BlurView } from 'expo-blur';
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
      {/* The hero's progressive blur: each layer blurs more and starts lower.
          iOS blurs the moving wall live. Android would re-render a masked blur
          on every frame, so it keeps the color fade only. */}
      {Platform.OS === 'ios' && BLUR_LAYERS.map(layer => <MaskedView key={layer.intensity} style={StyleSheet.absoluteFill}
        maskElement={<LinearGradient style={StyleSheet.absoluteFill} locations={[layer.start, layer.end]} colors={['transparent', 'black']} />}>
        <BlurView intensity={layer.intensity} tint={colorScheme === 'dark' ? 'dark' : 'light'} style={StyleSheet.absoluteFill} />
      </MaskedView>)}
      {/* Fade the wall into the page, so the form sits on a calm surface. */}
      <LinearGradient style={StyleSheet.absoluteFill} locations={[0, 0.18, 0.6, 0.9]}
        colors={[theme.background, withAlpha(theme.background, 0.25), withAlpha(theme.background, 0.65), theme.background]} />
    </View>
    {/* The scroll view exists only so the keyboard can lift the fields.
        With no keyboard the content fits, so it must not bounce: the wall
        stays still and the form would slide over it. */}
    <ScrollView style={{ flex: 1 }} alwaysBounceVertical={false} overScrollMode="never" keyboardShouldPersistTaps="handled" keyboardDismissMode="interactive" automaticallyAdjustKeyboardInsets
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

// The same stops as the hero artwork (lib/progressive-artwork.ts), with
// expo-blur intensities in place of the 4, 12 and 24 point radii.
const BLUR_LAYERS = [
  { intensity: 15, start: 0.42, end: 0.68 },
  { intensity: 40, start: 0.58, end: 0.82 },
  { intensity: 80, start: 0.72, end: 0.96 },
] as const;

const styles = StyleSheet.create({
  wall: { position: 'absolute', top: 0, left: 0, right: 0 },
});
