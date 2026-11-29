import { Button } from '@/components/ui/button';
import { Text } from '@/components/ui/text';
import { formatPlaybackTime, seekTarget } from '@/lib/playback-fixtures';
import { useEffect, useState } from 'react';
import { ActivityIndicator, Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { useAetherPlayer } from './aether-player';
import { AetherTrackControls } from './aether-track-controls';

export function AetherCatalogPlayer({ source, headers, onRetry }: { source: string; headers?: Record<string, string>; onRetry: () => void }) {
  const { status, video, toggle, seek, selectAudio, selectSubtitle } = useAetherPlayer({ source, headers });
  const [progressed, setProgressed] = useState(false);
  useEffect(() => { if (status.currentTime > 0.5) setProgressed(true); }, [status.currentTime]);
  const [trackWidth, setTrackWidth] = useState(0);
  const [showTracks, setShowTracks] = useState(false);
  const target = (fraction: number) => {
    const time = seekTarget(status.duration, fraction);
    if (time !== null) seek(time);
  };
  return <View className="flex-1">
    <Text testID="catalog-player-engine-aether" className="text-xs text-white/60 px-4">AetherEngine</Text>
    <View className="flex-1">
      {video}
      {!status.firstFrame && !status.failed && <View pointerEvents="none" style={[StyleSheet.absoluteFill, styles.center]}>
        <ActivityIndicator color="#fff" accessibilityLabel="Loading stream" />
      </View>}
      {status.failed && <View style={[StyleSheet.absoluteFill, styles.center, { backgroundColor: '#000' }]} className="gap-4 px-6">
        <Text testID="catalog-player-error" accessibilityRole="alert" className="text-center text-white">Could not play this stream. Retry or choose another stream.</Text>
        <Button variant="secondary" onPress={onRetry}><Text>Retry</Text></Button>
      </View>}
    </View>
    {!status.failed && <View className="gap-2 px-4 pb-2">
      <View className="flex-row items-center justify-between">
        <Text testID={status.firstFrame ? 'catalog-player-first-frame' : undefined} className="text-white">
          {status.firstFrame ? (status.ended ? 'Ended' : status.isPlaying ? 'Playing' : 'Paused') : 'Loading video…'}
        </Text>
        <Text testID={progressed ? 'catalog-player-progress' : undefined} className="text-white" style={{ fontVariant: ['tabular-nums'] }}>
          {formatPlaybackTime(status.currentTime)} / {formatPlaybackTime(status.duration)}
        </Text>
      </View>
      <Pressable testID="catalog-player-timeline" accessibilityRole="adjustable" accessibilityLabel="Playback timeline"
        accessibilityValue={{ min: 0, max: Math.max(1, Math.round(status.duration)), now: Math.max(0, Math.min(Math.max(1, Math.round(status.duration)), Math.round(status.currentTime))) }}
        accessibilityActions={[{ name: 'increment' }, { name: 'decrement' }]}
        onAccessibilityAction={({ nativeEvent }) => target((status.currentTime + (nativeEvent.actionName === 'increment' ? 10 : -10)) / status.duration)}
        onLayout={event => setTrackWidth(event.nativeEvent.layout.width)}
        onPress={event => target(trackWidth > 0 ? event.nativeEvent.locationX / trackWidth : Number.NaN)} disabled={!status.canSeek} className="h-12 justify-center">
        <View pointerEvents="none" className="h-1.5 rounded-full bg-white/20 overflow-hidden">
          <View className="h-full rounded-full bg-white" style={{ width: `${status.duration > 0 ? Math.max(0, Math.min(100, status.currentTime / status.duration * 100)) : 0}%` }} />
        </View>
      </Pressable>
      <View className="flex-row flex-wrap gap-2">
        <Button testID="catalog-player-toggle" variant="secondary" disabled={!status.firstFrame} onPress={toggle}><Text>{status.isPlaying ? 'Pause' : status.ended ? 'Replay' : 'Play'}</Text></Button>
        {(status.audioTracks.length > 0 || status.subtitleTracks.length > 0) && <Button variant="secondary" accessibilityState={{ expanded: showTracks }} onPress={() => setShowTracks(value => !value)}><Text>Audio & subtitles</Text></Button>}
      </View>
      {showTracks && <ScrollView style={{ maxHeight: 180 }}><AetherTrackControls onDark status={status} selectAudio={selectAudio} selectSubtitle={selectSubtitle} /></ScrollView>}
    </View>}
  </View>;
}
const styles = StyleSheet.create({ center: { alignItems: 'center', justifyContent: 'center' } });
