import { Button } from '@/components/ui/button';
import { Text } from '@/components/ui/text';
import { View } from 'react-native';
import type { AetherStatus, AetherTrack } from './aether-player';

function trackLabel(track: AetherTrack, index: number) {
  return [track.name || track.language || `Track ${index + 1}`, track.codec].filter(Boolean).join(' · ');
}

export function AetherTrackControls({ status, selectAudio, selectSubtitle, onDark = false }: {
  onDark?: boolean; status: AetherStatus; selectAudio: (id: number) => void; selectSubtitle: (id: number) => void;
}) {
  return <View className="gap-2">
    {status.audioTracks.length > 0 && <>
      <Text variant="muted" className={onDark ? "text-white/70" : undefined}>Audio</Text>
      <View className="flex-row flex-wrap gap-2">
        {status.audioTracks.map((track, index) => <Button key={track.id} testID={index === 0 ? 'playback-audio-select-first' : `playback-audio-select-${index}`}
          variant={status.activeAudioTrackId === track.id ? 'default' : 'outline'} accessibilityState={{ selected: status.activeAudioTrackId === track.id }} onPress={() => selectAudio(track.id)}>
          <Text>{trackLabel(track, index)}</Text>
        </Button>)}
      </View>
      {status.activeAudioTrackId >= 0 && <Text testID="playback-audio-active" variant="muted" className={onDark ? "text-white/70" : undefined}>Audio track selected</Text>}
    </>}
    {status.subtitleTracks.length > 0 && <>
      <Text variant="muted" className={onDark ? "text-white/70" : undefined}>Subtitles</Text>
      <View className="flex-row flex-wrap gap-2">
        <Button testID="playback-subtitle-off" variant={status.activeSubtitleTrackId < 0 ? 'default' : 'outline'} accessibilityState={{ selected: status.activeSubtitleTrackId < 0 }} onPress={() => selectSubtitle(-1)}><Text>Off</Text></Button>
        {status.subtitleTracks.map((track, index) => <Button key={track.id} testID={index === 0 ? 'playback-subtitle-select-first' : `playback-subtitle-select-${index}`}
          variant={status.activeSubtitleTrackId === track.id ? 'default' : 'outline'} accessibilityState={{ selected: status.activeSubtitleTrackId === track.id }} onPress={() => selectSubtitle(track.id)}>
          <Text>{trackLabel(track, index)}</Text>
        </Button>)}
      </View>
      {status.activeSubtitleTrackId >= 0 && <Text testID="playback-subtitle-active" variant="muted" className={onDark ? "text-white/70" : undefined}>Subtitle track selected</Text>}
    </>}
  </View>;
}
