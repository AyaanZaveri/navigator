import { GlassMaterialProvider } from '@/components/effects/glass-surface';
import { streamPageDuration, streamPageMotion } from '@/lib/stream-page-motion';
import { useCallback, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { Platform, StyleSheet, View } from 'react-native';
import Animated, { cancelAnimation, Easing, ReduceMotion, useAnimatedStyle, useReducedMotion, useSharedValue, withTiming } from 'react-native-reanimated';
import { scheduleOnRN } from 'react-native-worklets';

const easeOut = Easing.bezier(0.23, 1, 0.32, 1);

/** One stationary hit plane and one uniformly scaled presentation surface.
 * Android's native predictive Back owns the nested results view, so a
 * completed native gesture stays invisible even during this JS handoff. */
export function StreamPageTransition({ animateEntrance, closing, onDismissed, materialReady = true, children }: {
  animateEntrance: boolean; closing: boolean; onDismissed: () => void; materialReady?: boolean; children: ReactNode;
}) {
  const android = Platform.OS === 'android';
  const reducedMotion = useReducedMotion();
  const progress = useSharedValue(animateEntrance && !reducedMotion ? 0 : 1);
  const [glassReady, setGlassReady] = useState(!animateEntrance || reducedMotion);
  const dismissRef = useRef(onDismissed);
  useLayoutEffect(() => { dismissRef.current = onDismissed; }, [onDismissed]);
  const finish = useCallback(() => dismissRef.current(), []);
  useLayoutEffect(() => {
    const animate = () => {
      if (reducedMotion) {
        progress.set(closing ? 0 : 1);
        if (closing) finish();
        else setGlassReady(true);
        return;
      }
      progress.set(withTiming(closing ? 0 : 1, {
        duration: streamPageDuration(android, closing), easing: easeOut, reduceMotion: ReduceMotion.System,
      }, finished => {
        if (finished && closing) scheduleOnRN(finish);
        else if (finished) scheduleOnRN(setGlassReady, true);
      }));
    };
    // The React commit first clears every live native material. Start the
    // fade on the next frame, not while UIKit is still installing glass.
    if (closing && !android) {
      const frame = requestAnimationFrame(animate);
      return () => { cancelAnimationFrame(frame); cancelAnimation(progress); };
    }
    animate();
    return () => cancelAnimation(progress);
  }, [android, closing, reducedMotion, progress, finish]);
  const presentation = useAnimatedStyle(() => {
    const motion = streamPageMotion(progress.get(), android, reducedMotion);
    return { opacity: motion.opacity, borderRadius: motion.radius, transform: [{ scale: motion.scale }] };
  });
  return <View collapsable={false} pointerEvents={closing ? 'box-only' : 'box-none'} style={styles.host}>
    <Animated.View pointerEvents={closing ? 'none' : 'auto'} style={[styles.surface, presentation]}>
      <GlassMaterialProvider ready={materialReady && glassReady && !closing}>{children}</GlassMaterialProvider>
    </Animated.View>
  </View>;
}

const styles = StyleSheet.create({
  host: { ...StyleSheet.absoluteFill, zIndex: 10 },
  surface: { ...StyleSheet.absoluteFill, overflow: 'hidden', borderCurve: 'continuous' },
});
