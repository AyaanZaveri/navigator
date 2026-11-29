import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

test('Expo Router and the player use one native screen registration', () => {
  const lock = JSON.parse(readFileSync(new URL('../package-lock.json', import.meta.url), 'utf8'));
  const screenPackages = Object.keys(lock.packages).filter(path => /(?:^|\/)node_modules\/react-native-screens$/.test(path));
  assert.deepEqual(screenPackages, ['node_modules/react-native-screens']);
});
