import { useAetherPlayer } from './aether-player';
import { AetherTrackControls } from './aether-track-controls';
import { PlaybackLabControls, type PlaybackLabSource } from './playback-lab-controls';

export function AetherPlaybackLabPlayer({ source, label, expectedDuration }: PlaybackLabSource) {
  const player = useAetherPlayer({ source, loop: expectedDuration !== undefined });
  return <PlaybackLabControls {...player.status} label={label} chapters={player.chapters} expectedDuration={expectedDuration}
    seekComplete={player.seekComplete} seek={player.seek} extract={player.extract} toggle={player.toggle} video={player.video}
    trackControls={<AetherTrackControls status={player.status} selectAudio={player.selectAudio} selectSubtitle={player.selectSubtitle} />} />;
}
