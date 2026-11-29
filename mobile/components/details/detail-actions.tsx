import AsyncStorage from '@react-native-async-storage/async-storage';
import { Button, type ButtonProps } from '@/components/ui/button';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { GlassButton } from '@/components/ui/glass-button';
import { AndroidBackOutline } from './android-back-outline';
import { episodeCode } from './episode-rail';
import type { MediaEpisode, MediaItem } from '@/lib/home-catalog';
import { THEME } from '@/lib/theme';
import { androidButtonRipple } from '@/lib/interaction-policy';
import { ChevronLeft, Heart, Play, Shuffle } from 'lucide-react-native';
import { useColorScheme } from 'nativewind';
import { useEffect, useState } from 'react';
import { Platform, StyleSheet, View, type View as NativeView } from 'react-native';
import { BlurView } from 'expo-blur';
import type { RefObject } from 'react';
import Animated from 'react-native-reanimated';
import type { useCollapsibleHeader } from '@/lib/use-collapsible-header';

export function DetailBackControl({ onBack, blurTarget, collapsed = false, collapsedSurfaceStyle }: {
  onBack: () => void; blurTarget: RefObject<NativeView | null>; collapsed?: boolean; collapsedSurfaceStyle?: ReturnType<typeof useCollapsibleHeader>['surfaceStyle'];
}) {
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  if (Platform.OS === 'ios') return <GlassButton testID="title-detail-back" size="icon-compact" androidVariant="ghost" accessibilityLabel="Go back" className="rounded-full" haptic="selection" onPress={onBack}>
    <Icon as={ChevronLeft} size={21} color={theme.foreground} />
  </GlassButton>;
  const collapsedFill = colorScheme === 'dark' ? '#303030' : theme.muted;
  return <Button testID="title-detail-back" size="icon-compact" variant="ghost" accessibilityLabel="Go back" className="rounded-full" style={{ borderWidth: 0 }}
    android_ripple={androidButtonRipple(Platform.OS, !collapsed || colorScheme === 'dark')} haptic="selection" onPress={onBack}
    surface={<View pointerEvents="none" style={[StyleSheet.absoluteFill, styles.androidBackSurface]}>
      <BlurView blurTarget={blurTarget} blurMethod="dimezisBlurViewSdk31Plus" tint="dark" intensity={65} style={StyleSheet.absoluteFill} />
      <View style={[StyleSheet.absoluteFill, { backgroundColor: '#28282855' }]} />
      {collapsedSurfaceStyle && <Animated.View style={[StyleSheet.absoluteFill, { backgroundColor: collapsedFill }, collapsedSurfaceStyle]} />}
      <AndroidBackOutline lightSurface={collapsed && colorScheme !== 'dark'} />
    </View>}>
    <Icon as={ChevronLeft} size={21} color={!collapsed ? '#fff' : theme.foreground} />
  </Button>;
}

function SecondaryDetailAction(props: ButtonProps) {
  return <GlassButton {...props} surfaceStyle={styles.glass} size="icon" className="rounded-full" />;
}

export function DetailActions({ item, episode, episodes, onShuffle, onPlay }: {
  item: MediaItem;
  episode?: Pick<MediaEpisode, 'season' | 'number'>;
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
  return (
    <View className="flex-row items-center gap-2" testID="detail-actions">
      <View className="flex-1">
        <GlassButton
          testID="detail-play"
          accessibilityLabel={episode ? `Play ${episodeCode(episode)}` : 'Play'}
          className="rounded-full min-h-12"
          androidVariant="default"
          glassAppearance={light ? 'dark' : 'light'}
          glassTintColor={light ? '#0a0a0a' : '#ffffff'}
          haptic="impact"
          onPress={onPlay}
          disabled={!onPlay}
          accessibilityHint={onPlay ? 'Find streams' : 'No episode is available to select'}>
          <Icon as={Play} fill={theme.background} color={theme.background} size={20} />
          <Text className="shrink text-[17px] font-nav-semibold" style={{ color: theme.background }}>Play{episode ? <Text className="text-[17px] font-nav-medium" style={{ color: light ? '#d4d4d4' : '#555555' }}> {episodeCode(episode)}</Text> : null}</Text>
        </GlassButton>
      </View>
      {item.type === 'series' && <SecondaryDetailAction testID="detail-shuffle" accessibilityLabel="Choose a random episode" disabled={!episodes.length} haptic="selection" onPress={shuffle}><Icon as={Shuffle} size={20} /></SecondaryDetailAction>}
      <SecondaryDetailAction testID="detail-like" accessibilityLabel={liked ? 'Remove local like' : 'Like this title'} accessibilityState={{ selected: liked }} haptic="selection" onPress={like}><Icon as={Heart} size={20} color={liked ? theme.primary : theme.foreground} fill={liked ? theme.primary : 'transparent'} /></SecondaryDetailAction>
    </View>
  );
}
const styles = StyleSheet.create({
  glass: { width: 48, height: 48, padding: 0, borderRadius: 24, alignItems: 'center', justifyContent: 'center' },
  androidBackSurface: { borderRadius: 20, overflow: 'hidden', backgroundColor: '#28282844' },
});
