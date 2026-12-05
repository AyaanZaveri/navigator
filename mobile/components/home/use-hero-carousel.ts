import { advanceCarouselProgress, blendCopyOffsets, blendCopyWeights, blendWeights, carouselEaseOut, carouselFrameStep, carouselIndex, copyNeedsReentry, dominantSlide, dragProgress, HERO_SWIPE_SETTLE_MS, magneticProgress, magneticRailPosition, railCopyOffsets, railDetentIndex, railProgress, railWeights, readyDragProgress, restingWeights, snapDirection, swipeDetentIndex, swipeSettleProgress, updateRailPressMask, visualDragProgress } from '@/lib/hero-carousel';
import { triggerHaptic } from '@/lib/haptics';
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { I18nManager, Platform } from 'react-native';
import { Gesture, type GestureUpdateEvent, type PanGestureHandlerEventPayload } from 'react-native-gesture-handler';
import { cancelAnimation, Easing, ReduceMotion, useAnimatedReaction, useDerivedValue, useFrameCallback, useReducedMotion, useSharedValue, withDelay, withTiming, type FrameInfo, type SharedValue } from 'react-native-reanimated';
import { scheduleOnRN, scheduleOnUI } from 'react-native-worklets';

export const HERO_DOT_STEP = 24;
export const HERO_RAIL_PADDING = 6;

type Blend = { from: number[]; copyFrom?: number[]; offsets: number[]; anchor: number; backward: number; forward: number; settleSide: number };
type PendingSelection = { index: number; expiresAt: number; mode: 'tap' | 'swipe' | 'release'; side?: number; velocity?: number };
type Motion = { kind: 'drag'; target: number } | { kind: 'settle'; index: number; mode: 'tap' | 'swipe' | 'release'; elapsed: number; duration: number; velocity: number };

const ANDROID = Platform.OS === 'android';

function rest(index: number, count: number): Blend {
  'worklet';
  return { from: restingWeights(index, count), offsets: Array.from({ length: count }, () => 0), anchor: index, backward: index, forward: index, settleSide: 0 };
}

export function useHeroCarousel(count: number, width: number, focused: boolean, scrollY: SharedValue<number>) {
  const [selection, setSelection] = useState(0);
  const [warmRail, setWarmRail] = useState(false);
  const [previewMounted, setPreviewMounted] = useState(false);
  const [extraArtwork, setExtraArtwork] = useState<number[]>([]);
  const committed = useSharedValue(0);
  const blend = useSharedValue(rest(0, count));
  const progress = useSharedValue(0);
  const motion = useSharedValue<Motion | null>(null);
  const motionTimestamp = useSharedValue(-1);
  const swipeDetent = useSharedValue(-1);
  const readyArtwork = useSharedValue<number[]>([]);
  const readyPreview = useSharedValue<number[]>([]);
  const railPreviewOpacity = useSharedValue(0);
  const previewHandoff = useSharedValue(false);
  const swipePreviewActive = useSharedValue(false);
  const previewTarget = useSharedValue(-1);
  const railPosition = useSharedValue(-1);
  const railDetent = useSharedValue(-1);
  const railPressMask = useSharedValue(0);
  const railScale = useSharedValue(1);
  const reducedMotion = useReducedMotion();
  const pressedScale = reducedMotion ? 1 : 1.05;
  const pendingSelection = useSharedValue<PendingSelection | null>(null);
  const pendingTimeout = useRef<ReturnType<typeof setTimeout> | null>(null);
  const releaseTimeout = useRef<ReturnType<typeof setTimeout> | null>(null);
  const rtl = I18nManager.isRTL;
  const direction = rtl ? 1 : -1;
  const swipeDistance = width * (ANDROID ? 0.65 : 1);

  const stopMotion = useCallback(() => {
    'worklet';
    motion.set(null);
    previewHandoff.set(false);
    motionTimestamp.set(-1);
    if (ANDROID) cancelAnimation(progress);
  }, [motion, motionTimestamp, previewHandoff, progress]);

  const finishTransition = useCallback((index: number) => {
    'worklet';
    stopMotion();
    blend.set(rest(index, count));
    progress.set(0);
    if (index !== committed.get()) {
      committed.set(index);
      scheduleOnRN(setSelection, index);
    }
    if (ANDROID && swipePreviewActive.get()) {
      swipePreviewActive.set(false);
      previewTarget.set(index);
    }
  }, [blend, committed, count, progress, swipePreviewActive, previewTarget, stopMotion]);

  // The Android rail uses one sharp, cached image per title instead of
  // compositing the full masked backdrop at every detent. Commit the full
  // target only once it is ready, then dissolve the temporary preview.
  const fadePreview = useCallback((index: number) => {
    'worklet';
    if (reducedMotion || !readyPreview.get().includes(index)) railPreviewOpacity.set(0);
    else {
      // Make the committed full texture visible underneath a still-opaque
      // preview for two display intervals before changing preview alpha.
      // This avoids a frame with neither layer ready after a hidden texture
      // is restored by the Android compositor.
      previewHandoff.set(true);
      railPreviewOpacity.set(withDelay(34, withTiming(0, { duration: 120, reduceMotion: ReduceMotion.System })));
    }
  }, [railPreviewOpacity, readyPreview, reducedMotion, previewHandoff]);
  const finishRailPreview = useCallback((index: number) => {
    'worklet';
    // Keep the rail weights on the selected target until the full weights
    // are committed. Clearing first can expose the old, now-hidden slide.
    railPosition.set(index);
    finishTransition(index);
    railPosition.set(-1);
    fadePreview(index);
  }, [finishTransition, railPosition, fadePreview]);
  // A swipe can commit a cached preview immediately. The newly committed
  // title mounts its full artwork on RN; do not wait for that decode on UI.
  useAnimatedReaction(() => {
    const index = previewTarget.get();
    return ANDROID && index >= 0 && readyArtwork.get().includes(index) ? index : -1;
  }, index => {
    if (index < 0) return;
    previewTarget.set(-1);
    fadePreview(index);
  });

  // On iOS the UI renderer observes only presentation progress. Gesture events may
  // update the target many times before a native frame or with an older clock.
  // Neither case can skip the visible transition or complete a spring early.
  const frame = useCallback(({ timestamp }: FrameInfo) => {
    'worklet';
    const state = motion.get();
    if (!state) return;
    const previousTimestamp = motionTimestamp.get();
    const step = carouselFrameStep(previousTimestamp, timestamp);
    if (step.timestamp !== previousTimestamp) motionTimestamp.set(step.timestamp);
    if (step.delta === 0) return;
    const current = progress.get();
    if (state.kind === 'drag') {
      const presented = advanceCarouselProgress(current, state.target, step.delta);
      if (presented === current) return;
      progress.set(presented);
      const { anchor, backward, forward } = blend.get();
      const previous = swipeDetent.get();
      const detent = swipeDetentIndex(presented, anchor, backward, forward, previous);
      if (detent !== previous) {
        swipeDetent.set(detent);
        scheduleOnRN(triggerHaptic, 'carousel');
      }
      return;
    }
    const elapsed = Math.min(state.duration, state.elapsed + step.delta);
    const target = state.mode === 'swipe' ? swipeSettleProgress(elapsed, state.velocity) : carouselEaseOut(elapsed / state.duration);
    const presented = advanceCarouselProgress(current, target, step.delta);
    if (presented !== current) progress.set(presented);
    if (elapsed >= state.duration && presented >= 1) finishTransition(state.index);
    else motion.set({ ...state, elapsed });
  }, [blend, finishTransition, motion, motionTimestamp, progress, swipeDetent]);
  const frameCallback = useFrameCallback(frame, false);
  useEffect(() => {
    frameCallback.setActive(focused && !ANDROID);
    return () => frameCallback.setActive(false);
  }, [focused, frameCallback]);

  const readWeights = useCallback(() => {
    'worklet';
    const { from, backward, forward } = blend.get();
    const position = progress.get();
    return blendWeights(from, position < 0 ? backward : forward, position);
  }, [blend, progress]);
  const readCopyWeights = useCallback(() => {
    'worklet';
    const { from, copyFrom, offsets, backward, forward, settleSide } = blend.get();
    const position = progress.get();
    const side = settleSide || (position < 0 ? -1 : 1);
    return blendCopyWeights(copyFrom ?? from, offsets, position < 0 ? backward : forward, position, side);
  }, [blend, progress]);
  const readCopyOffsets = useCallback(() => {
    'worklet';
    const { from, copyFrom, offsets, backward, forward, settleSide } = blend.get();
    const position = progress.get();
    const side = settleSide || (position < 0 ? -1 : 1);
    return blendCopyOffsets(copyFrom ?? from, offsets, position < 0 ? backward : forward, position, side);
  }, [blend, progress]);
  const weights = useDerivedValue(readWeights);
  const artworkWeights = useDerivedValue(() => {
    const position = magneticRailPosition(railPosition.get());
    return position < 0 ? weights.get() : railWeights(position, count, (ANDROID ? readyPreview : readyArtwork).get(), committed.get());
  });
  const copyWeights = useDerivedValue(() => {
    if (railPosition.get() >= 0) return artworkWeights.get();
    const { from, copyFrom, offsets, backward, forward, settleSide } = blend.get();
    const position = progress.get();
    const side = settleSide || (position < 0 ? -1 : 1);
    const target = position < 0 ? backward : forward;
    // Ordinary swipes reuse the already-computed artwork weights. Only a
    // copy that is being reused while still exiting needs its own fade.
    return copyFrom || copyNeedsReentry(from, offsets, target, side) ? readCopyWeights() : weights.get();
  });
  const previewVisibility = useDerivedValue(() => ANDROID && readyPreview.get().length ? railPreviewOpacity.get() : 0);
  const dotWeights = useDerivedValue(() => {
    const position = magneticRailPosition(railPosition.get());
    return position < 0 ? weights.get() : railWeights(position, count);
  });
  const copyOffsets = useDerivedValue(() => {
    if (reducedMotion) return Array.from({ length: count }, () => 0);
    const position = magneticRailPosition(railPosition.get());
    const offsets = position < 0 ? readCopyOffsets() : railCopyOffsets(position, artworkWeights.get());
    const distance = Math.min(160, width * 0.32) * (rtl ? -1 : 1);
    return offsets.map(offset => offset * distance);
  });

  useAnimatedReaction(() => railPressMask.get() !== 0, (pressed, previous) => {
    if (pressed === previous) return;
    railScale.set(withTiming(pressed ? pressedScale : 1, {
      duration: pressed ? 110 : 150,
      easing: Easing.bezier(0.23, 1, 0.32, 1),
      reduceMotion: ReduceMotion.System,
    }));
  });

  // A rail recognizer can be disabled or replaced while a finger is down,
  // and then never finalizes. Never leave the rail enlarged off screen.
  useEffect(() => { if (!focused) railPressMask.set(0); }, [focused, railPressMask]);

  const warmRemainingArtwork = useCallback(() => setWarmRail(true), []);
  const warmPreviewArtwork = useCallback(() => setPreviewMounted(true), []);
  useEffect(() => { if (!focused) setPreviewMounted(false); }, [focused]);
  useAnimatedReaction(() => ANDROID && focused && readyArtwork.get().includes(committed.get()), (ready, previous) => {
    if (ready && previous !== true) scheduleOnRN(warmPreviewArtwork);
  });
  const onRailPreviewReady = useCallback((index: number, ready: boolean) => {
    scheduleOnUI(() => {
      'worklet';
      const previous = readyPreview.get();
      if (previous.includes(index) !== ready) readyPreview.set(ready ? [...previous, index] : previous.filter(value => value !== index));
    });
  }, [readyPreview]);
  // A cold flick or dot tap only needs its requested destination. Mounting the
  // entire gallery here competes with the active animation for decode/upload.
  const warmRequestedArtwork = useCallback((index: number) => {
    setExtraArtwork(previous => previous.includes(index) ? previous : [...previous, index]);
    if (pendingTimeout.current) clearTimeout(pendingTimeout.current);
    pendingTimeout.current = setTimeout(() => {
      scheduleOnUI(() => {
        'worklet';
        const pending = pendingSelection.get();
        if (pending && Date.now() >= pending.expiresAt) {
          pendingSelection.set(null);
          if (ANDROID && pending.mode === 'release' && railPosition.get() >= 0) finishRailPreview(committed.get());
        }
      });
    }, 8100);
  }, [pendingSelection, railPosition, finishRailPreview, committed]);
  const cancelArtworkRelease = useCallback(() => {
    if (releaseTimeout.current) clearTimeout(releaseTimeout.current);
    releaseTimeout.current = null;
  }, []);
  useEffect(() => () => {
    if (pendingTimeout.current) clearTimeout(pendingTimeout.current);
    cancelArtworkRelease();
  }, [cancelArtworkRelease]);
  const releaseRemainingArtwork = useCallback(() => { cancelArtworkRelease(); setWarmRail(false); setExtraArtwork(previous => previous.length ? [] : previous); }, [cancelArtworkRelease]);
  const scheduleArtworkRelease = useCallback(() => {
    cancelArtworkRelease();
    // Keep previously requested slides through a short burst of repeated
    // scrubs rather than remounting their masks on every release.
    releaseTimeout.current = setTimeout(releaseRemainingArtwork, 10000);
  }, [cancelArtworkRelease, releaseRemainingArtwork]);
  useEffect(() => {
    if (ANDROID && !focused) releaseRemainingArtwork();
  }, [focused, releaseRemainingArtwork]);
  useAnimatedReaction(
    () => ANDROID && focused && (motion.get() !== null || railPosition.get() >= 0 || pendingSelection.get() !== null),
    (busy, previous) => {
      if (!ANDROID) return;
      if (busy && previous !== true) scheduleOnRN(cancelArtworkRelease);
      else if (!busy && previous === true) scheduleOnRN(scheduleArtworkRelease);
    },
  );
  useAnimatedReaction(
    () => ANDROID && scrollY.get() > 24 && motion.get() === null && railPosition.get() < 0 && pendingSelection.get() === null,
    (away, previous) => {
      if (away && previous !== true) scheduleOnRN(releaseRemainingArtwork);
    },
  );
  const onArtworkReady = useCallback((index: number, ready: boolean) => {
    scheduleOnUI(() => {
      'worklet';
      const previous = readyArtwork.get();
      if (previous.includes(index) !== ready) {
        readyArtwork.set(ready ? [...previous, index] : previous.filter(value => value !== index));
      }
      // On Android, retain only the current slide and its neighbors at rest.
      // Direct navigation and rail scrubbing can temporarily warm the rest.
      if (!ANDROID && ready && index === committed.get()) scheduleOnRN(warmRemainingArtwork);
    });
  }, [committed, readyArtwork, warmRemainingArtwork]);

  useLayoutEffect(() => {
    scheduleOnUI(() => {
      'worklet';
      if (focused && blend.get().from.length === count) return;
      const next = carouselIndex(committed.get(), count);
      stopMotion();
      pendingSelection.set(null);
      railPosition.set(-1);
      railPreviewOpacity.set(0);
      swipePreviewActive.set(false);
      previewTarget.set(-1);
      railPressMask.set(0);
      swipeDetent.set(-1);
      blend.set(rest(next, count));
      progress.set(0);
      committed.set(next);
      scheduleOnRN(setSelection, next);
    });
  }, [blend, committed, count, focused, progress, railPosition, railPreviewOpacity, swipePreviewActive, previewTarget, railPressMask, pendingSelection, swipeDetent, stopMotion]);

  const transitionTo = useCallback((index: number, mode: 'tap' | 'swipe' | 'release', velocity = 0, sourceWeights?: number[], sourceOffsets?: number[], sideHint?: number) => {
    'worklet';
    if (index < 0 || index >= count) return;
    // Worklet closures are restored inside the body, after default parameters run.
    const from = sourceWeights ?? readWeights();
    const visibleCopy = sourceWeights ?? readCopyWeights();
    const copyFrom = visibleCopy.some((weight, index) => weight !== from[index]) ? visibleCopy : undefined;
    const offsets = sourceOffsets ?? readCopyOffsets();
    const settleSide = sideHint || (from[index] > 0 ? Math.sign(offsets[index]) : 0) || (index < dominantSlide(from) ? -1 : 1);
    stopMotion();
    if (reducedMotion || (from[index] === 1 && offsets[index] === 0)) {
      finishTransition(index);
      return;
    }
    blend.set({ from, copyFrom, offsets, anchor: index, backward: index, forward: index, settleSide });
    progress.set(0);
    const duration = mode === 'swipe' ? HERO_SWIPE_SETTLE_MS : mode === 'release' ? 150 : 220;
    const normalizedVelocity = Math.min(2.5, Math.max(0, velocity / Math.max(0.25, 1 - from[index])));
    motion.set({ kind: 'settle', index, mode, elapsed: 0, duration, velocity: normalizedVelocity });
    if (ANDROID) {
      // Native timing follows elapsed time, not the number of presented frames.
      // A dropped frame must not slow the rest of the gesture or its release.
      progress.set(withTiming(1, { duration, reduceMotion: ReduceMotion.System, easing: fraction => {
        'worklet';
        return mode === 'swipe' ? swipeSettleProgress(fraction * duration, normalizedVelocity) : carouselEaseOut(fraction);
      } }, finished => {
        'worklet';
        if (finished) finishTransition(index);
      }));
    }
  }, [blend, count, finishTransition, motion, progress, readWeights, readCopyWeights, readCopyOffsets, reducedMotion, stopMotion]);

  useAnimatedReaction(
    () => {
      const index = pendingSelection.get()?.index ?? -1;
      return index >= 0 && readyArtwork.get().includes(index) ? index : -1;
    },
    index => {
      if (index < 0) return;
      const request = pendingSelection.get();
      if (!request) return;
      pendingSelection.set(null);
      if (Date.now() > request.expiresAt) {
        if (ANDROID && request.mode === 'release' && railPosition.get() >= 0) finishRailPreview(committed.get());
        return;
      }
      if (index !== committed.get()) scheduleOnRN(triggerHaptic, 'carousel');
      if (ANDROID && request.mode === 'release' && railPosition.get() >= 0) { finishRailPreview(index); return; }
      transitionTo(index, request.mode, request.velocity ?? 0, undefined, undefined, request.side);
    },
  );

  const railPan = useMemo(() => {
    const move = (event: GestureUpdateEvent<PanGestureHandlerEventPayload>) => {
      'worklet';
      const position = railProgress(event.x, HERO_RAIL_PADDING, HERO_DOT_STEP, count, rtl);
      railPosition.set(position);
      const previous = railDetent.get();
      const index = railDetentIndex(position, previous);
      if (index !== previous) {
        railDetent.set(index);
        scheduleOnRN(triggerHaptic, 'rail-dot');
      }
    };
    const scrub = (recognizer: 1 | 2) => Gesture.Pan()
      .enabled(focused && count > 1)
      .failOffsetY([-8, 8])
      .maxPointers(1)
      .shouldCancelWhenOutside(false)
      .onBegin(() => {
        const previous = railPressMask.get();
        railPressMask.set(updateRailPressMask(previous, recognizer, true));
        if (previous === 0) scheduleOnRN(triggerHaptic, 'rail-press');
      })
      .onStart(event => {
        pendingSelection.set(null);
        stopMotion();
        // Android preloads cheap previews independently of the full masks.
        // Do not mount six expensive artwork compositions on touch-down.
        if (ANDROID) {
          swipePreviewActive.set(false);
          previewTarget.set(-1);
          scheduleOnRN(warmPreviewArtwork);
          // Keep the previous full texture beneath the preview during the
          // first presentation frames, especially on a rapid reversal.
          railPreviewOpacity.set(withTiming(1, { duration: 50, reduceMotion: ReduceMotion.System }));
        } else scheduleOnRN(warmRemainingArtwork);
        railDetent.set(committed.get());
        move(event);
      })
      .onUpdate(move)
      .onEnd((event, success) => {
        const position = magneticRailPosition(railPosition.get());
        if (position < 0) return;
        const ready = readyArtwork.get();
        // The last onUpdate can be skipped when the renderer is busy. Keep
        // the displayed mix as the animation source, but choose the actual
        // destination from the final touch coordinates, not stale progress.
        const releasePosition = magneticRailPosition(railProgress(event.x, HERO_RAIL_PADDING, HERO_DOT_STEP, count, rtl));
        const from = railWeights(position, count, ready, committed.get());
        const index = Math.round(releasePosition);
        if (success && railDetentIndex(releasePosition, railDetent.get()) !== railDetent.get()) scheduleOnRN(triggerHaptic, 'rail-dot');
        if (ANDROID) {
          const target = success ? index : committed.get();
          if (ready.includes(target)) finishRailPreview(target);
          else {
            // Leave the preview at the final detent while only that full
            // composition loads. No snap back to the previous title.
            railPosition.set(target);
            pendingSelection.set({ index: target, mode: 'release', expiresAt: Date.now() + 8000 });
            scheduleOnRN(warmRequestedArtwork, target);
          }
          return;
        }
        const preview = ready.includes(index) ? index : dominantSlide(from);
        railPosition.set(-1);
        transitionTo(success ? preview : committed.get(), 'release', 0, from, railCopyOffsets(position, from));
      })
      .onFinalize(() => {
        railPressMask.set(updateRailPressMask(railPressMask.get(), recognizer, false));
      });
    return Gesture.Race(scrub(1).activeOffsetX([-5, 5]), scrub(2).activateAfterLongPress(180));
  }, [committed, count, focused, railPosition, railDetent, railPressMask, readyArtwork, rtl, pendingSelection, transitionTo, warmRemainingArtwork, warmRequestedArtwork, warmPreviewArtwork, railPreviewOpacity, swipePreviewActive, previewTarget, finishRailPreview, stopMotion]);

  const pan = useMemo(() => Gesture.Pan()
    .enabled(focused && count > 1)
    .activeOffsetX(ANDROID ? [-6, 6] : [-10, 10])
    .failOffsetY([-12, 12])
    .maxPointers(1)
    .onStart(() => {
      pendingSelection.set(null);
      const rail = ANDROID ? magneticRailPosition(railPosition.get()) : -1;
      const from = rail >= 0 ? railWeights(rail, count, readyPreview.get(), committed.get()) : readWeights();
      const visibleCopy = rail >= 0 ? from : readCopyWeights();
      const copyFrom = visibleCopy.some((weight, index) => weight !== from[index]) ? visibleCopy : undefined;
      const offsets = rail >= 0 ? railCopyOffsets(rail, from) : readCopyOffsets();
      const previous = blend.get();
      if (ANDROID) {
        const continuePreview = railPreviewOpacity.get() > 0 || motion.get()?.kind === 'settle';
        railPosition.set(-1);
        previewTarget.set(-1);
        const ready = readyPreview.get();
        const available = continuePreview && from.every((weight, index) => !weight || ready.includes(index));
        swipePreviewActive.set(available);
        railPreviewOpacity.set(available ? 1 : 0);
      }
      stopMotion();
      // A second flick advances from the previous committed destination even
      // when its spring has not finished. Preserve the current visual mix.
      const anchor = rail >= 0 ? dominantSlide(from) : previous.settleSide ? previous.anchor : dominantSlide(from);
      const backward = carouselIndex(anchor - 1, count);
      const forward = carouselIndex(anchor + 1, count);
      blend.set({ from, copyFrom, offsets, anchor, backward, forward, settleSide: 0 });
      swipeDetent.set(anchor);
      // Keep the presentation unchanged until a real update arrives. A flick
      // that activates and releases between frames then animates from here.
      progress.set(0);
      motion.set({ kind: 'drag', target: 0 });
    })
    .onUpdate(event => {
      const next = visualDragProgress(event.translationX * direction, swipeDistance);
      const { backward, forward, from } = blend.get();
      if (motion.get()?.kind !== 'drag') return;
      const destination = next < 0 ? backward : forward;
      if (ANDROID && !swipePreviewActive.get() && !readyArtwork.get().includes(destination)) {
        const ready = readyPreview.get();
        if (ready.includes(destination) && from.every((weight, index) => !weight || ready.includes(index))) {
          swipePreviewActive.set(true);
          railPreviewOpacity.set(1);
        }
      }
      const direct = readyDragProgress(next, backward, forward, ANDROID && swipePreviewActive.get() ? readyPreview.get() : readyArtwork.get());
      const target = magneticProgress(direct);
      if (ANDROID) {
        // Apply the latest touch sample directly on the UI runtime. Do not
        // queue a second, rate-limited presentation animation behind the drag.
        progress.set(target);
        const previous = swipeDetent.get();
        const detent = swipeDetentIndex(target, blend.get().anchor, backward, forward, previous);
        if (detent !== previous) {
          swipeDetent.set(detent);
          scheduleOnRN(triggerHaptic, 'carousel');
        }
      } else motion.set({ kind: 'drag', target });
    })
    .onEnd((event, success) => {
      const velocity = event.velocityX * direction;
      // Very short flicks may have no final onUpdate before onEnd. Project
      // from the actual gesture, not the last displayed animation progress.
      const snap = success ? snapDirection(dragProgress(event.translationX * direction, swipeDistance), velocity, swipeDistance) : 0;
      const { anchor, backward, forward, from } = blend.get();
      const next = snap < 0 ? backward : forward;
      // The finger can release before the first update arrives. Make the
      // same preview decision here so a cold full composite never delays a
      // valid flick whose cached preview is already available.
      if (ANDROID && snap && !swipePreviewActive.get() && !readyArtwork.get().includes(next)) {
        const ready = readyPreview.get();
        if (ready.includes(next) && from.every((weight, index) => !weight || ready.includes(index))) {
          swipePreviewActive.set(true);
          railPreviewOpacity.set(1);
        }
      }
      const advances = !!snap && (ANDROID && swipePreviewActive.get() ? readyPreview.get() : readyArtwork.get()).includes(next);
      if (advances && next !== swipeDetent.get()) scheduleOnRN(triggerHaptic, 'carousel');
      if (snap && !advances) {
        // Keep the decoded artwork on screen. Complete the flick as soon as
        // its destination is ready rather than silently discarding the input.
        pendingSelection.set({ index: next, mode: 'swipe', side: snap, velocity: velocity * snap / Math.max(1, swipeDistance), expiresAt: Date.now() + 8000 });
        if (ANDROID) scheduleOnRN(warmRequestedArtwork, next);
        else scheduleOnRN(warmRemainingArtwork);
      }
      // A short pull interrupting a settle must not move the previous incoming
      // title away from center. Use its actual current side for the return.
      const side = advances ? snap : Math.sign(readCopyOffsets()[anchor] ?? 0) || -Math.sign(progress.get());
      transitionTo(advances ? next : anchor, 'swipe', velocity * side / Math.max(1, swipeDistance), undefined, undefined, side);
  }), [blend, count, direction, focused, motion, progress, readWeights, readCopyWeights, readCopyOffsets, readyArtwork, swipeDistance, swipeDetent, pendingSelection, transitionTo, warmRemainingArtwork, warmRequestedArtwork, railPosition, railPreviewOpacity, swipePreviewActive, previewTarget, readyPreview, committed, stopMotion]);

  const choose = useCallback((index: number) => {
    if (!ANDROID) warmRemainingArtwork();
    scheduleOnUI(() => {
      'worklet';
      if (railPosition.get() >= 0) {
        if (!ANDROID || !pendingSelection.get()) return;
        // A tap while a cold rail selection is waiting retargets that
        // existing preview. Do not clear it and expose stale full weights.
        railPosition.set(index);
        if (readyArtwork.get().includes(index)) {
          pendingSelection.set(null);
          finishRailPreview(index);
        } else {
          pendingSelection.set({ index, mode: 'release', expiresAt: Date.now() + 8000 });
          scheduleOnRN(warmRequestedArtwork, index);
        }
        return;
      }
      if (ANDROID && index !== committed.get()) {
        previewTarget.set(-1);
        if (railPreviewOpacity.get() > 0) swipePreviewActive.set(true);
      }
      if (ANDROID && index === committed.get() && motion.get() === null) {
        pendingSelection.set(null);
        return;
      }
      pendingSelection.set({ index, mode: 'tap', expiresAt: Date.now() + 8000 });
      if (ANDROID && !readyArtwork.get().includes(index)) scheduleOnRN(warmRequestedArtwork, index);
    });
  }, [railPosition, railPreviewOpacity, swipePreviewActive, previewTarget, pendingSelection, committed, motion, readyArtwork, warmRemainingArtwork, warmRequestedArtwork, finishRailPreview]);

  const nearby = [selection, carouselIndex(selection - 1, count), carouselIndex(selection + 1, count)];
  return { selection, artworkWeights, fullArtworkWeights: ANDROID ? weights : artworkWeights, copyWeights, previewVisibility, previewHandoff, previewMounted, onRailPreviewReady, dotWeights, copyOffsets, nearby, warmRail, extraArtwork, choose, pan, railPan, railScale, onArtworkReady, readyArtwork };
}
