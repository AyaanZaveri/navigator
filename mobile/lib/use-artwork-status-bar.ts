import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useAnimatedReaction, useAnimatedScrollHandler, useSharedValue } from 'react-native-reanimated';
import { scheduleOnRN } from 'react-native-worklets';
import { artworkStatusBarStyle } from './artwork-status-bar';
import { artworkBrightnessQueryOptions } from './artwork-brightness-query';

export function useArtworkStatusBar(uri: string | undefined, light: boolean, focused: boolean, topInset: number, artworkHeight: number, carousel: boolean) {
  const [style, setStyle] = useState<'light' | 'dark'>('dark');
  const scrollY = useSharedValue(0);
  const { data: brightness = null } = useQuery({
    ...artworkBrightnessQueryOptions(uri),
    enabled: !!uri && light && focused,
  });
  const onScroll = useAnimatedScrollHandler(event => { scrollY.set(event.contentOffset.y); });
  useAnimatedReaction(
    () => light ? artworkStatusBarStyle(brightness, scrollY.get(), topInset, uri ? artworkHeight : 0, carousel) : 'light',
    (next, previous) => { if (next !== previous) scheduleOnRN(setStyle, next); },
  );
  return { style: light ? style : 'light' as const, onScroll, scrollY };
}
