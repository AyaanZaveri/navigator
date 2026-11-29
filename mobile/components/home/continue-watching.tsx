import { ProgressiveArtwork } from '@/components/effects/progressive-artwork';
import { Text } from '@/components/ui/text';
import { TitleWordmark } from '@/components/media/title-wordmark';
import { useTitleLogo, useTitleQuery } from '@/lib/title-cache';
import { episodeArtworkSampleQueryOptions } from '@/lib/artwork-brightness-query';
import { episodeCardLayout } from '@/lib/episode-card';
import { resumeArtwork, type ResumeItem } from '@/lib/continue-watching';
import { triggerHaptic } from '@/lib/haptics';
import { THEME } from '@/lib/theme';
import { useCardPressMotion } from '@/lib/use-card-press-motion';
import { useQuery } from '@tanstack/react-query';
import { Play } from 'lucide-react-native';
import { memo, useState } from 'react';
import { FlatList, Pressable, StyleSheet, View, useWindowDimensions } from 'react-native';
import Animated from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

const RESUME_INDICATOR_COLOR = '#dedede';

const ResumeCard = memo(function ResumeCard({ item, width, onOpen }: { item: ResumeItem; width: number; onOpen: (item: ResumeItem) => void }) {
  const motion = useCardPressMotion(item.id, 0.985);
  const [failed, setFailed] = useState<string[]>([]);
  const [height, setHeight] = useState(0);
  const imageHeight = Math.round(width * 9 / 16);
  const artworkHeight = Math.round(width * 0.49);
  const { data: detail } = useTitleQuery(item.type, item.id);
  const { source, branded, logo: logoUri } = resumeArtwork(item, detail, failed);
  const logo = useTitleLogo(branded ? undefined : logoUri);
  const { data: sample, isPending } = useQuery({ ...episodeArtworkSampleQueryOptions(source), enabled: !!source });
  const progress = item.duration > 0 ? Math.min(1, item.position / item.duration) : 0;
  const remaining = Math.max(0, Math.ceil((item.duration - item.position) / 60));
  const caption = item.type === 'series' ? item.caption : undefined;
  const totalHeight = height || artworkHeight + 36;
  return <Pressable accessibilityRole="button" accessibilityLabel={[`Resume ${item.name}`, caption, item.duration ? `${remaining} minutes left` : undefined].filter(Boolean).join(', ')}
    onPressIn={motion.onPressIn} onPressOut={motion.onPressOut} onPress={() => { triggerHaptic('selection'); onOpen(item); }} style={{ width }}>
    <Animated.View style={[styles.card, motion.style]} onLayout={event => setHeight(event.nativeEvent.layout.height)}>
      {source && <ProgressiveArtwork uri={source} quality="episode" episodeBlurPlacement="lower" backgroundColor={THEME.dark.card}
        episodeImageHeight={imageHeight} episodeContentStart={artworkHeight / totalHeight} episodeImageEnd={imageHeight / totalHeight}
        episodeBrightness={sample?.brightness} episodeDiffusionUri={sample?.diffusionUri} episodeMaterialPending={isPending}
        onError={() => setFailed(previous => [...previous, source])} />}
      <View pointerEvents="none" style={{ height: artworkHeight, justifyContent: 'center', alignItems: 'center', paddingHorizontal: 16 }}>
        {!branded && (logo
          ? <TitleWordmark logo={logo} uri={logoUri} light={false} slot={{ width: width * 0.72, height: artworkHeight * 0.48 }} />
          : <Text className="font-nav-semibold" style={styles.fallbackTitle} numberOfLines={2}>{item.name}</Text>)}
      </View>
      <View style={styles.metadata}>
        <View style={styles.resumeStatus}>
          <Play size={12} color={RESUME_INDICATOR_COLOR} fill={RESUME_INDICATOR_COLOR} accessibilityElementsHidden importantForAccessibility="no" />
          {item.duration > 0 && <View style={styles.track}><View style={[styles.fill, { width: `${progress * 100}%` }]} /></View>}
          {caption && <Text style={styles.subtitle}>{caption}</Text>}
        </View>
        {item.duration > 0 && <Text style={[styles.subtitle, styles.remaining]}>{remaining} min left</Text>}
      </View>
      <View pointerEvents="none" style={styles.outline} />
    </Animated.View>
  </Pressable>;
});

export function ContinueWatching({ items, onOpen }: { items: ResumeItem[]; onOpen: (item: ResumeItem) => void }) {
  const { width, fontScale } = useWindowDimensions();
  const { left, right } = useSafeAreaInsets();
  const available = width - left - right;
  const gutter = available >= 1024 ? 32 : available >= 720 ? 24 : 16;
  const cardWidth = episodeCardLayout(available, fontScale).width;
  const padding = { paddingLeft: gutter + left, paddingRight: gutter + right };
  if (!items.length) return null;
  return <View className="gap-3" testID="continue-watching">
    <Text role="heading" className={available >= 720 ? 'text-2xl font-nav-semibold tracking-tight' : 'text-xl font-nav-semibold tracking-tight'} style={padding}>Continue Watching</Text>
    <FlatList horizontal data={items} keyExtractor={item => item.type + ':' + item.id}
      showsHorizontalScrollIndicator={false} contentContainerStyle={{ ...padding, gap: 12, paddingBottom: 4 }}
      initialNumToRender={Math.ceil(available / (cardWidth + 12)) + 1} windowSize={3}
      renderItem={({ item }) => <ResumeCard item={item} width={cardWidth} onOpen={onOpen} />} />
  </View>;
}
const styles = StyleSheet.create({
  card: { borderRadius: 12, overflow: 'hidden', backgroundColor: THEME.dark.card },
  outline: { ...StyleSheet.absoluteFill, borderRadius: 12, borderWidth: 1, borderColor: '#ffffff1f' },
  fallbackTitle: { color: '#fff', fontSize: 20, lineHeight: 24, textAlign: 'center', textShadowColor: '#000000b3', textShadowRadius: 5 },
  metadata: { flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'space-between', alignItems: 'center', columnGap: 8, rowGap: 4, paddingHorizontal: 12, paddingTop: 6, paddingBottom: 12 },
  resumeStatus: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', gap: 6 },
  subtitle: { color: '#dedede', fontSize: 13, lineHeight: 18 },
  remaining: { fontVariant: ['tabular-nums'], marginStart: 'auto' },
  track: { width: 36, height: 4, borderRadius: 2, backgroundColor: '#ffffff40', overflow: 'hidden' },
  fill: { height: 4, backgroundColor: RESUME_INDICATOR_COLOR, borderRadius: 2 },
});
