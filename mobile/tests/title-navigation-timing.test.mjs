import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

const mobile = fileURLToPath(new URL('../', import.meta.url));
const script = join(mobile, 'scripts/measure-title-navigation.py');

test('preview-only timing instrumentation matches every live title navigation entry point', () => {
  const root = mkdtempSync(join(tmpdir(), 'navigator-title-timing-'));
  try {
    const files = ['components/media/media-card.tsx', 'components/home/continue-watching.tsx', 'components/home/home-hero.tsx', 'app/(tabs)/index.tsx', 'components/details/media-detail-route.tsx', 'components/details/media-detail-screen.tsx'];
    for (const file of files) {
      mkdirSync(dirname(join(root, file)), { recursive: true });
      copyFileSync(join(mobile, file), join(root, file));
    }
    execFileSync('python3', [script, 'instrument', '--root', root], { env: { ...process.env, GITHUB_ACTIONS: 'true' } });
    for (const file of files) assert.match(readFileSync(join(root, file), 'utf8'), /NAVIGATOR_TITLE_NAV/);
    for (const file of files) assert.doesNotMatch(readFileSync(join(mobile, file), 'utf8'), /NAVIGATOR_TITLE_NAV/);
  } finally { rmSync(root, { recursive: true, force: true }); }
});

test('timing reports distinguish arrival from content layout and retain incomplete samples', () => {
  const root = mkdtempSync(join(tmpdir(), 'navigator-title-timing-'));
  try {
    const log = join(root, 'metro.log'), output = join(root, 'timing.json');
    writeFileSync(log, `LOG NAVIGATOR_TITLE_NAV press movie:tt1 1796000000000 poster\nLOG NAVIGATOR_TITLE_NAV arrival movie:tt1 1796000000040 layout\nLOG NAVIGATOR_TITLE_NAV detail movie:tt1 1796000000130 layout\nLOG NAVIGATOR_TITLE_NAV press series:tt2 1796000001000 hero\nLOG NAVIGATOR_TITLE_NAV arrival series:tt2 1796000001060 layout\nLOG NAVIGATOR_TITLE_NAV detail series:tt2 1796000001240 layout\nLOG NAVIGATOR_TITLE_NAV press movie:tt3 1796000002000 poster\n`);
    execFileSync('python3', [script, 'report', log, output]);
    const result = JSON.parse(readFileSync(output, 'utf8'));
    assert.equal(result.sample_count, 2);
    assert.equal(result.arrival_median_ms, 50);
    assert.equal(result.detail_median_ms, 185);
    assert.equal(result.samples[2].detail_ms, null);
    assert.match(result.measurement, /not first presented frame/);
  } finally { rmSync(root, { recursive: true, force: true }); }
});


test('layout callbacks from one native commit can arrive in either order', () => {
  const root = mkdtempSync(join(tmpdir(), 'navigator-title-timing-order-'));
  try {
    const log = join(root, 'metro.log'), output = join(root, 'timing.json');
    writeFileSync(log, `LOG NAVIGATOR_TITLE_NAV press movie:tt1 1796000000000 poster\nLOG NAVIGATOR_TITLE_NAV detail movie:tt1 1796000000040 layout\nLOG NAVIGATOR_TITLE_NAV arrival movie:tt1 1796000000041 layout\n`);
    execFileSync('python3', [script, 'report', log, output]);
    const result = JSON.parse(readFileSync(output, 'utf8'));
    assert.equal(result.sample_count, 1);
    assert.equal(result.arrival_median_ms, 41);
    assert.equal(result.detail_median_ms, 40);
  } finally { rmSync(root, { recursive: true, force: true }); }
});
