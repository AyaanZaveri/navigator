import { GlassAvailabilityProvider } from '@/components/effects/glass-surface';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { useAndroidBackPreviewBlocked } from '@/lib/android-predictive-back';
import { catalogPlaybackEngine } from '@/lib/playback-engine';
import { playerLayoutMetrics, type PlayerMetadata, type PlayerVideoFit } from '@/lib/player-presentation';
import { formatLanguageTrack } from '@/lib/player-track-language';
import { requireOptionalNativeModule, useEvent, useEventListener } from 'expo';
import { useNavigation } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import * as SystemUI from 'expo-system-ui';
import { useVideoPlayer, VideoView, type AudioTrack, type SubtitleTrack, type VideoSourceObject } from 'expo-video';
import { X } from 'lucide-react-native';
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { AppState, BackHandler, Platform, StyleSheet, View, useWindowDimensions } from 'react-native';
import { GestureHandlerRootView } from 'react-native-gesture-handler';
import Animated, { Easing, useAnimatedStyle, useSharedValue, withTiming } from 'react-native-reanimated';
import { scheduleOnRN } from 'react-native-worklets';
import { usePlayerSafeArea } from './use-player-safe-area';
import { Screen, ScreenContainer } from 'react-native-screens';
import { appOrientation } from '@/lib/app-orientation';
import { PlayerChromeButton } from './player-chrome-button';
import { PlayerBackContext } from './player-back-context';
import { PlayerInstantLoaderContext, PlayerLoadingArtwork, PlayerOverlay } from './player-overlay';
import { extractExpoThumbnail } from './expo-thumbnail';
import type { CatalogPlayerProps, PlayerController } from './player-types';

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
  onProgress?: (position: number, duration: number, ended: boolean, closed?: boolean) => void;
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

  // Playback time updates must not recreate lists consumed by track menus.
  const audioTracks = useMemo(() => audioTrackEntries.map(({ id, label, detail, language }) => ({ id, label, detail, language })), [audioTrackEntries]);
  const subtitleTracks = useMemo(() => subtitleTrackEntries.map(({ id, label, detail, language }) => ({ id, label, detail, language })), [subtitleTrackEntries]);
  const chapters = useMemo<PlayerController['chapters']>(() => [], []);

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

  const extractThumbnail = useCallback((time: number) => extractExpoThumbnail(player, time), [player]);
  // Seek previews read keyframes from the origin, apart from playback.
  const previewSource = useMemo(() => (source.uri ? { uri: source.uri, headers: source.headers } : null), [source.headers, source.uri]);

  const video = useMemo(() => (
    <VideoView
      testID="catalog-video"
      player={player}
      style={StyleSheet.absoluteFill}
      nativeControls={false}
      contentFit={videoFit}
      // A dedicated Android surface avoids compositing every video frame through HWUI.
      surfaceType="surfaceView"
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
    audioTracks,
    subtitleTracks,
    activeAudioTrackId,
    activeSubtitleTrackId,
    chapters,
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
    previewSource,
  }), [
    activeAudioTrackId,
    activeSubtitleTrackId,
    audioTracks,
    bufferedPosition,
    chapters,
    currentTime,
    duration,
    ended,
    extractThumbnail,
    previewSource,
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
    subtitleTracks,
    toggle,
    video,
    videoFit,
  ]);

  return <PlayerOverlay controller={controller} metadata={metadata} resumePosition={resumePosition} onProgress={onProgress} onClose={onClose} onRetry={onRetry} />;
}

function UnavailablePlayerMessage({ message, onClose }: { message: string; onClose: () => void }) {
  // Present the frame and insets only as a matching pair. See PlayerOverlay.
  const { frame: { width, height }, insets } = usePlayerSafeArea();
  const { fontScale } = useWindowDimensions();
  const layout = playerLayoutMetrics(width, height, insets, fontScale);
  return (
    <View testID="catalog-player" style={styles.unavailable}>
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
  onProgress?: (position: number, duration: number, ended: boolean, closed?: boolean) => void;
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

export function CatalogPlayer({ title, metadata, source, resumePosition, onProgress, onClose, onCoveredChange, presentation = 'overlay' }: CatalogPlayerProps) {
  const ownsOrientation = presentation === 'overlay';
  const navigation = useNavigation<{ setOptions?: (options: Record<string, unknown>) => void }>();
  const [attempt, setAttempt] = useState(0);
  // The system rotation is the only transition. Pressing Play shows the title
  // artwork and asks for landscape at once. Closing removes the video and shows
  // the title page at once, then turns it back.
  const [closing, setClosing] = useState(false);
  // Starting the video engine holds the main thread for a few hundred ms, and
  // a rotation request waits behind it. Start playback once the window has
  // turned, and show the light artwork cover until then.
  const [playbackReady, setPlaybackReady] = useState(false);
  const [bounds, setBounds] = useState({ width: 0, height: 0 });
  const [restoringOrientation, setRestoringOrientation] = useState(false);
  // iOS asks for landscape in the first layout pass. Android first prepares
  // the window background that its rotation can expose.
  const [rotationRequested, setRotationRequested] = useState(Platform.OS !== 'android');
  const [rotationBackgroundReady, setRotationBackgroundReady] = useState(Platform.OS !== 'android');
  const playerBackHandler = useRef<(() => boolean) | null>(null);
  const resolvedMetadata = useMemo<PlayerMetadata>(
    () => metadata ?? { title },
    [metadata, title],
  );
  useAndroidBackPreviewBlocked(true);
  const onCoveredChangeRef = useRef(onCoveredChange);
  useLayoutEffect(() => { onCoveredChangeRef.current = onCoveredChange; }, [onCoveredChange]);
  const onCloseRef = useRef(onClose);
  useLayoutEffect(() => { onCloseRef.current = onClose; }, [onClose]);

  // Android can expose the Activity decor during the system rotation, outside
  // the current React layout bounds. Prepare that native background before
  // locking orientation, then restore its original color when leaving playback.
  useEffect(() => {
    if (Platform.OS !== 'android') return;
    let mounted = true;
    let changedBackground = false;
    let previousBackground: Awaited<ReturnType<typeof SystemUI.getBackgroundColorAsync>> = null;
    void (async () => {
      try {
        previousBackground = await SystemUI.getBackgroundColorAsync();
        if (!mounted) return;
        changedBackground = true;
        await SystemUI.setBackgroundColorAsync('#000000');
      } catch {
        // Keep the React canvas usable even if the native module is unavailable.
      } finally {
        if (mounted) setRotationBackgroundReady(true);
      }
    })();
    return () => {
      mounted = false;
      if (changedBackground) void SystemUI.setBackgroundColorAsync(previousBackground).catch(() => {});
    };
  }, []);
  useEffect(() => {
    if (rotationBackgroundReady && !closing) setRotationRequested(true);
  }, [closing, rotationBackgroundReady]);

  useLayoutEffect(() => {
    if (Platform.OS !== 'ios' || !ownsOrientation) return;
    navigation.setOptions?.({ gestureEnabled: false, autoHideHomeIndicator: true, orientation: 'landscape' });
    return () => navigation.setOptions?.({ gestureEnabled: true, orientation: appOrientation, autoHideHomeIndicator: false });
  }, [navigation, ownsOrientation]);
  useLayoutEffect(() => {
    if (Platform.OS !== 'ios' || !ownsOrientation || !restoringOrientation) return;
    navigation.setOptions?.({ orientation: appOrientation });
  }, [navigation, ownsOrientation, restoringOrientation]);

  // Both platforms run the rotation animation outside the app's main thread
  // once it starts. Wait for the landscape layout to paint, then start playback.
  // The fallback lets iPad multitasking and Android multi-window layouts that
  // decline landscape play in their actual bounds.
  useEffect(() => {
    if (!rotationRequested || playbackReady || closing || bounds.width <= bounds.height) return;
    let paintFrame = 0;
    const frame = requestAnimationFrame(() => {
      paintFrame = requestAnimationFrame(() => setPlaybackReady(true));
    });
    return () => { cancelAnimationFrame(frame); cancelAnimationFrame(paintFrame); };
  }, [bounds, closing, playbackReady, rotationRequested]);
  useEffect(() => {
    if (!rotationRequested || playbackReady || closing) return;
    const timer = setTimeout(() => setPlaybackReady(true), 1200);
    return () => clearTimeout(timer);
  }, [closing, playbackReady, rotationRequested]);

  // The player covers the title page until closing starts. Android stops
  // drawing the covered page during playback.
  useLayoutEffect(() => {
    onCoveredChangeRef.current?.(!closing);
  }, [closing]);

  // Android rotates a capture of the window. Let the title page draw before
  // the orientation changes, so the rotation turns that page, not the video.
  useEffect(() => {
    if (!closing || restoringOrientation) return;
    if (Platform.OS !== 'android') {
      setRestoringOrientation(true);
      return;
    }
    let paintFrame = 0;
    const frame = requestAnimationFrame(() => {
      paintFrame = requestAnimationFrame(() => setRestoringOrientation(true));
    });
    return () => { cancelAnimationFrame(frame); cancelAnimationFrame(paintFrame); };
  }, [closing, restoringOrientation]);
  // Unmount after the orientation request reaches the native screen. The
  // Android bridge must request the app orientation before it unmounts.
  useEffect(() => {
    if (!restoringOrientation) return;
    let paintFrame = 0;
    const frame = requestAnimationFrame(() => {
      paintFrame = requestAnimationFrame(() => onCloseRef.current());
    });
    return () => { cancelAnimationFrame(frame); cancelAnimationFrame(paintFrame); };
  }, [restoringOrientation]);

  // A presented route turns back as UIKit dismisses it, and React Native lays
  // out the player for the new size a few frames late. Fade the video to black
  // first: a black modal looks the same in both orientations, so the turn shows
  // nothing cropped. The route then fades from black into the title page.
  const contentOpacity = useSharedValue(1);
  const contentStyle = useAnimatedStyle(() => ({ opacity: contentOpacity.get() }));
  const leaving = useRef(false);
  const handleClose = useCallback(() => {
    if (ownsOrientation) {
      setClosing(true);
      return;
    }
    if (leaving.current) return;
    leaving.current = true;
    contentOpacity.set(withTiming(0, { duration: 150, easing: Easing.out(Easing.cubic) }, finished => {
      if (finished) scheduleOnRN(setClosing, true);
    }));
  }, [contentOpacity, ownsOrientation]);
  useEffect(() => {
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      if (!playerBackHandler.current?.()) handleClose();
      return true;
    });
    return () => subscription.remove();
  }, [handleClose]);

  return (
    <GestureHandlerRootView
      style={[styles.playerRoot, !closing && styles.playerRootOpaque]}
      collapsable={false}
      accessibilityViewIsModal={!closing}
      onLayout={({ nativeEvent: { layout } }) => {
        setBounds(previous => previous.width === layout.width && previous.height === layout.height
          ? previous : { width: layout.width, height: layout.height });
      }}
    >
      <StatusBar style="light" hidden={!closing} />
      {Platform.OS === 'android' && rotationRequested && (
        <ScreenContainer pointerEvents="none" style={styles.orientationBridge}>
          <Screen activityState={2} statusBarHidden={!closing} navigationBarHidden={!closing} screenOrientation={restoringOrientation ? appOrientation : 'landscape'} />
        </ScreenContainer>
      )}
      <Animated.View pointerEvents="box-none" style={[StyleSheet.absoluteFill, contentStyle]}>
      {!playbackReady && !closing && (
        <View style={StyleSheet.absoluteFill}>
          <PlayerLoadingArtwork metadata={resolvedMetadata} visible still />
        </View>
      )}
      {playbackReady && !closing && (
        <GlassAvailabilityProvider>
          <PlayerInstantLoaderContext.Provider value>
          <PlayerBackContext.Provider value={playerBackHandler}>
            <CatalogVideoSession
              key={attempt}
              source={source}
              metadata={resolvedMetadata}
              resumePosition={resumePosition}
              onProgress={onProgress}
              onClose={handleClose}
              onRetry={() => setAttempt(value => value + 1)}
            />
          </PlayerBackContext.Provider>
          </PlayerInstantLoaderContext.Provider>
        </GlassAvailabilityProvider>
      )}
      </Animated.View>
    </GestureHandlerRootView>
  );
}

const styles = StyleSheet.create({
  orientationBridge: { position: 'absolute', width: 0, height: 0, opacity: 0 },
  playerRoot: { ...StyleSheet.absoluteFill, zIndex: 100 },
  playerRootOpaque: { backgroundColor: '#000000' },
  unavailable: { flex: 1, backgroundColor: '#000000', alignItems: 'center', justifyContent: 'center', paddingHorizontal: 24 },
  unavailableTop: { position: 'absolute', top: 0, left: 0, right: 0, flexDirection: 'row' },
  unavailableText: { color: '#ffffff', textAlign: 'center', fontSize: 15, lineHeight: 22 },
});
