import type { PlaybackChapter } from './playback-fixtures';

export type PlayerVideoFit = 'contain' | 'cover' | 'fill';

export type PlayerTrack = {
  id: string;
  label: string;
  detail?: string;
};

export type PlayerMetadata = {
  title: string;
  subtitle?: string;
  releaseYear?: number;
  artwork?: string;
  fallbackArtwork?: string;
  logo?: string;
};

export type PlayerAutoHideInput = {
  firstFrame: boolean;
  isPlaying: boolean;
  ended: boolean;
  failed: boolean;
  isBuffering: boolean;
  isScrubbing: boolean;
  hasOpenPanel: boolean;
  isSpeedBoost: boolean;
};

export type PlayerLayoutMetrics = {
  gutter: number;
  topPadding: number;
  bottomPadding: number;
  leftInset: number;
  rightInset: number;
  landscape: boolean;
  tablet: boolean;
  inlineSideTimes: boolean;
  titleFontSize: number;
  titleLineHeight: number;
  titleMaxLines: number;
  popoverWidth: number;
  popoverMaxHeight: number;
  subtitleBaseBottom: number;
  subtitleRaisedBottom: number;
  subtitleFontSize: number;
};

export const PLAYER_SEEK_STEP_SECONDS = 10;
export const PLAYER_AUTO_HIDE_MS = 5000;
export const PLAYER_SPEEDS = [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2] as const;

const VIDEO_FIT_ORDER: readonly PlayerVideoFit[] = ['contain', 'cover', 'fill'];

export const VIDEO_FIT_LABELS: Record<PlayerVideoFit, string> = {
  contain: 'Fit',
  cover: 'Fill',
  fill: 'Stretch',
};

export function nextVideoFitMode(current: PlayerVideoFit): PlayerVideoFit {
  const index = VIDEO_FIT_ORDER.indexOf(current);
  return VIDEO_FIT_ORDER[(index + 1) % VIDEO_FIT_ORDER.length];
}

export function clampSeekTime(time: number, duration: number): number | null {
  if (!Number.isFinite(duration) || duration <= 0 || !Number.isFinite(time)) return null;
  return Math.min(Math.max(0, duration - 0.1), Math.max(0, time));
}

export function seekByDelta(currentTime: number, deltaSeconds: number, duration: number): number | null {
  if (!Number.isFinite(currentTime)) return null;
  return clampSeekTime(currentTime + deltaSeconds, duration);
}

export function formatRemainingTime(currentTime: number, duration: number): string {
  if (!Number.isFinite(duration) || duration <= 0) return '-0:00';
  const current = Number.isFinite(currentTime) ? Math.max(0, currentTime) : 0;
  const remaining = Math.max(0, Math.floor(duration - current));
  const hours = Math.floor(remaining / 3600);
  const minutes = Math.floor(remaining / 60) % 60;
  const seconds = String(remaining % 60).padStart(2, '0');
  return hours ? `-${hours}:${String(minutes).padStart(2, '0')}:${seconds}` : `-${minutes}:${seconds}`;
}

export function formatEndTime(currentTime: number, duration: number, nowMs = Date.now(), playbackRate = 1): string | null {
  if (!Number.isFinite(duration) || duration <= 0 || !Number.isFinite(currentTime) || currentTime < 0) return null;
  const rate = Number.isFinite(playbackRate) && playbackRate > 0 ? playbackRate : 1;
  const remainingMs = Math.max(0, (duration - currentTime) / rate) * 1000;
  const endDate = new Date(nowMs + remainingMs);
  if (Number.isNaN(endDate.getTime())) return null;
  const formatted = endDate.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
  return `Ends at ${formatted}`;
}

export function activeChapterIndex(chapters: readonly PlaybackChapter[], currentTime: number): number {
  if (!chapters.length || !Number.isFinite(currentTime)) return -1;
  let active = -1;
  for (let index = 0; index < chapters.length; index++) {
    if (chapters[index].time <= currentTime + 0.25) active = index;
    else break;
  }
  return active;
}

export function shouldAutoHideControls(state: PlayerAutoHideInput): boolean {
  return (
    state.firstFrame &&
    state.isPlaying &&
    !state.ended &&
    !state.failed &&
    !state.isBuffering &&
    !state.isScrubbing &&
    !state.hasOpenPanel &&
    !state.isSpeedBoost
  );
}

export function doubleTapSeekZone(tapX: number, width: number): 'backward' | 'forward' | 'center' {
  if (!Number.isFinite(tapX) || !Number.isFinite(width) || width <= 0) return 'center';
  const ratio = tapX / width;
  if (ratio <= 0.32) return 'backward';
  if (ratio >= 0.68) return 'forward';
  return 'center';
}

export function scrubTooltipOffset(fraction: number, trackWidth: number, tooltipWidth: number): number {
  if (!Number.isFinite(trackWidth) || trackWidth <= 0) return 0;
  const clampedFraction = Math.max(0, Math.min(1, Number.isFinite(fraction) ? fraction : 0));
  const half = Math.max(0, tooltipWidth) / 2;
  const rawCenter = clampedFraction * trackWidth;
  return Math.max(half, Math.min(Math.max(half, trackWidth - half), rawCenter)) - half;
}

export function formatTrackDisplay(
  track: { name?: string; label?: string; language?: string; codec?: string },
  index: number,
): { label: string; detail?: string } {
  const primary = (track.name || track.label || track.language || '').trim() || `Track ${index + 1}`;
  const parts: string[] = [];
  if (track.language && track.language.trim() && track.language.trim().toLowerCase() !== primary.toLowerCase()) {
    parts.push(track.language.trim().toUpperCase());
  }
  if (track.codec && track.codec.trim()) {
    parts.push(track.codec.trim().toUpperCase());
  }
  return { label: primary, detail: parts.length ? parts.join(' · ') : undefined };
}

export function formatPlayerMetadataLine(metadata: Pick<PlayerMetadata, 'subtitle' | 'releaseYear'>): string | undefined {
  if (metadata.subtitle?.trim()) return metadata.subtitle.trim();
  if (typeof metadata.releaseYear === 'number' && Number.isFinite(metadata.releaseYear) && metadata.releaseYear > 0) {
    return String(metadata.releaseYear);
  }
  return undefined;
}

export function buildPlayerMetadata(input: {
  title?: string;
  episodeTitle?: string;
  episodeCode?: string;
  releaseYear?: number;
  artwork?: string;
  fallbackArtwork?: string;
  logo?: string;
}): PlayerMetadata {
  const showOrMovie = input.title?.trim() || 'Playback';
  const epTitle = input.episodeTitle?.trim();
  const epCode = input.episodeCode?.trim();
  if (epCode) {
    const primaryTitle = epTitle || showOrMovie;
    const subtitle = epTitle
      ? [showOrMovie, epCode].filter(Boolean).join(' · ')
      : epCode;
    return {
      title: primaryTitle,
      subtitle,
      artwork: input.artwork,
      fallbackArtwork: input.fallbackArtwork,
      logo: input.logo,
    };
  }
  return {
    title: showOrMovie,
    releaseYear: input.releaseYear,
    artwork: input.artwork,
    fallbackArtwork: input.fallbackArtwork,
    logo: input.logo,
  };
}

export function playerLayoutMetrics(
  width: number,
  height: number,
  insets: { top: number; bottom: number; left: number; right: number },
  fontScale = 1,
): PlayerLayoutMetrics {
  const landscape = width > height;
  const tablet = Math.min(width, height) >= 600;
  const safeWidth = Math.max(1, width - insets.left - insets.right);
  const safeHeight = Math.max(1, height - insets.top - insets.bottom);
  const gutter = tablet ? 32 : landscape ? 24 : 16;
  // Apple TV places elapsed/remaining on the sides of the bar when width permits;
  // narrow portrait phones follow Infuse and place them in the corners under the bar.
  const inlineSideTimes = safeWidth >= 520 && fontScale <= 1.3;
  const titleFontSize = tablet ? 28 : landscape ? 24 : 22;
  const titleLineHeight = tablet ? 34 : landscape ? 30 : 28;
  const titleMaxLines = landscape && !tablet ? 1 : 2;
  const topPadding = Math.max(insets.top + (landscape ? 10 : 12), landscape ? 16 : 18);
  const bottomPadding = Math.max(insets.bottom + (landscape ? 10 : 14), landscape ? 16 : 20);
  const popoverWidth = Math.min(340, Math.max(220, safeWidth - gutter * 2));
  const popoverMaxHeight = Math.max(180, Math.min(360, Math.floor(safeHeight * (landscape ? 0.56 : 0.44))));
  const subtitleBaseBottom = Math.max(insets.bottom + (landscape ? 22 : 34), landscape ? 28 : 44);
  const subtitleRaisedBottom = bottomPadding + (inlineSideTimes ? 116 : 136);
  const subtitleFontSize = tablet ? 22 : landscape ? 19 : 17;

  return {
    gutter,
    topPadding,
    bottomPadding,
    leftInset: insets.left + gutter,
    rightInset: insets.right + gutter,
    landscape,
    tablet,
    inlineSideTimes,
    titleFontSize,
    titleLineHeight,
    titleMaxLines,
    popoverWidth,
    popoverMaxHeight,
    subtitleBaseBottom,
    subtitleRaisedBottom,
    subtitleFontSize,
  };
}
