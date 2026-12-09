import type { PlaybackChapter } from './playback-fixtures';
import { playerSubtitleBaseBottom, playerSubtitleFontSize } from './player-subtitle-style';

export type PlayerVideoFit = 'contain' | 'cover' | 'fill';

export type PlayerTrack = {
  id: string;
  label: string;
  detail?: string;
  language?: string;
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
  stackTitleAndTools: boolean;
  titleFontSize: number;
  titleLineHeight: number;
  titleMaxLines: number;
  drawerWidth: number;
  drawerTopInset: number;
  drawerBottomInset: number;
  drawerRightInset: number;
  /** Radius of the trailing corners: concentric with the display corner when the drawer sits in it. */
  drawerTrailingRadius: number;
  subtitleBaseBottom: number;
  subtitleRaisedBottom: number;
  subtitleFontSize: number;
  /** Visible diameter of top and bottom utility buttons. */
  chromeButtonSize: number;
  chromeIconSize: number;
  /** Center transport: Back 10 and Forward 10 diameter, Play/Pause diameter, and edge-to-edge gap. */
  seekButtonSize: number;
  playButtonSize: number;
  transportGap: number;
};

export const PLAYER_SEEK_STEP_SECONDS = 10;
export const PLAYER_AUTO_HIDE_MS = 5000;
export const PLAYER_SPEEDS = [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2] as const;
export const PLAYER_TIME_GAP = 8;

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

/**
 * Formats a playback position in the same shape as the video's duration, so a
 * label keeps one length for the whole video: `0:01:38` in a 2-hour film,
 * `01:38` in a 45-minute episode and `1:38` in a 3-minute clip.
 */
export function formatPlayerClock(seconds: number, duration: number): string {
  const value = Number.isFinite(seconds) ? Math.max(0, Math.floor(seconds)) : 0;
  const total = Number.isFinite(duration) ? Math.max(0, Math.floor(duration)) : 0;
  // Never drop a field when a position runs past a stale duration.
  const shape = Math.max(value, total);
  const minutes = Math.floor(value / 60);
  const rest = String(value % 60).padStart(2, '0');
  const shapeHours = Math.floor(shape / 3600);
  if (shapeHours > 0) {
    const hours = String(Math.floor(value / 3600)).padStart(String(shapeHours).length, '0');
    return `${hours}:${String(minutes % 60).padStart(2, '0')}:${rest}`;
  }
  return `${String(minutes).padStart(String(Math.floor(shape / 60)).length, '0')}:${rest}`;
}

export function formatRemainingTime(currentTime: number, duration: number): string {
  if (!Number.isFinite(duration) || duration <= 0) return '-0:00';
  const current = Number.isFinite(currentTime) ? Math.max(0, currentTime) : 0;
  return `-${formatPlayerClock(duration - current, duration)}`;
}

// Advance widths at the 13pt time size, read from Sunghyun Sans SemiBold with
// tabular figures (`tnum`), so every digit is the same width.
const TIME_DIGIT_WIDTH = 8.34;
const TIME_COLON_WIDTH = 3.54;
const TIME_MINUS_WIDTH = 5.76;
// Absorbs rounding so a label never wraps inside its fixed column.
const TIME_LABEL_ALLOWANCE = 2;

function timeLabelWidth(label: string, fontScale: number): number {
  const width = [...label].reduce((sum, character) => sum
    + (character === ':' ? TIME_COLON_WIDTH : character === '-' ? TIME_MINUS_WIDTH : TIME_DIGIT_WIDTH), 0);
  return Math.ceil((width + TIME_LABEL_ALLOWANCE) * fontScale);
}

/**
 * Fixed widths for the inline time columns beside the timeline. Each column
 * fits its own label exactly, so the elapsed and remaining labels sit the same
 * distance from the track, and neither column changes width during playback
 * or when the trailing label switches to the total duration.
 */
export function playerTimeColumnWidths(duration: number, fontScale: number): { elapsed: number; trailing: number } {
  return {
    elapsed: timeLabelWidth(formatPlayerClock(0, duration), fontScale),
    trailing: timeLabelWidth(formatRemainingTime(0, duration), fontScale),
  };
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

/**
 * Timeline fractions of the chapter notches. Chapters at the very ends get
 * no notch, so they give no scrub tick either.
 */
export function timelineChapterMarks(chapters: readonly PlaybackChapter[], duration: number): number[] {
  if (!(duration > 0) || chapters.length <= 1) return [];
  return chapters
    .map(chapter => chapter.time / duration)
    .filter(ratio => ratio > 0.015 && ratio < 0.985)
    .sort((a, b) => a - b);
}

/** How many chapter notches lie at or before the finger. A change is a crossing. */
export function timelineChapterSegment(fraction: number, marks: readonly number[]): number {
  'worklet';
  let segment = 0;
  for (const mark of marks) {
    if (fraction < mark) break;
    segment += 1;
  }
  return segment;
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

// Fit the actual extracted frame inside a responsive preview envelope.
export function scrubPreviewSize(trackWidth: number, windowHeight: number, frameWidth: number, frameHeight: number) {
  const ratio = frameWidth > 0 && frameHeight > 0 ? frameWidth / frameHeight : 16 / 9;
  const maxWidth = Math.max(0, Math.min(trackWidth, Math.max(208, Math.min(320, trackWidth * 0.4))));
  const maxHeight = Math.max(0, windowHeight / 3);
  const width = Math.min(maxWidth, maxHeight * ratio);
  return { width, height: width / ratio };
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
    const subtitle = [epCode, epTitle && epTitle !== showOrMovie ? epTitle : undefined].filter(Boolean).join(' · ');
    return {
      title: showOrMovie,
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

/** Which side of a landscape screen holds the Dynamic Island or notch. */
export type SensorHousingSide = 'left' | 'right';

export const PLAYER_DRAWER_MARGIN = 8;
export const PLAYER_DRAWER_RADIUS = 24;

// Display corner radii in points, keyed by the portrait screen size. UIKit has
// no public API for this value. Sizes shared by models use the smaller radius.
const IPHONE_DISPLAY_RADII: Record<string, number> = {
  '375x812': 39, '414x896': 39, '360x780': 44, '390x844': 47.33, '428x926': 53.33,
  '393x852': 55, '430x932': 55, '402x874': 62, '420x912': 62, '440x956': 62,
};

export function iosDisplayCornerRadius(
  width: number,
  height: number,
  insets: { top: number; bottom: number; left: number; right: number },
): number {
  const key = `${Math.round(Math.min(width, height))}x${Math.round(Math.max(width, height))}`;
  // A new iPhone with a sensor housing still has rounded corners.
  return IPHONE_DISPLAY_RADII[key] ?? (Math.max(insets.top, insets.bottom, insets.left, insets.right) >= 44 ? 55 : 0);
}

export function playerLayoutMetrics(
  width: number,
  height: number,
  insets: { top: number; bottom: number; left: number; right: number },
  fontScale = 1,
  device: { platform?: string; sensorHousing?: SensorHousingSide } = {},
): PlayerLayoutMetrics {
  const landscape = width > height;
  const tablet = Math.min(width, height) >= 600;
  const gutter = tablet ? 40 : landscape ? 32 : 16;
  // Use one horizontal margin on both edges. A display cutout on one side
  // otherwise pushes the title and timeline off center under the centered
  // transport controls. The margin clears the larger inset or the gutter.
  const horizontalInset = Math.max(insets.left, insets.right, gutter);
  const safeWidth = Math.max(1, width - insets.left - insets.right);
  const contentWidth = Math.max(1, width - horizontalInset * 2);
  // Apple TV places elapsed/remaining on the sides of the bar when width permits;
  // narrow portrait phones follow Infuse and place them in the corners under the bar.
  const inlineSideTimes = contentWidth >= 520 && fontScale <= 1.3;
  // Keep the title beside the utility circles on ordinary portrait phones so
  // it sits just above the bar. Stacking them leaves an empty-looking row
  // between the title and the timeline. Stack only when the row cannot hold
  // a readable title: very narrow windows or large accessibility text.
  const stackTitleAndTools = !landscape && (contentWidth < 340 || fontScale > 1.3);
  const titleFontSize = tablet ? 26 : 22;
  const titleLineHeight = tablet ? 32 : 28;
  const titleMaxLines = landscape && !tablet ? 1 : 2;
  // Keep top and bottom chrome clear of the OS safe area and system gesture
  // zones (iOS home indicator, Android swipe-up bar). The status bar and
  // Android navigation bar stay hidden, so landscape often reports zero top
  // or bottom insets; enforce comfortable edge floors on all platforms.
  const topPadding = landscape ? Math.max(insets.top + 2, 20) : Math.max(insets.top + 6, 14);
  const bottomPadding = tablet
    ? Math.max(insets.bottom + 12, 32)
    : landscape
      ? Math.max(insets.bottom + 8, 24)
      : Math.max(insets.bottom + 12, 24);
  // Apply the larger of the safe area and the detached panel margin, not both.
  const drawerTopInset = Math.max(insets.top, PLAYER_DRAWER_MARGIN);
  // In landscape, iOS reports the sensor housing inset on both sides. Clear it
  // only on its actual side; the other edge takes the detached panel margin.
  // Without a reading (the Simulator has no motion data), assume the forced
  // landscape orientation, which puts the housing on the left.
  const symmetricIosInsets = device.platform === 'ios' && landscape && !tablet && insets.left === insets.right;
  // Match the top margin there too. The home indicator floats over the glass,
  // as it does over iOS floating sheets.
  const drawerBottomInset = symmetricIosInsets ? PLAYER_DRAWER_MARGIN : Math.max(insets.bottom, PLAYER_DRAWER_MARGIN);
  const drawerRightInset = symmetricIosInsets
    ? device.sensorHousing === 'right' ? Math.max(insets.right, PLAYER_DRAWER_MARGIN) : PLAYER_DRAWER_MARGIN
    : Math.max(insets.right, PLAYER_DRAWER_MARGIN);
  const drawerAvailableWidth = Math.max(1, width - Math.max(insets.left, PLAYER_DRAWER_MARGIN) - drawerRightInset);
  // In the trailing display corners, follow the display's curve.
  const inCorner = drawerTopInset === PLAYER_DRAWER_MARGIN && drawerRightInset === PLAYER_DRAWER_MARGIN;
  const displayRadius = device.platform === 'ios' && inCorner ? iosDisplayCornerRadius(width, height, insets) : 0;
  const drawerTrailingRadius = Math.max(PLAYER_DRAWER_RADIUS, Math.round(displayRadius - PLAYER_DRAWER_MARGIN));
  const drawerWidth = Math.min(drawerAvailableWidth, tablet ? 340 : 320,
    Math.max(260, Math.round(safeWidth * (landscape ? 0.36 : 0.86))));
  const subtitleBaseBottom = playerSubtitleBaseBottom(height, insets.bottom);
  const subtitleRaisedBottom = bottomPadding + (inlineSideTimes ? 104 : 124) + (stackTitleAndTools ? 48 : 0);
  const subtitleFontSize = playerSubtitleFontSize(width);
  const seekButtonSize = tablet ? 72 : landscape ? 64 : 56;
  const playButtonSize = tablet ? 96 : landscape ? 88 : 76;
  const transportGap = Math.max(0, Math.min(tablet ? 80 : landscape ? 60 : 32,
    (contentWidth - seekButtonSize * 2 - playButtonSize) / 2));

  return {
    gutter,
    topPadding,
    bottomPadding,
    leftInset: horizontalInset,
    rightInset: horizontalInset,
    landscape,
    tablet,
    inlineSideTimes,
    stackTitleAndTools,
    titleFontSize,
    titleLineHeight,
    titleMaxLines,
    drawerWidth,
    drawerTopInset,
    drawerBottomInset,
    drawerRightInset,
    drawerTrailingRadius,
    subtitleBaseBottom,
    subtitleRaisedBottom,
    subtitleFontSize,
    // Compact utility circles and a larger, widely spaced transport cluster.
    chromeButtonSize: tablet ? 40 : 36,
    chromeIconSize: tablet ? 20 : 18,
    seekButtonSize,
    playButtonSize,
    transportGap,
  };
}

// The pairing rule is shared with the app viewport. See lib/safe-area-pairing.ts.
export { SAFE_AREA_SETTLE_MS as PLAYER_SAFE_AREA_SETTLE_MS, safeAreaUpdate as playerSafeAreaUpdate, type SafeAreaGeometry as PlayerSafeArea } from './safe-area-pairing';
