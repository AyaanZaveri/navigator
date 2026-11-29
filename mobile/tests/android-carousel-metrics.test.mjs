import assert from 'node:assert/strict';
import { test } from 'node:test';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { readFileSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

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
    assert metrics['rendered_frame_gaps_ms'] == [100], metrics
    assert metrics['rendered_frame_gaps_over_50ms'] == 1, metrics
`, script], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr);
});

test('Android interaction benchmark locates actual rail and scroll landmarks', () => {
  const script = fileURLToPath(new URL('../scripts/measure-android-carousel.py', import.meta.url));
  const result = spawnSync('python3', ['-B', '-c', `
import importlib.util, sys
spec = importlib.util.spec_from_file_location('carousel_metrics', sys.argv[1])
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
xml = '''<hierarchy>
<node resource-id="app.navigator.mobile:id/home-scroll" bounds="[0,0][720,1418]">
<node resource-id="home-hero" bounds="[0,0][720,965]"/>
<node resource-id="hero-primary" bounds="[248,755][472,839]"/>
<node resource-id="hero-slide-0" bounds="[235,860][277,937]"/>
<node resource-id="hero-slide-1" bounds="[277,860][319,937]"/>
<node resource-id="catalog-cinemeta-movie" bounds="[0,979][720,1418]"/>
<node resource-id="catalog-ci-scroll-2-cinemeta-movie" bounds="[0,0][0,0]"/>
</node></hierarchy>'''
position = module.screen_position(xml)
assert position['hero'] == (0, 0, 720, 965), position
assert module.dot_centers(position, 2) == {0:(256,898), 1:(298,898)}
assert list(position['catalogs']) == ['catalog-cinemeta-movie'], position
up = module.vertical_gesture(position['viewport'], 1)
down = module.vertical_gesture(position['viewport'], -1)
assert up[0] == up[2] and up[1] > up[3], up
assert up[:2] == down[2:4] and up[2:4] == down[:2], (up, down)
below = module.screen_position(xml.replace('[0,0][720,965]', '[0,0][0,0]'))
assert below['hero'] is None
`, script], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr);
});

test('CI catalog instrumentation expands short live catalogs without changing featured data', t => {
  const script = fileURLToPath(new URL('../scripts/measure-android-carousel.py', import.meta.url));
  const source = fileURLToPath(new URL('../lib/home-api.ts', import.meta.url));
  const temp = mkdtempSync(join(tmpdir(), 'navigator-carousel-catalog-'));
  t.after(() => rmSync(temp, { recursive: true, force: true }));
  const copy = join(temp, 'home-api.ts');
  writeFileSync(copy, readFileSync(source));
  const result = spawnSync('python3', ['-B', script, '--instrument-catalog', copy], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr);
  const patched = readFileSync(copy, 'utf8');
  assert.match(patched, /Math\.max\(6, catalogRows\.length\)/);
  assert.match(patched, /featured: selectCinemetaFeatured\(sections, today\), sections: fixtureRows/);
  assert.match(patched, /ci-scroll-\$\{index\}-\$\{section\.key\}/);
});
