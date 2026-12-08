import { useViewport } from '@/lib/viewport';
import { useDeferredValue } from 'react';

/** The window width, font scale and horizontal insets that size a card rail.
 *
 * Native views take their new size as soon as the device turns, but sizes
 * computed in JS change only after React renders again. Every card in every
 * rail depends on these values, so that render is the largest one on the
 * screen. Defer it: React first commits the cheap screen layout with the new
 * size, then renders the cards in the background without blocking the JS
 * thread. The viewport changes all four values in one commit, so the cards
 * render once per rotation. */
export function useRailViewport() {
  const { width, fontScale, insets: { left, right } } = useViewport();
  return {
    width: useDeferredValue(width),
    fontScale: useDeferredValue(fontScale),
    left: useDeferredValue(left),
    right: useDeferredValue(right),
  };
}
