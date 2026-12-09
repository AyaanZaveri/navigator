import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const read = path => readFileSync(new URL(`../${path}`, import.meta.url), 'utf8');

test('the store build hides the add-on metadata switch', () => {
  const source = read('components/settings/metadata-settings.tsx');
  assert.match(source, /\{!isStoreBuild && <View className="gap-1">\s*<Host[^>]*>\s*<Switch label="Prefer add-on metadata"/);
});

test('a released store build hides the developer screens', () => {
  const source = read('app/(tabs)/settings.tsx');
  assert.match(source, /\{\(!isStoreBuild \|\| __DEV__\) && <>\s*<Button testID="open-design-system"[\s\S]*?testID="open-playback-lab"[\s\S]*?<\/>\}/);
});
