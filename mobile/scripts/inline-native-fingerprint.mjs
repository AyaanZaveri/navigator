import { createRequire } from 'node:module';
import { extname, relative } from 'node:path';

const require = createRequire(import.meta.url);
const { getConfig } = require('expo/config');
const { getMirrorStateObject } = require('expo-modules-autolinking/build/inlineModules/inlineModules');

// Use the same list of inline native files that Expo mirrors into prebuild.
// Expo's default fingerprint hashes the inlineModules config but does not hash
// the contents of these watched directories in a project without native folders.
export async function inlineNativeSources(project, platform) {
  const { exp } = getConfig(project);
  const watchedDirectories = exp.experiments?.inlineModules?.watchedDirectories ?? [];
  const { files } = await getMirrorStateObject({ appRoot: project, watchedDirectories });
  const extension = platform === 'android' ? '.kt' : '.swift';
  return files.filter(({ filePath }) => extname(filePath) === extension).map(({ filePath }) => ({
    type: 'file',
    filePath: relative(project, filePath),
    reasons: ['navigatorInlineModules'],
  }));
}
