import type { PlaybackChapter } from '@/lib/playback-fixtures';
import type { PreviewSourceUrl } from '@/lib/scrub-preview';
import type { PlayerMetadata, PlayerTrack, PlayerVideoFit } from '@/lib/player-presentation';
import type { SharedRefType } from 'expo';
import type { ReactNode } from 'react';

export type PlayerThumbnail = (SharedRefType<'image'> & { width: number; height: number }) | null;

export type PlayerDrawerPanel = 'tracks' | 'chapters';

export type PlayerCapabilities = {
  playbackRate: boolean;
  videoFit: boolean;
  thumbnails: boolean;
};

export type PlayerController = {
  engine: 'aether' | 'expo';
  video: ReactNode;
  currentTime: number;
  duration: number;
  bufferedPosition: number;
  firstFrame: boolean;
  isPlaying: boolean;
  ended: boolean;
  failed: boolean;
  isBuffering: boolean;
  canSeek: boolean;
  audioTracks: PlayerTrack[];
  subtitleTracks: PlayerTrack[];
  activeAudioTrackId: string | null;
  activeSubtitleTrackId: string | null;
  subtitleText?: string;
  chapters: PlaybackChapter[];
  playbackRate: number;
  videoFit: PlayerVideoFit;
  capabilities: PlayerCapabilities;
  toggle: () => void;
  play: () => void;
  pause: () => void;
  seek: (time: number) => void;
  selectAudio: (id: string) => void;
  selectSubtitle: (id: string | null) => void;
  setPlaybackRate?: (rate: number) => void;
  setVideoFit?: (mode: PlayerVideoFit) => void;
  extractThumbnail?: (time: number) => Promise<PlayerThumbnail>;
  /** An HTTP(S) title the native preview module can read keyframes from. */
  previewSource?: PreviewSourceUrl | null;
};

export type CatalogPlayerProps = {
  title: string;
  resumePosition?: number;
  onProgress?: (position: number, duration: number, ended: boolean) => void;
  metadata?: PlayerMetadata;
  source: import('expo-video').VideoSourceObject;
  onClose: () => void;
  /** `screen` when a route presents the player in its own landscape view
   * controller. The route then owns the orientation, and closing dismisses it.
   * `overlay` draws the player over the current screen and turns that screen. */
  presentation?: 'overlay' | 'screen';
  /** True while the player hides the screen behind it, false once closing
   * starts and shows that screen again. */
  onCoveredChange?: (covered: boolean) => void;
};
