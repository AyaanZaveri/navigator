import { useColorScheme } from 'nativewind';
import { View, useWindowDimensions } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type { heroLayout } from '@/lib/hero-presentation';
import { THEME } from '@/lib/theme';

type Layout = ReturnType<typeof heroLayout>;

/** A one-time cold-start placeholder. No pulse, spinner, or network-dependent
 * layout animation. Restored Home content bypasses it completely. */
export function HomeLoadingHero({ layout }: { layout: Layout }) {
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const shade = colorScheme === 'light' ? '#dedede' : '#242424';
  return <View accessibilityRole="progressbar" accessibilityLabel="Loading featured titles"
    style={{ height: layout.height, backgroundColor: theme.background, paddingLeft: layout.leadingPadding, paddingRight: layout.trailingPadding, paddingBottom: 28,
      justifyContent: 'flex-end', alignItems: layout.roomy ? 'flex-start' : 'center', gap: 18 }}>
    <View style={{ width: Math.min(layout.wordmarkWidth, 240), height: 64, borderRadius: 12, backgroundColor: shade }} />
    <View style={{ width: Math.min(layout.wordmarkWidth, 190), height: 12, borderRadius: 6, backgroundColor: shade }} />
    <View style={{ width: 128, height: 48, borderRadius: 24, backgroundColor: shade }} />
    <View style={{ width: 142, height: 28, borderRadius: 14, backgroundColor: shade }} />
  </View>;
}

export function HomeLoadingRail() {
  const { width } = useWindowDimensions();
  const { left, right } = useSafeAreaInsets();
  const { colorScheme } = useColorScheme();
  const shade = colorScheme === 'light' ? '#dedede' : '#242424';
  const available = width - left - right;
  const gutter = available >= 1024 ? 32 : available >= 720 ? 24 : 16;
  const cardWidth = available >= 720 ? 144 : Math.min(152, Math.max(116, Math.floor((available - 32 - 2.35 * 12) / 2.7)));
  return <View accessibilityRole="progressbar" accessibilityLabel="Loading catalogs" style={{ gap: 12, paddingLeft: gutter + left, overflow: 'hidden' }}>
    <View style={{ width: 144, height: 18, backgroundColor: shade, borderRadius: 5 }} />
    <View style={{ flexDirection: 'row', gap: 12 }}>
      {Array.from({ length: Math.ceil(available / (cardWidth + 12)) }, (_, index) => <View key={index} style={{ width: cardWidth, gap: 8 }}>
        <View style={{ width: cardWidth, aspectRatio: 2 / 3, borderRadius: 8, backgroundColor: shade }} />
        <View style={{ width: cardWidth * 0.8, height: 12, backgroundColor: shade, borderRadius: 4 }} />
      </View>)}
    </View>
  </View>;
}
