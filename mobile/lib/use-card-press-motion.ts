import { useEffect } from 'react';
import { ReduceMotion, useAnimatedStyle, useReducedMotion, useSharedValue, withSpring } from 'react-native-reanimated';

// Match the established media-card response on both platforms.
const PRESS_SPRING = { duration: 120, dampingRatio: 1, reduceMotion: ReduceMotion.System };
const RELEASE_SPRING = { duration: 300, dampingRatio: 0.8, reduceMotion: ReduceMotion.System };

export function useCardPressMotion(identity: unknown, pressedScale = 0.97, enabled = true) {
  const scale = useSharedValue(1);
  const reducedMotion = useReducedMotion();
  const style = useAnimatedStyle(() => ({ transform: [{ scale: scale.get() }] }));
  // A virtualized list may reuse the same card for another item.
  useEffect(() => { scale.set(1); }, [identity, enabled, scale]);
  return {
    style,
    onPressIn: () => { if (enabled) scale.set(withSpring(reducedMotion ? 1 : pressedScale, PRESS_SPRING)); },
    onPressOut: () => { if (enabled) scale.set(withSpring(1, RELEASE_SPRING)); },
  };
}
