import { useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { AnchoredMenu, type AnchoredMenuOverlayHost } from '@/components/ui/anchored-menu';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { triggerHaptic } from '@/lib/haptics';
import { PLAYER_SPEEDS } from '@/lib/player-presentation';
import { requireOptionalNativeModule } from 'expo';
import { Gauge } from 'lucide-react-native';
import type { RefObject } from 'react';
import { Platform, StyleSheet, View } from 'react-native';
import { PlayerChromeButton } from './player-chrome-button';

const nativeUIAvailable = Platform.OS === 'ios' && !!requireOptionalNativeModule('ExpoUI');
const swiftUI = nativeUIAvailable && Platform.OS === 'ios'
  ? require('@expo/ui/swift-ui') as typeof import('@expo/ui/swift-ui')
  : undefined;
const swiftModifiers = nativeUIAvailable && Platform.OS === 'ios'
  ? require('@expo/ui/swift-ui/modifiers') as typeof import('@expo/ui/swift-ui/modifiers')
  : undefined;

const SPEED_OPTIONS = PLAYER_SPEEDS.map(rate => ({
  value: rate,
  label: `${rate}×`,
}));

/** Use the system SwiftUI Menu on iOS and the shared AnchoredMenu on Android, matching SeasonMenu. */
export function PlayerSpeedMenu({
  playbackRate,
  visible,
  overlayHost,
  blurTarget,
  blurActive,
  onSelectSpeed,
}: {
  playbackRate: number;
  visible: boolean;
  overlayHost: AnchoredMenuOverlayHost;
  blurTarget?: RefObject<View | null>;
  blurActive?: boolean;
  onSelectSpeed: (rate: number) => void;
}) {
  const nativeGlass = useLiquidGlassSurfaceAvailable();
  const isCustomSpeed = Math.abs(playbackRate - 1) > 0.01;
  const currentLabel = `${playbackRate}×`;

  const choose = (rate: number) => {
    triggerHaptic('selection');
    onSelectSpeed(rate);
  };

  if (Platform.OS === 'ios' && swiftUI && swiftModifiers) {
    const { Host, Menu, Button: NativeButton, ZStack, Text: NativeText, Image: NativeImage } = swiftUI;
    const {
      accessibilityAddTraits,
      accessibilityLabel,
      font,
      foregroundStyle,
      frame,
      glassEffect,
      menuOrder,
    } = swiftModifiers;

    const triggerModifiers = [
      frame({ width: 40, height: 40 }),
      ...(nativeGlass
        ? [
            glassEffect({
              glass: {
                variant: visible ? 'clear' : 'identity',
                interactive: visible,
                ...(isCustomSpeed ? { tint: 'rgba(255, 255, 255, 0.24)' } : {}),
              },
              shape: 'circle',
            }),
          ]
        : []),
    ];

    return (
      <View pointerEvents={visible ? 'box-none' : 'none'} style={[styles.iosHostWrap, !visible && styles.hiddenHost]}>
        <Host matchContents ignoreSafeArea="all" colorScheme="dark" style={styles.host}>
          <Menu
            modifiers={[accessibilityLabel(`Playback speed, ${currentLabel}`), menuOrder('fixed')]}
            label={
              <ZStack alignment="center" modifiers={triggerModifiers}>
                {isCustomSpeed ? (
                  <NativeText modifiers={[font({ family: 'SunghyunSans-SemiBold', size: 12 }), foregroundStyle('#ffffff')]}>
                    {currentLabel}
                  </NativeText>
                ) : (
                  <NativeImage systemName="gauge.with.needle" modifiers={[font({ size: 18, weight: 'medium' }), foregroundStyle('#ffffff')]} />
                )}
              </ZStack>
            }
          >
            {SPEED_OPTIONS.map(option => {
              const selected = Math.abs(playbackRate - option.value) < 0.01;
              return (
                <NativeButton
                  key={option.value}
                  label={option.label}
                  systemImage={selected ? 'checkmark' : undefined}
                  modifiers={selected ? [accessibilityAddTraits(['isSelected'])] : []}
                  onPress={() => choose(option.value)}
                />
              );
            })}
          </Menu>
        </Host>
      </View>
    );
  }

  return (
    <AnchoredMenu
      options={SPEED_OPTIONS}
      value={playbackRate}
      onValueChange={choose}
      overlayHost={overlayHost}
      appearanceOverride="dark"
      triggerLabel={currentLabel}
      accessibilityLabel="Playback speed"
      dismissLabel="Dismiss playback speed"
      renderTrigger={({ ref, onPress, open, accessibilityLabel }) => (
        <View ref={ref} collapsable={false}>
          <PlayerChromeButton
            accessibilityLabel={accessibilityLabel}
            accessibilityState={{ expanded: open }}
            active={open || isCustomSpeed}
            visible={visible}
            blurTarget={blurTarget}
            blurActive={blurActive}
            onPress={onPress}
          >
            {isCustomSpeed ? (
              <Text style={styles.speedBadgeText}>{currentLabel}</Text>
            ) : (
              <Icon as={Gauge} size={19} color="#ffffff" />
            )}
          </PlayerChromeButton>
        </View>
      )}
    />
  );
}

const styles = StyleSheet.create({
  iosHostWrap: { minWidth: 48, minHeight: 48, alignItems: 'center', justifyContent: 'center', overflow: 'visible' },
  hiddenHost: { opacity: 0 },
  host: { alignItems: 'center', justifyContent: 'center' },
  speedBadgeText: {
    color: '#ffffff',
    fontSize: 12,
    lineHeight: 16,
    fontFamily: 'SunghyunSans-SemiBold',
    fontVariant: ['tabular-nums'],
  },
});
