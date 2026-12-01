const { readFileSync, writeFileSync } = require('node:fs');
const { dirname, join } = require('node:path');

// NativeWind 4.2.7 delegates manual appearance to React Native, but its
// JS override is only set in NODE_ENV=test. UIKit can report other view
// traits, including an opposite-style glass surface, as appearance events.
// Retain the explicit choice in the same observable used by CSS variables,
// dark variants and useColorScheme. Still update the native window normally.
const interopVersion = '0.2.7';
const edits = [
  {
    path: 'dist/runtime/native/appearance-observables.js',
    before: `        if (process.env.NODE_ENV === "test") {
            colorSchemeObservable.set(value === "system" ? "light" : value);
        }`,
    after: `        if (value === "system") {
            exports.systemColorScheme.set(resolveColorScheme(appearance.getColorScheme()));
        }
        colorSchemeObservable.set(value === "system" ? undefined : value);`,
  },
  {
    path: 'src/runtime/native/appearance-observables.ts',
    before: `    // Appearance.addChangeListener is not fired in a test environment
    if (process.env.NODE_ENV === "test") {
      colorSchemeObservable.set(value === "system" ? "light" : value);
    }`,
    after: `    // Explicit app appearance must survive unrelated native trait events.
    if (value === "system") {
      systemColorScheme.set(resolveColorScheme(appearance.getColorScheme()));
    }
    colorSchemeObservable.set(value === "system" ? undefined : value);`,
  },
];

function patchNativeWindAppearance(root = dirname(require.resolve('react-native-css-interop/package.json'))) {
  const { version } = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8'));
  if (version !== interopVersion) {
    throw new Error(`NativeWind appearance patch expects ${interopVersion}; review installed version ${version}.`);
  }
  const updates = edits.map(({ path, before, after }) => {
    const file = join(root, path);
    const source = readFileSync(file, 'utf8');
    if (source.includes(after)) return { file, source, patched: true };
    if (source.split(before).length !== 2) throw new Error(`Unexpected NativeWind appearance source: ${path}`);
    return { file, source: source.replace(before, after), patched: false };
  });
  for (const { file, source, patched } of updates) {
    if (!patched) writeFileSync(file, source);
  }
}

module.exports = { patchNativeWindAppearance, interopVersion, edits };
if (require.main === module) patchNativeWindAppearance();
