import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

const require = createRequire(import.meta.url);
const plugin = require('../plugins/with-media-server-network.js');
const project = fileURLToPath(new URL('../', import.meta.url));

/** Reads the app config in a fresh process, so each run sees its own environment. */
function appConfig(env = {}) {
  const script = "const { getConfig } = require('@expo/config'); process.stdout.write(JSON.stringify(getConfig(process.cwd()).exp));";
  return JSON.parse(execFileSync(process.execPath, ['-e', script], { cwd: project, env: { ...process.env, NAVIGATOR_DISTRIBUTION: '', ...env } }).toString());
}

test('iOS allows plain HTTP servers with the one key iOS does not override', () => {
  // NSAllowsLocalNetworking or NSAllowsArbitraryLoadsForMedia would make iOS ignore this key.
  assert.deepEqual(plugin.mediaServerTransportSecurity(), { NSAllowsArbitraryLoads: true });
  assert.match(plugin.localNetworkUsage, /Jellyfin/);
});

test('Android allows cleartext through a network security config', () => {
  assert.match(plugin.networkPolicy, /<base-config cleartextTrafficPermitted="true">/);
  assert.match(plugin.networkPolicy, /<certificates src="system" \/>/);
});

test('every build includes the plugin, and only NAVIGATOR_DISTRIBUTION=full keeps Stremio', () => {
  const store = appConfig();
  assert.ok(store.plugins.includes('./plugins/with-media-server-network'));
  assert.equal(store.extra.distribution, 'store');
  assert.equal(appConfig({ NAVIGATOR_DISTRIBUTION: 'full' }).extra.distribution, 'full');
  assert.equal(appConfig({ NAVIGATOR_DISTRIBUTION: 'appstore' }).extra.distribution, 'store');
});
