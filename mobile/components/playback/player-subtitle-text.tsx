import { memo } from 'react';
import { StyleSheet, Text, View } from 'react-native';
import {
  PLAYER_SUBTITLE_COLOR,
  PLAYER_SUBTITLE_FONT,
  PLAYER_SUBTITLE_LINE_HEIGHT,
  PLAYER_SUBTITLE_MAX_WIDTH,
  PLAYER_SUBTITLE_OUTLINE_OFFSETS,
} from '@/lib/player-subtitle-style';

// Keep all copies in the same text box for consistent wrapping. The black
// outline copies do not participate in layout or the accessibility tree.
export const PlayerSubtitleText = memo(function PlayerSubtitleText({
  text,
  fontSize,
}: {
  text: string;
  fontSize: number;
}) {
  const typography = { fontSize, lineHeight: fontSize * PLAYER_SUBTITLE_LINE_HEIGHT };

  return (
    <View style={styles.cue} pointerEvents="none">
      <View accessibilityElementsHidden importantForAccessibility="no-hide-descendants" style={StyleSheet.absoluteFill}>
        {PLAYER_SUBTITLE_OUTLINE_OFFSETS.map(({ x, y }, index) => (
          <Text
            accessible={false}
            key={index}
            style={[styles.text, typography, styles.outline, { transform: [{ translateX: x }, { translateY: y }] }]}
          >
            {text}
          </Text>
        ))}
      </View>
      <Text testID="playback-subtitle-visible" style={[styles.text, typography, styles.foreground]}>
        {text}
      </Text>
    </View>
  );
});

const styles = StyleSheet.create({
  cue: { maxWidth: PLAYER_SUBTITLE_MAX_WIDTH },
  text: {
    fontFamily: PLAYER_SUBTITLE_FONT,
    textAlign: 'center',
    includeFontPadding: false,
  },
  outline: { position: 'absolute', top: 0, right: 0, bottom: 0, left: 0, color: '#000000' },
  foreground: {
    color: PLAYER_SUBTITLE_COLOR,
    textShadowColor: 'rgba(0, 0, 0, 0.65)',
    textShadowOffset: { width: 0, height: 1 },
    textShadowRadius: 2,
  },
});
