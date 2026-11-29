import { useCallback, useState } from 'react';
import type { LayoutChangeEvent } from 'react-native';
import { useAnimatedReaction, useAnimatedStyle, useDerivedValue, useReducedMotion, useSharedValue, type SharedValue } from 'react-native-reanimated';
import { scheduleOnRN } from 'react-native-worklets';
import { collapsibleHeaderProgress } from './collapsible-header';

export function useCollapsibleHeader({ scrollY, toolbarHeight, initialTitleBounds, forceCollapsed = false, enabled = true }: {
  scrollY: SharedValue<number>;
  toolbarHeight: number;
  initialTitleBounds: { top: number; height: number };
  forceCollapsed?: boolean;
  enabled?: boolean;
}) {
  const titleBounds = useSharedValue(initialTitleBounds);
  const reducedMotion = useReducedMotion();
  const progress = useDerivedValue(() => {
    if (!enabled) return { surface: 0, title: 0 };
    if (forceCollapsed) return { surface: 1, title: 1 };
    const bounds = titleBounds.get();
    return collapsibleHeaderProgress(scrollY.get(), bounds.top, bounds.height, toolbarHeight);
  });
  const surfaceStyle = useAnimatedStyle(() => ({ opacity: progress.get().surface }));
  const compactTitleStyle = useAnimatedStyle(() => {
    const title = progress.get().title;
    return { opacity: title, transform: [{ translateY: reducedMotion ? 0 : 4 * (1 - title) }] };
  });
  const largeTitleStyle = useAnimatedStyle(() => ({ opacity: 1 - progress.get().title }));
  const [visibility, setVisibility] = useState({ surface: false, title: false });
  // Only semantic accessibility/status-bar changes cross to React. Visual
  // fades run directly from the native scroll position, including flings.
  useAnimatedReaction(() => ({ surface: progress.get().surface >= .5, title: progress.get().title >= .5 }),
    (next, previous) => {
      if (next.surface !== previous?.surface || next.title !== previous?.title) scheduleOnRN(setVisibility, next);
    });
  const onTitleLayout = useCallback((event: LayoutChangeEvent) => {
    const { y, height } = event.nativeEvent.layout;
    titleBounds.set({ top: y, height });
  }, [titleBounds]);
  return { surfaceStyle, compactTitleStyle, largeTitleStyle, visibility, onTitleLayout };
}
