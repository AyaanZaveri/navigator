import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import {
  playerSubtitleFontSize,
  playerSubtitleBaseBottom,
  PLAYER_SUBTITLE_FONT,
  PLAYER_SUBTITLE_COLOR,
  PLAYER_SUBTITLE_LINE_HEIGHT,
  PLAYER_SUBTITLE_OUTLINE_WIDTH,
  PLAYER_SUBTITLE_MAX_WIDTH,
  PLAYER_SUBTITLE_OUTLINE_OFFSETS,
} from '../lib/player-subtitle-style.ts';

test('subtitle typography scales with viewport width like the web player', () => {
  assert.equal(playerSubtitleFontSize(393), 18);
  assert.equal(playerSubtitleFontSize(852), 18);
  assert.equal(playerSubtitleFontSize(1000), 21);
  assert.equal(playerSubtitleFontSize(1600), 30);
  assert.equal(PLAYER_SUBTITLE_FONT, 'SunghyunSans-Medium');
  assert.equal(PLAYER_SUBTITLE_COLOR, '#ffffff');
  assert.equal(PLAYER_SUBTITLE_LINE_HEIGHT, 1.4);
  assert.equal(PLAYER_SUBTITLE_MAX_WIDTH, '90%');
  const webStyle = readFileSync(new URL('../../components/subtitle-text.module.css', import.meta.url), 'utf8');
  assert.match(webStyle, /font-size: calc\(clamp\(1\.125rem, 2\.1vw, 1\.875rem\)/);
  assert.match(webStyle, /font-weight: 500/);
  assert.match(webStyle, /line-height: 1\.4/);
  assert.match(webStyle, /--subtitle-stroke: 1\.5px/);
});

test('subtitle position preserves the web default and safe-area clearance', () => {
  assert.equal(playerSubtitleBaseBottom(393, 21), 39);
  assert.equal(playerSubtitleBaseBottom(852, 34), 85);
  assert.equal(playerSubtitleBaseBottom(200, 30), 38);
});

test('text outline covers the exterior half of the web stroke in all directions', () => {
  assert.equal(PLAYER_SUBTITLE_OUTLINE_WIDTH, 1.5);
  assert.equal(PLAYER_SUBTITLE_OUTLINE_OFFSETS.length, 8);
  for (const { x, y } of PLAYER_SUBTITLE_OUTLINE_OFFSETS) {
    assert.ok(Math.abs(Math.hypot(x, y) - 0.75) < 1e-9);
    assert.ok(PLAYER_SUBTITLE_OUTLINE_OFFSETS.some(offset => Math.hypot(offset.x + x, offset.y + y) < 1e-9));
  }
  const component = readFileSync(new URL('../components/playback/player-subtitle-text.tsx', import.meta.url), 'utf8');
  assert.match(component, /accessibilityElementsHidden importantForAccessibility="no-hide-descendants"/);
  assert.match(component, /testID="playback-subtitle-visible"/);
  assert.doesNotMatch(component, /backgroundColor/);
  assert.match(component, /textShadowRadius: 2/);
});
