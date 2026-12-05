import assert from 'node:assert/strict';
import { test } from 'node:test';
import { formatTimeLeft } from '../lib/time-left.ts';

test('time left uses hours and minutes, rounded up to whole minutes', () => {
  assert.deepEqual(formatTimeLeft(6120), { label: '1h 42m left', spoken: '1 hour 42 minutes left' });
  assert.deepEqual(formatTimeLeft(1140), { label: '19m left', spoken: '19 minutes left' });
  assert.deepEqual(formatTimeLeft(3600), { label: '1h left', spoken: '1 hour left' });
  assert.deepEqual(formatTimeLeft(3601), { label: '1h 1m left', spoken: '1 hour 1 minute left' });
  assert.deepEqual(formatTimeLeft(59), { label: '1m left', spoken: '1 minute left' });
  assert.deepEqual(formatTimeLeft(-30), { label: '0m left', spoken: '0 minutes left' });
});
