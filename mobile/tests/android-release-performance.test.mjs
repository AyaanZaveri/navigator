import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const script = fileURLToPath(new URL('../scripts/measure-android-release-performance.py', import.meta.url));

test('production browsing performance verifies movement and fixed detail titles', () => {
  const result = spawnSync('python3', ['-B', '-c', `
import importlib.util, sys, xml.etree.ElementTree as ET
spec = importlib.util.spec_from_file_location('perf', sys.argv[1]); perf = importlib.util.module_from_spec(spec); spec.loader.exec_module(perf)
xml = '<hierarchy><node resource-id="app.navigator.mobile:id/title-detail-scroll" bounds="[0,0][720,1500]"/><node resource-id="title-detail-name" content-desc="Inception" bounds="[0,100][700,300]"/></hierarchy>'
anchors = perf.nodes(ET.fromstring(xml)); assert perf.title_marker(xml) == 'Inception'
assert perf.center(anchors['title-detail-scroll']) == (360,750)
x1,y1,x2,y2,duration = perf.swipe(anchors['title-detail-scroll'], 'vertical', 1)
assert x1 == x2 and y1 > y2 and duration == 400
assert perf.verify_move(anchors, {**anchors,'title-detail-name':(0,20,700,220)}, 'title-detail-scroll') == ['title-detail-name']
try: perf.verify_move(anchors, anchors, 'title-detail-scroll')
except RuntimeError: pass
else: raise AssertionError('stationary content accepted')
`, script], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr);
});
