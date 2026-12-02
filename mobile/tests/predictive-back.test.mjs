import assert from 'node:assert/strict';
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';
import { test } from 'node:test';
import { inlineNativeSources } from '../scripts/inline-native-fingerprint.mjs';
import { completedInteractiveBackCount } from '../scripts/verify-predictive-back-log.mjs';

const require = createRequire(import.meta.url);
const project = fileURLToPath(new URL('..', import.meta.url));
const modulePath = 'native/predictive-back/NavigatorPredictiveBackModule.kt';

test('predictive Back CI fixture wraps the current stream session without modifying real account methods', t => {
  const directory = mkdtempSync(join(tmpdir(), 'navigator-predictive-fixture-'));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  mkdirSync(join(directory, 'scripts'));
  mkdirSync(join(directory, 'lib'));
  const script = join(directory, 'scripts', 'prepare-predictive-back-fixture.mjs');
  const session = join(directory, 'lib', 'stream-session.ts');
  copyFileSync(join(project, 'scripts', 'prepare-predictive-back-fixture.mjs'), script);
  copyFileSync(join(project, 'lib', 'stream-session.ts'), session);
  const original = readFileSync(session, 'utf8');
  const run = (actions, runner) => spawnSync(process.execPath, [script], {
    encoding: 'utf8', env: { ...process.env, GITHUB_ACTIONS: actions, RUNNER_OS: runner },
  });
  assert.notEqual(run('false', 'Linux').status, 0);
  assert.notEqual(run('true', 'macOS').status, 0);
  assert.equal(readFileSync(session, 'utf8'), original, 'Outside Android CI, the script must not modify the session');
  const result = run('true', 'Linux');
  assert.equal(result.status, 0, result.stderr);
  const patched = readFileSync(session, 'utf8');
  assert.ok(patched.startsWith(original.replace('export const stremioStreams = {', 'const realStremioStreams = {')));
  assert.match(patched, /export const stremioStreams = \{\s*\.\.\.realStremioStreams,\s*async loadStreamSnapshot/);
  assert.match(patched, /args\[2\]\?\.\(fixture\);\s*return fixture;/);
  const ts = require('typescript');
  const transpiled = ts.transpileModule(patched, { fileName: session, reportDiagnostics: true });
  assert.deepEqual(transpiled.diagnostics, []);
});

test('Android native development fingerprints include the actual inline Kotlin module', async () => {
  const extraSources = await inlineNativeSources(project, 'android');
  assert.ok(extraSources.some(source => source.filePath === modulePath));
  assert.ok(!(await inlineNativeSources(project, 'ios')).some(source => source.filePath === modulePath));
  const { createFingerprintAsync } = require('expo/fingerprint');
  const fingerprint = await createFingerprintAsync(project, { platforms: ['android'], silent: true, extraSources });
  assert.ok(fingerprint.sources.some(source => source.filePath === modulePath && source.hash), 'Kotlin contents must affect the APK cache key');
});

test('Expo discovers and registers the native module under the name JavaScript uses', async () => {
  const { getConfig } = require('expo/config');
  const { getMirrorStateObject } = require('expo-modules-autolinking/build/inlineModules/inlineModules');
  const { exp } = getConfig(project);
  assert.equal(exp.android.predictiveBackGestureEnabled, true);
  const mirror = await getMirrorStateObject({ appRoot: project, watchedDirectories: exp.experiments.inlineModules.watchedDirectories });
  assert.ok(mirror.kotlinClasses.includes('app.navigator.mobile.navigation.NavigatorPredictiveBackModule'));
  const { generateInlineModulesListFile } = require('expo-modules-autolinking/build/inlineModules/androidInlineModules');
  const directory = mkdtempSync(join(tmpdir(), 'navigator-inline-modules-'));
  try {
    await generateInlineModulesListFile(directory, mirror);
    const provider = readFileSync(join(directory, 'ExpoInlineModulesList.java'), 'utf8');
    const name = provider.match(/NavigatorPredictiveBackModule\.class, "([^"]+)"/)?.[1];
    assert.equal(name, 'NavigatorPredictiveBackModule');
    const javascript = readFileSync(new URL('../lib/android-predictive-back.ts', import.meta.url), 'utf8');
    assert.ok(javascript.includes(`}>('${name}')`), 'JavaScript must request the generated native registration name');
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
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
  const combined = log('Back preview started', 'Back preview progressed', 'Back preview committed',
    'Back preview started (overlay)', 'Back preview progressed', 'Back preview committed (overlay)');
  assert.equal(completedInteractiveBackCount(combined), 2);
  assert.equal(completedInteractiveBackCount(combined, 'overlay'), 1);
  assert.equal(completedInteractiveBackCount(combined, 'route'), 1);
});


test('CI root Back verification reads the full window dump and requires launcher focus plus a committed preview', () => {
  const script = readFileSync(new URL('../scripts/test-android-predictive-back.sh', import.meta.url), 'utf8');
  assert.match(script, /adb shell dumpsys window > "\$out\/root-back-window\.txt"/);
  assert.doesNotMatch(script, /adb shell dumpsys window windows/);
  assert.match(script, /grep -F 'mCurrentFocus'[^\n]*grep -F "\$launcher\/"/);
  assert.match(script, /\[\[ "\$launcher_focused" == 1 \]\] \|\| result=1/);
  assert.match(script, /'backType=1' in line and 'triggerBack=true' in line/);
  assert.match(script, /\[\[ "\$system_commit" == 1 \]\] \|\| result=1/);
});

test('predictive Back CI retries lost transport only, not an assertion failure on a connected emulator', t => {
  const directory = mkdtempSync(join(tmpdir(), 'navigator-predictive-transport-'));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  mkdirSync(join(directory, 'bin'));
  mkdirSync(join(directory, 'scripts'));
  copyFileSync(join(project, 'scripts/verify-predictive-back-log.mjs'), join(directory, 'scripts/verify-predictive-back-log.mjs'));
  const executable = (name, body) => writeFileSync(join(directory, 'bin', name), `#!/bin/sh\n${body}\n`, { mode: 0o755 });
  executable('timeout', 'shift; exec "$@"');
  executable('adb', `
if [ "$1" = get-state ]; then
  if [ -f disconnected ]; then exit 1; else echo device; fi
elif [ "$1" = logcat ] && [ "$2" = -d ]; then
  for i in 1 2 3; do
    echo 'D/NavigatorBack: Back preview started'
    echo 'D/NavigatorBack: Back preview progressed'
    echo 'D/NavigatorBack: Back preview committed'
  done
fi
exit 0`);
  executable('maestro', 'if [ "$MOCK_FAILURE" = disconnect ]; then touch disconnected; fi; exit 1');
  const run = mode => spawnSync('bash', [join(project, 'scripts/test-android-predictive-back.sh'), 'tests/android-back-gestures.yaml'], {
    cwd: directory, encoding: 'utf8', timeout: 5000,
    env: { ...process.env, GITHUB_ACTIONS: 'true', MOCK_FAILURE: mode, PATH: `${join(directory, 'bin')}:${process.env.PATH}` },
  });
  assert.equal(run('assertion').status, 1, 'A genuine assertion failure must remain a CI failure');
  const disconnected = run('disconnect');
  assert.equal(disconnected.status, 75, disconnected.stderr);
  assert.match(disconnected.stderr, /emulator disconnected/);
  const workflow = readFileSync(join(project, '../.github/workflows/mobile-predictive-back.yml'), 'utf8');
  assert.match(workflow, /if \[ "\$result" = 75 \]; then/);
  assert.match(workflow, /predictive-back-attempt-1/);
});

test('root Home hands Back to Android while other tabs and overlays retain React handling', () => {
  const source = readFileSync(new URL(`../${modulePath}`, import.meta.url), 'utf8');
  const javascript = readFileSync(new URL('../lib/android-predictive-back.ts', import.meta.url), 'utf8');
  assert.match(javascript, /setRootHome\?\.\(pathname === '\/'\)/);
  assert.match(source, /Build\.VERSION\.SDK_INT < 36 \|\| activity\.applicationInfo\.targetSdkVersion < 36/);
  assert.match(source, /allowSystemHomePreview\(resumed && !activity\.isDestroyed && rootHome\(\) &&\s*fragments\.backStackEntryCount == 0 && !sheetIsOpen\(\) && overlayTarget\(\) == null\)/);
  assert.match(source, /getDeclaredField\("mBackPressedCallback"\)/);
  assert.match(source, /originalRootBackEnabled\?\.let \{ callback\.isEnabled = it \}/);
  assert.match(source, /allowSystemHomePreview\(false\)/);
});

test('stream preview targets the retained full-screen overlay and leaves the title fragment intact', () => {
  const source = readFileSync(new URL(`../${modulePath}`, import.meta.url), 'utf8');
  const javascript = readFileSync(new URL('../lib/android-predictive-back.ts', import.meta.url), 'utf8');
  const selector = readFileSync(new URL('../components/details/stream-selector.tsx', import.meta.url), 'utf8');
  const results = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  assert.match(selector, /useAndroidBackPreviewBlocked\(open && !screenVisible\)/);
  assert.match(results, /useAndroidStreamBackPreview\(focused, filterPane\)/);
  assert.match(results, /ref=\{backPreviewView\} collapsable=\{false\} testID="stream-selector"/);
  assert.match(javascript, /filterPane \? 0 : findNodeHandle\(ref\.current\) \?\? 0/);
  assert.match(javascript, /predictiveBack\.setSheetOpen\(id, tag !== null\)/);
  assert.match(source, /activity\.findViewById<View>\(target\)/);
  assert.match(source, /if \(ancestor !== view\) return/);
  const overlayCommit = source.indexOf('if (active.overlayTag != null)');
  const stackCommit = source.indexOf('fragments.popBackStackImmediate');
  assert.ok(overlayCommit > 0 && overlayCommit < stackCommit);
  assert.match(source.slice(overlayCommit, stackCommit), /dispatchBack\(toReact = true\)[\s\S]*return/);
});

test('committed stream dismissal acknowledges registration cleanup without restoring a still-mounted overlay', () => {
  const source = readFileSync(new URL(`../${modulePath}`, import.meta.url), 'utf8');
  const update = source.slice(source.indexOf('AsyncFunction("setOverlayTarget")'), source.indexOf('AsyncFunction("setRootHome")'));
  assert.match(update, /val previousTag = overlayTargets\[id\]/);
  assert.match(update, /back\?\.onOverlayTargetChanged\(previousTag, tag\)/);
  assert.doesNotMatch(update, /back\?\.resetPreview\(\)/);
  const change = source.slice(source.indexOf('fun onOverlayTargetChanged('), source.indexOf('fun resetPreview('));
  assert.match(change, /committing && active != null && active\.overlayTag == previousTag && tag == null/);
  assert.match(change, /resetPreview\(holdDismissedOverlay = true\)/);
  const reset = source.slice(source.indexOf('fun resetPreview('), source.indexOf('fun dispose('));
  assert.match(reset, /if \(holdDismissedOverlay && active\?\.overlayTag != null\)/);
  assert.match(reset, /active\.restoreAfterDetach\s*\{/);
  const release = source.slice(source.indexOf('fun restoreAfterDetach('), source.indexOf('fun restore()'));
  assert.match(release, /if \(!view\.isAttachedToWindow\)/);
  assert.match(release, /view\.alpha = 0f/);
  assert.match(release, /override fun onViewDetachedFromWindow\(detached: View\)/);
  assert.match(release, /detached\.removeOnAttachStateChangeListener\(this\)/);
  assert.match(release, /restore\(\)/);
  assert.match(change, /dismissedOverlays\.remove\(tag\)\?\.restore\(\)/);
  const hook = readFileSync(new URL('../lib/android-predictive-back.ts', import.meta.url), 'utf8');
  assert.match(hook, /useLayoutEffect\(\(\) => \(\) => setTarget\(null\), \[setTarget\]\)/);
});

test('native Android page transitions target only the gamma stack and retain predictive Back', () => {
  const source = readFileSync(new URL(`../${modulePath}`, import.meta.url), 'utf8');
  const javascript = readFileSync(new URL('../lib/android-predictive-back.ts', import.meta.url), 'utf8');
  const plugin = readFileSync(new URL('../plugins/with-android-predictive-back.js', import.meta.url), 'utf8');
  const page = source.slice(source.indexOf('private class PageTransitions('), source.indexOf('@RequiresApi(34)'));
  assert.match(source, /if \(!started\) return/);
  assert.match(source, /pageTransitions = PageTransitions\(activity\)/);
  assert.match(source, /if \(Build\.VERSION\.SDK_INT < 34\) return/);
  assert.match(page, /registerFragmentLifecycleCallbacks\(this, false\)/);
  assert.match(page, /override fun onFragmentViewCreated/);
  assert.match(page, /if \(fragment\.javaClass\.name != STACK_FRAGMENT/);
  assert.match(page, /fragment\.enterTransition = sharedAxis\(view, true\)/);
  assert.match(page, /fragment\.exitTransition = sharedAxis\(view, true\)/);
  assert.match(page, /fragment\.returnTransition = sharedAxis\(view, false\)/);
  assert.match(page, /fragment\.reenterTransition = sharedAxis\(view, false\)/);
  assert.match(page, /MaterialSharedAxis\(MaterialSharedAxis\.Z, forward\)/);
  assert.match(page, /addTarget\(view\)/);
  assert.match(page, /override fun onFragmentViewDestroyed/);
  assert.match(page, /unregisterFragmentLifecycleCallbacks\(this\)/);
  assert.match(source, /active\.fragment\.returnTransition = null\s*previous\.reenterTransition = null/);
  assert.match(source, /active\.fragment\.returnTransition = outgoing\s*previous\.reenterTransition = incoming/);
  assert.match(source, /ValueAnimator\.areAnimatorsEnabled\(\)/);
  assert.match(javascript, /const navigationModule = Platform\.OS === 'android'/);
  assert.match(javascript, /void navigationModule\?\.start\(\)/);
  assert.match(plugin, /com\.google\.android\.material:material:1\.13\.0/);
});
