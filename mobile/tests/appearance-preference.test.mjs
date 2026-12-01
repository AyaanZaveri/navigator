import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { createAppearancePreference } from '../lib/appearance-preference.ts';
import { createHapticPreference } from '../lib/haptic-preference.ts';

function memoryStorage() {
  const values = new Map();
  return {
    getItem: async key => values.get(key) ?? null,
    setItem: async (key, value) => { values.set(key, value); },
  };
}

test('explicit theme and haptics survive a fresh app startup', async () => {
  const storage = memoryStorage();
  const appearance = createAppearancePreference(storage, () => {});
  const haptics = createHapticPreference(storage);
  await Promise.all([appearance.hydrate(), haptics.hydrate()]);
  await Promise.all([appearance.setAppearance('dark'), haptics.setEnabled(false)]);

  const applied = [];
  const reopened = createAppearancePreference(storage, value => applied.push(value));
  const reopenedHaptics = createHapticPreference(storage);
  await Promise.all([reopened.hydrate(), reopenedHaptics.hydrate()]);
  assert.equal(reopened.getSnapshot(), 'dark');
  assert.deepEqual(applied, ['dark']);
  assert.equal(reopenedHaptics.getSnapshot(), false);

  await reopened.setAppearance('light');
  const light = createAppearancePreference(storage, value => applied.push(value));
  await light.hydrate();
  assert.equal(light.getSnapshot(), 'light');

  await light.setAppearance('system');
  const followsSystem = createAppearancePreference(storage, value => applied.push(value));
  await followsSystem.hydrate();
  assert.equal(followsSystem.getSnapshot(), 'system');
  assert.equal(applied.at(-1), 'system', 'Restore automatic appearance, not the system color at save time');
});

test('missing, invalid, or unreadable appearance preferences follow the system', async () => {
  for (const getItem of [async () => null, async () => 'invalid', async () => { throw Error('Unavailable'); }]) {
    const applied = [];
    const preference = createAppearancePreference({ getItem, setItem: async () => {} }, value => applied.push(value));
    await preference.hydrate();
    assert.equal(preference.getSnapshot(), 'system');
    assert.deepEqual(applied, ['system']);
  }
});

test('the latest selection wins even if startup restoration is still pending', async () => {
  let finish;
  const writes = [];
  const applied = [];
  const preference = createAppearancePreference({
    getItem: () => new Promise(resolve => { finish = resolve; }),
    setItem: async (_, value) => { writes.push(value); },
  }, value => applied.push(value));
  const hydration = preference.hydrate();
  const changes = [];
  const unsubscribe = preference.subscribe(() => changes.push(preference.getSnapshot()));
  const first = preference.setAppearance('dark');
  const second = preference.setAppearance('light');
  finish('system');
  await Promise.all([first, second, hydration]);
  assert.deepEqual(changes, ['dark', 'light']);
  assert.deepEqual(writes, ['dark', 'light']);
  assert.equal(preference.getSnapshot(), 'light');
  assert.equal(applied.at(-1), 'light');
  unsubscribe();
});

test('a storage write failure keeps the live selection and does not block later saves', async () => {
  const applied = [];
  let attempt = 0;
  const preference = createAppearancePreference({
    getItem: async () => null,
    setItem: async () => { if (++attempt === 1) throw Error('Unavailable'); },
  }, value => applied.push(value));
  await preference.setAppearance('dark');
  assert.equal(preference.getSnapshot(), 'dark');
  await preference.setAppearance('light');
  assert.equal(attempt, 2);
  assert.deepEqual(applied, ['dark', 'light']);
});

test('startup waits for both preferences and both appearance controls use the shared store', () => {
  const read = path => readFileSync(new URL(path, import.meta.url), 'utf8');
  const root = read('../app/_layout.tsx');
  assert.match(root, /const startupReady = Promise\.all\(\[startupCache, initializeAppearancePreference\(\), initializeHapticsPreference\(\), initializeLiquidGlassPreference\(\)\]\)/);
  assert.match(root, /startupReady\.then\(\(\) => \{[\s\S]*?setCacheReady\(true\)/);
  assert.match(root, /if \(!loaded \|\| !cacheReady\) return null;/);
  for (const path of ['../app/(tabs)/settings.tsx', '../app/design-system.tsx']) {
    const screen = read(path);
    assert.match(screen, /const appearance = useAppearancePreference\(\)/);
    assert.match(screen, /setAppearancePreference\(mode\)/);
    assert.match(screen, /selected: appearance === mode/);
    assert.match(screen, /useHapticsPreference\(\)/);
    assert.match(screen, /setHapticsEnabled\(/);
  }
});
