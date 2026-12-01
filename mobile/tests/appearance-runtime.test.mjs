import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { tmpdir } from 'node:os';
import { createRequire } from 'node:module';
import { test } from 'node:test';
import { runInNewContext } from 'node:vm';
import { createAppearancePreference } from '../lib/appearance-preference.ts';

const require = createRequire(import.meta.url);
const entry = require.resolve('react-native-css-interop/dist/runtime/native/appearance-observables');
const runtimeRequire = createRequire(entry);

// Execute the actual installed NativeWind native runtime with a controllable
// React Native Appearance emitter, using its production (not test) path.
function createRuntime(initial = 'light') {
  let nativeScheme = initial;
  let systemScheme = initial;
  let appearanceListener;
  let appStateListener;
  const requests = [];
  const native = {
    Appearance: {
      getColorScheme: () => nativeScheme,
      setColorScheme(value) {
        requests.push(value);
        nativeScheme = value === 'unspecified' ? systemScheme : value;
      },
      addChangeListener(listener) {
        appearanceListener = listener;
        return { remove() {} };
      },
    },
    AppState: {
      currentState: 'active',
      addEventListener(_name, listener) {
        appStateListener = listener;
        return { remove() {} };
      },
    },
    Platform: { constants: { reactNativeVersion: { minor: 85 } } },
    AccessibilityInfo: { isReduceMotionEnabled: () => undefined, addEventListener() {} },
  };
  const exports = {};
  runInNewContext(readFileSync(entry, 'utf8'), {
    exports,
    require: name => name === 'react-native' ? native : runtimeRequire(name),
    process: { env: { NODE_ENV: 'production' } },
  }, { filename: entry });
  return {
    ...exports,
    requests,
    nativeAppearance(scheme) {
      nativeScheme = scheme;
      appearanceListener({ colorScheme: scheme });
    },
    foreground(scheme) {
      nativeScheme = scheme;
      appStateListener('active');
    },
    setSystem(scheme) { systemScheme = scheme; },
  };
}

test('explicit dark mode survives conflicting native traits and app resume in a light OS', () => {
  const runtime = createRuntime();
  const background = runtime.cssVariableObservable({ light: '#fff', dark: '#0a0a0a' });
  runtime.colorScheme.set('dark');
  runtime.nativeAppearance('dark');
  assert.equal(background.get(), '#0a0a0a');
  for (const notify of [runtime.nativeAppearance, runtime.foreground]) {
    notify('light');
    assert.equal(runtime.colorScheme.get(), 'dark', 'A native light trait must not replace explicit dark mode');
    assert.equal(background.get(), '#0a0a0a');
  }
  assert.deepEqual(runtime.requests, ['dark']);
});

test('explicit light mode survives a dark native trait, and System releases the override', () => {
  const runtime = createRuntime('dark');
  const ink = runtime.cssVariableObservable({ light: '#000', dark: '#fff' });
  runtime.colorScheme.set('light');
  assert.equal(runtime.colorScheme.get(), 'light', 'Apply the choice before waiting for native events');
  runtime.nativeAppearance('dark');
  assert.equal(ink.get(), '#000');

  runtime.colorScheme.set('system');
  assert.equal(runtime.colorScheme.get(), 'dark');
  assert.deepEqual(runtime.requests, ['light', 'unspecified']);
  runtime.setSystem('light');
  runtime.nativeAppearance('light');
  assert.equal(ink.get(), '#000');
  runtime.foreground('dark');
  assert.equal(ink.get(), '#fff');
});

test('restoring a stored dark choice does not wait for native trait notifications', async () => {
  const runtime = createRuntime();
  const appearance = createAppearancePreference({
    getItem: async () => 'dark',
    setItem: async () => {},
  }, runtime.colorScheme.set);
  await appearance.hydrate();
  assert.equal(appearance.getSnapshot(), 'dark');
  assert.equal(runtime.colorScheme.get(), 'dark');
  runtime.nativeAppearance('light');
  assert.equal(runtime.colorScheme.get(), 'dark');
});

test('the patch is reapplied on clean installs and does not silently patch new upstream versions', () => {
  const { patchNativeWindAppearance, interopVersion, edits } = require('../scripts/patch-nativewind-appearance.cjs');
  const installed = dirname(require.resolve('react-native-css-interop/package.json'));
  const root = mkdtempSync(join(tmpdir(), 'navigator-appearance-patch-'));
  try {
    writeFileSync(join(root, 'package.json'), JSON.stringify({ version: interopVersion }));
    for (const { path, before, after } of edits) {
      const source = readFileSync(join(installed, path), 'utf8');
      assert.ok(source.includes(after), `The installed runtime must include the fix: ${path}`);
      mkdirSync(dirname(join(root, path)), { recursive: true });
      writeFileSync(join(root, path), source.replace(after, before));
    }
    patchNativeWindAppearance(root);
    patchNativeWindAppearance(root);
    for (const { path } of edits) {
      assert.equal(readFileSync(join(root, path), 'utf8'), readFileSync(join(installed, path), 'utf8'));
    }
    writeFileSync(join(root, 'package.json'), JSON.stringify({ version: '0.2.8' }));
    assert.throws(() => patchNativeWindAppearance(root), /expects 0.2.7/);
    assert.match(require('../package.json').scripts.postinstall, /node scripts\/patch-nativewind-appearance\.cjs/);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

test('native tabs inherit the system style only when System is selected', () => {
  const tabs = readFileSync(new URL('../app/(tabs)/_layout.tsx', import.meta.url), 'utf8');
  assert.match(tabs, /unstable_nativeProps=\{\{ colorScheme: appearance === 'system' \? 'inherit' : appearance \}\}/);
  assert.match(tabs, /tintColor=\{theme.foreground\}/);
});
