// Match the standard web subtitle appearance in components/subtitle-text.module.css.
// Keep the viewport-based sizing in logical points so it scales across displays.
export function playerSubtitleFontSize(width: number): number {
  return Math.max(18, Math.min(30, width * 0.021));
}

export function playerSubtitleBaseBottom(height: number, bottomInset = 0): number {
  return Math.max(bottomInset + 8, Math.round(height * 0.1));
}

export const PLAYER_SUBTITLE_FONT = 'SunghyunSans-Medium';
export const PLAYER_SUBTITLE_COLOR = '#ffffff';
export const PLAYER_SUBTITLE_LINE_HEIGHT = 1.4;
export const PLAYER_SUBTITLE_OUTLINE_WIDTH = 1.5;
export const PLAYER_SUBTITLE_MAX_WIDTH = '90%';

// React Native Text does not expose a text stroke. Draw the exterior half of
// the web's stroke with evenly spaced black text copies behind the white text.
export const PLAYER_SUBTITLE_OUTLINE_OFFSETS = Array.from({ length: 8 }, (_, index) => {
  const radians = (index * Math.PI) / 4;
  const radius = PLAYER_SUBTITLE_OUTLINE_WIDTH / 2;
  return { x: Math.cos(radians) * radius, y: Math.sin(radians) * radius };
});
