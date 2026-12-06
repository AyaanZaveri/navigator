import { triggerHaptic } from '@/lib/haptics';
import { formatPlaybackTime, seekTarget, type PlaybackChapter } from '@/lib/playback-fixtures';
import type { PlaybackPreview } from '@/lib/playback-preview';
import { createScrubPreview, type PreviewSourceUrl, type ScrubPreview } from '@/lib/scrub-preview';
import { PLAYER_SEEK_STEP_SECONDS, scrubPreviewSize, seekByDelta, timelineChapterMarks, timelineChapterSegment } from '@/lib/player-presentation';
import { Image } from 'expo-image';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { StyleSheet, View, useWindowDimensions, type LayoutChangeEvent } from 'react-native';
import { Gesture, GestureDetector } from 'react-native-gesture-handler';
import Animated, { Easing, ReduceMotion, useAnimatedStyle, useReducedMotion, useSharedValue, withTiming } from 'react-native-reanimated';
import { scheduleOnRN } from 'react-native-worklets';
import type { PlayerThumbnail } from './player-types';

const SCRUB_EASE = Easing.bezier(0.23, 1, 0.32, 1);
const HIT_AREA_HEIGHT = 44;
const REST_TRACK_HEIGHT = 7;
const ACTIVE_TRACK_HEIGHT = 11;
const PREVIEW_BOTTOM = 88;

type NonNullThumbnail = Exclude<PlayerThumbnail, null>;
type PreviewState = {
  preview: PlaybackPreview<NonNullThumbnail> | null;
  width: number;
  height: number;
};

const EMPTY_PREVIEW: PreviewState = { preview: null, width: 16, height: 9 };

function showPreview(state: PreviewState, preview: PlaybackPreview<NonNullThumbnail> | null): PreviewState {
  if (preview === state.preview) return state;
  if (!preview) return state.preview ? { ...state, preview: null } : state;
  return { preview, width: preview.frame.width, height: preview.frame.height };
}

export function PlayerTimeline({
  currentTime,
  duration,
  bufferedPosition,
  canSeek,
  visible,
  chapters,
  extractThumbnail,
  previewSource,
  stalled = false,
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
  previewSource?: PreviewSourceUrl | null;
  stalled?: boolean;
  onSeek: (time: number) => void;
  onScrubStateChange: (scrubbing: boolean, previewTime: number | null) => void;
}) {
  const { height: windowHeight } = useWindowDimensions();
  const reduceMotion = useReducedMotion();

  const [trackWidth, setTrackWidth] = useState(0);
  const [scrubbing, setScrubbing] = useState(false);
  const [previewState, setPreviewState] = useState(EMPTY_PREVIEW);
  const previewImage = previewState.preview?.frame ?? null;
  const [previewDisplayed, setPreviewDisplayed] = useState(false);
  const [thumbnailVerified, setThumbnailVerified] = useState(false);
  const [pendingTime, setPendingTime] = useState<number | null>(null);

  const trackWidthSV = useSharedValue(0);
  const isHoldingSV = useSharedValue(0);
  const scrubFractionSV = useSharedValue(0);
  const lastReportedSecondSV = useSharedValue(-1);
  const trackHeightSV = useSharedValue(REST_TRACK_HEIGHT);
  const tooltipWidthSV = useSharedValue(0);
  const chapterMarksSV = useSharedValue<number[]>([]);
  const chapterSegmentSV = useSharedValue(0);

  const pendingTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const previewsRef = useRef<ScrubPreview | null>(null);
  const onScrubStateChangeRef = useRef(onScrubStateChange);
  onScrubStateChangeRef.current = onScrubStateChange;
  const hapticFiredOnHold = useRef(false);

  const validDuration = Number.isFinite(duration) && duration > 0 ? duration : 0;
  const pipelineDuration = validDuration > 0 ? Math.max(1, Math.floor(validDuration)) : 0;
  const effectiveTime = pendingTime ?? currentTime;
  const playbackFraction = validDuration > 0 ? Math.max(0, Math.min(1, effectiveTime / validDuration)) : 0;
  const bufferedFraction = validDuration > 0 && Number.isFinite(bufferedPosition) && bufferedPosition > 0
    ? Math.max(0, Math.min(1, bufferedPosition / validDuration))
    : 0;

  const previewUri = previewSource?.uri;
  const previewHeaders = previewSource?.headers ? JSON.stringify(previewSource.headers) : '';
  const currentTimeRef = useRef(currentTime);
  currentTimeRef.current = currentTime;

  useEffect(() => {
    setPreviewState(EMPTY_PREVIEW);
    if (pipelineDuration <= 0) return;
    const owner = createScrubPreview<NonNullThumbnail>({
      duration: pipelineDuration,
      source: previewUri ? { uri: previewUri, headers: previewHeaders ? JSON.parse(previewHeaders) as Record<string, string> : undefined } : null,
      playhead: currentTimeRef.current,
      extract: extractThumbnail,
      onDisplay: preview => setPreviewState(state => showPreview(state, preview)),
      onTarget: time => onScrubStateChangeRef.current(true, time),
      onWarm: preview => setPreviewState(state => ({ ...state, width: preview.frame.width, height: preview.frame.height })),
    });
    previewsRef.current = owner;
    return () => {
      owner.dispose();
      if (previewsRef.current === owner) previewsRef.current = null;
    };
  }, [extractThumbnail, pipelineDuration, previewHeaders, previewUri]);

  // The background preview grid fetches only while playback has room.
  useEffect(() => {
    previewsRef.current?.playback(currentTime, bufferedPosition - currentTime, stalled);
  }, [bufferedPosition, currentTime, stalled]);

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
    };
  }, []);

  const previewSize = scrubPreviewSize(
    trackWidth,
    windowHeight,
    previewState.width,
    previewState.height,
  );

  useEffect(() => {
    tooltipWidthSV.set(previewSize.width);
  }, [previewSize.width, tooltipWidthSV]);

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

  const handleHoldBegin = useCallback((fraction: number) => {
    const target = seekTarget(validDuration, fraction) ?? 0;
    hapticFiredOnHold.current = true;
    // The same firmer press as holding the home carousel rail. Chapter
    // crossings use the rail's lighter dot ticks.
    triggerHaptic('rail-press');
    setScrubbing(true);
    onScrubStateChange(true, target);
    previewsRef.current?.move(target);
  }, [onScrubStateChange, validDuration]);

  const handleScrubSecondChange = useCallback((fraction: number) => {
    const target = seekTarget(validDuration, fraction) ?? 0;
    previewsRef.current?.move(target);
  }, [validDuration]);

  const handleHoldEnd = useCallback((fraction: number, commit: boolean) => {
    previewsRef.current?.release();
    const alreadyHapticked = hapticFiredOnHold.current;
    hapticFiredOnHold.current = false;
    setScrubbing(false);
    setPreviewState(state => state.preview ? { ...state, preview: null } : state);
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
      chapterSegmentSV.set(timelineChapterSegment(fraction, chapterMarksSV.get()));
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
      const segment = timelineChapterSegment(fraction, chapterMarksSV.get());
      if (segment !== chapterSegmentSV.get()) {
        chapterSegmentSV.set(segment);
        scheduleOnRN(triggerHaptic, 'rail-dot');
      }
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
    }), [chapterMarksSV, chapterSegmentSV, handleHoldBegin, handleHoldEnd, handleScrubSecondChange, interactive, isHoldingSV, lastReportedSecondSV, reduceMotion, scrubFractionSV, trackHeightSV, trackWidthSV, validDuration]);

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
    // The fixed-width fill slides inside the clipped track. No Yoga width
    // update or layout calculation for each touch sample.
    const width = trackWidthSV.get();
    const offset = (Math.max(0, Math.min(1, fraction)) - 1) * width;
    return { opacity: width > 0 ? 1 : 0, transform: [{ translateX: offset }] };
  });

  const tooltipPositionStyle = useAnimatedStyle(() => {
    const width = trackWidthSV.get();
    const fraction = scrubFractionSV.get();
    const half = tooltipWidthSV.get() / 2;
    const rawCenter = fraction * width;
    const clampedLeft = Math.max(half, Math.min(Math.max(half, width - half), rawCenter)) - half;
    return { transform: [{ translateX: clampedLeft }] };
  });

  const chapterNotches = useMemo(() => timelineChapterMarks(chapters, validDuration), [chapters, validDuration]);
  useEffect(() => {
    chapterMarksSV.set(chapterNotches);
  }, [chapterMarksSV, chapterNotches]);

  const onPreviewDisplayed = useCallback(() => {
    setPreviewDisplayed(true);
    setThumbnailVerified(true);
  }, []);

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
      {scrubbing && extractThumbnail && trackWidth > 0 && (
        <Animated.View
          testID="catalog-player-scrub-preview"
          pointerEvents="none"
          style={[
            styles.tooltipAnchor,
            previewSize,
            tooltipPositionStyle,
          ]}
        >
          {previewImage && (
            <Image
              testID={previewDisplayed ? 'catalog-player-scrub-thumbnail' : undefined}
              source={previewImage}
              style={styles.previewImage}
              contentFit="contain"
              transition={0}
              onDisplay={onPreviewDisplayed}
            />
          )}
          <View pointerEvents="none" style={styles.previewOutline} />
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
    right: 0,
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
    left: 0,
    bottom: PREVIEW_BOTTOM,
    zIndex: 30,
    borderRadius: 16,
    borderCurve: 'continuous',
    overflow: 'hidden',
    backgroundColor: 'rgba(180, 180, 180, 0.24)',
  },
  previewImage: {
    width: '100%',
    height: '100%',
  },
  previewOutline: {
    ...StyleSheet.absoluteFill,
    borderRadius: 16,
    borderCurve: 'continuous',
    borderWidth: StyleSheet.hairlineWidth,
    borderColor: 'rgba(255, 255, 255, 0.28)',
  },
});
