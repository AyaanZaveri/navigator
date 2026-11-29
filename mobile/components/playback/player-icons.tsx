import { Icon } from '@/components/ui/icon';
import type { PlayerVideoFit } from '@/lib/player-presentation';
import { Crop, MoveHorizontal, RotateCcw, RotateCw, Scan } from 'lucide-react-native';
import { StyleSheet, Text, View } from 'react-native';

const FIT_ICONS: Record<PlayerVideoFit, typeof Scan> = {
  contain: Scan,
  cover: Crop,
  fill: MoveHorizontal,
};

/** Path-only Lucide icons keyed by mode so Android Fabric always renders every framing state. */
export function VideoFitIcon({ mode, size = 19, color = '#ffffff' }: {
  mode: PlayerVideoFit;
  size?: number;
  color?: string;
}) {
  const Component = FIT_ICONS[mode];
  return <Icon key={`fit-${mode}`} as={Component} size={size} color={color} />;
}

/** 10-second rewind/forward icons matching native Apple TV and Android media players. */
export function Seek10Icon({ direction, size = 30, color = '#ffffff' }: {
  direction: 'backward' | 'forward';
  size?: number;
  color?: string;
}) {
  return (
    <View pointerEvents="none" style={[styles.seekWrap, { width: size, height: size }]}>
      <Icon as={direction === 'backward' ? RotateCcw : RotateCw} size={size} strokeWidth={1.85} color={color} />
      <Text
        allowFontScaling={false}
        style={[
          styles.seekLabel,
          { color, fontSize: Math.round(size * 0.31), lineHeight: Math.round(size * 0.36) },
        ]}
      >
        10
      </Text>
    </View>
  );
}

const styles = StyleSheet.create({
  seekWrap: { alignItems: 'center', justifyContent: 'center', position: 'relative' },
  seekLabel: {
    position: 'absolute',
    fontFamily: 'SunghyunSans-Bold',
    fontVariant: ['tabular-nums'],
    paddingTop: 2,
  },
});
