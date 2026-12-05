import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { test } from 'node:test';

const require = createRequire(import.meta.url);
const { applyAppVariant } = require('../plugins/with-app-variant.js');
const base = () => ({ name: 'Navigator', slug: 'navigator-mobile', scheme: 'navigator-mobile',
  ios: { bundleIdentifier: 'app.navigator.mobile' }, android: { package: 'app.navigator.mobile' } });

test('release and CI builds keep the production identity', () => {
  for (const variant of [undefined, '', 'production']) assert.deepEqual(applyAppVariant(base(), variant), base());
});

test('the development client installs beside the release app', () => {
  const config = applyAppVariant(base(), 'development');
  assert.equal(config.android.package, 'app.navigator.mobile.dev');
  assert.equal(config.ios.bundleIdentifier, 'app.navigator.mobile.dev');
  assert.equal(config.scheme, 'navigator-mobile-dev');
  assert.equal(config.ios.infoPlist.CFBundleDisplayName, 'Navigator Dev');
  // The iOS project and Xcode scheme are named from `name`, and CI builds `-scheme Navigator`.
  assert.equal(config.name, 'Navigator');
  assert.equal(config.slug, 'navigator-mobile');
  assert.throws(() => applyAppVariant(base(), 'preview'), /Unknown APP_VARIANT/);
});

test('local dev scripts and the device dev build select the development variant', () => {
  const { scripts } = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8'));
  for (const name of ['dev', 'android', 'ios', 'dev:client']) assert.match(scripts[name], /^APP_VARIANT=development expo start/);
  const workflow = readFileSync(new URL('../../.github/workflows/mobile-dev-device-builds.yml', import.meta.url), 'utf8');
  assert.match(workflow, /\n  APP_VARIANT: development\n/);
  assert.match(workflow, /package: name='app\.navigator\.mobile\.dev'/);
  // Release packages never set the variant.
  assert.doesNotMatch(readFileSync(new URL('../../.github/workflows/mobile-device-packages.yml', import.meta.url), 'utf8'), /APP_VARIANT/);
});
