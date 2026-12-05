import { useCardMenuOpen } from '@/components/media/card-menu';
import { useCardMenuOpen } from '@/components/media/card-menu';
import { railRenderPolicy } from '@/lib/list-render-policy';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import type { MediaNetwork } from '@/lib/home-catalog';
import { networkLogoFor, networkLogoXml } from '@/lib/network-logos';
import { THEME } from '@/lib/theme';
import { Tv } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { FlatList, StyleSheet, View, useWindowDimensions } from 'react-native';
import { SvgXml } from 'react-native-svg';

function NetworkTile({ network }: { network: MediaNetwork }) {
  const { colorScheme } = useColorScheme();
  const dark = colorScheme === 'dark';
  const theme = THEME[dark ? 'dark' : 'light'];
  const surface = dark ? theme.card : theme.secondary;
  const mark = networkLogoFor(network.name);
  const width = mark ? Math.min(88, 34 * mark.aspect) : 0;
  return <View style={styles.tile} accessible accessibilityLabel={network.name}>
    <View className="items-center justify-center overflow-hidden rounded-lg" style={[styles.logo, { backgroundColor: surface }]}>
      {mark ? <SvgXml xml={networkLogoXml(mark, theme.foreground, surface)} width={width} height={width / mark.aspect} accessible={false} />
        : <Icon as={Tv} size={23} className="text-muted-foreground" accessible={false} />}
    </View>
    <Text className="text-xs font-nav-medium text-center text-muted-foreground">{network.name}</Text>
  </View>;
}

/** These are credited TV networks, not streaming availability or studios. */
export function NetworkCredits({ networks, bleed }: { networks?: MediaNetwork[]; bleed: { left: number; right: number } }) {
  const { width } = useWindowDimensions();
  const cardMenuOpen = useCardMenuOpen();
  if (!networks?.length) return null;
  return <View className="gap-3" testID="title-networks">
    <Text role="heading" className="text-xl font-nav-semibold">Networks</Text>
    <FlatList horizontal scrollEnabled={!cardMenuOpen} showsHorizontalScrollIndicator={false} data={networks} keyExtractor={network => network.id}
      {...railRenderPolicy('network', networks.length, width, 128)} style={{ marginLeft: -bleed.left, marginRight: -bleed.right }} contentContainerStyle={[styles.rail, { paddingLeft: bleed.left, paddingRight: bleed.right }]}
      getItemLayout={(_, index) => ({ length: 112, offset: bleed.left + 128 * index, index })}
      renderItem={({ item: network }) => <NetworkTile network={network} />} />
  </View>;
}

const styles = StyleSheet.create({
  rail: { gap: 16 },
  tile: { width: 112, gap: 8 },
  logo: { height: 56, paddingHorizontal: 12, paddingVertical: 8 },
});
