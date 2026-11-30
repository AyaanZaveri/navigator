import { useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { Text } from '@/components/ui/text';
import { triggerHaptic } from '@/lib/haptics';
import { formatPlaybackTime, seekTarget, type PlaybackChapter } from '@/lib/playback-fixtures';
import { createPlaybackPreviewPipeline, previewScrubStep } from '@/lib/playback-preview';
import { activeChapterIndex, PLAYER_SEEK_STEP_SECONDS, scrubTooltipOffset, seekByDelta } from '@/lib/player-presentation';
import { GlassView } from 'expo-glass-effect';
import { Image } from 'expo-image';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { StyleSheet, View, type LayoutChangeEvent } from 'react-native';
import { Gesture, GestureDetector } from 'react-native-gesture-handler';
import Animated, { Easing, ReduceMotion, useAnimatedStyle, useReducedMotion, useSharedValue, withTiming } from 'react-native-reanimated';
import { scheduleOnRN } from 'react-native-worklets';
import type { PlayerThumbnail } from './player-types';

const SCRUB_EASE = Easing.bezier(0.23, 1, 0.32, 1);
const HIT_AREA_HEIGHT = 44;
const REST_TRACK_HEIGHT = 7;
const ACTIVE_TRACK_HEIGHT = 11;
const THUMB_WIDTH_WITH_IMAGE = 172;
const THUMB_WIDTH_TEXT_ONLY = 112;
const SCRUB_COALESCE_MS = 60;
const WARM_DELAY_MS = 800;

type NonNullThumbnail = Exclude<PlayerThumbnail, null>;

function thumbnailBytes(frame: NonNullThumbnail): number {
  if ('width' in frame && 'height' in frame && frame.width > 0 && frame.height > 0) {
    return frame.width * frame.height * 4;
  }
  return 320 * 180 * 4;
}

export function PlayerTimeline({
  currentTime,
  duration,
  bufferedPosition,
  canSeek,
  visible,
  chapters,
  extractThumbnail,
  onSeek,
  onScrubStateChange,
}: {
  currentTime: number;
  duration: number;
  bufferedPosition: number;
  canSeek: boolean;
  visible: boolean;
  chapters: readonly PlaybackChapter[];
  extractThumbnail?: (time: number) => Promise<PlayerThumbnail>;
  onSeek: (time: number) => void;
  onScrubStateChange: (scrubbing: boolean, previewTime: number | null) => void;
}) {
  const nativeGlass = useLiquidGlassSurfaceAvailable();
  const reduceMotion = useReducedMotion();

  const [trackWidth, setTrackWidth] = useState(0);
  const [scrubbing, setScrubbing] = useState(false);
  const [previewTime, setPreviewTime] = useState<number | null>(null);
  const [previewImage, setPreviewImage] = useState<PlayerThumbnail>(null);
  const [previewPending, setPreviewPending] = useState(false);
  const [previewUnavailable, setPreviewUnavailable] = useState(false);
  const [previewDisplayed, setPreviewDisplayed] = useState(false);
  const [thumbnailVerified, setThumbnailVerified] = useState(false);
  const [pendingTime, setPendingTime] = useState<number | null>(null);

  const trackWidthSV = useSharedValue(0);
  const isHoldingSV = useSharedValue(0);
  const scrubFractionSV = useSharedValue(0);
  const lastReportedSecondSV = useSharedValue(-1);
  const trackHeightSV = useSharedValue(REST_TRACK_HEIGHT);
  const tooltipWidthSV = useSharedValue(THUMB_WIDTH_TEXT_ONLY);

  const pendingTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const scrubCoalesceTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const lastDispatchAtRef = useRef(0);
  const queuedScrubTimeRef = useRef<number | null>(null);
  const scrubRequestIdRef = useRef(0);
  const pipelineRef = useRef<ReturnType<typeof createPlaybackPreviewPipeline<NonNullThumbnail>> | null>(null);
  const scrubbingRef = useRef(false);
  const hapticFiredOnHold = useRef(false);

  const validDuration = Number.isFinite(duration) && duration > 0 ? duration : 0;
  const pipelineDuration = validDuration > 0 ? Math.max(1, Math.floor(validDuration)) : 0;
  const scrubStep = previewScrubStep(pipelineDuration);
  const effectiveTime = pendingTime ?? currentTime;
  const playbackFraction = validDuration > 0 ? Math.max(0, Math.min(1, effectiveTime / validDuration)) : 0;
  const bufferedFraction = validDuration > 0 && Number.isFinite(bufferedPosition) && bufferedPosition > 0
    ? Math.max(0, Math.min(1, bufferedPosition / validDuration))
    : 0;

  useEffect(() => {
    setPreviewUnavailable(false);
    if (!extractThumbnail || pipelineDuration <= 0) {
      pipelineRef.current?.dispose();
      pipelineRef.current = null;
      return;
    }
    const owner = createPlaybackPreviewPipeline<NonNullThumbnail>({
      duration: pipelineDuration,
      scrubStep,
      maxEntries: 64,
      maxBytes: 16 * 1024 * 1024,
      bytes: thumbnailBytes,
      extract: extractThumbnail,
      onScrubFrame: preview => {
        if (!scrubbingRef.current) return;
        setPreviewImage(preview.frame);
        setPreviewPending(false);
        setPreviewUnavailable(false);
      },
    });
    pipelineRef.current = owner;
    // Playback-first index warm-up: after playback settles, warm one keyframe
    // so the native retriever opens its container index before the first scrub.
    const warmTimer = setTimeout(() => {
      if (pipelineRef.current === owner && !scrubbingRef.current) {
        void owner.warm(0);
      }
    }, WARM_DELAY_MS);
    return () => {
      clearTimeout(warmTimer);
      owner.dispose();
      if (pipelineRef.current === owner) pipelineRef.current = null;
    };
  }, [extractThumbnail, pipelineDuration, scrubStep]);

  useEffect(() => {
    if (pendingTime === null) return;
    if (Math.abs(currentTime - pendingTime) < 0.8) {
      setPendingTime(null);
      if (pendingTimer.current) {
        clearTimeout(pendingTimer.current);
        pendingTimer.current = null;
      }
    }
  }, [currentTime, pendingTime]);

  useEffect(() => {
    return () => {
      if (pendingTimer.current) clearTimeout(pendingTimer.current);
      if (scrubCoalesceTimer.current) clearTimeout(scrubCoalesceTimer.current);
    };
  }, []);

  const showPreviewSlot = !!previewImage || (!!extractThumbnail && !previewUnavailable);

  useEffect(() => {
    tooltipWidthSV.set(showPreviewSlot ? THUMB_WIDTH_WITH_IMAGE : THUMB_WIDTH_TEXT_ONLY);
  }, [showPreviewSlot, tooltipWidthSV]);

  const commitSeek = useCallback((fraction: number, withHaptic: boolean) => {
    const target = seekTarget(validDuration, fraction);
    if (target === null) return;
    if (withHaptic) triggerHaptic('selection');
    setPendingTime(target);
    if (pendingTimer.current) clearTimeout(pendingTimer.current);
    pendingTimer.current = setTimeout(() => {
      setPendingTime(null);
      pendingTimer.current = null;
    }, 1400);
    onSeek(target);
  }, [onSeek, validDuration]);

  const dispatchScrubTarget = useCallback((time: number) => {
    const owner = pipelineRef.current;
    if (!owner || !scrubbingRef.current) return;
    const requestId = ++scrubRequestIdRef.current;
    lastDispatchAtRef.current = Date.now();
    const exact = owner.getCached(time);
    if (exact) {
      setPreviewImage(exact.frame);
      setPreviewPending(false);
      setPreviewUnavailable(false);
      return;
    }
    const nearby = owner.getNearestCached(time, Math.max(10, scrubStep * 3));
    if (nearby) {
      setPreviewImage(nearby.frame);
      setPreviewUnavailable(false);
    }
    setPreviewPending(true);
    void owner.requestScrub(time).then(result => {
      if (!scrubbingRef.current || pipelineRef.current !== owner || scrubRequestIdRef.current !== requestId) return;
      if (result) {
        setPreviewImage(result.frame);
        setPreviewPending(false);
        setPreviewUnavailable(false);
      } else if (queuedScrubTimeRef.current === null && owner.getNearestCached(time, validDuration) === null) {
        setPreviewPending(false);
        setPreviewUnavailable(true);
      }
    });
  }, [scrubStep, validDuration]);

  const requestThumbnail = useCallback((time: number) => {
    const owner = pipelineRef.current;
    if (!owner) return;
    // Exact cache hits publish with zero throttling.
    const exact = owner.getCached(time);
    if (exact) {
      if (scrubCoalesceTimer.current) {
        clearTimeout(scrubCoalesceTimer.current);
        scrubCoalesceTimer.current = null;
      }
      queuedScrubTimeRef.current = null;
      setPreviewImage(exact.frame);
      setPreviewPending(false);
      setPreviewUnavailable(false);
      return;
    }
    queuedScrubTimeRef.current = time;
    const delay = Math.max(0, SCRUB_COALESCE_MS - (Date.now() - lastDispatchAtRef.current));
    if (delay === 0) {
      if (scrubCoalesceTimer.current) {
        clearTimeout(scrubCoalesceTimer.current);
        scrubCoalesceTimer.current = null;
      }
      const next = queuedScrubTimeRef.current;
      queuedScrubTimeRef.current = null;
      if (next !== null) dispatchScrubTarget(next);
    } else if (!scrubCoalesceTimer.current) {
      scrubCoalesceTimer.current = setTimeout(() => {
        scrubCoalesceTimer.current = null;
        const next = queuedScrubTimeRef.current;
        queuedScrubTimeRef.current = null;
        if (next !== null) dispatchScrubTarget(next);
      }, delay);
    }
  }, [dispatchScrubTarget]);

  const handleHoldBegin = useCallback((fraction: number) => {
    const target = seekTarget(validDuration, fraction) ?? 0;
    scrubbingRef.current = true;
    hapticFiredOnHold.current = true;
    lastDispatchAtRef.current = 0;
    triggerHaptic('selection');
    setScrubbing(true);
    setPreviewTime(target);
    setPreviewUnavailable(false);
    onScrubStateChange(true, target);
    requestThumbnail(target);
  }, [onScrubStateChange, requestThumbnail, validDuration]);

  const handleScrubSecondChange = useCallback((fraction: number) => {
    const target = seekTarget(validDuration, fraction) ?? 0;
    setPreviewTime(target);
    onScrubStateChange(true, target);
    requestThumbnail(target);
  }, [onScrubStateChange, requestThumbnail, validDuration]);

  const handleHoldEnd = useCallback((fraction: number, commit: boolean) => {
    scrubbingRef.current = false;
    scrubRequestIdRef.current += 1;
    queuedScrubTimeRef.current = null;
    if (scrubCoalesceTimer.current) {
      clearTimeout(scrubCoalesceTimer.current);
      scrubCoalesceTimer.current = null;
    }
    pipelineRef.current?.cancelScrub();
    const alreadyHapticked = hapticFiredOnHold.current;
    hapticFiredOnHold.current = false;
    setScrubbing(false);
    setPreviewTime(null);
    setPreviewImage(null);
    setPreviewPending(false);
    setPreviewDisplayed(false);
    onScrubStateChange(false, null);
    if (commit) commitSeek(fraction, !alreadyHapticked);
  }, [commitSeek, onScrubStateChange]);

  const onLayout = useCallback((event: LayoutChangeEvent) => {
    const measured = event.nativeEvent.layout.width;
    setTrackWidth(measured);
    trackWidthSV.set(measured);
  }, [trackWidthSV]);

  const interactive = canSeek && validDuration > 0 && visible;

  const panGesture = useMemo(() => Gesture.Pan()
    .enabled(interactive)
    .minDistance(2)
    .onBegin(event => {
      const width = trackWidthSV.get();
      if (width <= 0) return;
      const fraction = Math.max(0, Math.min(1, event.x / width));
      isHoldingSV.set(1);
      scrubFractionSV.set(fraction);
      lastReportedSecondSV.set(Math.floor(fraction * validDuration));
      trackHeightSV.set(
        reduceMotion
          ? ACTIVE_TRACK_HEIGHT
          : withTiming(ACTIVE_TRACK_HEIGHT, { duration: 110, easing: SCRUB_EASE, reduceMotion: ReduceMotion.System }),
      );
      scheduleOnRN(handleHoldBegin, fraction);
    })
    .onUpdate(event => {
      const width = trackWidthSV.get();
      if (width <= 0) return;
      const fraction = Math.max(0, Math.min(1, event.x / width));
      scrubFractionSV.set(fraction);
      const second = Math.floor(fraction * validDuration);
      if (second !== lastReportedSecondSV.get()) {
        lastReportedSecondSV.set(second);
        scheduleOnRN(handleScrubSecondChange, fraction);
      }
    })
    .onEnd(event => {
      const width = trackWidthSV.get();
      const fraction = width > 0 ? Math.max(0, Math.min(1, event.x / width)) : scrubFractionSV.get();
      isHoldingSV.set(0);
      lastReportedSecondSV.set(-1);
      trackHeightSV.set(
        reduceMotion
          ? REST_TRACK_HEIGHT
          : withTiming(REST_TRACK_HEIGHT, { duration: 150, easing: SCRUB_EASE, reduceMotion: ReduceMotion.System }),
      );
      scheduleOnRN(handleHoldEnd, fraction, true);
    })
    .onFinalize((_event, success) => {
      if (isHoldingSV.get() === 0) return;
      isHoldingSV.set(0);
      lastReportedSecondSV.set(-1);
      trackHeightSV.set(
        reduceMotion
          ? REST_TRACK_HEIGHT
          : withTiming(REST_TRACK_HEIGHT, { duration: 150, easing: SCRUB_EASE, reduceMotion: ReduceMotion.System }),
      );
      scheduleOnRN(handleHoldEnd, scrubFractionSV.get(), success);
    }), [handleHoldBegin, handleHoldEnd, handleScrubSecondChange, interactive, isHoldingSV, lastReportedSecondSV, reduceMotion, scrubFractionSV, trackHeightSV, trackWidthSV, validDuration]);

  const tapGesture = useMemo(() => Gesture.Tap()
    .enabled(interactive)
    .maxDuration(10000)
    .maxDistance(12)
    .onEnd((event, success) => {
      if (!success) return;
      const width = trackWidthSV.get();
      if (width <= 0) return;
      const fraction = Math.max(0, Math.min(1, event.x / width));
      isHoldingSV.set(0);
      lastReportedSecondSV.set(-1);
      trackHeightSV.set(
        reduceMotion
          ? REST_TRACK_HEIGHT
          : withTiming(REST_TRACK_HEIGHT, { duration: 150, easing: SCRUB_EASE, reduceMotion: ReduceMotion.System }),
      );
      scheduleOnRN(handleHoldEnd, fraction, true);
    }), [handleHoldEnd, interactive, isHoldingSV, lastReportedSecondSV, reduceMotion, trackHeightSV, trackWidthSV]);

  const gesture = useMemo(() => Gesture.Race(panGesture, tapGesture), [panGesture, tapGesture]);

  const playbackFractionSV = useSharedValue(playbackFraction);
  useEffect(() => {
    playbackFractionSV.set(playbackFraction);
  }, [playbackFraction, playbackFractionSV]);

  const tooltipWidth = showPreviewSlot ? THUMB_WIDTH_WITH_IMAGE : THUMB_WIDTH_TEXT_ONLY;

  // Out-of-flow absolute pill keeps perfectly round end caps as height grows from 7 to 11.
  const trackStyle = useAnimatedStyle(() => {
    const height = trackHeightSV.get();
    return {
      height,
      top: (HIT_AREA_HEIGHT - height) / 2,
    };
  });

  const fillStyle = useAnimatedStyle(() => {
    const fraction = isHoldingSV.get() ? scrubFractionSV.get() : playbackFractionSV.get();
    return { width: `${Math.max(0, Math.min(100, fraction * 100))}%` };
  });

  const tooltipPositionStyle = useAnimatedStyle(() => {
    const width = trackWidthSV.get();
    const fraction = scrubFractionSV.get();
    const half = tooltipWidthSV.get() / 2;
    const rawCenter = fraction * width;
    const clampedLeft = Math.max(half, Math.min(Math.max(half, width - half), rawCenter)) - half;
    return { transform: [{ translateX: clampedLeft }] };
  });

  const chapterNotches = useMemo(() => {
    if (!validDuration || chapters.length <= 1) return [];
    return chapters
      .map(chapter => chapter.time / validDuration)
      .filter(ratio => ratio > 0.015 && ratio < 0.985);
  }, [chapters, validDuration]);

  const previewChapter = useMemo(() => {
    if (previewTime === null || !chapters.length) return undefined;
    const index = activeChapterIndex(chapters, previewTime);
    return index >= 0 ? chapters[index].title : undefined;
  }, [chapters, previewTime]);

  const fallbackTooltipLeft = scrubTooltipOffset(
    previewTime !== null && validDuration > 0 ? previewTime / validDuration : playbackFraction,
    trackWidth,
    tooltipWidth,
  );

  const previewCardContent = (
    <View style={styles.tooltipInner}>
      {showPreviewSlot && (
        <View
          testID={previewDisplayed && previewImage ? 'catalog-player-scrub-thumbnail' : undefined}
          style={styles.tooltipImageFrame}
        >
          {previewImage && (
            <Image
              source={previewImage}
              style={styles.tooltipImage}
              contentFit="cover"
              transition={0}
              onDisplay={() => {
                setPreviewDisplayed(true);
                setThumbnailVerified(true);
              }}
            />
          )}
          {previewPending && (
            <View pointerEvents="none" style={styles.tooltipPendingTint} />
          )}
        </View>
      )}
      <Text style={styles.tooltipTime}>{formatPlaybackTime(previewTime ?? effectiveTime)}</Text>
      {!!previewChapter && (
        <Text numberOfLines={1} style={styles.tooltipChapter}>{previewChapter}</Text>
      )}
    </View>
  );

  const maxAccessibility = Math.max(1, Math.round(validDuration));
  const nowAccessibility = Math.max(0, Math.min(maxAccessibility, Math.round(effectiveTime)));

  return (
    <View style={styles.container}>
      {thumbnailVerified && (
        <View
          testID="catalog-player-scrub-thumbnail-verified"
          collapsable={false}
          pointerEvents="none"
          accessible={false}
          style={styles.verifiedMarker}
        />
      )}
      {scrubbing && previewTime !== null && trackWidth > 0 && (
        <Animated.View
          testID="catalog-player-scrub-preview"
          pointerEvents="none"
          style={[
            styles.tooltipAnchor,
            { width: tooltipWidth, left: 0 },
            trackWidth > 0 ? tooltipPositionStyle : { transform: [{ translateX: fallbackTooltipLeft }] },
          ]}
        >
          {nativeGlass ? (
            <GlassView colorScheme="dark" glassEffectStyle="clear" style={styles.tooltipGlass}>
              {previewCardContent}
            </GlassView>
          ) : (
            <View style={styles.tooltipFallback}>{previewCardContent}</View>
          )}
        </Animated.View>
      )}

      <GestureDetector gesture={gesture}>
        <View
          testID="catalog-player-timeline"
          accessible={visible}
          accessibilityRole="adjustable"
          accessibilityLabel="Playback timeline"
          accessibilityValue={{
            min: 0,
            max: maxAccessibility,
            now: nowAccessibility,
            text: `${formatPlaybackTime(effectiveTime)} of ${formatPlaybackTime(validDuration)}`,
          }}
          accessibilityActions={[{ name: 'increment' }, { name: 'decrement' }]}
          accessibilityElementsHidden={!visible}
          importantForAccessibility={visible ? 'auto' : 'no-hide-descendants'}
          onAccessibilityAction={({ nativeEvent }) => {
            if (!canSeek || validDuration <= 0) return;
            const delta = nativeEvent.actionName === 'increment' ? PLAYER_SEEK_STEP_SECONDS : -PLAYER_SEEK_STEP_SECONDS;
            const target = seekByDelta(effectiveTime, delta, validDuration);
            if (target !== null) onSeek(target);
          }}
          onLayout={onLayout}
          style={styles.hitArea}
        >
          <Animated.View pointerEvents="none" style={[styles.track, trackStyle]}>
            {bufferedFraction > 0 && (
              <View style={[styles.buffered, { width: `${Math.min(100, bufferedFraction * 100)}%` }]} />
            )}
            <Animated.View style={[styles.progress, fillStyle]} />
            {chapterNotches.map((ratio, index) => (
              <View key={index} style={[styles.chapterNotch, { left: `${ratio * 100}%` }]} />
            ))}
          </Animated.View>
        </View>
      </GestureDetector>
    </View>
  );
}

const styles = StyleSheet.create({
  container: { width: '100%', justifyContent: 'center', position: 'relative', overflow: 'visible' },
  verifiedMarker: {
    position: 'absolute',
    bottom: 2,
    left: 2,
    width: 4,
    height: 4,
    backgroundColor: 'rgba(0, 0, 0, 0.02)',
    zIndex: 50,
    elevation: 20,
  },
  hitArea: { height: HIT_AREA_HEIGHT, width: '100%', position: 'relative' },
  track: {
    position: 'absolute',
    left: 0,
    right: 0,
    borderRadius: 999,
    backgroundColor: 'rgba(255, 255, 255, 0.26)',
    overflow: 'hidden',
  },
  // Fills are clipped by the rounded track and end square, as in Apple TV.
  // A rounded fill reads as a detached thumb near the start of playback.
  buffered: {
    position: 'absolute',
    top: 0,
    bottom: 0,
    left: 0,
    backgroundColor: 'rgba(255, 255, 255, 0.22)',
  },
  progress: {
    position: 'absolute',
    top: 0,
    bottom: 0,
    left: 0,
    backgroundColor: '#ffffff',
  },
  chapterNotch: {
    position: 'absolute',
    top: 0,
    bottom: 0,
    width: 2,
    marginLeft: -1,
    backgroundColor: 'rgba(0, 0, 0, 0.55)',
  },
  tooltipAnchor: {
    position: 'absolute',
    bottom: 52,
    zIndex: 30,
    elevation: 8,
  },
  tooltipGlass: {
    borderRadius: 14,
    borderCurve: 'continuous',
    padding: 6,
  },
  tooltipFallback: {
    borderRadius: 14,
    borderCurve: 'continuous',
    padding: 6,
    backgroundColor: 'rgba(18, 18, 22, 0.92)',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.14)',
    boxShadow: '0 8px 24px rgba(0, 0, 0, 0.4)',
  },
  tooltipInner: {
    alignItems: 'center',
    gap: 4,
  },
  tooltipImageFrame: {
    width: 160,
    height: 90,
    borderRadius: 9,
    overflow: 'hidden',
    backgroundColor: 'rgba(255, 255, 255, 0.10)',
  },
  tooltipImage: {
    width: '100%',
    height: '100%',
  },
  tooltipPendingTint: {
    ...StyleSheet.absoluteFill,
    backgroundColor: 'rgba(0, 0, 0, 0.14)',
  },
  tooltipTime: {
    color: '#ffffff',
    fontSize: 13,
    lineHeight: 17,
    fontFamily: 'SunghyunSans-SemiBold',
    fontVariant: ['tabular-nums'],
  },
  tooltipChapter: {
    color: 'rgba(255, 255, 255, 0.72)',
    fontSize: 11,
    lineHeight: 14,
    maxWidth: 136,
  },
});
