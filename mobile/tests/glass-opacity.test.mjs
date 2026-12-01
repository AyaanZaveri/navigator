import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { createLiquidGlassPreference } from '../lib/liquid-glass-preference.ts';

test('native glass preference resolves at startup and is reused by repeated screen mounts', async () => {
  let reads = 0;
  let subscriptions = 0;
  let change;
  const preference = createLiquidGlassPreference({
    supported: true,
    read: async () => { reads++; return false; },
    listen: listener => { subscriptions++; change = listener; },
  });
  const initialization = preference.initialize();
  assert.equal(preference.initialize(), initialization);
  await initialization;
  assert.equal(preference.getSnapshot(), true);
  let updates = 0;
  for (let i = 0; i < 5; i++) {
    const unmount = preference.subscribe(() => updates++);
    assert.equal(preference.getSnapshot(), true);
    await preference.initialize();
    assert.equal(preference.getSnapshot(), true);
    unmount();
  }
  assert.equal(reads, 1);
  assert.equal(subscriptions, 1);
  assert.equal(updates, 0);
  const unmount = preference.subscribe(() => updates++);
  change(true);
  assert.equal(preference.getSnapshot(), false);
  change(true);
  assert.equal(updates, 1);
  change(false);
  assert.equal(preference.getSnapshot(), true);
  assert.equal(updates, 2);
  unmount();
});

test('an accessibility event cannot be overwritten by a stale startup read', async () => {
  let resolve;
  let change;
  const preference = createLiquidGlassPreference({
    supported: true,
    read: () => new Promise(done => { resolve = done; }),
    listen: listener => { change = listener; },
  });
  const initialization = preference.initialize();
  await Promise.resolve();
  change(true);
  resolve(false);
  await initialization;
  assert.equal(preference.getSnapshot(), false);
  change(false);
  assert.equal(preference.getSnapshot(), true);
});

test('unsupported devices and a failed preference read keep the accessible solid surface', async () => {
  let calls = 0;
  const unsupported = createLiquidGlassPreference({
    supported: false,
    read: async () => { calls++; return false; },
    listen: () => { calls++; },
  });
  await unsupported.initialize();
  assert.equal(unsupported.getSnapshot(), false);
  assert.equal(calls, 0);
  const unavailable = createLiquidGlassPreference({
    supported: true,
    read: async () => { throw new Error('No preference'); },
    listen: () => {},
  });
  await unavailable.initialize();
  assert.equal(unavailable.getSnapshot(), false);
});

test('native glass renders from the resolved snapshot with no transition-driven material swap', () => {
  const read = path => readFileSync(new URL('../' + path, import.meta.url), 'utf8');
  const glass = read('components/effects/glass-surface.tsx');
  const layout = read('app/_layout.tsx');
  const filter = read('components/details/stream-filter-actions.tsx');
  const button = read('components/ui/button.tsx');
  const detail = read('components/details/media-detail-screen.tsx');
  const page = read('components/details/stream-page-transition.tsx');
  assert.match(glass, /createLiquidGlassPreference\(\{/);
  assert.match(glass, /useSyncExternalStore\(/);
  assert.match(glass, /glassEffectStyle="regular"/);
  assert.match(layout, /initializeLiquidGlassPreference\(\)/);
  for (const source of [glass, filter, page, detail]) {
    assert.doesNotMatch(source, /GlassMaterialProvider|glassReady|detailGlassReady|TransitionGlassView/);
  }
  assert.match(filter, /opacity: nativeGlass \? 1 : visibility.get\(\)/);
  assert.match(filter, /overflow: nativeGlass && extent.get\(\) >= 1 \? 'visible' : 'hidden'/);
  assert.match(button, /inert && !nativePressFeedback && 'opacity-50'/);
});

test('accessibility fallbacks preserve selected and primary tints', () => {
  const glass = readFileSync(new URL('../components/effects/glass-surface.tsx', import.meta.url), 'utf8');
  const button = readFileSync(new URL('../components/ui/glass-button.tsx', import.meta.url), 'utf8');
  assert.match(glass, /backgroundColor: theme.card, borderColor: theme.border, borderWidth: StyleSheet.hairlineWidth \}, style, fallbackStyle/);
  assert.match(button, /fallbackStyle=\{\{ backgroundColor: glassTintColor \?\? theme.secondary, borderWidth: 0 \}\}>\s*<Button/);
});

test('native glass buttons do not apply a second active material or dim their native host', () => {
  const button = readFileSync(new URL('../components/ui/glass-button.tsx', import.meta.url), 'utf8');
  const root = readFileSync(new URL('../app/_layout.tsx', import.meta.url), 'utf8');
  assert.match(button, /nativeGlass \? className\?\.split\(\/\\s\+\/\).filter\(token => !token.includes\('active:'\)\)/);
  assert.match(button, /className=\{cn\(materialClassName, 'p-0'\)\}/);
  assert.match(root, /<GlassAvailabilityProvider>[\s\S]*?<ThemeProvider/);
});
