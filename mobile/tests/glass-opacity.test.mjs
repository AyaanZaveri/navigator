import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { glassStyleForOpacity } from '../lib/glass-opacity.ts';

test('native glass detaches at zero opacity and returns on every reopening', () => {
  assert.deepEqual([0, .005, .01, .02, .5, 1, .5, .01, 0, .02, 1].map(glassStyleForOpacity),
    ['none', 'none', 'none', 'regular', 'regular', 'regular', 'regular', 'none', 'none', 'regular', 'regular']);
});

test('stream page and nested filter opacity use the shared material threshold on the UI runtime', () => {
  const read = path => readFileSync(new URL('../' + path, import.meta.url), 'utf8');
  const glass = read('components/effects/glass-surface.tsx');
  const page = read('components/details/stream-page-transition.tsx');
  const filter = read('components/details/stream-filter-actions.tsx');
  assert.match(glass, /Animated.createAnimatedComponent\(GlassView\)/);
  assert.match(glass, /useDerivedValue\(\(\) => \(parentOpacity\?\.get\(\) \?\? 1\) \* opacity.get\(\)\)/);
  assert.match(glass, /useDerivedValue\(\(\) => glassStyleForOpacity\(effectiveOpacity.get\(\)\)\)/);
  assert.match(glass, /glassEffectStyle: material.get\(\)/);
  assert.match(glass, /<AnimatedGlassView \{\.\.\.props\} animatedProps=\{animatedProps\}/);
  assert.match(glass, /if \(transitionMaterial\) return <FadingGlassView/);
  assert.match(page, /<GlassOpacityProvider opacity=\{progress\}>\{children\}/);
  assert.match(filter, /<GlassOpacityProvider opacity=\{visibility\}><GlassButton testID="stream-clear-filters"/);
});
