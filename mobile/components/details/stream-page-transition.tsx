import { STREAM_DRAG_RELEASE_DURATION, streamDragMotion, streamDragOffset, streamDragReleaseMotion, streamDragShouldDismiss, streamDismissIntent, streamDismissZone } from '@/lib/stream-dismiss-motion';
import { streamPageDuration, streamPageMotion } from '@/lib/stream-page-motion';
import { createContext, useCallback, useContext, useLayoutEffect, useMemo, useRef, type ReactNode } from 'react';
import { Platform, StyleSheet, View, useWindowDimensions } from 'react-native';
import { Gesture, GestureDetector, type PanGesture } from 'react-native-gesture-handler';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import Animated, { cancelAnimation, Easing, measure, ReduceMotion, useAnimatedStyle, useReducedMotion, useSharedValue, withSpring, withTiming, type AnimatedRef, type SharedValue } from 'react-native-reanimated';
import { scheduleOnRN } from 'react-native-worklets';

const easeOut = Easing.bezier(0.23, 1, 0.32, 1);
// A restrained release curve keeps the page visibly moving instead of
// covering most of the distance in its first few frames.
const releaseEase = Easing.bezier(0.25, 0.1, 0.3, 1);
const settle = { stiffness: 340, damping: 34, mass: 1, reduceMotion: ReduceMotion.System };

const DismissPanContext = createContext<PanGesture | undefined>(undefined);
export function useStreamDismissPan() { return useContext(DismissPanContext); }

export type StreamDismissGeometry = {
  scrollY: SharedValue<number>;
  identityRight: SharedValue<number>;
  filterPane: SharedValue<boolean>;
  /** The addon rail, and whether its content is wider than its viewport. */
  providerRail: AnimatedRef<View>;
  providerRailOverflows: SharedValue<boolean>;
};

/** One retained page and stationary gesture host. On iOS the live glass
 * hierarchy stays opaque and the whole page follows the finger. Android
 * keeps its existing fade and native predictive Back preview. */
export function StreamPageTransition({ animateEntrance, closing, onDismissed, onRequestClose, geometry, children }: {
  animateEntrance: boolean; closing: boolean; onDismissed: () => void; onRequestClose: () => void;
  geometry: StreamDismissGeometry; children: ReactNode;
}) {
  const android = Platform.OS === 'android';
  const ios = Platform.OS === 'ios';
  const { width, height } = useWindowDimensions();
  const { top } = useSafeAreaInsets();
  const reducedMotion = useReducedMotion();
  const progress = useSharedValue(animateEntrance && !reducedMotion ? 0 : 1);
  const releaseProgress = useSharedValue(0);
  const dragX = useSharedValue(0);
  const dragY = useSharedValue(0);
  const touchX = useSharedValue(0);
  const touchY = useSharedValue(0);
  const initialX = useSharedValue(0);
  const initialY = useSharedValue(0);
  const zone = useSharedValue(0);
  const dragging = useSharedValue(false);
  const committed = useSharedValue(false);
  const { scrollY, identityRight, filterPane, providerRail, providerRailOverflows } = geometry;
  const dismissRef = useRef(onDismissed);
  useLayoutEffect(() => { dismissRef.current = onDismissed; }, [onDismissed]);
  const finish = useCallback(() => dismissRef.current(), []);

  const gesture = useMemo(() => Gesture.Pan()
    .enabled(ios && !closing)
    .manualActivation(true)
    .maxPointers(1)
    .shouldCancelWhenOutside(false)
    .onTouchesDown((event, manager) => {
      const touch = event.allTouches[0];
      if (event.allTouches.length !== 1 || !touch || committed.get() || filterPane.get() || progress.get() < .999) {
        manager.fail();
        return;
      }
      touchX.set(touch.absoluteX);
      touchY.set(touch.absoluteY);
      // Measure at touch time so list scrolling and page motion are included.
      const rail = providerRailOverflows.get() ? measure(providerRail) : null;
      const onRail = !!rail && touch.absoluteY >= rail.pageY && touch.absoluteY <= rail.pageY + rail.height;
      const eligible = streamDismissZone(touch.absoluteX, touch.absoluteY, width, height, top, identityRight.get(), scrollY.get(), onRail);
      zone.set(eligible);
      if (!eligible) manager.fail();
    })
    .onTouchesMove((event, manager) => {
      if (dragging.get()) return;
      const touch = event.allTouches[0];
      if (event.allTouches.length !== 1 || !touch) { manager.fail(); return; }
      const intent = streamDismissIntent(zone.get(), touch.absoluteX - touchX.get(), touch.absoluteY - touchY.get());
      if (intent === 'activate') manager.activate();
      else if (intent === 'fail') manager.fail();
    })
    .onStart(() => {
      cancelAnimation(progress);
      progress.set(1);
      cancelAnimation(dragX);
      cancelAnimation(dragY);
      initialX.set(dragX.get());
      initialY.set(dragY.get());
      dragging.set(true);
    })
    .onUpdate(event => {
      const offset = streamDragOffset(initialX.get() + event.absoluteX - touchX.get(), initialY.get() + event.absoluteY - touchY.get(), width, height);
      dragX.set(offset.x);
      dragY.set(offset.y);
    })
    .onEnd((event, success) => {
      if (success && streamDragShouldDismiss(dragX.get(), dragY.get(), event.velocityX, event.velocityY, width, height)) {
        committed.set(true);
        scheduleOnRN(onRequestClose);
      }
    })
    .onFinalize((event, success) => {
      if (dragging.get() && !committed.get()) {
        dragX.set(withSpring(0, { ...settle, velocity: success ? event.velocityX : 0 }));
        dragY.set(withSpring(0, { ...settle, velocity: success ? event.velocityY : 0 }));
      }
      dragging.set(false);
    }), [ios, closing, committed, filterPane, progress, touchX, touchY, width, height, top, identityRight, scrollY, providerRail, providerRailOverflows, zone, dragging, dragX, dragY, initialX, initialY, onRequestClose]);

  useLayoutEffect(() => {
    if (reducedMotion) {
      progress.set(closing ? 0 : 1);
      if (closing) finish();
      return;
    }
    const timing = { duration: streamPageDuration(android, closing), easing: easeOut, reduceMotion: ReduceMotion.System };
    if (closing && ios && committed.get()) {
      // One trajectory starts at the exact release pose. Keep the glass
      // hierarchy opaque and finish only after the page clears the viewport.
      releaseProgress.set(withTiming(1, {
        duration: STREAM_DRAG_RELEASE_DURATION, easing: releaseEase, reduceMotion: ReduceMotion.System,
      }, finished => { if (finished) scheduleOnRN(finish); }));
    } else {
      progress.set(withTiming(closing ? 0 : 1, timing, finished => {
        if (finished && closing) scheduleOnRN(finish);
      }));
    }
    return () => { cancelAnimation(progress); cancelAnimation(releaseProgress); cancelAnimation(dragX); cancelAnimation(dragY); };
  }, [android, ios, closing, reducedMotion, progress, finish, committed, releaseProgress, dragX, dragY, width, height]);

  const presentation = useAnimatedStyle(() => {
    const p = progress.get();
    const motion = streamPageMotion(p, android, reducedMotion);
    if (!ios) return { opacity: motion.opacity, borderRadius: motion.radius, transform: [{ scale: motion.scale }] };
    if (committed.get()) {
      const release = streamDragReleaseMotion(dragX.get(), dragY.get(), releaseProgress.get(), width, height, reducedMotion);
      return { borderRadius: release.radius, transform: [
        { translateX: release.x }, { translateY: release.y }, { scale: release.scale },
      ] };
    }
    const drag = streamDragMotion(dragX.get(), dragY.get(), width, height, reducedMotion);
    // Never animate an ancestor's opacity on iOS: native UIVisualEffectView
    // can disappear after an alpha transition, even when the page reaches 1.
    return { borderRadius: Math.max(motion.radius, drag.radius), transform: [
      { translateX: dragX.get() }, { translateY: dragY.get() + (1 - p) * height * 1.05 }, { scale: motion.scale * drag.scale },
    ] };
  });
  const page = <View collapsable={false} pointerEvents={closing ? 'box-only' : 'box-none'} style={styles.host}>
    <Animated.View collapsable={false} pointerEvents={closing ? 'none' : 'auto'} style={[styles.surface, presentation]}>
      {children}
    </Animated.View>
  </View>;
  return ios ? <DismissPanContext.Provider value={gesture}><GestureDetector gesture={gesture}>{page}</GestureDetector></DismissPanContext.Provider> : page;
}

const styles = StyleSheet.create({
  host: { ...StyleSheet.absoluteFill, zIndex: 10 },
  surface: { ...StyleSheet.absoluteFill, overflow: 'hidden', borderCurve: 'continuous' },
});
