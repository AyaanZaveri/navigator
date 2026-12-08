#!/usr/bin/env node
// Builds lib/open-source-licenses.json for the Open source licenses screen.
// It joins the native libraries in licenses/native.json with the npm packages
// that the app bundle can load. Run `npm run licenses` after a dependency
// change. `--check` fails when the committed file is out of date.
import { existsSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const output = join(root, 'lib/open-source-licenses.json');
const require = createRequire(import.meta.url);

// Build and development tools that never reach the app bundle. Their own
// dependencies are skipped too, unless the app reaches them another way.
const BUILD_ONLY = new RegExp('^(' + [
  '@babel/.*', 'babel-.*', '@types/.*', '@jest/.*', '@testing-library/.*',
  '@expo/(cli|config|config-plugins|config-types|metro-config|metro|prebuild-config|fingerprint|package-manager|devtools|local-build-cache-provider|image-utils|json-file|plist|osascript|spawn-async|xcpretty|schema-utils|env|code-signing-certificates|ws-tunnel|server|router-server|inline-modules|log-box)',
  'metro', 'metro-(?!runtime$).*',
  '@react-native/(codegen|community-cli-plugin|gradle-plugin|dev-middleware|babel-.*|metro-.*|debugger-.*)',
  '@react-native-community/cli.*', 'hermes-compiler', 'react-devtools-core', 'react-refresh',
  'expo-modules-autolinking', 'expo-dev-client', 'expo-dev-launcher', 'expo-dev-menu', 'expo-dev-menu-interface',
  'jimp-compact', 'typescript', 'tailwindcss', 'lightningcss', 'postcss', 'postcss-.*',
].join('|') + ')$');

const LICENSE_FILE = /^(licen[cs]e|copying)([.-].*)?$/i;

function normalize(text) {
  return text.replace(/\r\n?/g, '\n').replace(/[ \t]+$/gm, '').trim();
}

function findPackage(name, from) {
  for (let dir = from; ; dir = dirname(dir)) {
    const candidate = join(dir, 'node_modules', name, 'package.json');
    if (existsSync(candidate)) return candidate;
    if (dirname(dir) === dir) return null;
  }
}

function licenseId(pkg) {
  if (typeof pkg.license === 'string') return pkg.license;
  if (pkg.license?.type) return pkg.license.type;
  if (Array.isArray(pkg.licenses)) return pkg.licenses.map(item => item.type ?? item).join(' OR ');
  return 'See package';
}

function repositoryUrl(pkg) {
  const repo = typeof pkg.repository === 'string' ? pkg.repository : pkg.repository?.url;
  if (!repo) return pkg.homepage;
  if (/^[\w.-]+\/[\w.-]+$/.test(repo)) return `https://github.com/${repo}`;
  return repo.replace(/^git\+/, '').replace(/^git:\/\//, 'https://').replace(/^ssh:\/\/git@/, 'https://')
    .replace(/^git@github\.com:/, 'https://github.com/').replace(/^github:/, 'https://github.com/').replace(/\.git$/, '');
}

function readLicenseText(dir) {
  const file = readdirSync(dir).filter(name => LICENSE_FILE.test(name)).sort()[0];
  return file ? normalize(readFileSync(join(dir, file), 'utf8')) : null;
}

/** Walks runtime dependencies from package.json, without build tools or platform binaries. */
function npmEntries() {
  const pkg = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8'));
  const queue = Object.keys(pkg.dependencies).map(name => [name, root]);
  const seen = new Set();
  const byId = new Map();
  while (queue.length) {
    const [name, from] = queue.shift();
    if (BUILD_ONLY.test(name)) continue;
    const manifest = findPackage(name, from);
    if (!manifest || seen.has(manifest)) continue;
    seen.add(manifest);
    const json = JSON.parse(readFileSync(manifest, 'utf8'));
    if (json.os || json.cpu) continue;
    const dir = dirname(manifest);
    for (const dependency of Object.keys(json.dependencies ?? {})) queue.push([dependency, dir]);
    const id = `${json.name}@${json.version}`;
    if (byId.has(id)) continue;
    byId.set(id, { name: json.name, version: json.version, license: licenseId(json), url: repositoryUrl(json), dir });
  }
  // Some monorepo packages ship without their own license file. Use the
  // repository's license, which the package states it is under.
  const fallback = {
    '@react-native/': 'react-native', 'metro-runtime': 'react-native',
    'expo-router': 'expo', '@expo/ui': 'expo', 'expo-server': 'expo', '@expo/metro-runtime': 'expo',
  };
  return [...byId.values()].map(({ dir, ...entry }) => {
    let text = readLicenseText(dir);
    if (!text) {
      const owner = Object.entries(fallback).find(([prefix]) => entry.name === prefix || entry.name.startsWith(prefix))?.[1];
      const ownerManifest = owner && findPackage(owner, root);
      if (ownerManifest) text = readLicenseText(dirname(ownerManifest));
    }
    return { ...entry, group: 'javascript', texts: text ? [text] : [] };
  });
}

/** Versions that other files own, so this list cannot drift from them. */
function knownVersions() {
  const android = require(join(root, 'scripts/patch-expo-video-android.cjs'));
  const spm = JSON.parse(readFileSync(require.resolve('expo-image/spm.config.json', { paths: [root] }), 'utf8'));
  const versions = { media3: android.media3Version, 'jellyfin-decoder': android.decoder.split(':').pop() };
  for (const product of spm.products) {
    for (const item of product.spmPackages ?? []) versions[`spm:${item.productName}`] = item.version.exact;
  }
  return versions;
}

function nativeEntries() {
  const { entries } = JSON.parse(readFileSync(join(root, 'licenses/native.json'), 'utf8'));
  const versions = knownVersions();
  const aether = readFileSync(join(root, 'plugins/with-aether-engine.js'), 'utf8').match(/const version = '([^']+)'/)?.[1];
  return entries.map(({ versionFrom, texts, ...entry }) => {
    let version = entry.version;
    if (versionFrom) {
      version = versions[versionFrom];
      if (!version) throw new Error(`No version is known for ${versionFrom} (${entry.name}).`);
    }
    if (entry.name === 'AetherEngine' && version !== aether) {
      throw new Error(`licenses/native.json lists AetherEngine ${version}, but the app builds ${aether}. Update the version and URL.`);
    }
    return { ...entry, ...(version ? { version } : {}), texts: texts.map(path => normalize(readFileSync(join(root, path), 'utf8'))) };
  });
}

export function buildLicenses() {
  const texts = [];
  const index = new Map();
  const textId = text => {
    if (!index.has(text)) { index.set(text, texts.length); texts.push(text); }
    return index.get(text);
  };
  const order = { app: 0, playback: 1, images: 2, design: 3, javascript: 4 };
  // A plain comparison keeps the order the same on every machine and ICU build.
  const compare = (a, b) => (a < b ? -1 : a > b ? 1 : 0);
  const entries = [...nativeEntries(), ...npmEntries()]
    .sort((a, b) => order[a.group] - order[b.group] || compare(a.name.toLowerCase(), b.name.toLowerCase()) || compare(String(a.version), String(b.version)))
    .map(({ texts: own, ...entry }, i) => ({ id: String(i), ...entry, texts: own.map(textId) }));
  return `${JSON.stringify({ entries, texts })}\n`;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const next = buildLicenses();
  if (process.argv.includes('--check')) {
    const current = existsSync(output) ? readFileSync(output, 'utf8') : '';
    if (current !== next) {
      console.error('lib/open-source-licenses.json is out of date. Run `npm run licenses` in mobile/.');
      process.exit(1);
    }
  } else {
    writeFileSync(output, next);
    const { entries, texts } = JSON.parse(next);
    console.log(`Wrote ${entries.length} entries and ${texts.length} license texts to lib/open-source-licenses.json.`);
  }
}
