import { TitleWordmark } from '@/components/media/title-wordmark';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { artworkCandidates } from '@/lib/artwork-quality';
import { triggerHaptic } from '@/lib/haptics';
import { formatPlaybackTime } from '@/lib/playback-fixtures';
import {
  doubleTapSeekZone,
  formatEndTime,
  formatPlayerMetadataLine,
  formatRemainingTime,
  nextVideoFitMode,
  PLAYER_AUTO_HIDE_MS,
  PLAYER_SEEK_STEP_SECONDS,
  playerLayoutMetrics,
  seekByDelta,
  shouldAutoHideControls,
  VIDEO_FIT_LABELS,
  type PlayerMetadata,
  type PlayerVideoFit,
} from '@/lib/player-presentation';
import { useTitleLogo } from '@/lib/title-cache';
import { Image } from 'expo-image';
import { LinearGradient } from 'expo-linear-gradient';
import { StatusBar } from 'expo-status-bar';
import {
  Captions,
  ChevronLeft,
  Crop,
  FastForward,
  Gauge,
  ListVideo,
  Pause,
  Play,
  RectangleHorizontal,
  RotateCcw,
  RotateCw,
  Scan,
} from 'lucide-react-native';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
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
import { PlayerPopover } from './player-popover';
import { PlayerTimeline } from './player-timeline';
import type { PlayerController, PlayerPanel } from './player-types';

const OVERLAY_EASE = Easing.bezier(0.23, 1, 0.32, 1);

const FIT_ICONS: Record<PlayerVideoFit, typeof Scan> = {
  contain: Scan,
  cover: Crop,
  fill: RectangleHorizontal,
};

export function PlayerOverlay({
  controller,
  metadata,
  onClose,
  onRetry,
}: {
  controller: PlayerController;
  metadata: PlayerMetadata;
  onClose: () => void;
  onRetry: () => void;
}) {
  const { width, height, fontScale } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const reduceMotion = useReducedMotion();
  const layout = useMemo(
    () => playerLayoutMetrics(width, height, insets, fontScale),
    [fontScale, height, insets, width],
  );

  const [chromeVisible, setChromeVisible] = useState(true);
  const [openPanel, setOpenPanel] = useState<PlayerPanel | null>(null);
  const [showRemaining, setShowRemaining] = useState(false);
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

  const canAutoHide = shouldAutoHideControls({
    firstFrame: controller.firstFrame,
    isPlaying: controller.isPlaying,
    ended: controller.ended,
    failed: controller.failed,
    isBuffering: controller.isBuffering,
    isScrubbing: scrubState.active,
    hasOpenPanel: openPanel !== null,
    isSpeedBoost: speedBoost,
  });

  const controlsVisible = !controller.firstFrame || controller.failed || controller.ended || openPanel !== null || scrubState.active || chromeVisible;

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

  useEffect(() => {
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      if (openPanel !== null) {
        setOpenPanel(null);
        bumpAutoHide();
        return true;
      }
      onClose();
      return true;
    });
    return () => subscription.remove();
  }, [bumpAutoHide, onClose, openPanel]);

  const chromeOpacity = useSharedValue(controlsVisible ? 1 : 0);
  const subtitleLift = useSharedValue(0);

  useEffect(() => {
    const duration = reduceMotion ? 0 : controlsVisible ? 200 : 160;
    chromeOpacity.set(withTiming(controlsVisible ? 1 : 0, {
      duration,
      easing: OVERLAY_EASE,
      reduceMotion: ReduceMotion.System,
    }));
  }, [chromeOpacity, controlsVisible, reduceMotion]);

  const liftDistance = Math.max(0, layout.subtitleRaisedBottom - layout.subtitleBaseBottom);
  useEffect(() => {
    const target = controlsVisible && controller.firstFrame && !controller.failed ? -liftDistance : 0;
    subtitleLift.set(reduceMotion ? target : withTiming(target, {
      duration: 200,
      easing: OVERLAY_EASE,
      reduceMotion: ReduceMotion.System,
    }));
  }, [controller.failed, controller.firstFrame, controlsVisible, liftDistance, reduceMotion, subtitleLift]);

  const scrimFadeStyle = useAnimatedStyle(() => ({ opacity: chromeOpacity.get() }));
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
    if (openPanel !== null) {
      setOpenPanel(null);
      bumpAutoHide();
      return;
    }
    if (!controller.firstFrame || controller.failed) return;
    setChromeVisible(visible => {
      const next = !visible;
      if (next) bumpAutoHide();
      return next;
    });
  }, [bumpAutoHide, controller.failed, controller.firstFrame, openPanel]);

  const handleSurfaceDoubleTap = useCallback((tapX: number) => {
    if (!controller.firstFrame || controller.failed) return;
    if (openPanel !== null) {
      setOpenPanel(null);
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
  }, [bumpAutoHide, controller, openPanel, performSeekBy, width]);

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
      .enabled(controller.capabilities.playbackRate && controller.firstFrame && !controller.failed && !controller.ended && openPanel === null)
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
    openPanel,
    startSpeedBoost,
    stopSpeedBoost,
  ]);

  const togglePanel = useCallback((panel: PlayerPanel) => {
    setChromeVisible(true);
    setOpenPanel(current => (current === panel ? null : panel));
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
  const durationLabel = controller.duration > 0 ? formatPlaybackTime(controller.duration) : '--:--';
  const timeLabel = showRemaining && controller.duration > 0
    ? `${formatRemainingTime(displayedTime, controller.duration)} / ${durationLabel}`
    : `${formatPlaybackTime(displayedTime)} / ${durationLabel}`;

  const endTimeLabel = layout.showEndTime
    ? formatEndTime(displayedTime, controller.duration, Date.now(), controller.playbackRate)
    : null;

  const metadataLine = formatPlayerMetadataLine(metadata);
  const loadingArtwork = artworkCandidates([metadata.artwork, metadata.fallbackArtwork], 'full')
    .find(uri => !failedArtwork.includes(uri));
  const loadingLogo = useTitleLogo(!controller.firstFrame ? metadata.logo : undefined);

  const hasTracks = controller.audioTracks.length > 0 || controller.subtitleTracks.length > 0;
  const hasChapters = controller.chapters.length > 0;
  const FitIcon = FIT_ICONS[controller.videoFit];
  const nextFit = nextVideoFitMode(controller.videoFit);

  const timeDisplay = (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={showRemaining ? `Time remaining ${timeLabel}` : `Playback time ${timeLabel}`}
      accessibilityHint="Double tap to switch between elapsed and remaining time"
      hitSlop={8}
      onPress={() => {
        if (!controlsVisible) return;
        triggerHaptic('selection');
        setShowRemaining(value => !value);
        bumpAutoHide();
      }}
      style={styles.timeButton}
    >
      <Text
        testID={progressed ? 'catalog-player-progress' : undefined}
        style={styles.timeText}
      >
        {timeLabel}
      </Text>
    </Pressable>
  );

  return (
    <View testID="catalog-player" style={styles.root}>
      <StatusBar
        style="light"
        hidden={controller.firstFrame && !controller.failed && !controlsVisible}
        animated
      />

      {/* Video layer */}
      <View
        testID={controller.engine === 'aether' ? 'catalog-player-engine-aether' : undefined}
        style={StyleSheet.absoluteFill}
      >
        {controller.video}
      </View>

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
          <View style={styles.subtitleBackdrop}>
            <Text
              testID="playback-subtitle-visible"
              style={[
                styles.subtitleText,
                { fontSize: layout.subtitleFontSize, lineHeight: Math.round(layout.subtitleFontSize * 1.38) },
              ]}
            >
              {controller.subtitleText}
            </Text>
          </View>
        </Animated.View>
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
            <Icon as={seekFeedback.direction === 'backward' ? RotateCcw : RotateCw} size={16} color="#ffffff" />
            <Text style={styles.statusPillText}>
              {seekFeedback.direction === 'backward' ? `-${seekFeedback.amount}s` : `+${seekFeedback.amount}s`}
            </Text>
          </PlayerStatusPill>
        </View>
      )}

      {/* Loading overlay (web-aligned full-bleed backdrop, wordmark, and bottom-left status) */}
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
                bottom: layout.bottomPadding + 8,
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
            outlined
            visible
            onPress={onRetry}
          >
            <Icon as={RotateCcw} size={17} color="#ffffff" />
            <Text style={styles.retryText}>Retry</Text>
          </PlayerChromeButton>
        </View>
      )}

      {/* Top chrome: Back button on leading edge, status pills centered */}
      <View
        pointerEvents="box-none"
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
          outlined
          visible={controlsVisible}
          onPress={onClose}
        >
          <Icon as={ChevronLeft} size={22} color="#ffffff" />
        </PlayerChromeButton>

        <View pointerEvents="none" style={styles.topCenter}>
          {speedBoost && (
            <PlayerStatusPill visible>
              <Icon as={FastForward} size={15} color="#ffffff" />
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

      {/* Bottom legibility scrim (sibling behind glass controls, never an ancestor of GlassView) */}
      {controller.firstFrame && !controller.failed && (
        <Animated.View pointerEvents="none" style={[styles.bottomScrim, scrimFadeStyle]}>
          <LinearGradient
            colors={['transparent', 'rgba(0, 0, 0, 0.44)', 'rgba(0, 0, 0, 0.86)']}
            locations={[0, 0.42, 1]}
            style={StyleSheet.absoluteFill}
          />
        </Animated.View>
      )}

      {/* Bottom controls overlay (matching Navigator web PlayerControlBar layout) */}
      {controller.firstFrame && !controller.failed && (
        <View
          pointerEvents={controlsVisible ? 'box-none' : 'none'}
          style={[
            styles.bottomContainer,
            {
              paddingLeft: layout.leftInset,
              paddingRight: layout.rightInset,
              paddingBottom: layout.bottomPadding,
            },
          ]}
        >
          {/* Floating popover anchored directly above the bottom controls */}
          {openPanel !== null && (
            <View style={styles.popoverAnchor}>
              <PlayerPopover
                panel={openPanel}
                width={layout.popoverWidth}
                maxHeight={layout.popoverMaxHeight}
                audioTracks={controller.audioTracks}
                subtitleTracks={controller.subtitleTracks}
                activeAudioTrackId={controller.activeAudioTrackId}
                activeSubtitleTrackId={controller.activeSubtitleTrackId}
                chapters={controller.chapters}
                currentTime={controller.currentTime}
                playbackRate={controller.playbackRate}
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
                onSelectSpeed={rate => {
                  controller.setPlaybackRate?.(rate);
                  bumpAutoHide();
                }}
                onClose={() => {
                  setOpenPanel(null);
                  bumpAutoHide();
                }}
              />
            </View>
          )}

          {/* Identity block: metadata line + title + trailing Ends at clock */}
          <Animated.View
            pointerEvents={controlsVisible ? 'auto' : 'none'}
            accessibilityElementsHidden={!controlsVisible}
            importantForAccessibility={controlsVisible ? 'auto' : 'no-hide-descendants'}
            style={[styles.identityBlock, scrimFadeStyle]}
          >
            {!!metadataLine && (
              <Text numberOfLines={1} style={styles.metadataText}>{metadataLine}</Text>
            )}
            <View style={styles.headingRow}>
              <Text
                accessibilityRole="header"
                numberOfLines={layout.titleMaxLines}
                style={[
                  styles.titleText,
                  styles.headingTitle,
                  { fontSize: layout.titleFontSize, lineHeight: layout.titleLineHeight },
                ]}
              >
                {metadata.title}
              </Text>
              {!!endTimeLabel && (
                <Text style={styles.endTimeText}>{endTimeLabel}</Text>
              )}
            </View>
          </Animated.View>

          {/* Full-width interactive timeline */}
          <Animated.View
            pointerEvents={controlsVisible ? 'auto' : 'none'}
            style={[styles.timelineRow, scrimFadeStyle]}
          >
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
          </Animated.View>

          {/* Compact portrait time readout above toolbar so buttons never crowd */}
          {layout.compactToolbar && (
            <Animated.View
              pointerEvents={controlsVisible ? 'auto' : 'none'}
              style={[styles.compactTimeRow, scrimFadeStyle]}
            >
              {timeDisplay}
            </Animated.View>
          )}

          {/* Bottom toolbar row: Leading transport + time, Trailing utilities */}
          <View pointerEvents={controlsVisible ? 'box-none' : 'none'} style={styles.toolbarRow}>
            <View pointerEvents={controlsVisible ? 'box-none' : 'none'} style={styles.toolbarLeading}>
              <PlayerGlassGroup spacing={6}>
                <PlayerChromeButton
                  testID="catalog-player-toggle"
                  accessibilityLabel={controller.isPlaying ? 'Pause' : controller.ended ? 'Replay' : 'Play'}
                  prominent
                  visible={controlsVisible}
                  onPress={handleTogglePlay}
                >
                  {controller.isPlaying ? (
                    <Icon as={Pause} size={20} color="#ffffff" fill="#ffffff" />
                  ) : controller.ended ? (
                    <Icon as={RotateCcw} size={20} color="#ffffff" />
                  ) : (
                    <Icon as={Play} size={20} color="#ffffff" fill="#ffffff" />
                  )}
                </PlayerChromeButton>

                <PlayerChromeButton
                  accessibilityLabel={`Back ${PLAYER_SEEK_STEP_SECONDS} seconds`}
                  disabled={!controller.canSeek}
                  visible={controlsVisible}
                  onPress={() => performSeekBy(-PLAYER_SEEK_STEP_SECONDS)}
                >
                  <Icon as={RotateCcw} size={19} color="#ffffff" />
                </PlayerChromeButton>

                <PlayerChromeButton
                  accessibilityLabel={`Forward ${PLAYER_SEEK_STEP_SECONDS} seconds`}
                  disabled={!controller.canSeek}
                  visible={controlsVisible}
                  onPress={() => performSeekBy(PLAYER_SEEK_STEP_SECONDS)}
                >
                  <Icon as={RotateCw} size={19} color="#ffffff" />
                </PlayerChromeButton>
              </PlayerGlassGroup>

              {!layout.compactToolbar && (
                <Animated.View style={[styles.inlineTimeWrap, scrimFadeStyle]}>
                  {timeDisplay}
                </Animated.View>
              )}
            </View>

            <View pointerEvents={controlsVisible ? 'box-none' : 'none'} style={styles.toolbarTrailing}>
              <PlayerGlassGroup spacing={6}>
                {hasChapters && (
                  <PlayerChromeButton
                    accessibilityLabel="Chapters"
                    accessibilityState={{ expanded: openPanel === 'chapters' }}
                    active={openPanel === 'chapters'}
                    visible={controlsVisible}
                    onPress={() => togglePanel('chapters')}
                  >
                    <Icon as={ListVideo} size={19} color="#ffffff" />
                  </PlayerChromeButton>
                )}

                {hasTracks && (
                  <PlayerChromeButton
                    accessibilityLabel="Audio & subtitles"
                    accessibilityState={{ expanded: openPanel === 'tracks' }}
                    active={openPanel === 'tracks' || controller.activeSubtitleTrackId !== null}
                    visible={controlsVisible}
                    onPress={() => togglePanel('tracks')}
                  >
                    <Icon as={Captions} size={20} color="#ffffff" />
                  </PlayerChromeButton>
                )}

                {controller.capabilities.videoFit && (
                  <PlayerChromeButton
                    accessibilityLabel={`Video framing: ${VIDEO_FIT_LABELS[controller.videoFit]}. Switch to ${VIDEO_FIT_LABELS[nextFit]}`}
                    active={controller.videoFit !== 'contain'}
                    visible={controlsVisible}
                    onPress={handleCycleVideoFit}
                  >
                    <Icon as={FitIcon} size={19} color="#ffffff" />
                  </PlayerChromeButton>
                )}

                {controller.capabilities.playbackRate && (
                  <PlayerChromeButton
                    accessibilityLabel={`Playback speed: ${controller.playbackRate}x`}
                    accessibilityState={{ expanded: openPanel === 'speed' }}
                    active={openPanel === 'speed' || Math.abs(controller.playbackRate - 1) > 0.01}
                    visible={controlsVisible}
                    onPress={() => togglePanel('speed')}
                  >
                    {Math.abs(controller.playbackRate - 1) > 0.01 ? (
                      <Text style={styles.speedBadgeText}>{controller.playbackRate}×</Text>
                    ) : (
                      <Icon as={Gauge} size={19} color="#ffffff" />
                    )}
                  </PlayerChromeButton>
                )}
              </PlayerGlassGroup>
            </View>
          </View>
        </View>
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: '#000000', position: 'relative' },
  firstFrameMarker: { position: 'absolute', top: 0, left: 0, width: 1, height: 1, opacity: 0.01 },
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
  subtitleBackdrop: {
    backgroundColor: 'rgba(0, 0, 0, 0.58)',
    borderRadius: 8,
    paddingHorizontal: 10,
    paddingVertical: 4,
    maxWidth: '92%',
  },
  subtitleText: {
    color: '#ffffff',
    fontFamily: 'SunghyunSans-Medium',
    textAlign: 'center',
    textShadowColor: 'rgba(0, 0, 0, 0.85)',
    textShadowOffset: { width: 0, height: 1 },
    textShadowRadius: 3,
  },
  seekFeedbackWrap: {
    position: 'absolute',
    top: '44%',
    zIndex: 18,
  },
  seekFeedbackLeft: { left: '14%' },
  seekFeedbackRight: { right: '14%' },
  bottomScrim: {
    position: 'absolute',
    left: 0,
    right: 0,
    bottom: 0,
    height: 260,
    zIndex: 14,
  },
  bottomContainer: {
    position: 'absolute',
    left: 0,
    right: 0,
    bottom: 0,
    zIndex: 20,
  },
  popoverAnchor: {
    alignSelf: 'flex-end',
    marginBottom: 12,
    zIndex: 35,
  },
  identityBlock: {
    gap: 2,
    marginBottom: 4,
  },
  metadataText: {
    color: 'rgba(255, 255, 255, 0.66)',
    fontSize: 13,
    lineHeight: 18,
    fontFamily: 'SunghyunSans-Medium',
  },
  headingRow: {
    flexDirection: 'row',
    alignItems: 'baseline',
    justifyContent: 'space-between',
    gap: 12,
  },
  headingTitle: { flex: 1, minWidth: 0 },
  titleText: {
    color: '#ffffff',
    fontFamily: 'SunghyunSans-SemiBold',
    letterSpacing: -0.3,
  },
  endTimeText: {
    color: 'rgba(255, 255, 255, 0.72)',
    fontSize: 13,
    lineHeight: 18,
    fontFamily: 'SunghyunSans-Medium',
    fontVariant: ['tabular-nums'],
    flexShrink: 0,
  },
  timelineRow: { width: '100%' },
  compactTimeRow: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    marginTop: -6,
    marginBottom: 2,
  },
  toolbarRow: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 8,
    marginTop: 2,
    overflow: 'visible',
  },
  toolbarLeading: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    flexShrink: 1,
    minWidth: 0,
    overflow: 'visible',
  },
  toolbarTrailing: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'flex-end',
    flexShrink: 0,
    overflow: 'visible',
  },
  inlineTimeWrap: { marginLeft: 4 },
  timeButton: {
    minHeight: 36,
    justifyContent: 'center',
    paddingHorizontal: 4,
  },
  timeText: {
    color: 'rgba(255, 255, 255, 0.86)',
    fontSize: 13,
    lineHeight: 18,
    fontFamily: 'SunghyunSans-Medium',
    fontVariant: ['tabular-nums'],
  },
  speedBadgeText: {
    color: '#ffffff',
    fontSize: 12,
    lineHeight: 16,
    fontFamily: 'SunghyunSans-SemiBold',
    fontVariant: ['tabular-nums'],
  },
});
