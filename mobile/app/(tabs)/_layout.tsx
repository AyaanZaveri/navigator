import { NativeTabs } from 'expo-router/unstable-native-tabs';
import { useColorScheme } from 'nativewind';
import { useAppearancePreference } from '@/lib/appearance';
import { Platform } from 'react-native';
import { THEME } from '@/lib/theme';
import { CardMenuHost } from '@/components/media/card-menu';
import { FloatingTabs } from '@/components/navigation/floating-tab-bar';
import { tabsOrientation } from '@/lib/app-orientation';

export default function TabLayout() {
  // Android card menus blur the whole screen, tab bar included, so the host wraps the tabs.
  // The Material bottom navigation view cannot float, so Android draws its own bar.
  return <CardMenuHost>{Platform.OS === 'android' ? <FloatingTabs /> : <IosTabs />}</CardMenuHost>;
}

function IosTabs() {
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const appearance = useAppearancePreference();
  return (
    <NativeTabs tintColor={theme.foreground} sidebarAdaptable={false}
      unstable_nativeProps={{ colorScheme: appearance === 'system' ? 'inherit' : appearance }}>
      <NativeTabs.Trigger name="index" unstable_nativeProps={{ orientation: tabsOrientation }} testID="tab-home" disableAutomaticContentInsets>
        <NativeTabs.Trigger.Icon sf={{ default: 'house', selected: 'house.fill' }} />
        <NativeTabs.Trigger.Label>Home</NativeTabs.Trigger.Label>
      </NativeTabs.Trigger>
      <NativeTabs.Trigger name="search" unstable_nativeProps={{ orientation: tabsOrientation }} testID="tab-search">
        <NativeTabs.Trigger.Icon sf="magnifyingglass" />
        <NativeTabs.Trigger.Label>Search</NativeTabs.Trigger.Label>
      </NativeTabs.Trigger>
      <NativeTabs.Trigger name="settings" unstable_nativeProps={{ orientation: tabsOrientation }} testID="tab-settings">
        <NativeTabs.Trigger.Icon sf="gearshape" />
        <NativeTabs.Trigger.Label>Settings</NativeTabs.Trigger.Label>
      </NativeTabs.Trigger>
    </NativeTabs>
  );
}
