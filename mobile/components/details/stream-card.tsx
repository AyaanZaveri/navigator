import { GlassSurface, useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { useViewport } from '@/lib/viewport';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { triggerHaptic } from '@/lib/haptics';
import { getStreamCardMetadata, type StreamChoice, type StreamPlayback } from '@/lib/stream-selection';
import { THEME } from '@/lib/theme';
import { useCardPressMotion } from '@/lib/use-card-press-motion';
import { Star, Zap } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { memo, useMemo, type ReactNode } from 'react';
import { Platform, Pressable, StyleSheet, View, type DimensionValue } from 'react-native';
import Animated from 'react-native-reanimated';
import { hasStreamFormatLogo, StreamFormatLogo } from './stream-format-logo';

/** Resolved rows and placeholders share the same layout and material. */
function StreamCardLayout({ heading, fileSize, stars, metadata, badges }: {
  heading: ReactNode; fileSize?: ReactNode; stars?: ReactNode; metadata?: ReactNode; badges?: ReactNode;
}) {
  return <>
    <View style={styles.identity}>
      <View style={styles.headerRow}>
        <View style={styles.heading}>{heading}</View>
        {fileSize}
      </View>
      {stars}
    </View>
    {metadata && <View style={styles.metadata}>{metadata}</View>}
    {badges && <View style={styles.badges}>{badges}</View>}
  </>;
}

function StreamCardBadge({ children, label }: { children: ReactNode; label?: string }) {
  const { colorScheme } = useColorScheme();
  const dark = colorScheme === 'dark';
  const theme = THEME[dark ? 'dark' : 'light'];
  const badgeColor = dark ? theme.secondary : theme.background;
  return Platform.OS === 'ios'
    ? <GlassSurface accessible={!!label} accessibilityLabel={label} style={[{ padding: 0 }, styles.badge]}
        fallbackStyle={{ backgroundColor: badgeColor, borderWidth: 0 }}>{children}</GlassSurface>
    : <View accessible={!!label} accessibilityLabel={label} style={[styles.badge, { backgroundColor: badgeColor }]}>{children}</View>;
}

function StreamCardFrame({ stream, action, onSelect, accessibilityLabel, children }: {
  stream?: StreamChoice; action?: StreamPlayback['kind']; onSelect?: () => void; accessibilityLabel?: string; children: ReactNode;
}) {
  const { colorScheme } = useColorScheme();
  const dark = colorScheme === 'dark';
  const theme = THEME[dark ? 'dark' : 'light'];
  const notice = !action;
  const glass = Platform.OS === 'ios';
  const nativeGlass = useLiquidGlassSurfaceAvailable();
  const motion = useCardPressMotion(stream, 0.985, !nativeGlass);
  const cardColor = dark ? theme.card : theme.muted;
  const body = <View style={styles.content}>{children}</View>;
  const pressProps = {
    accessibilityRole: 'button' as const,
    accessibilityLabel,
    accessibilityHint: action === 'native' ? 'Play this stream' : 'Open this link in another app',
    pressRetentionOffset: 16,
    onPress: () => { if (onSelect) { triggerHaptic('selection'); onSelect(); } },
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
}

export const StreamCard = memo(function StreamCard({ stream, action, onSelect }: {
  stream: StreamChoice;
  action?: StreamPlayback['kind'];
  onSelect: () => void;
}) {
  const { colorScheme } = useColorScheme();
  const dark = colorScheme === 'dark';
  const theme = THEME[dark ? 'dark' : 'light'];
  const metadata = useMemo(() => getStreamCardMetadata(stream), [stream]);
  const { resolution, source, lightning, stars, badges, filename, fileSize, label, details, summary } = metadata;
  const heading = resolution ?? source ?? label ?? stream.addonName;
  // A Jellyfin description is only the technical line, which the badges already show.
  const detailLines = (stream.jellyfin ? summary : details).filter(line => line !== heading);
  const detailText = detailLines.join('\n');
  const starLabel = `${stars.filter(Boolean).length} of ${stars.length} stars`;
  const accessibilityLabel = [heading, resolution && source, lightning ? 'Provider lightning badge' : undefined,
    fileSize, stars.length ? starLabel : undefined, detailText, filename, ...badges].filter(Boolean).join(', ');
  return <StreamCardFrame stream={stream} action={action} onSelect={onSelect} accessibilityLabel={accessibilityLabel}>
    <StreamCardLayout heading={<>
      <Text className="shrink text-[15px] font-nav-semibold">{heading}</Text>
      {lightning && <Icon as={Zap} size={14} color="#eab308" fill="#eab308" accessibilityLabel="Provider lightning badge" />}
      {resolution && source && <Text className="shrink text-sm font-nav-medium text-muted-foreground">{source}</Text>}
    </>}
      fileSize={!!fileSize && <Text className="text-sm font-nav-semibold" style={styles.fileSize}>{fileSize}</Text>}
      stars={!!stars.length && <View accessible accessibilityLabel={starLabel} style={styles.stars}>
        {stars.map((filled, index) => <Icon key={index} as={Star} size={14} color={theme.foreground} fill={filled ? theme.foreground : 'none'} />)}
      </View>}
      metadata={(!!detailText || !!filename) && <>
        {!!detailText && <Text className="text-sm leading-5 text-muted-foreground">{detailText}</Text>}
        {!!filename && <Text className="text-sm leading-5 text-muted-foreground">{filename}</Text>}
      </>}
      badges={!!badges.length && badges.map(badge => <StreamCardBadge key={badge} label={badge}>
        {hasStreamFormatLogo(badge)
          ? <StreamFormatLogo format={badge} color={theme.foreground} lightInk={dark} compact />
          : <Text className="text-xs font-nav-semibold">{badge}</Text>}
      </StreamCardBadge>)} />
  </StreamCardFrame>;
});

/** Static bars reserve text line boxes, without inventing streams or ratings. */
export const StreamCardSkeleton = memo(function StreamCardSkeleton() {
  const { colorScheme } = useColorScheme();
  const { fontScale } = useViewport();
  const ink = colorScheme === 'dark' ? '#ffffff24' : '#00000014';
  const line = (width: DimensionValue, lineHeight = 20, barHeight = 11) => (
    <View style={{ width, height: lineHeight * fontScale, justifyContent: 'center' }}>
      <View style={{ width: '100%', height: barHeight * fontScale, borderRadius: 4, backgroundColor: ink }} />
    </View>
  );
  return <View pointerEvents="none" accessible={false} accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
    <StreamCardFrame>
      <StreamCardLayout heading={<>{line(60, 22, 13)}{line(46, 20, 11)}</>}
        fileSize={<View style={styles.fileSize}>{line(46, 20, 11)}</View>}
        metadata={<><View>{line('46%')}{line('70%')}</View>{line('90%')}</>}
        badges={<>{[28, 36, 18].map(width => <StreamCardBadge key={width}>{line(width, 16, 9)}</StreamCardBadge>)}</>} />
    </StreamCardFrame>
  </View>;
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
