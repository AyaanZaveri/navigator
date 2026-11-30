import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import { decode } from 'jpeg-js';

const load = name => readFileSync(new URL(name, import.meta.url), 'utf8');

test('the benchmark fixture is a bounded local JPEG pair from the same scene', () => {
  const fixture = JSON.parse(load('../assets/artwork-benchmark/fixture.json'));
  const source = decode(Buffer.from(fixture.scene, 'base64'), { maxResolutionInMP: 1, maxMemoryUsageInMB: 32, useTArray: true });
  const sample = decode(Buffer.from(fixture['scene-sample'], 'base64'), { maxResolutionInMP: 0.25, maxMemoryUsageInMB: 24, useTArray: true });
  assert.deepEqual([source.width, source.height], [1280, 720]);
  assert.deepEqual([sample.width, sample.height], [300, 169]);
  assert.ok(Buffer.from(fixture['scene-sample'], 'base64').length < 256 * 1024);
  // The two files have corresponding broad features and lower-edge colors.
  for (const [x, y] of [[.1, .2], [.8, .65], [.2, .4], [.6, .95]]) {
    const pixel = image => image.data.subarray((Math.floor(y * image.height) * image.width + Math.floor(x * image.width)) * 4, (Math.floor(y * image.height) * image.width + Math.floor(x * image.width)) * 4 + 3);
    assert.ok(pixel(source).every((value, i) => Math.abs(value - pixel(sample)[i]) < 36), `Corresponding fixture colors must match at ${x}, ${y}`);
  }
});

test('benchmark validator rejects missing samples, fallback native results and false cache hits', () => {
  const script = fileURLToPath(new URL('../scripts/benchmark-artwork.py', import.meta.url));
  const result = spawnSync('python3', ['-B', '-c', `
import copy, importlib.util, pathlib, sys
spec = importlib.util.spec_from_file_location('benchmark', sys.argv[1]); module = importlib.util.module_from_spec(spec); spec.loader.exec_module(module)
profiles = [{'id': name, 'width': 272, 'height': 258, 'imageEnd': .593} for name in sorted(module.PROFILES)]
rows = [[profile, mode, i, 20 + i, 10, None if mode == 'current-cold' else 5, None if mode == 'current-cold' else mode == 'native-cached'] for profile in sorted(module.PROFILES) for mode in sorted(module.MODES) for i in range(module.REPETITIONS)]
report = {'version': 1, 'status': 'completed', 'platform': 'android', 'density': 2, 'repetitions': module.REPETITIONS, 'profiles': profiles, 'rows': rows}
validated = module.validate(report, 'android')
summary = module.summarize(validated)
assert summary['profiles']['episode']['modes']['current-cold']['median_ms'] == 22
assert summary['profiles']['episode']['modes']['native-cold']['p95_ms'] == 24
for mutate in [lambda copy: copy['rows'].pop(), lambda copy: copy['rows'].append(copy['rows'][0]), lambda copy: next(row for row in copy['rows'] if row[1] == 'native-cold').__setitem__(6, True), lambda copy: next(row for row in copy['rows'] if row[1] == 'native-cold').__setitem__(5, None), lambda copy: next(row for row in copy['rows'] if row[1] == 'native-cached').__setitem__(6, False), lambda copy: copy.__setitem__('status', 'failed')]:
    changed = copy.deepcopy(report); mutate(changed)
    try: module.validate(changed, 'android')
    except ValueError: pass
    else: raise AssertionError('Invalid evidence passed validation')
xml = '<hierarchy><node content-desc="NAVIGATOR_ARTWORK_BENCHMARK:{&quot;status&quot;:&quot;completed&quot;}" /></hierarchy>'
assert module.report_from_android_tree(xml) == {'status':'completed'}
`, script], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || result.stdout);
});

test('release workflow runs the paired benchmark without skipping existing interaction suites', () => {
  const workflow = load('../../.github/workflows/mobile-expo.yml');
  assert.match(workflow, /benchmark-artwork\.py --platform android/);
  assert.match(workflow, /benchmark-artwork\.py --platform ios/);
  assert.match(workflow, /for family in iPhone iPad/);
  assert.match(workflow, /steps\.android_artwork_benchmark\.outcome == 'failure'/);
  assert.match(workflow, /steps\.ios_artwork_benchmark\.outcome == 'failure'/);
  assert.match(workflow, /Android component and interaction tests/);
  assert.match(workflow, /iPhone and iPad component and interaction tests/);
});
