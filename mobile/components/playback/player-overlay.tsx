import { RevealingImage } from '@/components/media/revealing-image';
import { TitleWordmark } from '@/components/media/title-wordmark';
import { useAnchoredMenuHost } from '@/components/ui/anchored-menu';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { artworkCandidates } from '@/lib/artwork-quality';
import { triggerHaptic } from '@/lib/haptics';
import { formatPlaybackTime } from '@/lib/playback-fixtures';
import {
  activeChapterIndex,
  doubleTapSeekZone,
  formatPlayerMetadataLine,
  formatPlayerClock,
  formatRemainingTime,
  nextVideoFitMode,
  PLAYER_AUTO_HIDE_MS,
  PLAYER_SEEK_STEP_SECONDS,
  PLAYER_TIME_GAP,
  playerLayoutMetrics,
  playerTimeColumnWidths,
  type SensorHousingSide,
  seekByDelta,
  shouldAutoHideControls,
  VIDEO_FIT_LABELS,
  type PlayerMetadata,
} from '@/lib/player-presentation';
import { useTitleLogo } from '@/lib/title-cache';
import { createScrubClock, type ScrubClock } from '@/lib/player-scrub-clock';
import { PortalHost } from '@rn-primitives/portal';
import { LinearGradient } from 'expo-linear-gradient';
import {
  Captions,
  ChevronsLeft,
  ChevronsRight,
  FastForward,
  ListVideo,
  Pause,
  Play,
  RotateCcw,
  X,
} from 'lucide-react-native';
import { createContext, memo, useCallback, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react';
import {
  ActivityIndicator,
  BackHandler,
  Platform,
  Pressable,
  StyleSheet,
  View,
  useWindowDimensions,
} from 'react-native';
import { Gesture, GestureDetector } from 'react-native-gesture-handler';
import Animated, {
  Easing,
  cancelAnimation,
  ReduceMotion,
  useAnimatedStyle,
  useReducedMotion,
  useSharedValue,
  withTiming,
} from 'react-native-reanimated';
import { usePlayerSafeArea } from './use-player-safe-area';
import { scheduleOnRN } from 'react-native-worklets';
import { PlayerChromeButton, PlayerGlassGroup, PlayerStatusPill } from './player-chrome-button';
import { PlayerDrawer } from './player-drawer';
import { SensorHousingProbe } from './sensor-housing-probe';
import { Seek10Icon, VideoFitIcon } from './player-icons';
import { PlayerBackContext } from './player-back-context';
import { PlayerSpeedMenu } from './player-speed-menu';
import { PlayerSubtitleText } from './player-subtitle-text';
import { PlayerTimeline } from './player-timeline';
import type { PlayerController, PlayerDrawerPanel } from './player-types';
import { useChapterPreviews } from './use-chapter-previews';

const OVERLAY_EASE = Easing.bezier(0.23, 1, 0.32, 1);
// Space between the lifted subtitle box and the top of the bottom chrome.
const PLAYER_SUBTITLE_CHROME_GAP = 12;

/** True when the player opens straight into its loader. The loader then
 * appears at full opacity, so pressing Play never shows a black screen. */
export const PlayerInstantLoaderContext = createContext(false);

const PlayerElapsedTime = memo(function PlayerElapsedTime({ clock, currentTime, duration, progressed, width }: {
  clock: ScrubClock; currentTime: number; duration: number; progressed: boolean; width?: number;
}) {
  const preview = useSyncExternalStore(clock.subscribe, clock.getSnapshot, clock.getSnapshot);
  return <Text testID={progressed ? 'catalog-player-progress' : undefined} numberOfLines={1}
    style={[styles.timeText, width !== undefined && { width, textAlign: 'left' }]}>
    {formatPlayerClock(preview ?? currentTime, duration)}
  </Text>;
});

const PlayerTrailingTime = memo(function PlayerTrailingTime({ clock, currentTime, duration, showTotal, width, onPress }: {
  clock: ScrubClock; currentTime: number; duration: number; showTotal: boolean; width?: number; onPress: () => void;
}) {
  const preview = useSyncExternalStore(clock.subscribe, clock.getSnapshot, clock.getSnapshot);
  const label = duration > 0
    ? showTotal ? formatPlaybackTime(duration) : formatRemainingTime(preview ?? currentTime, duration)
    : '--:--';
  return <Pressable accessibilityRole="button"
    accessibilityLabel={showTotal ? `Total duration ${label}` : `Time remaining ${label}`}
    accessibilityHint="Tap to switch between remaining time and total duration"
    hitSlop={8} onPress={onPress}
    style={[styles.timeHitArea, width !== undefined && { width, alignItems: 'flex-end' }]}>
    <Text numberOfLines={1} style={styles.timeText}>{label}</Text>
  </Pressable>;
});

export function PlayerOverlay({
  controller,
  metadata,
  resumePosition,
  onProgress,
  onClose,
  onRetry,
}: {
  controller: PlayerController;
  metadata: PlayerMetadata;
  resumePosition?: number;
  onProgress?: (position: number, duration: number, ended: boolean, closed?: boolean) => void;
  onClose: () => void;
  onRetry: () => void;
}) {
  const { fontScale } = useWindowDimensions();
  // During a rotation the window size reaches JS before the new insets. A
  // layout that mixes them shifts the chrome twice. See usePlayerSafeArea.
  const { frame: { width, height }, insets } = usePlayerSafeArea();
  const reduceMotion = useReducedMotion();
  const menuHost = useAnchoredMenuHost();
  const playerBackHandler = useContext(PlayerBackContext);
  const [sensorHousing, setSensorHousing] = useState<SensorHousingSide>();
  const layout = useMemo(
    () => playerLayoutMetrics(width, height, insets, fontScale, { platform: Platform.OS, sensorHousing }),
    [fontScale, height, insets, sensorHousing, width],
  );

  // Keep native gesture subscriptions stable while the playback clock ticks.
  const latestController = useRef(controller);
  useLayoutEffect(() => { latestController.current = controller; }, [controller]);
  const resumed = useRef(false);
  useEffect(() => {
    if (resumed.current || !controller.canSeek || !controller.firstFrame || !resumePosition || !Number.isFinite(resumePosition) || resumePosition <= 0) return;
    resumed.current = true;
    if (resumePosition < controller.duration) controller.seek(resumePosition);
  }, [controller, resumePosition]);

  const lastProgress = useRef<{ position: number; duration: number; ended: boolean } | undefined>(undefined);
  const progressCallback = useRef(onProgress);
  const lastReport = useRef(0);
  useEffect(() => { progressCallback.current = onProgress; }, [onProgress]);
  useEffect(() => {
    if (!onProgress || !controller.firstFrame || controller.currentTime <= 0 || controller.duration <= 0) return;
    if (resumePosition && Math.abs(controller.currentTime - resumePosition) > 5 && !lastProgress.current && controller.currentTime < 5) return;
    const newlyEnded = controller.ended && !lastProgress.current?.ended;
    lastProgress.current = { position: controller.currentTime, duration: controller.duration, ended: controller.ended };
    if (Date.now() - lastReport.current >= 15000 || newlyEnded) {
      lastReport.current = Date.now();
      onProgress(controller.currentTime, controller.duration, controller.ended);
    }
  }, [controller.currentTime, controller.duration, controller.firstFrame, controller.ended, onProgress, resumePosition]);
  // The last report says the player closed, so a media server can end its playback session.
  useEffect(() => () => {
    const progress = lastProgress.current;
    if (progress) progressCallback.current?.(progress.position, progress.duration, progress.ended, true);
  }, []);

  const [chromeVisible, setChromeVisible] = useState(true);
  const [openDrawer, setOpenDrawer] = useState<PlayerDrawerPanel | null>(null);
  const [showTotalDuration, setShowTotalDuration] = useState(false);
  const [bottomChromeHeight, setBottomChromeHeight] = useState(0);
  // Top edges, in the above-timeline row, of what the viewer sees: the title
  // text and the utility glass circles. Their layout boxes include touch
  // target slack, so the bottom chrome box is taller than the visible chrome.
  const [identityTop, setIdentityTop] = useState<number | null>(null);
  const [utilityCircleTop, setUtilityCircleTop] = useState<number | null>(null);
  const [scrubbing, setScrubbing] = useState(false);
  const scrubActive = useRef(false);
  const scrubClock = useMemo(createScrubClock, []);
  const [progressed, setProgressed] = useState(false);
  const [seekFeedback, setSeekFeedback] = useState<{ direction: 'backward' | 'forward'; amount: number } | null>(null);
  const [speedBoost, setSpeedBoost] = useState(false);

  const hideTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const feedbackTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const savedSpeedRef = useRef<number>(1);
  const boostActive = useRef(false);
  const interactionNonce = useRef(0);
  const [timerTrigger, setTimerTrigger] = useState(0);

  useEffect(() => {
    if (controller.currentTime > 0.5) setProgressed(true);
  }, [controller.currentTime]);

  const bumpAutoHide = useCallback(() => {
    interactionNonce.current += 1;
    setTimerTrigger(interactionNonce.current);
  }, []);

  const hasOpenOverlay = openDrawer !== null || menuHost.isOpen;

  const canAutoHide = shouldAutoHideControls({
    firstFrame: controller.firstFrame,
    isPlaying: controller.isPlaying,
    ended: controller.ended,
    failed: controller.failed,
    isBuffering: controller.isBuffering,
    isScrubbing: scrubbing,
    hasOpenPanel: hasOpenOverlay,
    isSpeedBoost: speedBoost,
  });

  const controlsVisible = !controller.firstFrame || controller.failed || controller.ended || hasOpenOverlay || scrubbing || chromeVisible;
  const secondaryChromeVisible = controlsVisible && !scrubbing;
  const centerTransportVisible = secondaryChromeVisible && controller.firstFrame && !controller.failed && !hasOpenOverlay;

  useEffect(() => {
    if (hideTimer.current) {
      clearTimeout(hideTimer.current);
      hideTimer.current = null;
    }
    if (!controlsVisible || !canAutoHide) return;
    hideTimer.current = setTimeout(() => {
      setChromeVisible(false);
    }, PLAYER_AUTO_HIDE_MS);
    return () => {
      if (hideTimer.current) {
        clearTimeout(hideTimer.current);
        hideTimer.current = null;
      }
    };
  }, [canAutoHide, controlsVisible, timerTrigger]);

  useEffect(() => {
    return () => {
      if (hideTimer.current) clearTimeout(hideTimer.current);
      if (feedbackTimer.current) clearTimeout(feedbackTimer.current);
    };
  }, []);

  const dismissOverlay = useCallback(() => {
    if (menuHost.dismiss()) return true;
    if (openDrawer !== null) {
      setOpenDrawer(null);
      bumpAutoHide();
      return true;
    }
    return false;
  }, [bumpAutoHide, menuHost.dismiss, openDrawer]);

  useEffect(() => {
    if (!playerBackHandler) return;
    playerBackHandler.current = dismissOverlay;
    return () => {
      if (playerBackHandler.current === dismissOverlay) playerBackHandler.current = null;
    };
  }, [dismissOverlay, playerBackHandler]);

  useEffect(() => {
    if (playerBackHandler) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      if (dismissOverlay()) return true;
      onClose();
      return true;
    });
    return () => subscription.remove();
  }, [dismissOverlay, playerBackHandler, onClose]);

  const chromeOpacity = useSharedValue(controlsVisible ? 1 : 0);
  const secondaryOpacity = useSharedValue(secondaryChromeVisible ? 1 : 0);
  const subtitleLift = useSharedValue(0);

  useEffect(() => {
    const duration = reduceMotion ? 0 : controlsVisible ? 200 : 160;
    chromeOpacity.set(withTiming(controlsVisible ? 1 : 0, {
      duration,
      easing: OVERLAY_EASE,
      reduceMotion: ReduceMotion.System,
    }));
  }, [chromeOpacity, controlsVisible, reduceMotion]);

  useEffect(() => {
    const duration = reduceMotion ? 0 : secondaryChromeVisible ? 180 : 120;
    secondaryOpacity.set(withTiming(secondaryChromeVisible ? 1 : 0, {
      duration,
      easing: OVERLAY_EASE,
      reduceMotion: ReduceMotion.System,
    }));
  }, [reduceMotion, secondaryChromeVisible, secondaryOpacity]);

  // Lift subtitles just clear of the visible bottom chrome. The fixed
  // estimate and the chrome's layout box both reach above the title and the
  // glass circles, which pushed cues up to the transport buttons. Use the
  // estimate only before the chrome is measured.
  const visibleChromeTops = [identityTop, utilityCircleTop].filter((top): top is number => top !== null);
  const raisedSubtitleBottom = bottomChromeHeight > 0 && visibleChromeTops.length > 0
    ? bottomChromeHeight - Math.min(...visibleChromeTops) + PLAYER_SUBTITLE_CHROME_GAP
    : layout.subtitleRaisedBottom;
  const liftDistance = Math.max(0, raisedSubtitleBottom - layout.subtitleBaseBottom);
  useEffect(() => {
    const target = controlsVisible && controller.firstFrame && !controller.failed ? -liftDistance : 0;
    subtitleLift.set(reduceMotion ? target : withTiming(target, {
      duration: 200,
      easing: OVERLAY_EASE,
      reduceMotion: ReduceMotion.System,
    }));
  }, [controller.failed, controller.firstFrame, controlsVisible, liftDistance, reduceMotion, subtitleLift]);

  const scrimFadeStyle = useAnimatedStyle(() => ({ opacity: chromeOpacity.get() }));
  const secondaryFadeStyle = useAnimatedStyle(() => ({ opacity: secondaryOpacity.get() }));
  const subtitleTransformStyle = useAnimatedStyle(() => ({
    transform: [{ translateY: subtitleLift.get() }],
  }));

  const flashSeekFeedback = useCallback((direction: 'backward' | 'forward') => {
    setSeekFeedback(previous => ({
      direction,
      amount: previous && previous.direction === direction
        ? previous.amount + PLAYER_SEEK_STEP_SECONDS
        : PLAYER_SEEK_STEP_SECONDS,
    }));
    if (feedbackTimer.current) clearTimeout(feedbackTimer.current);
    feedbackTimer.current = setTimeout(() => {
      setSeekFeedback(null);
      feedbackTimer.current = null;
    }, 750);
  }, []);

  const performSeekBy = useCallback((delta: number) => {
    const controller = latestController.current;
    if (!controller.canSeek) return;
    const target = seekByDelta(controller.currentTime, delta, controller.duration);
    if (target === null) return;
    controller.seek(target);
    flashSeekFeedback(delta < 0 ? 'backward' : 'forward');
    bumpAutoHide();
  }, [bumpAutoHide, flashSeekFeedback]);

  const handleSurfaceSingleTap = useCallback(() => {
    if (openDrawer !== null) {
      setOpenDrawer(null);
      bumpAutoHide();
      return;
    }
    if (!controller.firstFrame || controller.failed) return;
    setChromeVisible(visible => {
      const next = !visible;
      if (next) bumpAutoHide();
      return next;
    });
  }, [bumpAutoHide, controller.failed, controller.firstFrame, openDrawer]);

  const handleSurfaceDoubleTap = useCallback((tapX: number) => {
    const controller = latestController.current;
    if (!controller.firstFrame || controller.failed) return;
    if (openDrawer !== null) {
      setOpenDrawer(null);
      return;
    }
    const zone = doubleTapSeekZone(tapX, width);
    if (zone === 'backward') {
      triggerHaptic('selection');
      performSeekBy(-PLAYER_SEEK_STEP_SECONDS);
    } else if (zone === 'forward') {
      triggerHaptic('selection');
      performSeekBy(PLAYER_SEEK_STEP_SECONDS);
    } else {
      triggerHaptic('selection');
      controller.toggle();
      setChromeVisible(true);
      bumpAutoHide();
    }
  }, [bumpAutoHide, openDrawer, performSeekBy, width]);

  const startSpeedBoost = useCallback(() => {
    const controller = latestController.current;
    if (!controller.capabilities.playbackRate || !controller.setPlaybackRate) return;
    savedSpeedRef.current = controller.playbackRate;
    boostActive.current = true;
    setSpeedBoost(true);
    triggerHaptic('selection');
    controller.setPlaybackRate(2);
  }, []);

  const stopSpeedBoost = useCallback(() => {
    if (!boostActive.current) return;
    boostActive.current = false;
    setSpeedBoost(false);
    latestController.current.setPlaybackRate?.(savedSpeedRef.current);
    bumpAutoHide();
  }, [bumpAutoHide]);

  const surfaceGesture = useMemo(() => {
    const doubleTap = Gesture.Tap()
      .numberOfTaps(2)
      .maxDelay(220)
      .onEnd((event, success) => {
        if (!success) return;
        scheduleOnRN(handleSurfaceDoubleTap, event.x);
      });

    const singleTap = Gesture.Tap()
      .numberOfTaps(1)
      .onEnd((_event, success) => {
        if (!success) return;
        scheduleOnRN(handleSurfaceSingleTap);
      });

    const longPress = Gesture.LongPress()
      .enabled(controller.capabilities.playbackRate && controller.firstFrame && !controller.failed && !controller.ended && !hasOpenOverlay)
      .minDuration(380)
      .maxDistance(28)
      .onStart(() => {
        scheduleOnRN(startSpeedBoost);
      })
      .onFinalize(() => {
        scheduleOnRN(stopSpeedBoost);
      });

    return Gesture.Simultaneous(longPress, Gesture.Exclusive(doubleTap, singleTap));
  }, [
    controller.capabilities.playbackRate,
    controller.ended,
    controller.failed,
    controller.firstFrame,
    handleSurfaceDoubleTap,
    handleSurfaceSingleTap,
    hasOpenOverlay,
    startSpeedBoost,
    stopSpeedBoost,
  ]);

  const toggleDrawer = useCallback((panel: PlayerDrawerPanel) => {
    setChromeVisible(true);
    setOpenDrawer(current => (current === panel ? null : panel));
    bumpAutoHide();
  }, [bumpAutoHide]);

  const handleTogglePlay = useCallback(() => {
    controller.toggle();
    setChromeVisible(true);
    bumpAutoHide();
  }, [bumpAutoHide, controller]);

  const handleCycleVideoFit = useCallback(() => {
    if (!controller.capabilities.videoFit || !controller.setVideoFit) return;
    controller.setVideoFit(nextVideoFitMode(controller.videoFit));
    bumpAutoHide();
  }, [bumpAutoHide, controller]);

  const handleScrubStateChange = useCallback((active: boolean, time: number | null) => {
    scrubClock.publish(active ? time : null);
    if (scrubActive.current === active) return;
    scrubActive.current = active;
    setScrubbing(active);
    if (active) setChromeVisible(true);
    else bumpAutoHide();
  }, [bumpAutoHide, scrubClock]);
  const seekTimeline = useCallback((time: number) => {
    latestController.current.seek(time);
    bumpAutoHide();
  }, [bumpAutoHide]);

  const selectSpeed = useCallback((rate: number) => {
    latestController.current.setPlaybackRate?.(rate);
    bumpAutoHide();
  }, [bumpAutoHide]);
  const selectAudio = useCallback((id: string) => {
    latestController.current.selectAudio(id);
    bumpAutoHide();
  }, [bumpAutoHide]);
  const selectSubtitle = useCallback((id: string | null) => {
    latestController.current.selectSubtitle(id);
    bumpAutoHide();
  }, [bumpAutoHide]);
  const selectChapter = useCallback((time: number) => {
    latestController.current.seek(time);
    bumpAutoHide();
  }, [bumpAutoHide]);
  const closeDrawer = useCallback(() => {
    setOpenDrawer(null);
    bumpAutoHide();
  }, [bumpAutoHide]);

  const metadataLine = formatPlayerMetadataLine(metadata);

  const hasTracks = controller.audioTracks.length > 0 || controller.subtitleTracks.length > 0;
  const hasChapters = controller.chapters.length > 0;
  // As on web, chapter images load once playback runs, and rows on screen go
  // first while the drawer is open. Background reads wait while the seek bar
  // or a stall needs the decoder and the network.
  const chapterPreviews = useChapterPreviews({
    chapters: controller.chapters,
    duration: controller.duration,
    currentTime: controller.currentTime,
    source: controller.capabilities.thumbnails ? controller.previewSource : undefined,
    extract: controller.capabilities.thumbnails ? controller.extractThumbnail : undefined,
    open: openDrawer === 'chapters',
    warm: controller.firstFrame && !controller.failed && !controller.isBuffering && !scrubbing,
  });
  const nextFit = nextVideoFitMode(controller.videoFit);
  const seekIconSize = Math.round(layout.seekButtonSize * 0.5);
  const playIconSize = Math.round(layout.playButtonSize * 0.42);
  const timeColumns = playerTimeColumnWidths(controller.duration, fontScale);

  const toggleTimeDisplay = useCallback(() => {
    if (!controlsVisible) return;
    triggerHaptic('selection');
    setShowTotalDuration(value => !value);
    bumpAutoHide();
  }, [bumpAutoHide, controlsVisible]);
  const trailingTimeControl = <PlayerTrailingTime clock={scrubClock} currentTime={controller.currentTime}
    duration={controller.duration} showTotal={showTotalDuration}
    width={layout.inlineSideTimes ? timeColumns.trailing : undefined} onPress={toggleTimeDisplay} />;

  return (
    <View ref={menuHost.root} collapsable={false} testID="catalog-player" style={styles.root}>
      {/* Keep the video outside the chrome's rendering pass. In particular,
          no Android effect samples a new full-resolution texture every frame. */}
      <View
        testID={controller.engine === 'aether' ? 'catalog-player-engine-aether' : 'catalog-player-engine-expo'}
        style={StyleSheet.absoluteFill}
      >
        {controller.video}
      </View>

      {/* Video tap, double-tap seek, and 2x hold gesture plane */}
      {controller.firstFrame && !controller.failed && (
        <GestureDetector gesture={surfaceGesture}>
          <View style={StyleSheet.absoluteFill} />
        </GestureDetector>
      )}

      {/* Subtle full-screen dim + bottom legibility scrim (sibling behind glass controls, never an ancestor of GlassView) */}
      {controller.firstFrame && !controller.failed && (
        <Animated.View pointerEvents="none" style={[styles.scrimLayer, scrimFadeStyle]}>
          <LinearGradient
            colors={['rgba(0, 0, 0, 0.49)', 'rgba(0, 0, 0, 0.22)', 'rgba(0, 0, 0, 0.22)', 'rgba(0, 0, 0, 0.56)', 'rgba(0, 0, 0, 0.88)']}
            locations={[0, 0.22, 0.56, 0.78, 1]}
            style={StyleSheet.absoluteFill}
          />
        </Animated.View>
      )}

      {/* Subtitles (for custom-rendered Aether text cues, smoothly lifted when chrome is visible) */}
      {!!controller.subtitleText && controller.firstFrame && !controller.failed && (
        <Animated.View
          pointerEvents="none"
          style={[
            styles.subtitleContainer,
            {
              bottom: layout.subtitleBaseBottom,
              paddingLeft: layout.leftInset,
              paddingRight: layout.rightInset,
            },
            subtitleTransformStyle,
          ]}
        >
          <PlayerSubtitleText text={controller.subtitleText} fontSize={layout.subtitleFontSize} />
        </Animated.View>
      )}

      {/* Center transport controls: Rewind 10 | Play/Pause | Forward 10 (Apple TV circular clusters) */}
      {controller.firstFrame && !controller.failed && (
        <View pointerEvents="box-none" style={styles.centerTransportLayer}>
          <PlayerGlassGroup spacing={24} style={{ gap: layout.transportGap }}>
            <PlayerChromeButton
              accessibilityLabel={`Back ${PLAYER_SEEK_STEP_SECONDS} seconds`}
              disabled={!controller.canSeek}
              visible={centerTransportVisible}
              size={layout.seekButtonSize}
              onPress={() => performSeekBy(-PLAYER_SEEK_STEP_SECONDS)}
            >
              <Seek10Icon direction="backward" size={seekIconSize} color="#ffffff" />
            </PlayerChromeButton>

            <PlayerChromeButton
              testID="catalog-player-toggle"
              accessibilityLabel={controller.isPlaying ? 'Pause' : controller.ended ? 'Replay' : 'Play'}
              prominent
              visible={centerTransportVisible}
              size={layout.playButtonSize}
              onPress={handleTogglePlay}
            >
              {controller.isPlaying ? (
                <Icon as={Pause} size={playIconSize} color="#ffffff" fill="#ffffff" />
              ) : controller.ended ? (
                <Icon as={RotateCcw} size={playIconSize - 2} color="#ffffff" />
              ) : (
                <Icon as={Play} size={playIconSize} color="#ffffff" fill="#ffffff" style={styles.playOpticalOffset} />
              )}
            </PlayerChromeButton>

            <PlayerChromeButton
              accessibilityLabel={`Forward ${PLAYER_SEEK_STEP_SECONDS} seconds`}
              disabled={!controller.canSeek}
              visible={centerTransportVisible}
              size={layout.seekButtonSize}
              onPress={() => performSeekBy(PLAYER_SEEK_STEP_SECONDS)}
            >
              <Seek10Icon direction="forward" size={seekIconSize} color="#ffffff" />
            </PlayerChromeButton>
          </PlayerGlassGroup>
        </View>
      )}

      {/* Double-tap seek feedback pill */}
      {seekFeedback && controller.firstFrame && !controller.failed && (
        <View
          pointerEvents="none"
          style={[
            styles.seekFeedbackWrap,
            seekFeedback.direction === 'backward' ? styles.seekFeedbackLeft : styles.seekFeedbackRight,
          ]}
        >
          <PlayerStatusPill visible>
            <Icon as={seekFeedback.direction === 'backward' ? ChevronsLeft : ChevronsRight} size={16} color="#ffffff" />
            <Text style={styles.statusPillText}>
              {seekFeedback.direction === 'backward' ? `-${seekFeedback.amount}s` : `+${seekFeedback.amount}s`}
            </Text>
          </PlayerStatusPill>
        </View>
      )}

      {/* Error overlay */}
      {controller.failed && (
        <View style={[styles.errorLayer, { paddingLeft: layout.leftInset, paddingRight: layout.rightInset }]}>
          <Text testID="catalog-player-error" accessibilityRole="alert" style={styles.errorTitle}>
            Could not play this stream
          </Text>
          <Text style={styles.errorSubtitle}>
            Retry playback or go back to choose another stream.
          </Text>
          <PlayerChromeButton
            accessibilityLabel="Retry playback"
            shape="pill"
            prominent
            visible
            onPress={onRetry}
          >
            <Icon as={RotateCcw} size={17} color="#ffffff" />
            <Text style={styles.retryText}>Retry</Text>
          </PlayerChromeButton>
        </View>
      )}

      <PlayerLoadingArtwork metadata={metadata} visible={!controller.firstFrame && !controller.failed} />

      {/* Top chrome: Close (X) on the leading edge, because the player is a full-screen modal; status pills centered */}
      <View
        pointerEvents="box-none"
        accessibilityElementsHidden={hasOpenOverlay}
        importantForAccessibility={hasOpenOverlay ? 'no-hide-descendants' : 'auto'}
        style={[
          styles.topBar,
          {
            paddingTop: layout.topPadding,
            paddingLeft: layout.leftInset,
            paddingRight: layout.rightInset,
          },
        ]}
      >
        <PlayerChromeButton
          testID="catalog-player-close"
          accessibilityLabel="Close player"
          visible={controlsVisible}
          size={layout.chromeButtonSize}
          onPress={onClose}
        >
          <Icon as={X} size={layout.chromeIconSize} color="#ffffff" />
        </PlayerChromeButton>

        <View pointerEvents="none" style={styles.topCenter}>
          {speedBoost && (
            <PlayerStatusPill visible>
              <Icon as={FastForward} size={15} color="#ffffff" fill="#ffffff" />
              <Text style={styles.statusPillText}>2× speed</Text>
            </PlayerStatusPill>
          )}
          {!speedBoost && controller.firstFrame && controller.isBuffering && !controller.failed && (
            <PlayerStatusPill visible>
              <ActivityIndicator size="small" color="#ffffff" />
              <Text style={styles.statusPillText}>Buffering…</Text>
            </PlayerStatusPill>
          )}
        </View>

        <View style={styles.topSpacer} />
      </View>

      {/* Bottom controls overlay (Apple TV layout: Title + Right Controls above the timeline) */}
      {controller.firstFrame && !controller.failed && (
        <View
          pointerEvents={controlsVisible ? 'box-none' : 'none'}
          accessibilityElementsHidden={hasOpenOverlay}
          importantForAccessibility={hasOpenOverlay ? 'no-hide-descendants' : 'auto'}
          onLayout={event => setBottomChromeHeight(event.nativeEvent.layout.height)}
          style={[
            styles.bottomContainer,
            {
              paddingLeft: layout.leftInset,
              paddingRight: layout.rightInset,
              paddingBottom: layout.bottomPadding,
            },
          ]}
        >
          {/* Above-scrubber row: Title/metadata on the left, circular utility actions on the right */}
          <View pointerEvents={secondaryChromeVisible ? 'box-none' : 'none'} style={[styles.aboveTimelineRow, layout.stackTitleAndTools && styles.stackedAboveTimeline]}>
            <Animated.View
              pointerEvents={secondaryChromeVisible ? 'auto' : 'none'}
              accessibilityElementsHidden={!secondaryChromeVisible}
              importantForAccessibility={secondaryChromeVisible ? 'auto' : 'no-hide-descendants'}
              onLayout={event => setIdentityTop(event.nativeEvent.layout.y)}
              style={[styles.identityBlock, layout.stackTitleAndTools && styles.stackedIdentity, secondaryFadeStyle]}
            >
              {!!metadataLine && (
                <Text numberOfLines={2} style={styles.metadataText}>{metadataLine}</Text>
              )}
              <Text
                accessibilityRole="header"
                numberOfLines={layout.titleMaxLines}
                style={[
                  styles.titleText,
                  { fontSize: layout.titleFontSize, lineHeight: layout.titleLineHeight },
                ]}
              >
                {metadata.title}
              </Text>
            </Animated.View>

            {/* Each glass circle is centered in a larger touch target. Pull the group
                out by that slack so the last circle's edge lines up with the time label. */}
            <View
              pointerEvents={secondaryChromeVisible ? 'box-none' : 'none'}
              onLayout={event => {
                const { y, height } = event.nativeEvent.layout;
                // The circles are centered in their touch targets.
                setUtilityCircleTop(height > 0 ? y + Math.max(0, (height - layout.chromeButtonSize) / 2) : null);
              }}
              style={[
                styles.utilityGroup,
                layout.stackTitleAndTools && styles.stackedUtilityGroup,
                { marginRight: -(Math.max(48, layout.chromeButtonSize) - layout.chromeButtonSize) / 2 },
              ]}
            >
              <PlayerGlassGroup spacing={6} style={styles.utilityButtons}>
                {hasChapters && (
                  <PlayerChromeButton
                    accessibilityLabel="Chapters"
                    accessibilityState={{ expanded: openDrawer === 'chapters' }}
                    active={openDrawer === 'chapters'}
                    visible={secondaryChromeVisible}
                    size={layout.chromeButtonSize}
                    onPress={() => toggleDrawer('chapters')}
                  >
                    <Icon as={ListVideo} size={layout.chromeIconSize} color="#ffffff" />
                  </PlayerChromeButton>
                )}

                {controller.capabilities.videoFit && (
                  <PlayerChromeButton
                    accessibilityLabel={`Video framing: ${VIDEO_FIT_LABELS[controller.videoFit]}. Switch to ${VIDEO_FIT_LABELS[nextFit]}`}
                    active={controller.videoFit !== 'contain'}
                    visible={secondaryChromeVisible}
                    size={layout.chromeButtonSize}
                    onPress={handleCycleVideoFit}
                  >
                    <VideoFitIcon mode={controller.videoFit} size={layout.chromeIconSize} color="#ffffff" />
                  </PlayerChromeButton>
                )}

                {controller.capabilities.playbackRate && (
                  <PlayerSpeedMenu
                    playbackRate={controller.playbackRate}
                    visible={secondaryChromeVisible}
                    overlayHost={menuHost}
                    buttonSize={layout.chromeButtonSize}
                    iconSize={layout.chromeIconSize}
                    onSelectSpeed={selectSpeed}
                  />
                )}

                {hasTracks && (
                  <PlayerChromeButton
                    accessibilityLabel="Audio & subtitles"
                    accessibilityState={{ expanded: openDrawer === 'tracks' }}
                    active={openDrawer === 'tracks' || controller.activeSubtitleTrackId !== null}
                    visible={secondaryChromeVisible}
                    size={layout.chromeButtonSize}
                    onPress={() => toggleDrawer('tracks')}
                  >
                    <Icon as={Captions} size={layout.chromeIconSize + 1} color="#ffffff" />
                  </PlayerChromeButton>
                )}
              </PlayerGlassGroup>
            </View>
          </View>

          {/* Timeline row: inline side times on wide/landscape (Apple TV), corner times underneath on narrow portrait (Infuse) */}
            <Animated.View
            pointerEvents={controlsVisible ? 'auto' : 'none'}
            accessibilityElementsHidden={!controlsVisible}
            importantForAccessibility={controlsVisible ? 'auto' : 'no-hide-descendants'}
            style={[styles.timelineSection, scrimFadeStyle]}
          >
            {layout.inlineSideTimes ? (
              <View style={styles.inlineTimelineRow}>
                <PlayerElapsedTime clock={scrubClock} currentTime={controller.currentTime} duration={controller.duration} progressed={progressed} width={timeColumns.elapsed} />
                <View style={styles.timelineFlex}>
                  <PlayerTimeline
                    currentTime={controller.currentTime}
                    duration={controller.duration}
                    bufferedPosition={controller.bufferedPosition}
                    canSeek={controller.canSeek}
                    visible={controlsVisible}
                    chapters={controller.chapters}
                    extractThumbnail={controller.capabilities.thumbnails ? controller.extractThumbnail : undefined}
                    previewSource={controller.capabilities.thumbnails ? controller.previewSource : undefined}
                    stalled={controller.isBuffering}
                    onSeek={seekTimeline}
                    onScrubStateChange={handleScrubStateChange}
                  />
                </View>
                {trailingTimeControl}
              </View>
            ) : (
              <>
                <PlayerTimeline
                  currentTime={controller.currentTime}
                  duration={controller.duration}
                  bufferedPosition={controller.bufferedPosition}
                  canSeek={controller.canSeek}
                  visible={controlsVisible}
                  chapters={controller.chapters}
                  extractThumbnail={controller.capabilities.thumbnails ? controller.extractThumbnail : undefined}
                    previewSource={controller.capabilities.thumbnails ? controller.previewSource : undefined}
                    stalled={controller.isBuffering}
                  onSeek={seekTimeline}
                  onScrubStateChange={handleScrubStateChange}
                />
                <View style={styles.underTimelineTimes}>
                  <PlayerElapsedTime clock={scrubClock} currentTime={controller.currentTime} duration={controller.duration} progressed={progressed} />
                  {trailingTimeControl}
                </View>
              </>
            )}
          </Animated.View>
        </View>
      )}

      {/* iOS hides which side holds the sensor housing; read it while the chrome is up. */}
      {Platform.OS === 'ios' && layout.landscape && !layout.tablet && controlsVisible && (
        <SensorHousingProbe onChange={setSensorHousing} />
      )}

      {/* Right-side slide-in drawer for Audio & Subtitles and Chapters */}
      {openDrawer !== null && controller.firstFrame && !controller.failed && (
        <PlayerDrawer
          panel={openDrawer}
          width={layout.drawerWidth}
          topInset={layout.drawerTopInset}
          bottomInset={layout.drawerBottomInset}
          rightInset={layout.drawerRightInset}
          trailingRadius={layout.drawerTrailingRadius}
          audioTracks={controller.audioTracks}
          subtitleTracks={controller.subtitleTracks}
          activeAudioTrackId={controller.activeAudioTrackId}
          activeSubtitleTrackId={controller.activeSubtitleTrackId}
          chapters={controller.chapters}
          currentChapter={openDrawer === 'chapters' ? activeChapterIndex(controller.chapters, controller.currentTime) : -1}
          chapterImages={chapterPreviews.images}
          onVisibleChapters={chapterPreviews.showChapters}
          onSelectAudio={selectAudio}
          onSelectSubtitle={selectSubtitle}
          onSelectChapter={selectChapter}
          onClose={closeDrawer}
        />
      )}

      {/* First-frame state marker for automated playback checks (last sibling so Android accessibility sees it unoccluded) */}
      {controller.firstFrame && !controller.failed && (
        <View
          testID="catalog-player-first-frame"
          collapsable={false}
          pointerEvents="none"
          accessible={false}
          style={styles.firstFrameMarker}
        />
      )}

      <PortalHost name={menuHost.name} />
    </View>
  );
}

/** Use the window width in landscape so wide logos fill the frame as on web. */
export function loadingWordmarkSlot(width: number, height: number) {
  const shortSide = Math.min(width, height);
  return {
    width: Math.min(Math.max(shortSide * 0.8, width * 0.55), 560),
    height: Math.min(height * 0.26, 140),
  };
}

/** Keep the artwork and wordmark together through the first-frame crossfade.
 * A still loader holds the first keyframe of each loop, so the animated loader
 * that replaces it starts from the same pose. */
export function PlayerLoadingArtwork({ metadata, visible, still = false }: { metadata: PlayerMetadata; visible: boolean; still?: boolean }) {
  const instant = useContext(PlayerInstantLoaderContext);
  const [mounted, setMounted] = useState(visible);
  const opacity = useSharedValue(visible && (still || instant) ? 1 : 0);
  const fade = useAnimatedStyle(() => ({ opacity: opacity.get() }));
  useEffect(() => {
    opacity.set(withTiming(visible ? 1 : 0, {
      duration: visible ? 180 : 240,
      easing: OVERLAY_EASE,
      reduceMotion: ReduceMotion.System,
    }, finished => {
      if (finished && !visible) scheduleOnRN(setMounted, false);
    }));
    return () => cancelAnimation(opacity);
  }, [opacity, visible]);
  const { width, height } = useWindowDimensions();
  const [failedArtwork, setFailedArtwork] = useState<string[]>([]);
  const artwork = artworkCandidates([metadata.artwork, metadata.fallbackArtwork], 'full')
    .find(uri => !failedArtwork.includes(uri));
  const logo = useTitleLogo(mounted ? metadata.logo : undefined);
  const reducedMotion = useReducedMotion();
  const shortSide = Math.min(width, height);
  if (!mounted) return null;
  return (
    <Animated.View
      collapsable={false}
      pointerEvents="none"
      accessibilityLabel="Loading video"
      accessible={visible}
      accessibilityElementsHidden={!visible}
      importantForAccessibility={visible ? 'yes' : 'no-hide-descendants'}
      accessibilityRole="progressbar"
      style={[styles.loadingLayer, fade]}
    >
      {artwork && <RevealingImage
        key={artwork}
        source={artwork}
        style={StyleSheet.absoluteFill}
        imageStyle={[StyleSheet.absoluteFill, styles.loadingArtwork]}
        contentFit="cover"
        cachePolicy="memory-disk"
        onError={() => setFailedArtwork(previous => previous.includes(artwork) ? previous : [...previous, artwork])}
      />}
      <View style={styles.loadingScrim} />
      <View style={styles.loadingStack}>
        <Animated.View style={still
          ? reducedMotion ? styles.loadingLogoReducedStill : styles.loadingLogoStill
          : reducedMotion ? styles.loadingLogoReduced : styles.loadingLogo}>
          {logo ? <TitleWordmark
            logo={logo}
            uri={metadata.logo}
            light={false}
            slot={loadingWordmarkSlot(width, height)}
          /> : !metadata.logo && <Text numberOfLines={2} style={styles.loadingFallback}>{metadata.title}</Text>}
        </Animated.View>
        <View style={[styles.loadingTrack, { width: Math.min(shortSide * 0.36, 180) }]}>
          <Animated.View style={still
            ? reducedMotion ? styles.loadingBarReducedStill : styles.loadingBarStill
            : reducedMotion ? styles.loadingBarReduced : styles.loadingBar} />
        </View>
      </View>
    </Animated.View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: '#000000', position: 'relative' },
  firstFrameMarker: {
    position: 'absolute',
    bottom: 12,
    left: 12,
    width: 4,
    height: 4,
    backgroundColor: 'rgba(0, 0, 0, 0.02)',
    zIndex: 50,
    elevation: 20,
  },
  scrimLayer: {
    ...StyleSheet.absoluteFill,
    zIndex: 10,
  },
  centerTransportLayer: {
    ...StyleSheet.absoluteFill,
    alignItems: 'center',
    justifyContent: 'center',
    zIndex: 18,
  },
  playOpticalOffset: { marginLeft: 3 },
  topBar: {
    position: 'absolute',
    top: 0,
    left: 0,
    right: 0,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    zIndex: 30,
  },
  topCenter: {
    flex: 1,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: 8,
  },
  topSpacer: { width: 48, height: 48 },
  statusPillText: {
    color: '#ffffff',
    fontSize: 13,
    lineHeight: 18,
    fontFamily: 'SunghyunSans-SemiBold',
    fontVariant: ['tabular-nums'],
  },
  loadingLayer: {
    ...StyleSheet.absoluteFill,
    backgroundColor: '#000000',
    zIndex: 29,
    alignItems: 'center',
    justifyContent: 'center',
  },
  loadingArtwork: { opacity: 0.72 },
  loadingStack: { alignItems: 'center', gap: 24 },
  // Match the web loading loop: a slow breathe that is independent of stream progress.
  loadingLogo: {
    animationName: {
      '0%': { opacity: 0.72, transform: [{ scale: 0.985 }] },
      '50%': { opacity: 0.95, transform: [{ scale: 1.015 }] },
      '100%': { opacity: 0.72, transform: [{ scale: 0.985 }] },
    },
    animationDuration: 2880,
    animationTimingFunction: 'ease-in-out',
    animationIterationCount: 'infinite',
  },
  loadingLogoReduced: {
    animationName: {
      '0%': { opacity: 0.8 },
      '50%': { opacity: 0.95 },
      '100%': { opacity: 0.8 },
    },
    animationDuration: 4800,
    animationTimingFunction: 'ease-in-out',
    animationIterationCount: 'infinite',
  },
  // The first keyframe of each loop. The bar starts outside its track.
  loadingLogoStill: { opacity: 0.72, transform: [{ scale: 0.985 }] },
  loadingLogoReducedStill: { opacity: 0.8 },
  loadingBarStill: { width: '40%', height: '100%', opacity: 0 },
  loadingBarReducedStill: { width: '100%', height: '100%', backgroundColor: 'rgba(255, 255, 255, 0.6)', opacity: 0.35 },
  loadingTrack: {
    height: 3,
    borderRadius: 1.5,
    overflow: 'hidden',
    backgroundColor: 'rgba(255, 255, 255, 0.18)',
  },
  // An indeterminate segment. Percent translations use the segment's own width.
  loadingBar: {
    width: '40%',
    height: '100%',
    borderRadius: 1.5,
    backgroundColor: 'rgba(255, 255, 255, 0.85)',
    animationName: {
      '0%': { transform: [{ translateX: '-100%' }] },
      '100%': { transform: [{ translateX: '250%' }] },
    },
    animationDuration: 1400,
    animationTimingFunction: 'ease-in-out',
    animationIterationCount: 'infinite',
  },
  loadingBarReduced: {
    width: '100%',
    height: '100%',
    backgroundColor: 'rgba(255, 255, 255, 0.6)',
    animationName: {
      '0%': { opacity: 0.35 },
      '50%': { opacity: 0.85 },
      '100%': { opacity: 0.35 },
    },
    animationDuration: 2400,
    animationTimingFunction: 'ease-in-out',
    animationIterationCount: 'infinite',
  },
  loadingScrim: { ...StyleSheet.absoluteFill, backgroundColor: 'rgba(0, 0, 0, 0.28)' },
  loadingFallback: {
    color: '#ffffff',
    fontFamily: 'SunghyunSans-SemiBold',
    fontSize: 24,
    textAlign: 'center',
    paddingHorizontal: 24,
  },
  errorLayer: {
    ...StyleSheet.absoluteFill,
    backgroundColor: 'rgba(0, 0, 0, 0.92)',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 10,
    zIndex: 25,
  },
  errorTitle: {
    color: '#ffffff',
    fontSize: 18,
    lineHeight: 24,
    fontFamily: 'SunghyunSans-SemiBold',
    textAlign: 'center',
  },
  errorSubtitle: {
    color: 'rgba(255, 255, 255, 0.68)',
    fontSize: 14,
    lineHeight: 20,
    textAlign: 'center',
    maxWidth: 320,
    marginBottom: 8,
  },
  retryText: {
    color: '#ffffff',
    fontSize: 15,
    lineHeight: 20,
    fontFamily: 'SunghyunSans-SemiBold',
  },
  subtitleContainer: {
    position: 'absolute',
    left: 0,
    right: 0,
    alignItems: 'center',
    zIndex: 12,
  },
  seekFeedbackWrap: {
    position: 'absolute',
    top: '28%',
    zIndex: 19,
  },
  seekFeedbackLeft: { left: '14%' },
  seekFeedbackRight: { right: '14%' },
  bottomContainer: {
    position: 'absolute',
    left: 0,
    right: 0,
    bottom: 0,
    zIndex: 20,
    overflow: 'visible',
  },
  aboveTimelineRow: {
    flexDirection: 'row',
    alignItems: 'flex-end',
    justifyContent: 'space-between',
    gap: 12,
    marginBottom: -4,
    overflow: 'visible',
  },
  identityBlock: {
    flex: 1,
    minWidth: 0,
    gap: 3,
    paddingBottom: 6,
  },
  stackedAboveTimeline: { flexDirection: 'column', alignItems: 'stretch', gap: 4 },
  stackedIdentity: { flex: 0, paddingBottom: 0 },
  stackedUtilityGroup: { alignSelf: 'flex-end' },
  utilityButtons: { gap: 0 },
  utilityGroup: {
    flexDirection: 'row',
    alignItems: 'center',
    flexShrink: 0,
    overflow: 'visible',
  },
  metadataText: {
    color: 'rgba(255, 255, 255, 0.78)',
    fontSize: 14,
    lineHeight: 19,
    fontFamily: 'SunghyunSans-Medium',
  },
  titleText: {
    color: '#ffffff',
    fontFamily: 'SunghyunSans-SemiBold',
    letterSpacing: -0.3,
  },
  timelineSection: { width: '100%', overflow: 'visible' },
  inlineTimelineRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: PLAYER_TIME_GAP,
    direction: 'ltr',
    width: '100%',
    overflow: 'visible',
  },
  timelineFlex: { flex: 1, minWidth: 0, overflow: 'visible' },
  underTimelineTimes: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    marginTop: -6,
  },
  timeHitArea: {
    minHeight: 28,
    justifyContent: 'center',
  },
  timeText: {
    color: 'rgba(255, 255, 255, 0.72)',
    fontSize: 13,
    lineHeight: 17,
    fontFamily: 'SunghyunSans-SemiBold',
    fontVariant: ['tabular-nums'],
  },
});
