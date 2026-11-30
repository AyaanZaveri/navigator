import { GlassAvailabilityProvider } from '@/components/effects/glass-surface';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { catalogPlaybackEngine } from '@/lib/playback-engine';
import { playerLayoutMetrics, type PlayerMetadata, type PlayerVideoFit } from '@/lib/player-presentation';
import { formatLanguageTrack } from '@/lib/player-track-language';
import { requireOptionalNativeModule, useEvent, useEventListener } from 'expo';
import { useNavigation } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useVideoPlayer, VideoView, type AudioTrack, type SubtitleTrack, type VideoSourceObject } from 'expo-video';
import { X } from 'lucide-react-native';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { AppState, Modal, Platform, StyleSheet, View, useWindowDimensions } from 'react-native';
import { GestureHandlerRootView } from 'react-native-gesture-handler';
import { SafeAreaProvider, useSafeAreaInsets } from 'react-native-safe-area-context';
import { Screen, ScreenContainer } from 'react-native-screens';
import { PlayerChromeButton } from './player-chrome-button';
import { PlayerModalBackContext } from './player-modal-back';
import { PlayerOverlay } from './player-overlay';
import type { CatalogPlayerProps, PlayerController, PlayerThumbnail } from './player-types';

const THUMBNAIL_SIZE = { maxWidth: 320, maxHeight: 180 };

function expoTrackId(track: { id?: string; language: string; label: string; name?: string }, index: number) {
  return track.id || `${track.language}:${track.name || track.label}:${index}`;
}

function sameExpoTrack(
  candidate: AudioTrack | SubtitleTrack,
  selected: AudioTrack | SubtitleTrack | null,
) {
  if (!selected) return false;
  if (candidate.id && selected.id) return candidate.id === selected.id;
  return candidate.language === selected.language && candidate.label === selected.label && candidate.name === selected.name;
}

function ExpoCatalogSession({
  source,
  metadata,
  resumePosition,
  onProgress,
  onClose,
  onRetry,
}: {
  source: VideoSourceObject;
  metadata: PlayerMetadata;
  resumePosition?: number;
  onProgress?: (position: number, duration: number, ended: boolean) => void;
  onClose: () => void;
  onRetry: () => void;
}) {
  const player = useVideoPlayer(source, instance => {
    instance.timeUpdateEventInterval = 0.25;
    instance.staysActiveInBackground = false;
    instance.keepScreenOnWhilePlaying = true;
    instance.preservesPitch = true;
    instance.play();
  });

  const { status } = useEvent(player, 'statusChange', { status: player.status });
  const { isPlaying } = useEvent(player, 'playingChange', { isPlaying: player.playing });
  const { playbackRate } = useEvent(player, 'playbackRateChange', { playbackRate: player.playbackRate || 1 });
  const { availableAudioTracks } = useEvent(player, 'availableAudioTracksChange', {
    availableAudioTracks: player.availableAudioTracks,
  });
  const { audioTrack } = useEvent(player, 'audioTrackChange', { audioTrack: player.audioTrack });
  const { availableSubtitleTracks } = useEvent(player, 'availableSubtitleTracksChange', {
    availableSubtitleTracks: player.availableSubtitleTracks,
  });
  const { subtitleTrack } = useEvent(player, 'subtitleTrackChange', { subtitleTrack: player.subtitleTrack });

  const [currentTime, setCurrentTime] = useState(0);
  const [bufferedPosition, setBufferedPosition] = useState(0);
  const [duration, setDuration] = useState(0);
  const [firstFrame, setFirstFrame] = useState(false);
  const [ended, setEnded] = useState(false);
  const [videoFit, setVideoFit] = useState<PlayerVideoFit>('contain');

  useEventListener(player, 'timeUpdate', event => {
    if (Number.isFinite(event.currentTime)) setCurrentTime(event.currentTime);
    if (Number.isFinite(event.bufferedPosition) && event.bufferedPosition >= 0) {
      setBufferedPosition(event.bufferedPosition);
    }
  });

  useEventListener(player, 'sourceLoad', event => {
    if (Number.isFinite(event.duration) && event.duration > 0) setDuration(event.duration);
  });

  useEventListener(player, 'playToEnd', () => {
    setEnded(true);
  });

  useEffect(() => {
    if (status === 'readyToPlay') {
      if (Number.isFinite(player.duration) && player.duration > 0) setDuration(player.duration);
      setFirstFrame(true);
    }
  }, [player, status]);

  useEffect(() => {
    const subscription = AppState.addEventListener('change', state => {
      if (state === 'background') player.pause();
    });
    return () => subscription.remove();
  }, [player]);

  const play = useCallback(() => {
    setEnded(false);
    player.play();
  }, [player]);

  const pause = useCallback(() => {
    player.pause();
  }, [player]);

  const toggle = useCallback(() => {
    if (isPlaying) {
      player.pause();
    } else if (ended) {
      setEnded(false);
      player.replay();
    } else {
      player.play();
    }
  }, [ended, isPlaying, player]);

  const seek = useCallback((target: number) => {
    setEnded(false);
    player.currentTime = target;
    setCurrentTime(target);
  }, [player]);

  const audioTrackEntries = useMemo(
    () => availableAudioTracks.map((track, index) => ({
      id: expoTrackId(track, index),
      raw: track,
      ...formatLanguageTrack({ name: track.name, label: track.label, language: track.language }, index),
    })),
    [availableAudioTracks],
  );

  const subtitleTrackEntries = useMemo(
    () => availableSubtitleTracks.map((track, index) => ({
      id: expoTrackId(track, index),
      raw: track,
      ...formatLanguageTrack({ name: track.name, label: track.label, language: track.language }, index),
    })),
    [availableSubtitleTracks],
  );

  const activeAudioTrackId = useMemo(() => {
    const match = audioTrackEntries.find(entry => sameExpoTrack(entry.raw, audioTrack));
    return match?.id ?? null;
  }, [audioTrack, audioTrackEntries]);

  const activeSubtitleTrackId = useMemo(() => {
    const match = subtitleTrackEntries.find(entry => sameExpoTrack(entry.raw, subtitleTrack));
    return match?.id ?? null;
  }, [subtitleTrack, subtitleTrackEntries]);

  const selectAudio = useCallback((id: string) => {
    const match = audioTrackEntries.find(entry => entry.id === id);
    if (match) player.audioTrack = match.raw;
  }, [audioTrackEntries, player]);

  const selectSubtitle = useCallback((id: string | null) => {
    if (id === null) {
      player.subtitleTrack = null;
      return;
    }
    const match = subtitleTrackEntries.find(entry => entry.id === id);
    if (match) player.subtitleTrack = match.raw;
  }, [player, subtitleTrackEntries]);

  const handleSetPlaybackRate = useCallback((rate: number) => {
    if (!Number.isFinite(rate) || rate <= 0) return;
    player.playbackRate = rate;
  }, [player]);

  const extractThumbnail = useCallback(async (time: number): Promise<PlayerThumbnail> => {
    try {
      const result = await player.generateThumbnailsAsync([time], THUMBNAIL_SIZE);
      return result[0] ?? null;
    } catch {
      return null;
    }
  }, [player]);

  const video = useMemo(() => (
    <VideoView
      testID="catalog-video"
      player={player}
      style={StyleSheet.absoluteFill}
      nativeControls={false}
      contentFit={videoFit}
      surfaceType="textureView"
      fullscreenOptions={{ enable: false }}
      allowsVideoFrameAnalysis={false}
      onFirstFrameRender={() => setFirstFrame(true)}
    />
  ), [player, videoFit]);

  const controller = useMemo<PlayerController>(() => ({
    engine: 'expo',
    video,
    currentTime,
    duration,
    bufferedPosition,
    firstFrame,
    isPlaying,
    ended,
    failed: status === 'error',
    isBuffering: firstFrame && status === 'loading',
    canSeek: duration > 0,
    audioTracks: audioTrackEntries.map(({ id, label, detail, language }) => ({ id, label, detail, language })),
    subtitleTracks: subtitleTrackEntries.map(({ id, label, detail, language }) => ({ id, label, detail, language })),
    activeAudioTrackId,
    activeSubtitleTrackId,
    chapters: [],
    playbackRate: playbackRate || 1,
    videoFit,
    capabilities: {
      playbackRate: true,
      videoFit: true,
      thumbnails: true,
    },
    toggle,
    play,
    pause,
    seek,
    selectAudio,
    selectSubtitle,
    setPlaybackRate: handleSetPlaybackRate,
    setVideoFit,
    extractThumbnail,
  }), [
    activeAudioTrackId,
    activeSubtitleTrackId,
    audioTrackEntries,
    bufferedPosition,
    currentTime,
    duration,
    ended,
    extractThumbnail,
    firstFrame,
    handleSetPlaybackRate,
    isPlaying,
    pause,
    play,
    playbackRate,
    seek,
    selectAudio,
    selectSubtitle,
    status,
    subtitleTrackEntries,
    toggle,
    video,
    videoFit,
  ]);

  return <PlayerOverlay controller={controller} metadata={metadata} resumePosition={resumePosition} onProgress={onProgress} onClose={onClose} onRetry={onRetry} />;
}

function UnavailablePlayerMessage({ message, onClose }: { message: string; onClose: () => void }) {
  const insets = useSafeAreaInsets();
  const { width, height, fontScale } = useWindowDimensions();
  const layout = playerLayoutMetrics(width, height, insets, fontScale);
  return (
    <View testID="catalog-player" style={styles.unavailable}>
      <StatusBar style="light" hidden />
      <View style={[styles.unavailableTop, { paddingTop: layout.topPadding, paddingLeft: layout.leftInset }]}>
        <PlayerChromeButton testID="catalog-player-close" accessibilityLabel="Close player" size={layout.chromeButtonSize} visible onPress={onClose}>
          <Icon as={X} size={layout.chromeIconSize} color="#ffffff" />
        </PlayerChromeButton>
      </View>
      <Text accessibilityRole="alert" style={styles.unavailableText}>{message}</Text>
    </View>
  );
}

function CatalogVideoSession({
  source,
  metadata,
  resumePosition,
  onProgress,
  onClose,
  onRetry,
}: {
  source: VideoSourceObject;
  metadata: PlayerMetadata;
  resumePosition?: number;
  onProgress?: (position: number, duration: number, ended: boolean) => void;
  onClose: () => void;
  onRetry: () => void;
}) {
  if (catalogPlaybackEngine(Platform.OS) === 'expo') {
    return <ExpoCatalogSession source={source} metadata={metadata} resumePosition={resumePosition} onProgress={onProgress} onClose={onClose} onRetry={onRetry} />;
  }
  // Never silently fall back to AVPlayer for extensionless or unsupported sources.
  if (!requireOptionalNativeModule('NavigatorAether')) {
    return (
      <UnavailablePlayerMessage
        message="This iOS app does not include AetherEngine. Install an Aether-enabled build to play streams."
        onClose={onClose}
      />
    );
  }
  if (!source.uri) {
    return <UnavailablePlayerMessage message="No video URL was provided." onClose={onClose} />;
  }
  const { AetherCatalogPlayer } = require('./aether-catalog-player') as typeof import('./aether-catalog-player');
  return (
    <AetherCatalogPlayer
      source={source.uri}
      headers={source.headers}
      metadata={metadata}
      resumePosition={resumePosition}
      onProgress={onProgress}
      onClose={onClose}
      onRetry={onRetry}
    />
  );
}

export function CatalogPlayer({ title, metadata, source, resumePosition, onProgress, onClose }: CatalogPlayerProps) {
  const navigation = useNavigation<{ setOptions?: (options: Record<string, unknown>) => void }>();
  const [attempt, setAttempt] = useState(0);
  const [closing, setClosing] = useState(false);
  const closeTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const modalBackHandler = useRef<(() => boolean) | null>(null);
  const resolvedMetadata = useMemo<PlayerMetadata>(
    () => metadata ?? { title },
    [metadata, title],
  );

  // Start playback in landscape on iOS via the native stack screen orientation.
  useEffect(() => {
    if (Platform.OS !== 'ios') return;
    navigation.setOptions?.({ orientation: 'landscape' });
    return () => {
      navigation.setOptions?.({ orientation: 'default' });
    };
  }, [navigation]);

  useEffect(() => {
    return () => {
      if (closeTimer.current) clearTimeout(closeTimer.current);
    };
  }, []);

  const handleClose = useCallback(() => {
    if (Platform.OS !== 'android') {
      onClose();
      return;
    }
    if (closing) return;
    // Flip the Android screen orientation bridge back to default before unmounting.
    setClosing(true);
    closeTimer.current = setTimeout(() => {
      closeTimer.current = null;
      onClose();
    }, 32);
  }, [closing, onClose]);

  const handleRequestClose = useCallback(() => {
    if (!modalBackHandler.current?.()) handleClose();
  }, [handleClose]);

  return (
    <>
      {Platform.OS === 'android' && (
        <ScreenContainer pointerEvents="none" style={styles.orientationBridge}>
          <Screen activityState={2} screenOrientation={closing ? 'default' : 'landscape'} />
        </ScreenContainer>
      )}
      <Modal
        visible
        onRequestClose={handleRequestClose}
        presentationStyle="fullScreen"
        statusBarTranslucent
        navigationBarTranslucent
        supportedOrientations={['landscape', 'landscape-left', 'landscape-right']}
      >
        <GestureHandlerRootView style={styles.modalRoot}>
          <SafeAreaProvider>
            <GlassAvailabilityProvider>
              <PlayerModalBackContext.Provider value={modalBackHandler}>
                <CatalogVideoSession
                  key={attempt}
                  source={source}
                  metadata={resolvedMetadata}
                  resumePosition={resumePosition}
                  onProgress={onProgress}
                  onClose={handleClose}
                  onRetry={() => setAttempt(value => value + 1)}
                />
              </PlayerModalBackContext.Provider>
            </GlassAvailabilityProvider>
          </SafeAreaProvider>
        </GestureHandlerRootView>
      </Modal>
    </>
  );
}

const styles = StyleSheet.create({
  orientationBridge: { position: 'absolute', width: 0, height: 0, opacity: 0 },
  modalRoot: { flex: 1, backgroundColor: '#000000' },
  unavailable: { flex: 1, backgroundColor: '#000000', alignItems: 'center', justifyContent: 'center', paddingHorizontal: 24 },
  unavailableTop: { position: 'absolute', top: 0, left: 0, right: 0, flexDirection: 'row' },
  unavailableText: { color: '#ffffff', textAlign: 'center', fontSize: 15, lineHeight: 22 },
});
