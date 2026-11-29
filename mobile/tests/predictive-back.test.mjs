import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';
import { test } from 'node:test';
import { inlineNativeSources } from '../scripts/inline-native-fingerprint.mjs';
import { completedInteractiveBackCount } from '../scripts/verify-predictive-back-log.mjs';

const require = createRequire(import.meta.url);
const project = fileURLToPath(new URL('..', import.meta.url));
const modulePath = 'native/predictive-back/NavigatorPredictiveBackModule.kt';

test('Android native development fingerprints include the actual inline Kotlin module', async () => {
  const extraSources = await inlineNativeSources(project, 'android');
  assert.ok(extraSources.some(source => source.filePath === modulePath));
  assert.ok(!(await inlineNativeSources(project, 'ios')).some(source => source.filePath === modulePath));
  const { createFingerprintAsync } = require('expo/fingerprint');
  const fingerprint = await createFingerprintAsync(project, { platforms: ['android'], silent: true, extraSources });
  assert.ok(fingerprint.sources.some(source => source.filePath === modulePath && source.hash), 'Kotlin contents must affect the APK cache key');
});

test('Expo discovers the native module and applies the predictive Back manifest setting', async () => {
  const { getConfig } = require('expo/config');
  const { getMirrorStateObject } = require('expo-modules-autolinking/build/inlineModules/inlineModules');
  const { exp } = getConfig(project);
  assert.equal(exp.android.predictiveBackGestureEnabled, true);
  const mirror = await getMirrorStateObject({ appRoot: project, watchedDirectories: exp.experiments.inlineModules.watchedDirectories });
  assert.ok(mirror.kotlinClasses.includes('app.navigator.mobile.navigation.NavigatorPredictiveBackModule'));
});

test('native Back owns window-level animation callbacks and retains ordinary Back fallback', () => {
  const source = readFileSync(new URL(`../${modulePath}`, import.meta.url), 'utf8');
  assert.match(source, /: OnBackAnimationCallback, FragmentManager\.OnBackStackChangedListener/);
  assert.match(source, /dispatcher\.registerOnBackInvokedCallback\(OnBackInvokedDispatcher\.PRIORITY_DEFAULT, this\)/);
  assert.match(source, /override fun onBackProgressed\(backEvent: BackEvent\)/);
  assert.match(source, /preview\?\.move\(backEvent\.progress\)/);
  assert.match(source, /override fun onBackCancelled\(\)/);
  assert.match(source, /if \(toReact\) activity\.onBackPressed\(\) else activity\.onBackPressedDispatcher\.onBackPressed\(\)/);
  assert.doesNotMatch(source, /dispatcher\.addCallback\(/);
});

test('CI requires evidence of an actual outgoing screen transform, not only Back navigation', () => {
  const log = (...events) => events.map(event => `D/NavigatorBack(123): ${event}`).join('\n');
  assert.equal(completedInteractiveBackCount(log('Back preview committed')), 0);
  assert.equal(completedInteractiveBackCount(log('Back preview started', 'Back preview committed')), 0);
  assert.equal(completedInteractiveBackCount(log('Back preview started', 'Back preview progressed', 'Back preview cancelled', 'Back preview committed')), 0);
  assert.equal(completedInteractiveBackCount(log('Back preview started', 'Back preview progressed', 'Back preview committed')), 1);
  assert.equal(completedInteractiveBackCount(log('Back preview started', 'Back preview progressed', 'Back invoked without an interactive preview')), 0);
});
