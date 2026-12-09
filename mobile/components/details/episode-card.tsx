import { ProgressiveArtwork } from '@/components/effects/progressive-artwork';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { MetadataLine } from '@/components/ui/metadata-line';
import { metadataFactLabel } from '@/lib/metadata-facts';
import { episodeCardLayout, episodeMetadataParts } from '@/lib/episode-card';
import { triggerHaptic } from '@/lib/haptics';
import { type MediaEpisode } from '@/lib/home-catalog';
import { artworkCandidates } from '@/lib/artwork-quality';
import { THEME } from '@/lib/theme';
import { useCardPressMotion } from '@/lib/use-card-press-motion';
import { CARD_MENU_HOLD, useCardMenuPress, useHasCardMenu, type BoundCardMenuAction } from '@/components/media/card-menu';
import { EpisodeContextMenu } from './episode-context-menu';
import { nativeArtworkAvailable } from '@/lib/native-artwork';
import { episodeGlassGeometry } from '@/lib/episode-glass';
import { episodeArtworkSampleQueryOptions } from '@/lib/artwork-brightness-query';
import { useQuery } from '@tanstack/react-query';
import { Film } from 'lucide-react-native';
import { memo, useRef, useState } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';
import Animated from 'react-native-reanimated';

export const episodeCode = (episode: Pick<MediaEpisode, 'season' | 'number'>) =>
  `S${String(episode.season).padStart(2, '0')}E${String(episode.number).padStart(2, '0')}`;

type Layout = ReturnType<typeof episodeCardLayout>;

export const EpisodeCard = memo(function EpisodeCard({ episode, layout, fallback, onPress, artworkActive = true }: {
  episode: MediaEpisode; layout: Layout; fallback?: string; onPress: (episode: MediaEpisode) => void; artworkActive?: boolean;
}) {
  const hasMenu = useHasCardMenu();
  const motion = useCardPressMotion(episode.id, 0.985, true, hasMenu ? { scale: 0.96, duration: CARD_MENU_HOLD } : undefined);
  const [failedArtwork, setFailedArtwork] = useState<string[]>([]);
  const [measuredHeight, setMeasuredHeight] = useState(0);
  const [displayedSource, setDisplayedSource] = useState<string>();
  const [nativeFallbackSource, setNativeFallbackSource] = useState<string>();
  const source = artworkCandidates([episode.thumbnail, fallback], 'episode').find(uri => !failedArtwork.includes(uri));
  const minimumHeight = layout.artworkHeight + layout.copyHeight;
  const height = Math.max(minimumHeight, measuredHeight);
  const contentStart = layout.artworkHeight / Math.max(1, height);
  const imageEnd = episodeGlassGeometry(layout.imageHeight, height);
  const { data: sample = null, isPending: samplePending } = useQuery({ ...episodeArtworkSampleQueryOptions(source, imageEnd), enabled: !!source && source === displayedSource && artworkActive && (!nativeArtworkAvailable() || nativeFallbackSource === source) });
  const facts = episodeMetadataParts(episode);
  const label = [episodeCode(episode), episode.name, ...facts.map(metadataFactLabel), episode.description].filter(Boolean).join(', ');
  // The preview uses exactly the same still, glass and text layout as the
  // live card, but never restarts its arrival animation or changes its state.
  const face = (preview: boolean) => <>
    {source ? <ProgressiveArtwork uri={source} backgroundColor={THEME.dark.card} quality="episode" reveal="new" revealImmediately={preview} retainOnBlur={preview}
      renderSize={{ width: layout.width, height }} episodeContentStart={contentStart}
      episodeImageHeight={layout.imageHeight} episodeImageEnd={imageEnd} episodeBrightness={sample?.brightness} episodeGlassUri={sample?.glassUri}
      episodeMaterialPending={samplePending && artworkActive}
      onDisplayed={preview ? undefined : () => setDisplayedSource(source)}
      onNativeFallback={preview ? undefined : () => setNativeFallbackSource(source)}
      onError={preview ? undefined : () => setFailedArtwork(previous => previous.includes(source) ? previous : [...previous, source])} />
      : <View pointerEvents="none" style={[styles.placeholder, { height: layout.artworkHeight }]}><Icon as={Film} size={28} color="#a3a3a3" /></View>}
    <View style={{ height: layout.artworkHeight }} />
    <View style={[styles.copy, { minHeight: layout.copyHeight }]}>
      <View style={styles.copyGroup}>
        <Text className="font-nav-medium" style={styles.eyebrow} numberOfLines={1}>EPISODE {episode.number}</Text>
        <Text className="font-nav-medium" style={styles.title} numberOfLines={layout.titleLines}>{episode.name}</Text>
        {!!episode.description && <Text style={styles.description} numberOfLines={3}>{episode.description}</Text>}
      </View>
      <MetadataLine parts={facts} fontSize={13} color="#dedede" separatorColor="#c7c7c7" align="flex-start" accessible={false} />
    </View>
    <View pointerEvents="none" accessible={false} style={styles.outline} />
  </>;
  const card = useRef<View>(null);
  const action: BoundCardMenuAction = { id: 'play', label: 'Play', subtitle: episodeCode(episode), run: () => onPress(episode) };
  const menuPress = useCardMenuPress({
    anchor: card, scale: motion.scale, onPressIn: motion.onPressIn, onPressOut: motion.onPressOut,
    content: () => ({ actions: [action], label: episode.name, preview: <View style={[styles.card, { width: layout.width }]}>{face(true)}</View> }),
  });
  return (
    <EpisodeContextMenu onPlay={action.run} width={layout.width}>
      <Pressable testID={`episode-card-${episode.season}-${episode.number}`} style={{ width: layout.width }}
        accessibilityRole="button" accessibilityLabel={label} accessibilityHint="Find streams for this episode"
        {...menuPress}
        onPress={() => { triggerHaptic('selection'); onPress(episode); }}>
        {/* Measure stable geometry outside the press transform for the Android lift. */}
        <View ref={card} collapsable={false}>
          <Animated.View style={[styles.card, motion.style]} onLayout={event => {
            const height = Math.round(event.nativeEvent.layout.height);
            setMeasuredHeight(height > minimumHeight + 1 ? height : 0);
          }}>
            {face(false)}
          </Animated.View>
        </View>
      </Pressable>
    </EpisodeContextMenu>
  );
});

const styles = StyleSheet.create({
  card: { borderRadius: 12, overflow: 'hidden', backgroundColor: THEME.dark.card },
  outline: { ...StyleSheet.absoluteFill, borderRadius: 12, borderWidth: 1, borderColor: '#ffffff1f' },
  placeholder: { position: 'absolute', top: 0, left: 0, right: 0, alignItems: 'center', justifyContent: 'center' },
  copy: { paddingHorizontal: 12, paddingTop: 6, paddingBottom: 10, justifyContent: 'space-between', gap: 6 },
  copyGroup: { gap: 2 },
  eyebrow: { color: '#e5e5e5', textShadowColor: '#00000080', textShadowRadius: 3, fontSize: 12, lineHeight: 15, letterSpacing: 0.4 },
  title: { color: '#ffffff', textShadowColor: '#00000080', textShadowRadius: 3, fontSize: 16, lineHeight: 20 },
  description: { color: '#dedede', textShadowColor: '#00000080', textShadowRadius: 3, fontSize: 14, lineHeight: 18 },
});
