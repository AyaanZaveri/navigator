import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const read = path => readFileSync(new URL(path, import.meta.url), 'utf8');

test('the iOS seek preview reader is the desktop file', () => {
  // Change desktop/macos/aether/Sources/NavigatorAetherBridge/KeyframePreviewer.swift
  // and copy it to mobile/native/preview. Both apps then read keyframes the same way.
  assert.equal(
    read('../native/preview/KeyframePreviewer.swift'),
    read('../../desktop/macos/aether/Sources/NavigatorAetherBridge/KeyframePreviewer.swift'),
  );
});

test('the preview module is compiled into both apps', () => {
  assert.match(read('../app.config.js'), /watchedDirectories = \[[^\]]*'native\/preview'/);
  assert.match(read('../native/preview/NavigatorPreview.swift'), /Name\("NavigatorPreview"\)/);
});
