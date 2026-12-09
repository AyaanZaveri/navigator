import type { PlayerMetadata } from '@/lib/player-presentation';
import { formatLanguageTrack } from '@/lib/player-track-language';
import { useCallback, useMemo } from 'react';
import { useAetherPlayer } from './aether-player';
import { PlayerOverlay } from './player-overlay';
import type { PlayerController } from './player-types';

export function AetherCatalogPlayer({
  source,
  headers,
  metadata,
  resumePosition,
  onProgress,
  onClose,
  onRetry,
}: {
  source: string;
  headers?: Record<string, string>;
  metadata: PlayerMetadata;
  resumePosition?: number;
  onProgress?: (position: number, duration: number, ended: boolean, closed?: boolean) => void;
  onClose: () => void;
  onRetry: () => void;
}) {
  const { status, chapters, video, play, pause, toggle, seek, extract, selectAudio, selectSubtitle } = useAetherPlayer({
    source,
    headers,
    renderSubtitle: false,
  });

  // Seek previews read keyframes from the origin, apart from playback.
  const previewSource = useMemo(() => ({ uri: source, headers }), [headers, source]);

  const audioTracks = useMemo(
    () => status.audioTracks.map((track, index) => ({
      id: String(track.id),
      ...formatLanguageTrack(track, index),
    })),
    [status.audioTracks],
  );

  const subtitleTracks = useMemo(
    () => status.subtitleTracks.map((track, index) => ({
      id: String(track.id),
      ...formatLanguageTrack(track, index),
    })),
    [status.subtitleTracks],
  );

  const handleSelectAudio = useCallback((id: string) => {
    const parsed = Number(id);
    if (Number.isFinite(parsed)) selectAudio(parsed);
  }, [selectAudio]);

  const handleSelectSubtitle = useCallback((id: string | null) => {
    if (id === null) {
      selectSubtitle(-1);
      return;
    }
    const parsed = Number(id);
    if (Number.isFinite(parsed)) selectSubtitle(parsed);
  }, [selectSubtitle]);

  const controller = useMemo<PlayerController>(() => ({
    engine: 'aether',
    video,
    currentTime: status.currentTime,
    duration: status.duration,
    bufferedPosition: status.bufferedPosition,
    firstFrame: status.firstFrame,
    isPlaying: status.isPlaying,
    ended: status.ended,
    failed: status.failed,
    isBuffering: status.isBuffering,
    canSeek: status.canSeek,
    audioTracks,
    subtitleTracks,
    activeAudioTrackId: status.activeAudioTrackId >= 0 ? String(status.activeAudioTrackId) : null,
    activeSubtitleTrackId: status.activeSubtitleTrackId >= 0 ? String(status.activeSubtitleTrackId) : null,
    subtitleText: status.subtitleText,
    chapters,
    playbackRate: 1,
    videoFit: 'contain',
    capabilities: {
      playbackRate: false,
      videoFit: false,
      thumbnails: true,
    },
    toggle,
    play,
    pause,
    seek,
    selectAudio: handleSelectAudio,
    selectSubtitle: handleSelectSubtitle,
    extractThumbnail: extract,
    previewSource,
  }), [
    audioTracks,
    chapters,
    extract,
    handleSelectAudio,
    handleSelectSubtitle,
    pause,
    play,
    previewSource,
    seek,
    status.activeAudioTrackId,
    status.activeSubtitleTrackId,
    status.bufferedPosition,
    status.canSeek,
    status.currentTime,
    status.duration,
    status.ended,
    status.failed,
    status.firstFrame,
    status.isBuffering,
    status.isPlaying,
    status.subtitleText,
    subtitleTracks,
    toggle,
    video,
  ]);

  return <PlayerOverlay controller={controller} metadata={metadata} resumePosition={resumePosition} onProgress={onProgress} onClose={onClose} onRetry={onRetry} />;
}
