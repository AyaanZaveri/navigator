import { Icon } from '@/components/ui/icon';
import type { PlayerVideoFit } from '@/lib/player-presentation';
import { Crop, MoveHorizontal, Scan } from 'lucide-react-native';
import Svg, { Path, Rect } from 'react-native-svg';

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

/**
 * Back 10 and Forward 10 glyphs drawn on the Lucide grid: a 24 x 24 view box,
 * round caps and joins, and at least 1 unit of padding. The default stroke is
 * 1.75 units, so the digit counters stay open at transport sizes. The open
 * ring follows the SF Symbols `gobackward.10` silhouette, with the arrowhead
 * at 12 o'clock pointing in the seek direction. The digits are stroked paths,
 * so they match the ring weight and stay centered without font metrics.
 * Only the ring mirrors. The digits never do.
 */
const SEEK_RING = {
  backward: 'M10 4.5h2a8.5 8.5 0 1 1-7.36 4.25',
  forward: 'M14 4.5h-2a8.5 8.5 0 1 0 7.36 4.25',
} as const;
const SEEK_ARROW = {
  backward: 'M12.5 2 10 4.5 12.5 7',
  forward: 'M11.5 2 14 4.5 11.5 7',
} as const;

export function Seek10Icon({ direction, size = 30, color = '#ffffff', strokeWidth = 1.75 }: {
  direction: 'backward' | 'forward';
  size?: number;
  color?: string;
  strokeWidth?: number;
}) {
  return (
    <Svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      stroke={color}
      strokeWidth={strokeWidth}
      strokeLinecap="round"
      strokeLinejoin="round"
    >
      <Path d={SEEK_RING[direction]} />
      <Path d={SEEK_ARROW[direction]} />
      <Path d="M7.75 11 9.25 9.5v7" />
      <Rect x={12.25} y={9.5} width={4.25} height={7} rx={2.125} />
    </Svg>
  );
}
