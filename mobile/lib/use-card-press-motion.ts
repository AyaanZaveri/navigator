import { useEffect } from 'react';
import { Easing, ReduceMotion, useAnimatedStyle, useReducedMotion, useSharedValue, withSpring, withTiming } from 'react-native-reanimated';

// Match the established media-card response on both platforms.
const PRESS_SPRING = { duration: 120, dampingRatio: 1, reduceMotion: ReduceMotion.System };
const RELEASE_SPRING = { duration: 300, dampingRatio: 1, reduceMotion: ReduceMotion.System };

/** `hold` shrinks a held card steadily toward `scale` over `duration`, as iOS
 * does before its context menu opens, so a long press shows its progress.
 * One decelerating curve: a press spring followed by a second segment reads
 * as a stop and a restart. */
export function useCardPressMotion(identity: unknown, pressedScale = 0.97, enabled = true, hold?: { scale: number; duration: number }) {
  const scale = useSharedValue(1);
  const reducedMotion = useReducedMotion();
  const style = useAnimatedStyle(() => ({ transform: [{ scale: scale.get() }] }));
  // A virtualized list may reuse the same card for another item.
  useEffect(() => { scale.set(1); }, [identity, enabled, scale]);
  return {
    style,
    scale,
    onPressIn: () => {
      if (!enabled) return;
      if (reducedMotion) scale.set(1);
      else if (!hold) scale.set(withSpring(pressedScale, PRESS_SPRING));
      else scale.set(withTiming(hold.scale, { duration: hold.duration, easing: Easing.out(Easing.quad) }));
    },
    onPressOut: () => { if (enabled) scale.set(withSpring(1, RELEASE_SPRING)); },
  };
}
