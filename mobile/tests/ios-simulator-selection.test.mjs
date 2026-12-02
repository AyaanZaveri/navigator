import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

const script = fileURLToPath(new URL('../scripts/select_ios_simulator.py', import.meta.url));
const runtime = version => `com.apple.CoreSimulator.SimRuntime.iOS-${version}`;
const device = (name, udid, isAvailable = true) => ({ name, udid, isAvailable });
const select = (family, devices, full = false) => spawnSync('python3', ['-B', script, family, ...(full ? ['--json'] : [])], {
  encoding: 'utf8', input: JSON.stringify({ devices }),
});

test('one-screen iOS CI selects the latest available conventional iPhone and leaves iPad coverage unchanged', () => {
  const devices = {
    [runtime('27-0')]: [device('iPhone 18 Pro', 'older-phone'), device('iPad Pro', 'older-pad')],
    [runtime('27-1')]: [device('iPhone Duo', 'dual-display'), device('iPhone 18 Pro', 'new-phone'), device('iPad Pro', 'new-pad')],
    [runtime('26-5')]: [device('iPhone 17 Pro', 'old-phone')],
    [runtime('27-2')]: [device('iPhone 18 Pro', 'unavailable', false)],
  };
  assert.equal(select('iPhone', devices).stdout.trim(), 'new-phone');
  assert.equal(select('iPad', devices).stdout.trim(), 'new-pad');
  const selected = JSON.parse(select('iPhone', devices, true).stdout);
  assert.equal(selected.runtime, runtime('27-1'));
  assert.equal(selected.version, '27.1');
});

test('choose the latest compatible runtime if the newest has only a dual-display phone; fail explicitly if none exist', () => {
  const devices = { [runtime('27-1')]: [device('iPhone Duo', 'dual-display')] };
  assert.notEqual(select('iPhone', devices).status, 0);
  devices[runtime('27-0')] = [device('iPhone 18', 'single-display')];
  assert.equal(select('iPhone', devices).stdout.trim(), 'single-display');
});
