import { HorizontalRail } from '@/components/media/horizontal-rail';
import { ProgressiveArtwork } from '@/components/effects/progressive-artwork';
import { Text } from '@/components/ui/text';
import { useMediaZoomLayer } from '@/components/media/media-zoom-layer';
import { MediaZoomSource, useMediaZoomEnabled } from '@/components/media/media-zoom-source';
import { TitleWordmark } from '@/components/media/title-wordmark';
import { heroLogoFallback } from '@/lib/artwork-quality';
import { useTitleLogoState, useTitleQuery } from '@/lib/title-cache';
import { continueWatchingKey, preferredResumeArtwork, resumeArtwork, resumeArtworkCandidates, resumeCardLayout, type ResumeArtwork, type ResumeItem } from '@/lib/continue-watching';
import { useExhaustedArtworkRetry } from '@/lib/use-exhausted-artwork-retry';
import { triggerHaptic } from '@/lib/haptics';
import { formatTimeLeft } from '@/lib/time-left';
import { THEME } from '@/lib/theme';
import { useCardPressMotion } from '@/lib/use-card-press-motion';
import { useRouter, type Href } from 'expo-router';
import { CARD_MENU_HOLD, CardLink, useCardPreviewLayout, useCardMenuPress, useHasCardMenu, type BoundCardMenuAction } from '@/components/media/card-menu';
import { cardMenuTriggerStyle, cardTriggerZIndex, resumeCardMenu } from '@/lib/card-menu';
import { stremioStreams } from '@/lib/stream-session';
import { useQueryClient } from '@tanstack/react-query';
import { Play } from 'lucide-react-native';
import { memo, useCallback, useMemo, useRef, useState } from 'react';
import { Alert, Platform, Pressable, StyleSheet, View, useWindowDimensions, type ViewStyle } from 'react-native';
import Animated from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

const RESUME_INDICATOR_COLOR = '#dedede';
// Match the web card's drop shadow so the wordmark stays legible on bright art.
const WORDMARK_SHADOW: ViewStyle | undefined = Platform.OS === 'ios'
  ? { shadowColor: '#000', shadowOffset: { width: 0, height: 1 }, shadowRadius: 4, shadowOpacity: 0.45 }
  : Platform.OS === 'android' && Platform.Version >= 31
    ? { filter: [{ dropShadow: { offsetX: 0, offsetY: 1, standardDeviation: 4, color: 'rgba(0, 0, 0, 0.45)' } }] }
    : undefined;

const ResumeCard = memo(function ResumeCard({ item, width, onOpen, onRemove }: { item: ResumeItem; width: number; onOpen: (item: ResumeItem) => void; onRemove: (item: ResumeItem) => void }) {
  const zoomEnabled = useMediaZoomEnabled();
  const zoomLayer = useMediaZoomLayer(zoomEnabled);
  const hasMenu = useHasCardMenu();
  const motion = useCardPressMotion(item.id, 0.985, !zoomEnabled, hasMenu ? { scale: 0.96, duration: CARD_MENU_HOLD } : undefined);
  const [failed, setFailed] = useState<string[]>([]);
  const backdropHeight = Math.round(width * 9 / 16);
  const { data: detail } = useTitleQuery(item.type, item.id);
  // As on the web, draw the title logo over a textless backdrop. The slot is
  // 78% of the card width and 36% of the 16:9 image height.
  const { logo, unavailable: logoUnavailable } = useTitleLogoState(detail?.logo ?? item.logo, heroLogoFallback(item.id));
  // Like the hero, fade a mark that arrives after its slot, even on a disk
  // cache hit. Keep an already-decoded initial mark immediate on remount.
  const initialLogoUri = useRef(logo?.uri).current;
  const lateLogo = !initialLogoUri || logo?.uri !== initialLogoUri;
  const wordmarkSlot = { width: Math.round(width * 0.78), height: Math.round(width * 0.2025) };
  const candidate = resumeArtwork(item, detail, failed);
  // A metadata refresh can replace an ordinary backdrop with textless
  // artwork. Only retain an image that actually displayed; a cold candidate
  // should not delay the preferred backdrop if metadata arrives first.
  const [presented, setPresented] = useState<ResumeArtwork>();
  const preferred = preferredResumeArtwork(candidate, presented, failed);
  const requested = preferred.source;
  const current = presented?.source && !failed.includes(presented.source) ? presented.source : requested;
  const candidates = useMemo(() => resumeArtworkCandidates(item, detail), [item, detail]);
  useExhaustedArtworkRetry(item.type + ':' + item.id, candidates, failed, setFailed, !!current);
  const pending = requested && requested !== current ? requested : undefined;
  const layers = current ? (pending ? [current, pending] : [current]) : [];
  const progress = item.duration > 0 ? Math.min(1, item.position / item.duration) : 0;
  const remaining = formatTimeLeft(item.duration - item.position);
  const resumeHref: Href = item.target.type === 'series'
    ? { pathname: '/series/[id]', params: { id: item.id, season: String(item.target.season), episode: String(item.target.episode), resume: String(item.position) } }
    : { pathname: '/movie/[id]', params: { id: item.id, resume: String(item.position) } };
  const detailsHref: Href = item.target.type === 'series'
    ? { pathname: '/series/[id]', params: { id: item.id, season: String(item.target.season), episode: String(item.target.episode) } }
    : { pathname: '/movie/[id]', params: { id: item.id } };
  const router = useRouter();
  const card = useRef<View>(null);
  const previewLayout = useCardPreviewLayout();
  const label = `Resume ${item.name}${item.caption ? ', ' + item.caption : ''}${item.duration ? ', ' + remaining.spoken : ''}`;
  const actions: BoundCardMenuAction[] = resumeCardMenu(item).map(action => ({ ...action, run: () => {
    if (action.id === 'resume' || action.id === 'details') { onOpen(item); router.push(action.id === 'resume' ? resumeHref : detailsHref); }
    if (action.id === 'remove') onRemove(item);
  } }));
  const face = (shown: string[], preview: boolean) => <View collapsable={false} style={StyleSheet.flatten([styles.card, { minHeight: backdropHeight }])}>
    {shown.map(uri => <View key={uri} pointerEvents="none" style={[StyleSheet.absoluteFill, { opacity: uri === current ? 1 : 0 }]}>
      <ProgressiveArtwork uri={uri} quality="episode" episodeBlurPlacement="lower" backgroundColor={THEME.dark.card} retainOnBlur revealImmediately
        onBaseDisplayed={preview ? undefined : () => { if (uri === requested) setPresented(previous => previous?.source === uri ? previous : preferred); }}
        onError={preview ? undefined : () => setFailed(previous => previous.includes(uri) ? previous : [...previous, uri])} />
    </View>)}
    <View pointerEvents="none" style={[styles.titleArea, { minHeight: Math.round(backdropHeight * 0.55) }]} />
    {/* Center against the entire card, not the space above the progress row. */}
    <View pointerEvents="none" style={styles.titleOverlay}>
      {logo ? <View style={WORDMARK_SHADOW}><TitleWordmark logo={logo} key={logo.uri} uri={logo.uri} light={false} slot={wordmarkSlot} reveal={preview ? false : 'new'} revealArrival={!preview && lateLogo} /></View>
        : (logoUnavailable || !current) && <Text className="font-nav-semibold" style={styles.fallbackTitle} numberOfLines={2}>{item.name}</Text>}
    </View>
    <View style={styles.metadata}>
      <View style={styles.resumeStatus}>
        <Play size={12} color={RESUME_INDICATOR_COLOR} fill={RESUME_INDICATOR_COLOR} accessibilityElementsHidden importantForAccessibility="no" />
        {item.duration > 0 && <View style={styles.track}><View style={[styles.fill, { width: `${progress * 100}%` }]} /></View>}
        {!!item.caption && <Text style={styles.subtitle}>{item.caption}</Text>}
      </View>
      {item.duration > 0 && <Text style={[styles.subtitle, styles.remaining]}>{remaining.label}</Text>}
    </View>
    <View pointerEvents="none" style={styles.outline} />
  </View>;
  const previewContent = <View style={{ width }}>{face(current ? [current] : [], true)}</View>;
  // Android lifts a copy of the card into the shared card menu. iOS uses the native context menu.
  const menuPress = useCardMenuPress({ anchor: card, scale: motion.scale, onPressIn: motion.onPressIn, onPressOut: motion.onPressOut,
    content: () => ({ actions, label: item.name, preview: previewContent }) });
  return (
    <CardLink href={resumeHref} actions={actions} onPreviewCommit={() => { zoomLayer.activate(); onOpen(item); }}
      preview={previewLayout.size && { ...previewLayout.size, content: previewContent }}>
      <Pressable accessibilityRole="button" accessibilityLabel={label}
        {...menuPress} onPress={() => { zoomLayer.activate(); triggerHaptic('selection'); onOpen(item); }} style={{ ...cardMenuTriggerStyle(width, Platform.OS), zIndex: cardTriggerZIndex(zoomLayer.raised, Platform.OS, actions.length) }}>
        {/* Measure the full card before the press scale is applied. */}
        <View ref={card} collapsable={false} onLayout={previewLayout.onLayout}><Animated.View style={zoomEnabled ? undefined : motion.style}>
          <MediaZoomSource enabled={zoomEnabled} radius={styles.card.borderRadius}>
            {face(layers, false)}
          </MediaZoomSource>
        </Animated.View></View>
      </Pressable>
    </CardLink>
  );
});

export const ContinueWatching = memo(function ContinueWatching({ items, onOpen }: { items: ResumeItem[]; onOpen: (item: ResumeItem) => void }) {
  const { width, fontScale } = useWindowDimensions();
  const { left, right } = useSafeAreaInsets();
  const available = width - left - right;
  const isPad = Platform.OS === 'ios' && Platform.isPad;
  const { width: cardWidth, gutter, gap } = resumeCardLayout(available, fontScale, isPad);
  const padding = { paddingLeft: gutter + left, paddingRight: gutter + right };
  const queryClient = useQueryClient();
  // Hide the card at once, then restore it if Stremio does not accept the change.
  const remove = useCallback(async (item: ResumeItem) => {
    const same = (row: ResumeItem) => row.id === item.id && row.type === item.type;
    await queryClient.cancelQueries({ queryKey: continueWatchingKey });
    const previous = queryClient.getQueryData<ResumeItem[]>(continueWatchingKey);
    queryClient.setQueryData<ResumeItem[]>(continueWatchingKey, rows => rows?.filter(row => !same(row)));
    try {
      await stremioStreams.clearResumePosition(item);
    } catch {
      queryClient.setQueryData(continueWatchingKey, previous);
      Alert.alert('Could not remove from Continue Watching', 'Check your connection and try again.');
    } finally {
      void queryClient.invalidateQueries({ queryKey: continueWatchingKey });
    }
  }, [queryClient]);
  const onRemove = useCallback((item: ResumeItem) => { void remove(item); }, [remove]);
  const renderItem = useCallback(({ item }: { item: ResumeItem }) => <ResumeCard item={item} width={cardWidth} onOpen={onOpen} onRemove={onRemove} />, [cardWidth, onOpen, onRemove]);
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
  titleArea: { flexGrow: 1 },
  titleOverlay: { ...StyleSheet.absoluteFill, justifyContent: 'center', alignItems: 'center', paddingHorizontal: 16 },
  outline: { ...StyleSheet.absoluteFill, borderRadius: 12, borderWidth: 1, borderColor: '#ffffff1f' },
  fallbackTitle: { maxWidth: '78%', color: '#fff', fontSize: 20, lineHeight: 24, textAlign: 'center', textShadowColor: '#000000b3', textShadowRadius: 5 },
  metadata: { flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'space-between', alignItems: 'center', columnGap: 8, rowGap: 4, paddingHorizontal: 12, paddingTop: 6, paddingBottom: 12 },
  resumeStatus: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', gap: 6 },
  subtitle: { color: '#dedede', fontSize: 13, lineHeight: 18 },
  remaining: { fontVariant: ['tabular-nums'], marginStart: 'auto' },
  track: { width: 36, height: 4, borderRadius: 2, backgroundColor: '#ffffff40', overflow: 'hidden' },
  fill: { height: 4, backgroundColor: RESUME_INDICATOR_COLOR, borderRadius: 2 },
});
