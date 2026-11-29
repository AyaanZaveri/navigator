import assert from 'node:assert/strict';
import { test } from 'node:test';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

test('carousel metrics parse both Android frame timeline header formats', () => {
  const script = fileURLToPath(new URL('../scripts/measure-android-carousel.py', import.meta.url));
  const result = spawnSync('python3', ['-B', '-c', `
import importlib.util, sys
spec = importlib.util.spec_from_file_location('carousel_metrics', sys.argv[1])
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
for column, identifier in [('', ''), ('FrameTimelineVsyncId,', '43725,')]:
    raw = f'''Total frames rendered: 2
Janky frames: 1 (50.00%)
---PROFILEDATA---
Flags,{column}IntendedVsync,FrameDeadline,FrameCompleted,
0,{identifier}1000000000,1016666667,1015000000,
0,{identifier}1100000000,1116666667,1170000000,
---PROFILEDATA---'''
    metrics = module.frame_metrics(raw)
    assert metrics['profile_frames'] == 2, metrics
    assert metrics['profile_late_frames'] == 1, metrics
    assert metrics['profile_max_ms'] == 70, metrics
    assert metrics['profile_over_50ms'] == 1, metrics
`, script], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr);
});
