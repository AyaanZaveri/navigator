import type { VideoSourceObject } from 'expo-video';
import type { PlayerMetadata } from './player-presentation';

/** What the full-screen player route plays. A stream source can carry request
 * headers and the progress callback is a function, so neither fits in a URL. */
export type PlayerLaunch = {
  title: string;
  metadata: PlayerMetadata;
  source: VideoSourceObject;
  resumePosition?: number;
  onProgress?: (position: number, duration: number, ended: boolean, closed?: boolean) => void;
};

let current: PlayerLaunch | undefined;

/** Store the next session before pushing the player route. */
export function setPlayerLaunch(launch: PlayerLaunch) {
  current = launch;
}

/** The session for the player route. It stays set until the next launch, so a
 * remounted route plays the same stream. */
export function playerLaunch() {
  return current;
}
