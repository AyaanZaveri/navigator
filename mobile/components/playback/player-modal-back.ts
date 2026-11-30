import { createContext, type RefObject } from 'react';

// React Native Modal intercepts hardware Back. Give its onRequestClose
// handler access to the currently open player overlay before closing playback.
export const PlayerModalBackContext = createContext<RefObject<(() => boolean) | null> | null>(null);
