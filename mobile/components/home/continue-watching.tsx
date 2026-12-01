import { HorizontalRail } from '@/components/media/horizontal-rail';
import { ProgressiveArtwork } from '@/components/effects/progressive-artwork';
import { Text } from '@/components/ui/text';
import { useMediaZoomLayer } from '@/components/media/media-zoom-layer';
import { MediaZoomSource, useMediaZoomEnabled } from '@/components/media/media-zoom-source';
import { TitleWordmark } from '@/components/media/title-wordmark';
import { useTitleLogoState, useTitleQuery, type TitleLogo } from '@/lib/title-cache';
import { heroLogoFallback } from '@/lib/artwork-quality';
import { artworkUrl } from '@/lib/home-catalog';
import { isResumeBackdropAllowed, preferredResumeArtwork, resumeArtwork, resumeArtworkCandidates, resumeCardLayout, type ResumeArtwork, type ResumeItem } from '@/lib/continue-watching';
import { useExhaustedArtworkRetry } from '@/lib/use-exhausted-artwork-retry';
import { triggerHaptic } from '@/lib/haptics';
import { THEME } from '@/lib/theme';
import { useCardPressMotion } from '@/lib/use-card-press-motion';
import { Link, type Href } from 'expo-router';
import { Play } from 'lucide-react-native';
import { memo, useCallback, useMemo, useState } from 'react';
import { Platform, Pressable, StyleSheet, View, useWindowDimensions } from 'react-native';
import Animated from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

const RESUME_INDICATOR_COLOR = '#dedede';

const ResumeCard = memo(function ResumeCard({ item, width, onOpen }: { item: ResumeItem; width: number; onOpen: (item: ResumeItem) => void }) {
  const zoomEnabled = useMediaZoomEnabled();
  const zoomLayer = useMediaZoomLayer(zoomEnabled);
  const motion = useCardPressMotion(item.id, 0.985, !zoomEnabled);
  const [failed, setFailed] = useState<string[]>([]);
  const backdropHeight = Math.round(width * 9 / 16);
  const { data: detail } = useTitleQuery(item.type, item.id);
  const candidate = resumeArtwork(item, detail, failed);
  // Keep a displayed backdrop until its textless replacement can display.
  // If refreshed metadata identifies it as title-bearing, remove it at once.
  const [presented, setPresented] = useState<ResumeArtwork>();
  const safePresented = presented?.source && isResumeBackdropAllowed(presented.source, item, detail) ? presented : undefined;
  const preferred = preferredResumeArtwork(candidate, safePresented, failed);
  const requested = preferred.source;
  const current = safePresented?.source && !failed.includes(safePresented.source) ? safePresented.source : requested;
  const candidates = useMemo(() => resumeArtworkCandidates(item, detail), [item, detail]);
  useExhaustedArtworkRetry(item.type + ':' + item.id, candidates, failed, setFailed, !!current);
  const pending = requested && requested !== current ? requested : undefined;
  const layers = current ? (pending ? [current, pending] : [current]) : [];
  const [presentedLogo, setPresentedLogo] = useState<TitleLogo>();
  const [failedLogos, setFailedLogos] = useState<string[]>([]);
  const logoUri = [presentedLogo?.uri, detail?.logo, item.logo].map(artworkUrl)
    .find(uri => uri && !failedLogos.includes(uri));
  const alternateLogoUri = heroLogoFallback(item.id);
  const { logo: decodedLogo, unavailable: logoUnavailable } = useTitleLogoState(logoUri,
    alternateLogoUri && !failedLogos.includes(alternateLogoUri) ? alternateLogoUri : undefined);
  const logo = presentedLogo?.uri && !failedLogos.includes(presentedLogo.uri) ? presentedLogo : decodedLogo;
  const failLogo = (uri: string | undefined) => {
    if (uri) setFailedLogos(previous => previous.includes(uri) ? previous : [...previous, uri]);
  };
  const progress = item.duration > 0 ? Math.min(1, item.position / item.duration) : 0;
  const remaining = Math.max(0, Math.ceil((item.duration - item.position) / 60));
  const resumeHref: Href = item.target.type === 'series'
    ? { pathname: '/series/[id]', params: { id: item.id, season: String(item.target.season), episode: String(item.target.episode), resume: String(item.position) } }
    : { pathname: '/movie/[id]', params: { id: item.id, resume: String(item.position) } };
  return (
    <Link href={resumeHref} push asChild>
      <Pressable accessibilityRole="button" accessibilityLabel={`Resume ${item.name}${item.caption ? ', ' + item.caption : ''}${item.duration ? ', ' + remaining + ' minutes left' : ''}`}
        onPressIn={() => { zoomLayer.prepare(); motion.onPressIn(); }} onPressOut={() => { motion.onPressOut(); zoomLayer.releasePress(); }} onPress={() => { zoomLayer.activate(); triggerHaptic('selection'); onOpen(item); }} style={{ width, zIndex: zoomLayer.raised ? 1 : undefined }}>
        <Animated.View style={zoomEnabled ? undefined : motion.style}>
          <MediaZoomSource enabled={zoomEnabled} radius={styles.card.borderRadius}>
            <View collapsable={false} style={StyleSheet.flatten([styles.card, { minHeight: backdropHeight }])}>
              {layers.map(uri => <View key={uri} pointerEvents="none" style={[StyleSheet.absoluteFill, { opacity: uri === current ? 1 : 0 }]}>
                <ProgressiveArtwork uri={uri} quality="episode" episodeBlurPlacement="lower" backgroundColor={THEME.dark.card} retainOnBlur revealImmediately
                  onBaseDisplayed={() => { if (uri === requested) setPresented(previous => previous?.source === uri ? previous : preferred); }}
                  onError={() => setFailed(previous => previous.includes(uri) ? previous : [...previous, uri])} />
              </View>)}
              <View pointerEvents="none" style={[styles.titleArea, { minHeight: Math.round(backdropHeight * 0.55) }]}>
                {logo ? <TitleWordmark key={logo.uri} logo={logo} uri={logo.uri} light={false} artworkShadow
                  slot={{ width: Math.min(width * 0.78, width - 32), height: backdropHeight * 0.36 }}
                  canvasWidth={width - 32}
                  onDisplayed={() => setPresentedLogo(logo)} onError={() => failLogo(logo.uri)} />
                  : logoUnavailable && <Text className="font-nav-semibold" style={styles.fallbackTitle} numberOfLines={2}>{item.name}</Text>}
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
  const isPad = Platform.OS === 'ios' && Platform.isPad;
  const { width: cardWidth, gutter, gap } = resumeCardLayout(available, fontScale, isPad);
  const padding = { paddingLeft: gutter + left, paddingRight: gutter + right };
  const renderItem = useCallback(({ item }: { item: ResumeItem }) => <ResumeCard item={item} width={cardWidth} onOpen={onOpen} />, [cardWidth, onOpen]);
  if (!items.length) return null;
  return <View className="gap-3" testID="continue-watching">
    <Text role="heading" className={available >= 720 ? 'text-2xl font-nav-semibold tracking-tight' : 'text-xl font-nav-semibold tracking-tight'} style={padding}>Continue Watching</Text>
    <HorizontalRail kind="resume" data={items} keyExtractor={item => item.type + ':' + item.id}
      viewport={available} itemWidth={cardWidth} gap={gap} leadingInset={padding.paddingLeft}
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
