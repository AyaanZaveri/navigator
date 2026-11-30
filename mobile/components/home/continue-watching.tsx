import { HorizontalRail } from '@/components/media/horizontal-rail';
import { ProgressiveArtwork } from '@/components/effects/progressive-artwork';
import { Text } from '@/components/ui/text';
import { MediaZoomSource } from '@/components/media/media-zoom-source';
import { TitleWordmark } from '@/components/media/title-wordmark';
import { useTitleLogo, useTitleQuery } from '@/lib/title-cache';
import { episodeCardLayout } from '@/lib/episode-card';
import { resumeArtwork, resumeArtworkCandidates, type ResumeItem } from '@/lib/continue-watching';
import { useExhaustedArtworkRetry } from '@/lib/use-exhausted-artwork-retry';
import { triggerHaptic } from '@/lib/haptics';
import { THEME } from '@/lib/theme';
import { useCardPressMotion } from '@/lib/use-card-press-motion';
import { Link, type Href } from 'expo-router';
import { Play } from 'lucide-react-native';
import { memo, useCallback, useMemo, useState } from 'react';
import { Pressable, StyleSheet, View, useWindowDimensions } from 'react-native';
import Animated from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

const RESUME_INDICATOR_COLOR = '#dedede';

const ResumeCard = memo(function ResumeCard({ item, width, onOpen }: { item: ResumeItem; width: number; onOpen: (item: ResumeItem) => void }) {
  const motion = useCardPressMotion(item.id, 0.985);
  const [failed, setFailed] = useState<string[]>([]);
  const backdropHeight = Math.round(width * 9 / 16);
  const { data: detail } = useTitleQuery(item.type, item.id);
  const requested = resumeArtwork(item, detail, failed);
  // A metadata refresh can replace an ordinary backdrop with title-bearing
  // artwork. Keep the old image visible until the replacement actually loads.
  const [presented, setPresented] = useState(requested);
  const [displayedSource, setDisplayedSource] = useState<string>();
  const current = !presented.source || presented.source === requested.source || failed.includes(presented.source) ? requested : presented;
  // A delayed retry must never displace the last successfully presented
  // backdrop, even if every replacement candidate was unavailable.
  const candidates = useMemo(() => resumeArtworkCandidates(item, detail), [item, detail]);
  useExhaustedArtworkRetry(item.type + ':' + item.id, candidates, failed, setFailed, !!current.source);
  const pending = requested.source && requested.source !== current.source ? requested : undefined;
  const layers = pending ? [current, pending] : [current];
  const branded = current.branded && displayedSource === current.source;
  const logoUri = current.logo;
  const logo = useTitleLogo(current.branded ? undefined : logoUri);
  const progress = item.duration > 0 ? Math.min(1, item.position / item.duration) : 0;
  const remaining = Math.max(0, Math.ceil((item.duration - item.position) / 60));
  const resumeHref: Href = item.target.type === 'series'
    ? { pathname: '/series/[id]/[season]/[episode]', params: { id: item.id, season: String(item.target.season), episode: String(item.target.episode), resume: String(item.position) } }
    : { pathname: '/movie/[id]', params: { id: item.id, resume: String(item.position) } };
  return (
    <Link href={resumeHref} push asChild>
      <Pressable accessibilityRole="button" accessibilityLabel={`Resume ${item.name}${item.caption ? ', ' + item.caption : ''}${item.duration ? ', ' + remaining + ' minutes left' : ''}`}
        onPressIn={motion.onPressIn} onPressOut={motion.onPressOut} onPress={() => { triggerHaptic('selection'); onOpen(item); }} style={{ width }}>
        <Animated.View style={motion.style}>
          <MediaZoomSource>
            <View collapsable={false} style={[styles.card, { minHeight: backdropHeight }]}>
              {layers.map(layer => layer.source && <View key={layer.source} pointerEvents="none" style={[StyleSheet.absoluteFill, { opacity: layer.source === current.source ? 1 : 0 }]}>
                <ProgressiveArtwork uri={layer.source} quality="episode" episodeBlurPlacement="lower" backgroundColor={THEME.dark.card} retainOnBlur revealImmediately
                  onBaseDisplayed={() => {
                    if (layer.source === current.source || layer.source === requested.source) setDisplayedSource(layer.source);
                    if (layer.source === requested.source) setPresented(layer);
                  }}
                  onError={() => setFailed(previous => previous.includes(layer.source!) ? previous : [...previous, layer.source!])} />
              </View>)}
              <View pointerEvents="none" style={[styles.titleArea, { minHeight: Math.round(backdropHeight * 0.55) }]}>
                {!branded && (logo
                  ? <TitleWordmark logo={logo} uri={logoUri} light={false} reveal={false} slot={{ width: width * 0.72, height: backdropHeight * 0.384 }} />
                  : <Text className="font-nav-semibold" style={styles.fallbackTitle} numberOfLines={2}>{item.name}</Text>)}
              </View>
              <View style={styles.metadata}>
                <View style={styles.resumeStatus}>
                  <Play size={12} color={RESUME_INDICATOR_COLOR} fill={RESUME_INDICATOR_COLOR} accessibilityElementsHidden importantForAccessibility="no" />
                  {item.duration > 0 && <View style={styles.track}><View style={[styles.fill, { width: `${progress * 100}%` }]} /></View>}
                  {!!item.caption && <Text style={styles.subtitle}>{item.caption}</Text>}
                </View>
                {item.duration > 0 && <Text style={[styles.subtitle, styles.remaining]}>{remaining} min left</Text>}
              </View>
              <View pointerEvents="none" style={styles.outline} />
            </View>
          </MediaZoomSource>
        </Animated.View>
      </Pressable>
    </Link>
  );
});

export const ContinueWatching = memo(function ContinueWatching({ items, onOpen }: { items: ResumeItem[]; onOpen: (item: ResumeItem) => void }) {
  const { width, fontScale } = useWindowDimensions();
  const { left, right } = useSafeAreaInsets();
  const available = width - left - right;
  const gutter = available >= 1024 ? 32 : available >= 720 ? 24 : 16;
  const cardWidth = episodeCardLayout(available, fontScale).width;
  const padding = { paddingLeft: gutter + left, paddingRight: gutter + right };
  const renderItem = useCallback(({ item }: { item: ResumeItem }) => <ResumeCard item={item} width={cardWidth} onOpen={onOpen} />, [cardWidth, onOpen]);
  if (!items.length) return null;
  return <View className="gap-3" testID="continue-watching">
    <Text role="heading" className={available >= 720 ? 'text-2xl font-nav-semibold tracking-tight' : 'text-xl font-nav-semibold tracking-tight'} style={padding}>Continue Watching</Text>
    <HorizontalRail kind="resume" data={items} keyExtractor={item => item.type + ':' + item.id}
      viewport={available} itemWidth={cardWidth} gap={12} leadingInset={padding.paddingLeft}
      contentContainerStyle={{ ...padding, paddingBottom: 4 }} renderItem={renderItem} />
  </View>;
});
const styles = StyleSheet.create({
  card: { borderRadius: 12, overflow: 'hidden', backgroundColor: THEME.dark.card },
  titleArea: { flexGrow: 1, justifyContent: 'center', alignItems: 'center', paddingHorizontal: 16 },
  outline: { ...StyleSheet.absoluteFill, borderRadius: 12, borderWidth: 1, borderColor: '#ffffff1f' },
  fallbackTitle: { color: '#fff', fontSize: 20, lineHeight: 24, textAlign: 'center', textShadowColor: '#000000b3', textShadowRadius: 5 },
  metadata: { flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'space-between', alignItems: 'center', columnGap: 8, rowGap: 4, paddingHorizontal: 12, paddingTop: 6, paddingBottom: 12 },
  resumeStatus: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', gap: 6 },
  subtitle: { color: '#dedede', fontSize: 13, lineHeight: 18 },
  remaining: { fontVariant: ['tabular-nums'], marginStart: 'auto' },
  track: { width: 36, height: 4, borderRadius: 2, backgroundColor: '#ffffff40', overflow: 'hidden' },
  fill: { height: 4, backgroundColor: RESUME_INDICATOR_COLOR, borderRadius: 2 },
});
