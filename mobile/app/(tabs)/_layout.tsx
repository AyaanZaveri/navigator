import { NativeTabs } from 'expo-router/unstable-native-tabs';
import { useColorScheme } from 'nativewind';
import { useAppearancePreference } from '@/lib/appearance';
import { Platform } from 'react-native';
import { THEME } from '@/lib/theme';
import { CardMenuHost } from '@/components/media/card-menu';

export default function TabLayout() {
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const appearance = useAppearancePreference();
  // Android card menus blur the whole screen, tab bar included, so the host wraps the tabs.
  return (
    <CardMenuHost>
    <NativeTabs tintColor={theme.foreground} sidebarAdaptable={false}
      unstable_nativeProps={{ colorScheme: appearance === 'system' ? 'inherit' : appearance }} {...(Platform.OS === 'android' ? {
      backgroundColor: theme.background, indicatorColor: theme.muted,
      labelVisibilityMode: 'labeled' as const,
      labelStyle: { fontFamily: 'SunghyunSans-Medium' },
    } : {})}>
      <NativeTabs.Trigger name="index" testID="tab-home" disableAutomaticContentInsets={Platform.OS === 'ios'}>
        <NativeTabs.Trigger.Icon sf={{ default: 'house', selected: 'house.fill' }} src={require('@/assets/images/tab-icons/home.png')} />
        <NativeTabs.Trigger.Label>Home</NativeTabs.Trigger.Label>
      </NativeTabs.Trigger>
      <NativeTabs.Trigger name="search" testID="tab-search">
        <NativeTabs.Trigger.Icon sf="magnifyingglass" src={require('@/assets/images/tab-icons/search.png')} />
        <NativeTabs.Trigger.Label>Search</NativeTabs.Trigger.Label>
      </NativeTabs.Trigger>
      <NativeTabs.Trigger name="settings" testID="tab-settings">
        <NativeTabs.Trigger.Icon sf="gearshape" src={require('@/assets/images/tab-icons/settings.png')} />
        <NativeTabs.Trigger.Label>Settings</NativeTabs.Trigger.Label>
      </NativeTabs.Trigger>
    </NativeTabs>
    </CardMenuHost>
  );
}
