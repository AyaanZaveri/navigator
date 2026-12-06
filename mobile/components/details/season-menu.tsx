import { AnchoredMenu, type AnchoredMenuOverlayHost } from '@/components/ui/anchored-menu';
import { triggerHaptic } from '@/lib/haptics';
import { THEME } from '@/lib/theme';
import { requireOptionalNativeModule } from 'expo';
import { useColorScheme } from 'nativewind';
import { useState } from 'react';
import { Platform, StyleSheet } from 'react-native';

// Older iOS development clients may not contain Expo UI. Android retains
// the existing anchored selector and its native ripple/blur treatment.
const nativeUIAvailable = Platform.OS === 'ios' && !!requireOptionalNativeModule('ExpoUI');
const swiftUI = nativeUIAvailable && Platform.OS === 'ios'
  ? require('@expo/ui/swift-ui') as typeof import('@expo/ui/swift-ui') : undefined;
const swiftModifiers = nativeUIAvailable && Platform.OS === 'ios'
  ? require('@expo/ui/swift-ui/modifiers') as typeof import('@expo/ui/swift-ui/modifiers') : undefined;

const SEASON_LABEL_HEIGHT = 48;

type SeasonMenuProps = {
  seasons: { number: number; name: string }[];
  season: number;
  onSeason: (season: number) => void;
  overlayHost: AnchoredMenuOverlayHost;
};

/** Use the system action menu on iOS and the established anchored menu on Android. */
export function SeasonMenu({ seasons, season, onSeason, overlayHost }: SeasonMenuProps) {
  const { colorScheme } = useColorScheme();
  // A matchContents host starts at 0x0 until SwiftUI reports its size, so
  // its first frames draw the label centered on a zero frame (shifted left
  // and up) and the rail below jumps when the real height arrives.
  const [measured, setMeasured] = useState(false);
  const name = seasons.find(row => row.number === season)?.name ?? `Season ${season}`;
  const choose = (value: number) => {
    if (!seasons.some(row => row.number === value)) return;
    triggerHaptic('selection');
    if (value !== season) onSeason(value);
  };

  if (seasons.length > 1 && swiftUI && swiftModifiers) {
    const { Host, Menu, Button: NativeButton, HStack, Text: NativeText, Image: NativeImage } = swiftUI;
    const { accessibilityAddTraits, accessibilityIdentifier, accessibilityLabel, font, foregroundStyle, frame, menuOrder } = swiftModifiers;
    const theme = THEME[colorScheme ?? 'light'];
    return <Host matchContents ignoreSafeArea="all" colorScheme={colorScheme ?? 'light'}
      onLayoutContent={({ nativeEvent }) => { if (nativeEvent.width > 0 && nativeEvent.height > 0) setMeasured(true); }}
      style={[styles.host, !measured && styles.unmeasured]}>
      <Menu testID="season-picker" modifiers={[accessibilityIdentifier('season-picker'), accessibilityLabel(`Choose season, ${name}`), menuOrder('fixed')]}
        label={<HStack alignment="center" spacing={4} modifiers={[frame({ minHeight: SEASON_LABEL_HEIGHT })]}>
          <NativeText modifiers={[font({ family: 'SunghyunSans-SemiBold', size: 20, textStyle: 'title3' }), foregroundStyle(theme.foreground)]}>{name}</NativeText>
          <NativeImage systemName="chevron.up.chevron.down" modifiers={[font({ size: 16, weight: 'semibold' }), foregroundStyle(theme.mutedForeground)]} />
        </HStack>}>
        {/* Ordinary actions retain the system menu appearance without the
            picker-style selected-row alignment across the trigger. */}
        {seasons.map(row => <NativeButton key={row.number} label={row.name}
          modifiers={[accessibilityIdentifier(`season-option-${row.number}`), ...(row.number === season ? [accessibilityAddTraits(['isSelected'])] : [])]}
          onPress={() => choose(row.number)} />)}
      </Menu>
    </Host>;
  }
  return <AnchoredMenu
    options={seasons.map(row => ({ value: row.number, label: row.name }))}
    value={season} onValueChange={onSeason} overlayHost={overlayHost}
    triggerLabel={name}
    accessibilityLabel="Choose season" dismissLabel="Dismiss seasons" staticWhenSingle
    testIDs={{ trigger: 'season-picker', heading: 'season-heading', menu: 'season-menu', option: value => `season-option-${value}` }} />;
}

const styles = StyleSheet.create({
  // Reserve the label's 48pt row so the rail never moves when it measures.
  host: { alignSelf: 'flex-start', maxWidth: '100%', minHeight: SEASON_LABEL_HEIGHT },
  unmeasured: { opacity: 0 },
});
