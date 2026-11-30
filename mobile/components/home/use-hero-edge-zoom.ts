import { HERO_EDGE_MOMENTUM_STIFFNESS, HERO_EDGE_RELEASE_STIFFNESS, heroEdgeReleaseVelocity, homeEdgeDragStretch, homeEdgeMomentumStretch, homeEdgePanShouldYield } from '@/lib/hero-presentation';
import { useCallback, useEffect, useMemo, useRef } from 'react';
import { Platform, type LayoutChangeEvent } from 'react-native';
import { Gesture } from 'react-native-gesture-handler';
import { cancelAnimation, Easing, ReduceMotion, useAnimatedScrollHandler, useReducedMotion, useSharedValue, withSequence, withSpring, withTiming, type SharedValue } from 'react-native-reanimated';

const ANDROID = Platform.OS === 'android';

/** iOS already supplies native overscroll. Android clamps both edges, so
 * observe the native scroll and apply signed elastic movement at either end. */
export function useHeroEdgeZoom(scrollY: SharedValue<number>, focused: boolean, artworkHeight: number) {
  const stretch = useSharedValue(0);
  const startScroll = useSharedValue(0);
  const startTouchY = useSharedValue(0);
  const initialStretch = useSharedValue(0);
  const dragging = useSharedValue(false);
  const previousY = useSharedValue(0);
  const previousVelocity = useSharedValue(0);
  const maxScroll = useSharedValue(0);
  const impulseEdge = useSharedValue(0);
  const measurements = useRef({ content: 0, viewport: 0 });
  const reducedMotion = useReducedMotion();
  const enabled = ANDROID && focused && !reducedMotion;

  const onScrollLayout = useCallback((event: LayoutChangeEvent) => {
    measurements.current.viewport = event.nativeEvent.layout.height;
    if (measurements.current.content > 0) maxScroll.set(Math.max(0, measurements.current.content - measurements.current.viewport));
  }, [maxScroll]);
  const onContentSizeChange = useCallback((_width: number, height: number) => {
    measurements.current.content = height;
    if (measurements.current.viewport > 0) maxScroll.set(Math.max(0, height - measurements.current.viewport));
  }, [maxScroll]);

  const returnToRest = useCallback((velocity: number) => {
    'worklet';
    const distance = stretch.get();
    if (distance === 0) return;
    stretch.set(withSpring(0, {
      mass: 1, stiffness: HERO_EDGE_RELEASE_STIFFNESS, damping: 2 * Math.sqrt(HERO_EDGE_RELEASE_STIFFNESS),
      velocity: heroEdgeReleaseVelocity(velocity, distance), energyThreshold: 1e-5, reduceMotion: ReduceMotion.System,
    }));
  }, [stretch]);

  const animateMomentum = useCallback((peak: number) => {
    'worklet';
    if (peak <= 0 || impulseEdge.get() === 1) return;
    impulseEdge.set(1);
    cancelAnimation(stretch);
    stretch.set(withSequence(
      withTiming(peak, { duration: 105, easing: Easing.bezier(0.23, 1, 0.32, 1), reduceMotion: ReduceMotion.System }),
      withSpring(0, { mass: 1, stiffness: HERO_EDGE_MOMENTUM_STIFFNESS, damping: 2 * Math.sqrt(HERO_EDGE_MOMENTUM_STIFFNESS), energyThreshold: 1e-5, reduceMotion: ReduceMotion.System }),
    ));
  }, [impulseEdge, stretch]);

  useEffect(() => {
    if (!enabled) {
      cancelAnimation(stretch);
      stretch.set(0);
      dragging.set(false);
      previousVelocity.set(0);
      impulseEdge.set(0);
    }
  }, [enabled, stretch, dragging, previousVelocity, impulseEdge]);

  const edgeGesture = useMemo(() => Gesture.Pan()
    .enabled(enabled)
    .maxPointers(1)
    .activeOffsetY([-8, 8])
    .failOffsetX([-12, 12])
    .onTouchesDown((event, manager) => {
      const start = Math.max(0, scrollY.get());
      startScroll.set(start);
      startTouchY.set(event.allTouches[0]?.absoluteY ?? 0);
      impulseEdge.set(0);
      if (homeEdgePanShouldYield(start, maxScroll.get(), 0, stretch.get())) manager.fail();
    })
    .onTouchesMove((event, manager) => {
      if (dragging.get() || event.allTouches.length !== 1) return;
      const dy = event.allTouches[0].absoluteY - startTouchY.get();
      if (homeEdgePanShouldYield(startScroll.get(), maxScroll.get(), dy, stretch.get())) manager.fail();
    })
    .onStart(() => {
      cancelAnimation(stretch);
      const current = stretch.get();
      const atSameEdge = current > 0 ? startScroll.get() <= 1 : maxScroll.get() - startScroll.get() <= 1;
      initialStretch.set(atSameEdge ? current : 0);
      dragging.set(true);
    })
    .onUpdate(event => {
      const y = scrollY.get();
      const end = maxScroll.get();
      const current = stretch.get();
      // Native scrolling owns the interior. The elastic gesture has no
      // visual work until an edge is reached or an existing stretch decays.
      if (current === 0 && y > 1 && y < end - 1) return;
      // When reversing out of the stretch, preserve the remaining offset
      // rather than dropping the whole translated page in one frame.
      const distance = current > 0 && y > 1
        ? Math.min(current, Math.max(0, homeEdgeDragStretch(event.translationY, startScroll.get(), 0, end, artworkHeight, initialStretch.get())))
        : current < 0 && y < end - 1
          ? Math.max(current, Math.min(0, homeEdgeDragStretch(event.translationY, startScroll.get(), end, end, artworkHeight, initialStretch.get())))
          : homeEdgeDragStretch(event.translationY, startScroll.get(), y, end, artworkHeight, initialStretch.get());
      if (distance !== 0) impulseEdge.set(Math.sign(distance));
      if (distance !== current) stretch.set(distance);
    })
    .onEnd((event, success) => {
      dragging.set(false);
      // A forceful release can arrive on the same event as the top boundary,
      // leaving no extra drag update to show the stretch.
      const peak = success && Math.abs(stretch.get()) < 1 ? homeEdgeMomentumStretch(startScroll.get(), scrollY.get(), -event.velocityY / 1000, artworkHeight) : 0;
      if (peak !== 0 && impulseEdge.get() !== Math.sign(peak)) animateMomentum(peak);
      else returnToRest(success ? event.velocityY : 0);
    }), [animateMomentum, artworkHeight, dragging, enabled, impulseEdge, initialStretch, maxScroll, returnToRest, scrollY, startScroll, startTouchY, stretch]);

  // Keep an active scroll drag alive when the finger crosses a native tab
  // bar or another sibling surface. Cancellation discards the release velocity
  // before Android ScrollView can start its native fling.
  const scrollGesture = useMemo(() => Gesture.Simultaneous(Gesture.Native().shouldCancelWhenOutside(false), edgeGesture), [edgeGesture]);

  const onEdgeScroll = useAnimatedScrollHandler(event => {
    if (!enabled) return;
    const y = Math.max(0, event.contentOffset.y);
    const end = Math.max(0, event.contentSize.height - event.layoutMeasurement.height);
    if (end !== maxScroll.get()) maxScroll.set(end);
    // RN Android onScroll velocity is in dp/ms, measured from native offsets.
    const velocity = event.velocity?.y ?? 0;
    const momentum = y <= 1 ? Math.min(0, velocity, previousVelocity.get()) : velocity;
    const peak = homeEdgeMomentumStretch(previousY.get(), y, momentum, artworkHeight);
    if ((impulseEdge.get() > 0 && y > 1) || (impulseEdge.get() < 0 && y < end - 1)) impulseEdge.set(0);
    if (!dragging.get()) animateMomentum(peak);
    previousY.set(y);
    previousVelocity.set(y > 1 && y < end - 1 ? velocity : 0);
  });

  return { scrollGesture, edgeStretch: stretch, onEdgeScroll, onScrollLayout, onContentSizeChange };
}
