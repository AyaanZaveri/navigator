import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { glassSurfacePhase } from '../lib/glass-opacity.ts';

test('native glass mounts only after settling, retires without an unmount, and starts fresh on each reopen', () => {
  assert.equal(glassSurfacePhase(false, false), 'fallback');
  assert.equal(glassSurfacePhase(true, false), 'native');
  assert.equal(glassSurfacePhase(true, true), 'native');
  assert.equal(glassSurfacePhase(false, true), 'retiring');
  assert.equal(glassSurfacePhase(false, false), 'fallback');
  assert.equal(glassSurfacePhase(true, false), 'native');
});

test('native material mounts at rest, clears before retiring and bypasses animated native props', () => {
  const read = path => readFileSync(new URL('../' + path, import.meta.url), 'utf8');
  const glass = read('components/effects/glass-surface.tsx');
  const page = read('components/details/stream-page-transition.tsx');
  const filter = read('components/details/stream-filter-actions.tsx');
  const selector = read('components/details/stream-selector.tsx');
  assert.doesNotMatch(glass, /Animated\.createAnimatedComponent\(GlassView\)/);
  assert.match(glass, /GlassMaterialContext\.Provider value=\{parentReady && ready\}/);
  assert.match(glass, /if \(phase === 'fallback'\) \{[\s\S]*return <View/);
  assert.match(glass, /glassEffectStyle=\{ready \? 'regular' : 'none'\}/);
  assert.match(page, /GlassMaterialProvider ready=\{materialReady && glassReady && !closing\}/);
  assert.match(page, /if \(closing && !android\)[\s\S]*requestAnimationFrame/);
  assert.match(page, /scheduleOnRN\(setGlassReady, true\)/);
  assert.match(selector, /<StreamPageTransition[^>]*materialReady=\{materialReady\}/);
  assert.match(filter, /GlassMaterialProvider ready=\{active && glassReady\}/);
});

test('transition and accessibility fallbacks preserve selected and primary tints', () => {
  const read = path => readFileSync(new URL('../' + path, import.meta.url), 'utf8');
  const glass = read('components/effects/glass-surface.tsx');
  const button = read('components/ui/glass-button.tsx');
  assert.match(glass, /backgroundColor: tintColor \?\? \(surfaceAppearance === 'dark' \? '#252525cc' : '#ffffffd9'\)/);
  assert.match(button, /fallbackStyle=\{\{ backgroundColor: glassTintColor \?\? theme.secondary, borderWidth: 0 \}\}>\s*<Button/);
});
