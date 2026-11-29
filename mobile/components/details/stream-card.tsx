import { GlassSurface, useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { triggerHaptic } from '@/lib/haptics';
import { getStreamCardMetadata, type StreamChoice, type StreamPlayback } from '@/lib/stream-selection';
import { THEME } from '@/lib/theme';
import { useCardPressMotion } from '@/lib/use-card-press-motion';
import { Star, Zap } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { memo, useMemo } from 'react';
import { Platform, Pressable, StyleSheet, View } from 'react-native';
import Animated from 'react-native-reanimated';
import { hasStreamFormatLogo, StreamFormatLogo } from './stream-format-logo';

export const StreamCard = memo(function StreamCard({ stream, action, onSelect }: {
  stream: StreamChoice;
  action?: StreamPlayback['kind'];
  onSelect: () => void;
}) {
  const { colorScheme } = useColorScheme();
  const dark = colorScheme === 'dark';
  const theme = THEME[dark ? 'dark' : 'light'];
  const metadata = useMemo(() => getStreamCardMetadata(stream), [stream]);
  const { resolution, source, lightning, stars, badges, filename, fileSize, label, details } = metadata;
  const notice = !action;
  const glass = Platform.OS === 'ios';
  const nativeGlass = useLiquidGlassSurfaceAvailable();
  const motion = useCardPressMotion(stream, 0.985, !nativeGlass);
  const heading = resolution ?? source ?? label ?? stream.addonName;
  const detailLines = details.filter(line => line !== heading);
  const detailText = detailLines.join('\n');
  const cardColor = dark ? theme.card : theme.muted;
  const badgeColor = dark ? theme.secondary : theme.background;
  const starLabel = `${stars.filter(Boolean).length} of ${stars.length} stars`;
  const accessibilityLabel = [heading, resolution && source, lightning ? 'Provider lightning badge' : undefined,
    fileSize, stars.length ? starLabel : undefined, detailText, filename, ...badges].filter(Boolean).join(', ');

  const content = <>
    <View style={styles.identity}>
      <View style={styles.headerRow}>
        <View style={styles.heading}>
          <Text className="shrink text-[15px] font-nav-semibold">{heading}</Text>
          {lightning && <Icon as={Zap} size={14} color="#eab308" fill="#eab308" accessibilityLabel="Provider lightning badge" />}
          {resolution && source && <Text className="shrink text-sm font-nav-medium text-muted-foreground">{source}</Text>}
        </View>
        {!!fileSize && <Text className="text-sm font-nav-semibold" style={styles.fileSize}>{fileSize}</Text>}
      </View>
      {!!stars.length && <View accessible accessibilityLabel={starLabel} style={styles.stars}>
        {stars.map((filled, index) => <Icon key={index} as={Star} size={14} color={theme.foreground} fill={filled ? theme.foreground : 'none'} />)}
      </View>}
    </View>
    {(!!detailText || !!filename) && <View style={styles.metadata}>
      {!!detailText && <Text className="text-sm leading-5 text-muted-foreground">{detailText}</Text>}
      {!!filename && <Text className="text-sm leading-5 text-muted-foreground">{filename}</Text>}
    </View>}
    {!!badges.length && <View style={styles.badges}>
      {badges.map(badge => {
        const mark = hasStreamFormatLogo(badge)
          ? <StreamFormatLogo format={badge} color={theme.foreground} lightInk={dark} compact />
          : <Text className="text-xs font-nav-semibold">{badge}</Text>;
        return glass
          ? <GlassSurface key={badge} accessible accessibilityLabel={badge} style={[{ padding: 0 }, styles.badge]}
              fallbackStyle={{ backgroundColor: badgeColor, borderWidth: 0 }}>{mark}</GlassSurface>
          : <View key={badge} accessible accessibilityLabel={badge} style={[styles.badge, { backgroundColor: badgeColor }]}>{mark}</View>;
      })}
    </View>}
  </>;

  const body = <View style={styles.content}>{content}</View>;
  const pressProps = {
    accessibilityRole: 'button' as const,
    accessibilityLabel,
    accessibilityHint: action === 'native' ? 'Play this stream' : 'Open this link in another app',
    pressRetentionOffset: 16,
    onPress: () => { triggerHaptic('selection'); onSelect(); },
  };
  const card = glass
    ? <GlassSurface isInteractive={!notice} style={[styles.card, (!nativeGlass || notice) && styles.clippedCard, { padding: 0 }]}
        fallbackStyle={{ backgroundColor: cardColor, borderWidth: 0 }}>
        {nativeGlass && !notice ? <Pressable {...pressProps}>{body}</Pressable> : body}
      </GlassSurface>
    : <View style={[styles.card, styles.clippedCard, { backgroundColor: cardColor }]}>{body}</View>;
  if (notice || nativeGlass) return card;
  return <Pressable {...pressProps} onPressIn={motion.onPressIn} onPressOut={motion.onPressOut}>
    <Animated.View style={motion.style}>{card}</Animated.View>
  </Pressable>;
});

const styles = StyleSheet.create({
  card: { borderRadius: 16, borderCurve: 'continuous' },
  clippedCard: { overflow: 'hidden' },
  // The inset belongs to an ordinary View, not a Pressable style callback.
  content: { minHeight: 48, paddingHorizontal: 16, paddingVertical: 16, gap: 12 },
  identity: { gap: 4 },
  headerRow: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', columnGap: 12, rowGap: 4 },
  heading: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', columnGap: 8, rowGap: 4, minWidth: 0, flexShrink: 1 },
  metadata: { gap: 6, minWidth: 0 },
  fileSize: { marginStart: 'auto', flexShrink: 1, fontVariant: ['tabular-nums'] },
  badges: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', gap: 6 },
  badge: { borderRadius: 6, minHeight: 24, maxWidth: '100%', justifyContent: 'center', paddingHorizontal: 7, paddingVertical: 4 },
  stars: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', gap: 2 },
});
