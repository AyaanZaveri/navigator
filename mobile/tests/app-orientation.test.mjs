import assert from 'node:assert/strict';
import test from 'node:test';
import { appOrientationFor } from '../lib/app-orientation-policy.ts';

test('phones stay in portrait and tablets keep every orientation', () => {
  assert.equal(appOrientationFor('ios', false, 402), 'portrait_up');
  assert.equal(appOrientationFor('ios', true, 744), 'default');
  assert.equal(appOrientationFor('android', false, 412), 'portrait_up');
  assert.equal(appOrientationFor('android', false, 600), 'default');
  assert.equal(appOrientationFor('web', false, 390), 'default');
});
