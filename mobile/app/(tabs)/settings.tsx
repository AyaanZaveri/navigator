import { setHapticsEnabled, triggerHaptic, useHapticsPreference } from '@/lib/haptics';
import { MetadataSettings } from '@/components/settings/metadata-settings';
import { AccountSettings } from '@/components/settings/account-settings';
import { JellyfinSettings } from '@/components/settings/jellyfin-settings';
import { isStoreBuild } from '@/lib/distribution';
import { Switch } from '@/components/ui/switch';
import { Button } from '@/components/ui/button';
import { Text } from '@/components/ui/text';
import { Icon } from '@/components/ui/icon';
import { Image } from 'expo-image';
import { useRouter } from 'expo-router';
import { ChevronRight } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { setAppearancePreference, useAppearancePreference } from '@/lib/appearance';
import { Platform, ScrollView, Switch as NativeSwitch, View } from 'react-native';
import { THEME } from '@/lib/theme';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useTabBarClearance } from '@/components/navigation/floating-tab-bar';

const TMDB_LOGO = 'https://www.themoviedb.org/assets/v4/logos/v2/blue_short-8e7b30f73a4020692ccca9c88bafe5dcb6f8a62a4c6bc55cd9ba82bb2cd95f6c.svg';

export default function SettingsScreen() {
  const { top } = useSafeAreaInsets();
  const tabBarClearance = useTabBarClearance();
  const hapticsEnabled = useHapticsPreference();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const changeHaptics = (value: boolean) => {
    void setHapticsEnabled(value);
    if (value && Platform.OS !== 'ios') triggerHaptic('selection');
  };
  const appearance = useAppearancePreference();
  const router = useRouter();
  return (
    <ScrollView testID="settings-page" className="flex-1 bg-background" contentInsetAdjustmentBehavior="automatic" automaticallyAdjustKeyboardInsets keyboardShouldPersistTaps="handled" contentContainerStyle={{ paddingTop: Platform.OS === "ios" ? 12 : top + 12, paddingHorizontal: 16, paddingBottom: Math.max(24, tabBarClearance), width: "100%", maxWidth: 680, alignSelf: "center" }}>
      <Text role="heading" className="text-3xl font-nav-semibold tracking-tight">Settings</Text>
      <View className="gap-3 pt-6">
        <Text role="heading" className="text-lg font-nav-medium">Appearance</Text>
        <View className="flex-row gap-2">
          {(['system', 'light', 'dark'] as const).map(mode => <Button key={mode} testID={`setting-appearance-${mode}`} containerClassName="flex-1" variant={appearance === mode ? 'secondary' : 'outline'} androidFeedback="scale" accessibilityState={{ selected: appearance === mode }} haptic="selection" onPress={() => { void setAppearancePreference(mode); }}><Text>{mode[0].toUpperCase() + mode.slice(1)}</Text></Button>)}
        </View>
        <Text role="heading" className="text-lg font-nav-medium pt-4">Interaction</Text>
        <View className="flex-row items-center justify-between gap-4 py-2">
          <View className="flex-1 gap-1">
            <Text className="font-nav-medium">Haptic feedback</Text>
            <Text variant="muted">{hapticsEnabled ? 'Small selection ticks and button feedback.' : 'Feedback is off.'}</Text>
          </View>
          {Platform.OS === 'ios' ? <NativeSwitch testID="settings-haptics" accessibilityLabel="Haptic feedback" value={hapticsEnabled} onValueChange={changeHaptics} trackColor={{ true: theme.primary }} /> :
            <Switch testID="settings-haptics" accessibilityLabel="Haptic feedback" checked={hapticsEnabled} onCheckedChange={changeHaptics} />}
        </View>
        {isStoreBuild ? <JellyfinSettings /> : <AccountSettings />}
        <MetadataSettings />
        <Text role="heading" className="text-lg font-nav-medium pt-4">About</Text>
        <Button testID="open-licenses" variant="outline" className="justify-between" onPress={() => router.push('/licenses')}><Text>Open source licenses</Text><Icon as={ChevronRight} size={18} /></Button>
        {/* Developer tools stay out of a released store build. */}
        {(!isStoreBuild || __DEV__) && <>
          <Button testID="open-design-system" variant="outline" className="justify-between" onPress={() => router.push('/design-system')}><Text>Design system</Text><Icon as={ChevronRight} size={18} /></Button>
          <Button testID="open-playback-lab" variant="outline" className="justify-between" onPress={() => router.push('/playback-lab')}><Text>Playback lab</Text><Icon as={ChevronRight} size={18} /></Button>
        </>}
        <Text variant="muted">Navigator Mobile</Text>
        <View className="gap-2">
          <Image source={TMDB_LOGO} style={{ width: 68, height: 20 }} contentFit="contain" contentPosition="left center" accessibilityLabel="TMDB" accessible />
          <Text variant="muted">Movie and TV data by TMDB. Streaming availability by JustWatch (US).</Text>
          <Text variant="muted">This product uses the TMDB API but is not endorsed or certified by TMDB.</Text>
        </View>
      </View>
    </ScrollView>
  );
}
