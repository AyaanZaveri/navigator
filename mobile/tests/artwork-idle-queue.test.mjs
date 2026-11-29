import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { createArtworkIdleQueue } from '../lib/artwork-idle-queue.ts';

test('artwork decoding executes one task per idle callback and skips aborted work', async () => {
  const callbacks = [];
  const run = createArtworkIdleQueue(callback => callbacks.push(callback));
  const completed = [];
  const abort = new AbortController();
  const jobs = [run(() => completed.push(1)), run(() => completed.push(2), abort.signal), run(() => completed.push(3))];
  assert.equal(callbacks.length, 1);
  assert.deepEqual(completed, []);
  abort.abort();
  callbacks.shift()();
  assert.deepEqual(completed, [1]);
  assert.equal(callbacks.length, 1);
  callbacks.shift()();
  await Promise.all(jobs);
  assert.deepEqual(completed, [1, 3]);
  assert.equal(callbacks.length, 0);
});

test('Android warming uses bounded native decodes and the original source stays available', () => {
  const warm = readFileSync(new URL('../lib/artwork-prefetch.ts', import.meta.url), 'utf8');
  const prefetch = readFileSync(new URL('../lib/episode-artwork-prefetch.ts', import.meta.url), 'utf8');
  const title = readFileSync(new URL('../lib/title-cache.ts', import.meta.url), 'utf8');
  assert.match(warm, /if \(Platform.OS === 'android'\)/);
  assert.match(warm, /Image.loadAsync\(\{ uri \}, \{ maxWidth: 64, maxHeight: 64 \}\)/);
  assert.match(warm, /image.release\(\)/);
  assert.match(warm, /return Image.prefetch\(uri, 'disk'\)/);
  assert.match(title, /warmArtworkSource\(uri\)/);
  assert.match(prefetch, /Platform.OS === 'android' \? 2 : 6/);
  assert.match(prefetch, /if \(active\(\)\) await client.prefetchQuery/);
});
