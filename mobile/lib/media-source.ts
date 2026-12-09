// The service that answers "what can I play, and where did I stop". The store
// build uses the user's Jellyfin server. The full build uses Stremio add-ons.
import type { ResumeItem } from './continue-watching';
import { isStoreBuild } from './distribution';
import type { MediaItem } from './home-catalog';
import { jellyfinSource } from './jellyfin-session';
import type { StreamSnapshot, StreamTarget } from './stream-selection';
import { stremioStreams } from './stream-session';

export type MediaSource = {
  kind: 'jellyfin' | 'stremio';
  hasSession(signal?: AbortSignal): Promise<boolean>;
  signOut(): Promise<void>;
  loadStreamSnapshot(target: StreamTarget, signal?: AbortSignal, onUpdate?: (snapshot: StreamSnapshot) => void): Promise<StreamSnapshot>;
  loadContinueWatching(signal?: AbortSignal): Promise<ResumeItem[]>;
  /** `closed` is true for the last report, when the player closes. */
  saveResumePosition(item: MediaItem, target: StreamTarget, position: number, duration: number, ended: boolean, closed?: boolean): Promise<void>;
  clearResumePosition(item: { id: string; type: 'movie' | 'series'; target: StreamTarget }): Promise<boolean>;
};

/** Whether the user is signed in to the media source on this device. */
export const accountStatusKey = ['media-source-account-status'] as const;

const stremioSource: MediaSource = {
  kind: 'stremio',
  hasSession: signal => stremioStreams.hasSession(signal),
  signOut: () => stremioStreams.signOut(),
  loadStreamSnapshot: (target, signal, onUpdate) => stremioStreams.loadStreamSnapshot(target, signal, onUpdate),
  loadContinueWatching: signal => stremioStreams.loadContinueWatching(signal),
  saveResumePosition: (item, target, position, duration, ended) => stremioStreams.saveResumePosition(item, target, position, duration, ended),
  clearResumePosition: item => stremioStreams.clearResumePosition(item),
};

export const mediaSource: MediaSource = isStoreBuild ? jellyfinSource : stremioSource;
