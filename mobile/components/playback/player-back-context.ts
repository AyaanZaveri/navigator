import { createContext, type RefObject } from 'react';

// Let the full-screen player dismiss its active menu or drawer before
// the hardware Back action closes playback.
export const PlayerBackContext = createContext<RefObject<(() => boolean) | null> | null>(null);
