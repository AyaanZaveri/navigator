import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

const root = fileURLToPath(new URL('..', import.meta.url));

test('Android catalog scrub dismisses only the specific immersive tutorial before finding a visible timeline', t => {
  const temp = mkdtempSync(join(tmpdir(), 'navigator-catalog-timeline-'));
  t.after(() => rmSync(temp, { recursive: true, force: true }));
  const path = join(temp, 'hierarchy.xml');
  const action = nodes => {
    writeFileSync(path, `<hierarchy>${nodes}</hierarchy>`);
    return spawnSync('python3', ['-B', join(root, 'scripts/catalog-timeline-action.py'), path], { encoding: 'utf8' });
  };
  const ok = '<node resource-id="android:id/ok" bounds="[1072,291][1195,375]"/>';
  const prompt = '<node resource-id="android:id/immersive_cling_title" text="Viewing full screen"/>';
  const timeline = '<node resource-id="app.navigator.mobile:id/catalog-player-timeline" bounds="[40,200][540,240]"/>';
  assert.equal(action(prompt + ok + timeline).stdout.trim(), 'dismiss 1133 333');
  assert.equal(action(timeline).stdout.trim(), 'scrub 140 430 220');
  assert.equal(action(ok).status, 1, 'Unrelated system buttons must not be tapped');
  assert.equal(action(prompt + timeline).status, 1, 'Do not swipe behind an immersive overlay');
  assert.equal(action('<node resource-id="catalog-player-timeline" bounds="[0,0][0,0]"/>').status, 1);
});

test('iOS playback CI retries readiness rather than replaying failed media cases', () => {
  const script = readFileSync(join(root, 'scripts/test-native-playback.sh'), 'utf8');
  const open = script.slice(script.indexOf('open_ios_lab()'), script.indexOf('run_case()'));
  assert.match(open, /for attempt in 1 2 3/);
  assert.match(open, /simctl openurl[^\n]*playback-lab/);
  assert.match(open, /TARGET_ID=playback-lab/);
  assert.match(open, /tests\/capture-ready\.yaml/);
  assert.match(script, /if ! open_ios_lab "\$destination"; then\s*result=1\s*return/);
  assert.match(script, /"tests\/playback\/\$flow\.yaml" \| tee/);
});
