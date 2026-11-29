import type { PlayerVideoFit } from '@/lib/player-presentation';
import Svg, { Path, Text as SvgText } from 'react-native-svg';

/** Path-only video framing icons so Android Fabric never drops SVG rect primitives on mode changes. */
export function VideoFitIcon({ mode, size = 19, color = '#ffffff' }: {
  mode: PlayerVideoFit;
  size?: number;
  color?: string;
}) {
  if (mode === 'contain') {
    return (
      <Svg key="fit-contain" width={size} height={size} viewBox="0 0 24 24" fill="none">
        <Path d="M3 7V5a2 2 0 0 1 2-2h2" stroke={color} strokeWidth={2} strokeLinecap="round" strokeLinejoin="round" />
        <Path d="M17 3h2a2 2 0 0 1 2 2v2" stroke={color} strokeWidth={2} strokeLinecap="round" strokeLinejoin="round" />
        <Path d="M21 17v2a2 2 0 0 1-2 2h-2" stroke={color} strokeWidth={2} strokeLinecap="round" strokeLinejoin="round" />
        <Path d="M7 21H5a2 2 0 0 1-2-2v-2" stroke={color} strokeWidth={2} strokeLinecap="round" strokeLinejoin="round" />
      </Svg>
    );
  }
  if (mode === 'cover') {
    return (
      <Svg key="fit-cover" width={size} height={size} viewBox="0 0 24 24" fill="none">
        <Path d="M6 2v14a2 2 0 0 0 2 2h14" stroke={color} strokeWidth={2} strokeLinecap="round" strokeLinejoin="round" />
        <Path d="M18 22V8a2 2 0 0 0-2-2H2" stroke={color} strokeWidth={2} strokeLinecap="round" strokeLinejoin="round" />
      </Svg>
    );
  }
  return (
    <Svg key="fit-fill" width={size} height={size} viewBox="0 0 24 24" fill="none">
      <Path
        d="M4 5h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2Z"
        stroke={color}
        strokeWidth={2}
        strokeLinecap="round"
        strokeLinejoin="round"
      />
      <Path d="m8 10-2 2 2 2" stroke={color} strokeWidth={1.75} strokeLinecap="round" strokeLinejoin="round" />
      <Path d="m16 10 2 2-2 2" stroke={color} strokeWidth={1.75} strokeLinecap="round" strokeLinejoin="round" />
    </Svg>
  );
}

/** 10-second rewind/forward icons matching native media players. */
export function Seek10Icon({ direction, size = 30, color = '#ffffff' }: {
  direction: 'backward' | 'forward';
  size?: number;
  color?: string;
}) {
  return (
    <Svg key={`seek10-${direction}`} width={size} height={size} viewBox="0 0 24 24" fill="none">
      {direction === 'backward' ? (
        <>
          <Path d="M3 12a9 9 0 1 0 3-6.7L3 8" stroke={color} strokeWidth={1.9} strokeLinecap="round" strokeLinejoin="round" />
          <Path d="M3 3v5h5" stroke={color} strokeWidth={1.9} strokeLinecap="round" strokeLinejoin="round" />
        </>
      ) : (
        <>
          <Path d="M21 12a9 9 0 1 1-3-6.7L21 8" stroke={color} strokeWidth={1.9} strokeLinecap="round" strokeLinejoin="round" />
          <Path d="M21 3v5h-5" stroke={color} strokeWidth={1.9} strokeLinecap="round" strokeLinejoin="round" />
        </>
      )}
      <SvgText
        x="12"
        y="15.2"
        fill={color}
        fontSize="8.2"
        fontWeight="700"
        textAnchor="middle"
      >
        10
      </SvgText>
    </Svg>
  );
}
