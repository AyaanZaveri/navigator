import type { PlaybackChapter } from '@/lib/playback-fixtures';
import { playerSubtitleFontSize } from '@/lib/player-subtitle-style';
import { requireNativeView } from 'expo';
import { useKeepAwake } from 'expo-keep-awake';
import { useCallback, useEffect, useRef, useState, type Ref } from 'react';
import { AppState, StyleSheet, View, useWindowDimensions, type ViewProps } from 'react-native';
import type { PlaybackImage } from './playback-lab-controls';
import { PlayerSubtitleText } from './player-subtitle-text';

export type AetherTrack = { id: number; name: string; language?: string; codec: string };
export type AetherStatus = {
  currentTime: number;
  bufferedPosition: number;
  duration: number;
  firstFrame: boolean;
  isPlaying: boolean;
  ended: boolean;
  failed: boolean;
  subtitleCount: number;
  audioTracks: AetherTrack[];
  subtitleTracks: AetherTrack[];
  activeAudioTrackId: number;
  activeSubtitleTrackId: number;
  subtitleText: string;
  isBuffering: boolean;
  canSeek: boolean;
  errorKind: string;
};
type Commands = {
  setPlaying: (playing: boolean) => Promise<void>;
  seek: (time: number) => Promise<void>;
  thumbnail: (time: number) => Promise<PlaybackImage | null>;
  selectAudioTrack: (id: number) => Promise<void>;
  selectSubtitleTrack: (id: number) => Promise<void>;
};
type NativeProps = ViewProps & {
  source: string;
  headers: Record<string, string>;
  loop: boolean;
  onStatus: (event: { nativeEvent: AetherStatus }) => void;
  onChapters: (event: { nativeEvent: { chapters: PlaybackChapter[] } }) => void;
  onSeekLanded: (event: { nativeEvent: { requestedTime: number } }) => void;
  ref: Ref<Commands>;
};
const NativePlayer = requireNativeView<NativeProps>('NavigatorAether');
function KeepDisplayAwake() {
  useKeepAwake(undefined, { suppressDeactivateWarnings: true });
  return null;
}
const EMPTY_HEADERS: Record<string, string> = {};
const initialStatus: AetherStatus = {
  currentTime: 0, bufferedPosition: 0, duration: 0, firstFrame: false, isPlaying: false, ended: false, failed: false,
  subtitleCount: 0, audioTracks: [], subtitleTracks: [], activeAudioTrackId: -1, activeSubtitleTrackId: -1,
  subtitleText: '', isBuffering: false, canSeek: false, errorKind: '',
};

// One native surface and command contract for both the lab and catalog player.
export function useAetherPlayer({ source, headers = EMPTY_HEADERS, loop = false, renderSubtitle = true }: {
  source: string; headers?: Record<string, string>; loop?: boolean; renderSubtitle?: boolean;
}) {
  const { width } = useWindowDimensions();
  const [status, setStatus] = useState(initialStatus);
  const [chapters, setChapters] = useState<PlaybackChapter[]>([]);
  const [seekComplete, setSeekComplete] = useState(false);
  const player = useRef<Commands>(null);
  const pendingSeek = useRef<number | null>(null);
  useEffect(() => {
    const listener = AppState.addEventListener('change', state => {
      if (state !== 'active') void player.current?.setPlaying(false).catch(() => {});
    });
    return () => listener.remove();
  }, []);
  const seek = useCallback((time: number) => {
    pendingSeek.current = time;
    setSeekComplete(false);
    void player.current?.seek(time).catch(() => {});
  }, []);
  const extract = useCallback((time: number) => player.current?.thumbnail(time) ?? Promise.resolve(null), []);
  const selectAudio = useCallback((id: number) => { void player.current?.selectAudioTrack(id).catch(() => {}); }, []);
  const selectSubtitle = useCallback((id: number) => { void player.current?.selectSubtitleTrack(id).catch(() => {}); }, []);
  const play = useCallback(() => { void player.current?.setPlaying(true).catch(() => {}); }, []);
  const pause = useCallback(() => { void player.current?.setPlaying(false).catch(() => {}); }, []);
  const toggle = useCallback(() => { void player.current?.setPlaying(!status.isPlaying).catch(() => {}); }, [status.isPlaying]);
  const video = <View style={styles.video}>
    {status.isPlaying && <KeepDisplayAwake />}
    <NativePlayer ref={player} style={styles.video} source={source} headers={headers} loop={loop}
      onStatus={event => setStatus({ ...initialStatus, ...event.nativeEvent })}
      onChapters={event => setChapters(event.nativeEvent.chapters)}
      onSeekLanded={event => {
        const { requestedTime } = event.nativeEvent;
        if (pendingSeek.current === null || !Number.isFinite(requestedTime) || Math.abs(pendingSeek.current - requestedTime) > 0.1) return;
        pendingSeek.current = null;
        setSeekComplete(true);
      }} />
    {renderSubtitle && !!status.subtitleText && <View pointerEvents="none" style={styles.subtitlePosition}>
      <PlayerSubtitleText text={status.subtitleText} fontSize={playerSubtitleFontSize(width)} />
    </View>}
  </View>;
  return { status, chapters, seekComplete, seek, extract, selectAudio, selectSubtitle, play, pause, toggle, video };
}

const styles = StyleSheet.create({
  video: { flex: 1, backgroundColor: '#000' },
  subtitlePosition: { position: 'absolute', bottom: '10%', left: 0, right: 0, alignItems: 'center' },
});
