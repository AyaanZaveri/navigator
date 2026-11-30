import { TitleWordmark } from '@/components/media/title-wordmark';
import { useAnchoredMenuHost } from '@/components/ui/anchored-menu';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { artworkCandidates } from '@/lib/artwork-quality';
import { triggerHaptic } from '@/lib/haptics';
import { formatPlaybackTime } from '@/lib/playback-fixtures';
import {
  doubleTapSeekZone,
  formatPlayerMetadataLine,
  formatRemainingTime,
  nextVideoFitMode,
  PLAYER_AUTO_HIDE_MS,
  PLAYER_SEEK_STEP_SECONDS,
  PLAYER_TIME_GAP,
  playerLayoutMetrics,
  playerTimeColumnWidth,
  seekByDelta,
  shouldAutoHideControls,
  VIDEO_FIT_LABELS,
  type PlayerMetadata,
} from '@/lib/player-presentation';
import { useTitleLogo } from '@/lib/title-cache';
import { PortalHost } from '@rn-primitives/portal';
import { BlurTargetView } from 'expo-blur';
import { Image } from 'expo-image';
import { LinearGradient } from 'expo-linear-gradient';
import { StatusBar } from 'expo-status-bar';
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
import { useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import {
  ActivityIndicator,
  BackHandler,
  Pressable,
  StyleSheet,
  View,
  useWindowDimensions,
} from 'react-native';
import { Gesture, GestureDetector } from 'react-native-gesture-handler';
import Animated, {
  Easing,
  ReduceMotion,
  useAnimatedStyle,
  useReducedMotion,
  useSharedValue,
  withTiming,
} from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { scheduleOnRN } from 'react-native-worklets';
import { PlayerChromeButton, PlayerGlassGroup, PlayerStatusPill } from './player-chrome-button';
import { PlayerDrawer } from './player-drawer';
import { Seek10Icon, VideoFitIcon } from './player-icons';
import { PlayerModalBackContext } from './player-modal-back';
import { PlayerSpeedMenu } from './player-speed-menu';
import { PlayerSubtitleText } from './player-subtitle-text';
import { PlayerTimeline } from './player-timeline';
import type { PlayerController, PlayerDrawerPanel } from './player-types';

const OVERLAY_EASE = Easing.bezier(0.23, 1, 0.32, 1);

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
  onProgress?: (position: number, duration: number, ended: boolean) => void;
  onClose: () => void;
  onRetry: () => void;
}) {
  const { width, height, fontScale } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const reduceMotion = useReducedMotion();
  const menuHost = useAnchoredMenuHost();
  const modalBackHandler = useContext(PlayerModalBackContext);
  const layout = useMemo(
    () => playerLayoutMetrics(width, height, insets, fontScale),
    [fontScale, height, insets, width],
  );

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
  useEffect(() => () => {
    const progress = lastProgress.current;
    if (progress) progressCallback.current?.(progress.position, progress.duration, progress.ended);
  }, []);

  const [chromeVisible, setChromeVisible] = useState(true);
  const [openDrawer, setOpenDrawer] = useState<PlayerDrawerPanel | null>(null);
  const [showTotalDuration, setShowTotalDuration] = useState(false);
  const [bottomChromeHeight, setBottomChromeHeight] = useState(0);
  const [scrubState, setScrubState] = useState<{ active: boolean; time: number | null }>({ active: false, time: null });
  const [progressed, setProgressed] = useState(false);
  const [seekFeedback, setSeekFeedback] = useState<{ direction: 'backward' | 'forward'; amount: number } | null>(null);
  const [speedBoost, setSpeedBoost] = useState(false);
  const [failedArtwork, setFailedArtwork] = useState<string[]>([]);

  const hideTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const feedbackTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const savedSpeedRef = useRef<number>(1);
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
    isScrubbing: scrubState.active,
    hasOpenPanel: hasOpenOverlay,
    isSpeedBoost: speedBoost,
  });

  const controlsVisible = !controller.firstFrame || controller.failed || controller.ended || hasOpenOverlay || scrubState.active || chromeVisible;
  const secondaryChromeVisible = controlsVisible && !scrubState.active;
  const centerTransportVisible = secondaryChromeVisible && controller.firstFrame && !controller.failed && !hasOpenOverlay;
  const androidBlurActive = controlsVisible && !controller.failed;
  const androidSecondaryBlurActive = secondaryChromeVisible && !controller.failed;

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
    if (!modalBackHandler) return;
    modalBackHandler.current = dismissOverlay;
    return () => {
      if (modalBackHandler.current === dismissOverlay) modalBackHandler.current = null;
    };
  }, [dismissOverlay, modalBackHandler]);

  useEffect(() => {
    if (modalBackHandler) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      if (dismissOverlay()) return true;
      onClose();
      return true;
    });
    return () => subscription.remove();
  }, [dismissOverlay, modalBackHandler, onClose]);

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

  const raisedSubtitleBottom = Math.max(layout.subtitleRaisedBottom, bottomChromeHeight + 8);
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
    if (!controller.canSeek) return;
    const target = seekByDelta(controller.currentTime, delta, controller.duration);
    if (target === null) return;
    controller.seek(target);
    flashSeekFeedback(delta < 0 ? 'backward' : 'forward');
    bumpAutoHide();
  }, [bumpAutoHide, controller, flashSeekFeedback]);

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
  }, [bumpAutoHide, controller, openDrawer, performSeekBy, width]);

  const startSpeedBoost = useCallback(() => {
    if (!controller.capabilities.playbackRate || !controller.setPlaybackRate) return;
    savedSpeedRef.current = controller.playbackRate;
    setSpeedBoost(true);
    triggerHaptic('selection');
    controller.setPlaybackRate(2);
  }, [controller]);

  const stopSpeedBoost = useCallback(() => {
    if (!speedBoost) return;
    setSpeedBoost(false);
    controller.setPlaybackRate?.(savedSpeedRef.current);
    bumpAutoHide();
  }, [bumpAutoHide, controller, speedBoost]);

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
    setScrubState({ active, time });
    if (active) setChromeVisible(true);
    else bumpAutoHide();
  }, [bumpAutoHide]);

  const displayedTime = scrubState.active && scrubState.time !== null ? scrubState.time : controller.currentTime;
  const elapsedLabel = formatPlaybackTime(displayedTime);
  const trailingTimeLabel = controller.duration > 0
    ? showTotalDuration
      ? formatPlaybackTime(controller.duration)
      : formatRemainingTime(displayedTime, controller.duration)
    : '--:--';

  const metadataLine = formatPlayerMetadataLine(metadata);
  const loadingArtwork = artworkCandidates([metadata.artwork, metadata.fallbackArtwork], 'full')
    .find(uri => !failedArtwork.includes(uri));
  const loadingLogo = useTitleLogo(!controller.firstFrame ? metadata.logo : undefined);

  const hasTracks = controller.audioTracks.length > 0 || controller.subtitleTracks.length > 0;
  const hasChapters = controller.chapters.length > 0;
  const nextFit = nextVideoFitMode(controller.videoFit);
  const seekIconSize = Math.round(layout.seekButtonSize * 0.5);
  const playIconSize = Math.round(layout.playButtonSize * 0.42);
  const timeColumnWidth = playerTimeColumnWidth(controller.duration, fontScale);

  const trailingTimeControl = (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={showTotalDuration ? `Total duration ${trailingTimeLabel}` : `Time remaining ${trailingTimeLabel}`}
      accessibilityHint="Tap to switch between remaining time and total duration"
      hitSlop={8}
      onPress={() => {
        if (!controlsVisible) return;
        triggerHaptic('selection');
        setShowTotalDuration(value => !value);
        bumpAutoHide();
      }}
      style={[styles.timeHitArea, layout.inlineSideTimes && { width: timeColumnWidth, alignItems: 'flex-end' }]}
    >
      <Text style={styles.timeText}>{trailingTimeLabel}</Text>
    </Pressable>
  );

  return (
    <View ref={menuHost.root} collapsable={false} testID="catalog-player" style={styles.root}>
      {/* Full-screen playback never shows the status bar, as in Apple TV. Keeping it hidden also keeps the top inset stable. */}
      <StatusBar style="light" hidden animated />

      {/* Video and loading backdrop live inside BlurTargetView so Android 12+ BlurView samples live pixels */}
      <BlurTargetView ref={menuHost.blurTarget} style={StyleSheet.absoluteFill}>
        <View
          testID={controller.engine === 'aether' ? 'catalog-player-engine-aether' : 'catalog-player-engine-expo'}
          style={StyleSheet.absoluteFill}
        >
          {controller.video}
        </View>

        {!controller.firstFrame && !controller.failed && (
          <View style={styles.loadingLayer}>
            {loadingArtwork && (
              <Image
                source={loadingArtwork}
                style={[StyleSheet.absoluteFill, styles.loadingArtwork]}
                contentFit="cover"
                cachePolicy="memory-disk"
                onError={() => setFailedArtwork(previous => (previous.includes(loadingArtwork) ? previous : [...previous, loadingArtwork]))}
              />
            )}
            <LinearGradient
              pointerEvents="none"
              colors={['rgba(0, 0, 0, 0.36)', 'rgba(0, 0, 0, 0.24)', 'rgba(0, 0, 0, 0.86)']}
              locations={[0, 0.45, 1]}
              style={StyleSheet.absoluteFill}
            />
            {loadingLogo && (
              <View pointerEvents="none" style={styles.loadingWordmark}>
                <TitleWordmark
                  logo={loadingLogo}
                  uri={metadata.logo}
                  light={false}
                  reveal={false}
                  slot={{
                    width: Math.min(width * 0.62, layout.tablet ? 380 : 280),
                    height: layout.landscape ? 88 : 112,
                  }}
                />
              </View>
            )}
            <View
              style={[
                styles.loadingCopy,
                {
                  left: layout.leftInset,
                  right: layout.rightInset,
                  bottom: layout.bottomPadding + 14,
                },
              ]}
            >
              {!!metadataLine && (
                <Text numberOfLines={1} style={styles.metadataText}>{metadataLine}</Text>
              )}
              <Text
                numberOfLines={2}
                style={[
                  styles.titleText,
                  { fontSize: layout.titleFontSize, lineHeight: layout.titleLineHeight },
                ]}
              >
                {metadata.title}
              </Text>
              <View style={styles.loadingStatusRow}>
                <ActivityIndicator size="small" color="rgba(255, 255, 255, 0.78)" accessibilityLabel="Loading stream" />
                <Text style={styles.loadingStatusText}>Loading stream…</Text>
              </View>
            </View>
          </View>
        )}
      </BlurTargetView>

      {/* First-frame state marker for automated playback checks */}
      {controller.firstFrame && !controller.failed && (
        <View
          testID="catalog-player-first-frame"
          pointerEvents="none"
          accessible={false}
          style={styles.firstFrameMarker}
        />
      )}

      {/* Video tap, double-tap seek, and 2x hold gesture plane */}
      {controller.firstFrame && !controller.failed && (
        <GestureDetector gesture={surfaceGesture}>
          <View style={StyleSheet.absoluteFill} />
        </GestureDetector>
      )}

      {/* Subtle full-screen dim + bottom legibility scrim (sibling behind glass controls, never an ancestor of GlassView) */}
      {controller.firstFrame && !controller.failed && (
        <Animated.View pointerEvents="none" style={[styles.scrimLayer, scrimFadeStyle]}>
          <View style={styles.centerDimScrim} />
          <LinearGradient
            colors={['rgba(0, 0, 0, 0.34)', 'transparent', 'transparent', 'rgba(0, 0, 0, 0.44)', 'rgba(0, 0, 0, 0.84)']}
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
              blurTarget={menuHost.blurTarget}
              blurActive={centerTransportVisible}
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
              blurTarget={menuHost.blurTarget}
              blurActive={centerTransportVisible}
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
              blurTarget={menuHost.blurTarget}
              blurActive={centerTransportVisible}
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
          <PlayerStatusPill visible blurTarget={menuHost.blurTarget} blurActive>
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
          blurTarget={menuHost.blurTarget}
          blurActive={androidBlurActive}
          size={layout.chromeButtonSize}
          onPress={onClose}
        >
          <Icon as={X} size={layout.chromeIconSize} color="#ffffff" />
        </PlayerChromeButton>

        <View pointerEvents="none" style={styles.topCenter}>
          {speedBoost && (
            <PlayerStatusPill visible blurTarget={menuHost.blurTarget} blurActive>
              <Icon as={FastForward} size={15} color="#ffffff" fill="#ffffff" />
              <Text style={styles.statusPillText}>2× speed</Text>
            </PlayerStatusPill>
          )}
          {!speedBoost && controller.firstFrame && controller.isBuffering && !controller.failed && (
            <PlayerStatusPill visible blurTarget={menuHost.blurTarget} blurActive>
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

            <View pointerEvents={secondaryChromeVisible ? 'box-none' : 'none'} style={[styles.utilityGroup, layout.stackTitleAndTools && styles.stackedUtilityGroup]}>
              <PlayerGlassGroup spacing={6} style={styles.utilityButtons}>
                {hasChapters && (
                  <PlayerChromeButton
                    accessibilityLabel="Chapters"
                    accessibilityState={{ expanded: openDrawer === 'chapters' }}
                    active={openDrawer === 'chapters'}
                    visible={secondaryChromeVisible}
                    blurTarget={menuHost.blurTarget}
                    blurActive={androidSecondaryBlurActive}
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
                    blurTarget={menuHost.blurTarget}
                    blurActive={androidSecondaryBlurActive}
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
                    blurTarget={menuHost.blurTarget}
                    blurActive={androidSecondaryBlurActive}
                    buttonSize={layout.chromeButtonSize}
                    iconSize={layout.chromeIconSize}
                    onSelectSpeed={rate => {
                      controller.setPlaybackRate?.(rate);
                      bumpAutoHide();
                    }}
                  />
                )}

                {hasTracks && (
                  <PlayerChromeButton
                    accessibilityLabel="Audio & subtitles"
                    accessibilityState={{ expanded: openDrawer === 'tracks' }}
                    active={openDrawer === 'tracks' || controller.activeSubtitleTrackId !== null}
                    visible={secondaryChromeVisible}
                    blurTarget={menuHost.blurTarget}
                    blurActive={androidSecondaryBlurActive}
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
                <Text
                  testID={progressed ? 'catalog-player-progress' : undefined}
                  style={[styles.timeText, { width: timeColumnWidth, textAlign: 'left' }]}
                >
                  {elapsedLabel}
                </Text>
                <View style={styles.timelineFlex}>
                  <PlayerTimeline
                    currentTime={controller.currentTime}
                    duration={controller.duration}
                    bufferedPosition={controller.bufferedPosition}
                    canSeek={controller.canSeek}
                    visible={controlsVisible}
                    chapters={controller.chapters}
                    extractThumbnail={controller.capabilities.thumbnails ? controller.extractThumbnail : undefined}
                    onSeek={time => {
                      controller.seek(time);
                      bumpAutoHide();
                    }}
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
                  onSeek={time => {
                    controller.seek(time);
                    bumpAutoHide();
                  }}
                  onScrubStateChange={handleScrubStateChange}
                />
                <View style={styles.underTimelineTimes}>
                  <Text
                    testID={progressed ? 'catalog-player-progress' : undefined}
                    style={styles.timeText}
                  >
                    {elapsedLabel}
                  </Text>
                  {trailingTimeControl}
                </View>
              </>
            )}
          </Animated.View>
        </View>
      )}

      {/* Right-side slide-in drawer for Audio & Subtitles and Chapters */}
      {openDrawer !== null && controller.firstFrame && !controller.failed && (
        <PlayerDrawer
          panel={openDrawer}
          width={layout.drawerWidth}
          topInset={layout.drawerTopInset}
          bottomInset={layout.drawerBottomInset}
          rightInset={layout.drawerRightInset}
          blurTarget={menuHost.blurTarget}
          audioTracks={controller.audioTracks}
          subtitleTracks={controller.subtitleTracks}
          activeAudioTrackId={controller.activeAudioTrackId}
          activeSubtitleTrackId={controller.activeSubtitleTrackId}
          chapters={controller.chapters}
          currentTime={controller.currentTime}
          onSelectAudio={id => {
            controller.selectAudio(id);
            bumpAutoHide();
          }}
          onSelectSubtitle={id => {
            controller.selectSubtitle(id);
            bumpAutoHide();
          }}
          onSelectChapter={time => {
            controller.seek(time);
            bumpAutoHide();
          }}
          onClose={() => {
            setOpenDrawer(null);
            bumpAutoHide();
          }}
        />
      )}

      <PortalHost name={menuHost.name} />
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: '#000000', position: 'relative' },
  firstFrameMarker: { position: 'absolute', top: 0, left: 0, width: 1, height: 1, opacity: 0.01 },
  scrimLayer: {
    ...StyleSheet.absoluteFill,
    zIndex: 10,
  },
  centerDimScrim: {
    ...StyleSheet.absoluteFill,
    backgroundColor: 'rgba(0, 0, 0, 0.22)',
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
    zIndex: 20,
  },
  loadingArtwork: { opacity: 0.72 },
  loadingWordmark: {
    ...StyleSheet.absoluteFill,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: 24,
  },
  loadingCopy: {
    position: 'absolute',
    gap: 4,
  },
  loadingStatusRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    marginTop: 6,
  },
  loadingStatusText: {
    color: 'rgba(255, 255, 255, 0.78)',
    fontSize: 14,
    lineHeight: 20,
    fontFamily: 'SunghyunSans-Medium',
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
