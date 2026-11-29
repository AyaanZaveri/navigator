import assert from 'node:assert/strict';
import { test } from 'node:test';
import { copyFileSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import { runInNewContext } from 'node:vm';
import { transformFileSync } from '@babel/core';

const root = fileURLToPath(new URL('..', import.meta.url));
const probe = join(root, 'scripts/carousel-frame-probe.py');
const hook = join(root, 'components/home/use-hero-carousel.ts');

test('carousel UI frame probe compiles into a worklet and records positive timestamp gaps only', t => {
  const temp = mkdtempSync(join(tmpdir(), 'navigator-carousel-probe-'));
  t.after(() => rmSync(temp, { recursive: true, force: true }));
  const copy = join(temp, 'use-hero-carousel.ts');
  copyFileSync(hook, copy);
  const result = spawnSync('python3', [probe, '--diagnostics', copy], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr);
  const { ast } = transformFileSync(copy, { cwd: root, caller: { name: 'metro', platform: 'ios', isDev: true }, ast: true, code: false });
  const codes = ast.program.body
    .filter(node => node.type === 'VariableDeclaration')
    .flatMap(node => node.declarations)
    .filter(node => node.init?.type === 'ObjectExpression')
    .flatMap(node => node.init.properties)
    .filter(node => node.type === 'ObjectProperty' && node.key.name === 'code' && node.value.type === 'StringLiteral')
    .map(node => node.value.value);
  const code = codes.find(code => code.includes('value.intervals.push'));
  assert.ok(code);
  assert.ok(codes.some(code => code.includes('reportCarouselGestureStart')));
  assert.ok(codes.some(code => code.includes('reportCarouselGestureRelease')));
  const frame = runInNewContext(`(${code})`);
  const state = { startAt: 1, releaseAt: 0, lastFrame: -1, intervals: [] };
  const worklet = frame.bind({ __closure: { probe: { get: () => state, modify: cb => cb(state) } } });
  for (const timestamp of [100, 116, 116, 115, 149, 209]) worklet({ timestamp });
  assert.deepEqual(state.intervals, [16, 33, 60]);
  state.startAt = 0;
  worklet({ timestamp: 260 });
  assert.deepEqual(state.intervals, [16, 33, 60]);
});

test('common frame callback metrics pair the release and subsequent React commit', () => {
  const result = spawnSync('python3', ['-B', '-c', `
import importlib.util, sys
spec = importlib.util.spec_from_file_location('probe', sys.argv[1])
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
log = ''' LOG NAVIGATOR_CAROUSEL_UI_PROBE {"index":1,"startAt":1795976833597,"releaseAt":1795976833700,"finishAt":1795976834000,"intervals":[16,33,60]}
LOG NAVIGATOR_CAROUSEL_COMMIT 1 1795976834005
'''
row, = module.probes(log)
metrics = module.metrics(row, module.react_commits(log))
assert metrics['ui_callback_samples'] == 3, metrics
assert metrics['ui_callback_median_ms'] == 33, metrics
assert metrics['ui_callback_over_25ms'] == 2, metrics
assert metrics['ui_callback_over_50ms'] == 1, metrics
assert metrics['release_to_ui_finish_ms'] == 300, metrics
assert metrics['release_to_react_commit_ms'] == 305, metrics
`, probe], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr);
});

test('failed iOS carousel swipe preserves actual selection and excludes invalid timing', () => {
  const script = join(root, 'scripts/measure-ios-carousel.py');
  const result = spawnSync('python3', ['-B', '-c', `
import importlib.util, json, pathlib, sys, tempfile
spec = importlib.util.spec_from_file_location('harness', sys.argv[1])
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
with tempfile.TemporaryDirectory() as temp:
    root = pathlib.Path(temp)
    folder = root / 'swipe' / 'screen-hierarchy'
    folder.mkdir(parents=True)
    (folder / 'step-assertion.json').write_text(json.dumps({'children':[{'attributes':{'resource-id':'hero-current-1'}}]}))
    observed = module.selected_index_from_hierarchy(root)
    assert observed == 1, observed
    log = 'LOG NAVIGATOR_CAROUSEL_GESTURE_START 1795976833597\\nLOG NAVIGATOR_CAROUSEL_GESTURE_RELEASE {"startAt":1795976833597,"releaseAt":1795976833700,"snap":1,"ready":false}'
    row = module.trial_result('forward', 1, 2, 300, log, 'failed', observed)
    assert row['actual_slide'] == 1 and not row['selection_verified'] and not row['timing_complete'], row
    assert row['gesture_start_count'] == 1 and not row['gesture_releases'][0]['ready'], row
    row = module.trial_result('forward', 1, 2, 300, '', 'failed', 3)
    assert row['actual_slide'] == 3 and not row['selection_verified'], row
    row = module.trial_result('forward', 1, 2, 300, '', 'passed', 2)
    assert row['actual_slide'] == 2 and row['selection_verified'] and not row['timing_complete'], row
    log = '''LOG NAVIGATOR_CAROUSEL_UI_PROBE {"index":2,"startAt":1795976833597,"releaseAt":1795976833700,"finishAt":1795976834000,"intervals":[16,33,60]}
LOG NAVIGATOR_CAROUSEL_COMMIT 2 1795976834005'''
    row = module.trial_result('forward', 1, 2, 300, log, 'passed', 2)
    assert row['actual_slide'] == 2 and row['selection_verified'] and row['timing_complete'], row
    assert row['release_to_react_commit_ms'] == 305, row
`, script], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr);
});
