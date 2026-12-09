import AsyncStorage from '@react-native-async-storage/async-storage';
import type { ButtonProps } from '@/components/ui/button';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { GlassButton } from '@/components/ui/glass-button';
import { episodeCode } from './episode-rail';
import type { MediaEpisode, MediaItem } from '@/lib/home-catalog';
import { formatPlaybackTime } from '@/lib/playback-fixtures';
import { THEME } from '@/lib/theme';
import { Heart, Play, ServerOff, Shuffle } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { useEffect, useState } from 'react';
import { StyleSheet, View } from 'react-native';

function SecondaryDetailAction(props: ButtonProps) {
  return <GlassButton {...props} surfaceStyle={styles.glass} size="icon" className="rounded-full" />;
}

export function DetailActions({ item, episode, resumePosition, episodes, onShuffle, onPlay, missing = false }: {
  item: MediaItem;
  /** The signed-in Jellyfin library does not have this title. */
  missing?: boolean;
  episode?: Pick<MediaEpisode, 'season' | 'number'>;
  /** Saved progress, in seconds, for the movie or episode that Play starts. */
  resumePosition?: number;
  episodes: MediaEpisode[];
  onShuffle: (episode: MediaEpisode) => void;
  onPlay?: () => void;
}) {
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const light = colorScheme !== 'dark';
  const [liked, setLiked] = useState(false);
  const key = `navigator.liked.${item.type}.${item.id}`;
  useEffect(() => {
    let current = true;
    void AsyncStorage.getItem(key).then(value => { if (current) setLiked(value === '1'); }).catch(() => {});
    return () => { current = false; };
  }, [key]);
  const like = () => {
    const next = !liked;
    setLiked(next);
    void AsyncStorage.setItem(key, next ? '1' : '0').catch(() => {});
  };
  const shuffle = () => {
    if (!episodes.length) return;
    const available = episodes.filter(row => !row.released || !Number.isFinite(Date.parse(row.released)) || Date.parse(row.released) <= Date.now());
    if (!available.length) return;
    const alternatives = available.filter(row => row.season !== episode?.season || row.number !== episode?.number);
    const choices = alternatives.length ? alternatives : available;
    onShuffle(choices[Math.floor(Math.random() * choices.length)]);
  };
  // As on web: Resume when the target has saved progress. A show names the
  // episode. A movie names the position it resumes from.
  const resume = typeof resumePosition === 'number' && resumePosition > 0;
  const verb = resume ? 'Resume' : 'Play';
  const detail = episode ? episodeCode(episode) : resume ? `from ${formatPlaybackTime(resumePosition)}` : undefined;
  return (
    <View className="flex-row items-center gap-2" testID="detail-actions">
      <View className="flex-1">
        {missing ? (
          // A status, not a control: a flat muted capsule in the Play button's
          // slot and shape. It has no glass, border or press feedback.
          <View testID="detail-not-in-library" accessible accessibilityRole="text" className="min-h-12 flex-row items-center justify-center gap-2 rounded-full bg-muted px-4">
            <Icon as={ServerOff} size={18} color={theme.mutedForeground} accessible={false} />
            <Text className="shrink text-[15px] font-nav-medium text-muted-foreground">Not in your Jellyfin library</Text>
          </View>
        ) : <GlassButton
          testID="detail-play"
          accessibilityLabel={detail ? `${verb} ${detail}` : verb}
          className="rounded-full min-h-12"
          androidVariant="default"
          glassAppearance={light ? 'dark' : 'light'}
          glassTintColor={light ? '#0a0a0a' : '#ffffff'}
          haptic="impact"
          onPress={onPlay}
          disabled={!onPlay}
          accessibilityHint={onPlay ? 'Find streams' : 'No episode is available to select'}>
          <Icon as={Play} fill={theme.background} color={theme.background} size={20} />
          <Text className="shrink text-[17px] font-nav-semibold" style={{ color: theme.background }}>{verb}{detail ? <Text className="text-[17px] font-nav-medium tabular-nums" style={{ color: light ? '#d4d4d4' : '#555555' }}> {detail}</Text> : null}</Text>
        </GlassButton>}
      </View>
      {item.type === 'series' && !missing && <SecondaryDetailAction testID="detail-shuffle" accessibilityLabel="Choose a random episode" disabled={!episodes.length} haptic="selection" onPress={shuffle}><Icon as={Shuffle} size={20} /></SecondaryDetailAction>}
      <SecondaryDetailAction testID="detail-like" accessibilityLabel={liked ? 'Remove local like' : 'Like this title'} accessibilityState={{ selected: liked }} haptic="selection" onPress={like}><Icon as={Heart} size={20} color={liked ? theme.primary : theme.foreground} fill={liked ? theme.primary : 'transparent'} /></SecondaryDetailAction>
    </View>
  );
}
const styles = StyleSheet.create({
  glass: { width: 48, height: 48, padding: 0, borderRadius: 24, alignItems: 'center', justifyContent: 'center' },
});
