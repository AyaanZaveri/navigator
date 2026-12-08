import { useDeferredValue } from 'react';
import { useWindowDimensions } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

/** The window width, font scale and horizontal insets that size a card rail.
 *
 * Native views take their new size as soon as the device turns, but sizes
 * computed in JS change only after React renders again. Every card in every
 * rail depends on these values, so that render is the largest one on the
 * screen. Defer it: React first commits the cheap screen layout with the new
 * size, then renders the cards in the background without blocking the JS
 * thread. */
export function useRailViewport() {
  const { width, fontScale } = useWindowDimensions();
  const { left, right } = useSafeAreaInsets();
  return {
    width: useDeferredValue(width),
    fontScale: useDeferredValue(fontScale),
    left: useDeferredValue(left),
    right: useDeferredValue(right),
  };
}
