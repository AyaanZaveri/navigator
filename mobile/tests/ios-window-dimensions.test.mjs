import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join } from 'node:path';
import { test } from 'node:test';

const require = createRequire(import.meta.url);
const sceneDelegate = readFileSync(new URL('../native/aether/NavigatorSceneDelegate.swift', import.meta.url), 'utf8');
const deviceInfo = readFileSync(join(dirname(require.resolve('react-native/package.json')), 'React', 'CoreModules', 'RCTDeviceInfo.mm'), 'utf8');

test('the scene window reports each settled resize to React Native', () => {
  // A scene-lifecycle window is not key when RCTDeviceInfo starts, so its
  // frame observer never attaches and rotation leaves JS with stale dimensions.
  assert.match(sceneDelegate, /let window = NavigatorWindow\(windowScene: windowScene\)/);
  assert.match(sceneDelegate, /class NavigatorWindow: UIWindow[\s\S]*override func layoutSubviews\(\)/);
  assert.match(sceneDelegate, /name: Notification\.Name\(RCTUserInterfaceStyleDidChangeNotification\)/);
});

test('RCTDeviceInfo still re-reads window dimensions on the trait notification', () => {
  assert.match(deviceInfo,
    /addObserver:self\s+selector:@selector\(interfaceFrameDidChange\)\s+name:RCTUserInterfaceStyleDidChangeNotification/);
  assert.match(deviceInfo, /CGSize windowSize = mainWindow \? mainWindow\.bounds\.size : screenSize;/);
});
