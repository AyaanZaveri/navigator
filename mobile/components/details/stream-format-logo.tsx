import { Image } from 'expo-image';
import { useViewport } from '@/lib/viewport';
import { StyleSheet, Text, View } from 'react-native';
import Svg, { Path } from 'react-native-svg';

// Bundled format artwork. Vision and Atmos use Dolby's official vertical
// media-kit lockups, as used for compact Apple TV format metadata.
// https://news.dolby.com/en-WW/assets/228231/
// https://news.dolby.com/en-WW/assets/228229/
const formatLogos: Record<string, { source: number; whiteSource?: number; width: number; height: number }> = {
  bluray: { source: require('../../assets/images/stream-formats/bluray.png'), width: 37, height: 20 },
  dvd: { source: require('../../assets/images/stream-formats/dvd.png'), width: 36, height: 16 },
  'dolby-vision': { source: require('../../assets/images/stream-formats/dolby-vision-stacked.png'), width: 52, height: 52 * 138 / 372 },
  hdr10plus: { source: require('../../assets/images/stream-formats/hdr10plus.png'), width: 63, height: 14 },
  atmos: { source: require('../../assets/images/stream-formats/dolby-atmos-stacked.png'), width: 52, height: 52 * 138 / 372 },
  truehd: { source: require('../../assets/images/stream-formats/dolby-truehd.png'), width: 74, height: 18 },
  'dts-x': { source: require('../../assets/images/stream-formats/dts-x.png'), width: 49, height: 16 },
  // Monochrome IMAX wordmark: https://commons.wikimedia.org/wiki/File:IMAX.svg
  imax: { source: require('../../assets/images/stream-formats/imax.png'), width: 68, height: 68 * 95 / 500 },
  av1: {
    source: require('../../assets/images/stream-formats/av1-black.png'),
    whiteSource: require('../../assets/images/stream-formats/av1-white.png'),
    width: 32,
    height: 18,
  },
};

function formatKey(format: string) {
  const normalized = format.toLowerCase().replace(/\s+/g, '-');
  return ({ 'blu-ray': 'bluray', 'dolby-atmos': 'atmos', 'hdr10+': 'hdr10plus', 'dts:x': 'dts-x' } as Record<string, string>)[normalized] ?? normalized;
}

export function hasStreamFormatLogo(format: string) {
  const key = formatKey(format);
  return key === 'dd+' || key === 'dd' || !!formatLogos[key];
}

/** Shared artwork for passive stream badges and interactive quality chips. */
export function StreamFormatLogo({ format, color, lightInk, compact = false }: {
  format: string;
  color: string;
  lightInk: boolean;
  compact?: boolean;
}) {
  const { fontScale } = useViewport();
  const scale = (compact ? 0.8 : 1) * Math.min(2, Math.max(1, fontScale));
  const key = formatKey(format);
  if (key === 'dd+' || key === 'dd') {
    return <View accessible={false} style={styles.dolbyLabel}>
      {/* The double-D glyph is the original mark from public/logo/formats/dolby-vision.svg. */}
      <Svg width={20 * scale} height={14 * scale} viewBox="0 0 17.0869904 12.0119934">
        <Path fill={color} d="M0,12.0119934h1.7720032c3.3089905,0,6.0059967-2.697998,6.0059967-6.0059814C7.7779999,2.6960144,5.0809937,0,1.7720032,0H0V12.0119934z M17.0869904,0h-1.7719879c-3.3090057,0-6.0070038,2.6960144-6.0070038,6.006012c0,3.3079834,2.697998,6.0059814,6.0070038,6.0059814h1.7719879V0z" />
      </Svg>
      <Text style={{ fontFamily: 'SunghyunSans-SemiBold', fontSize: compact ? 12 : 14, color }}>{key.toUpperCase()}</Text>
    </View>;
  }
  const logo = formatLogos[key];
  if (!logo) return null;
  return <Image accessible={false} source={lightInk ? logo.whiteSource ?? logo.source : logo.source}
    tintColor={logo.whiteSource ? undefined : color} contentFit="contain"
    style={{ width: logo.width * scale, height: logo.height * scale, maxWidth: '100%' }} />;
}

const styles = StyleSheet.create({
  dolbyLabel: { flexDirection: 'row', alignItems: 'center', gap: 4, flexShrink: 1 },
});
