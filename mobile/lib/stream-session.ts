import { createStreamClient } from './stream-api';
import { resolveAddonCatalogs } from './addon-metadata';
import { getMetadataSettingsSnapshot } from './metadata-settings';
import { fetch as nativeFetch } from 'expo/fetch';
import AsyncStorage from '@react-native-async-storage/async-storage';
import { createAccountHomeCache } from './home-startup-cache-core';

const SESSION_KEY = 'navigator.stremio.session';
const CACHE_SCOPE_KEY = 'navigator.stremio.cache-scope';
// Serialize scope creation with session changes. Cache identity is a local
// opaque ID, never the session credential or a raw provider URL.
let sessionTasks = Promise.resolve<unknown>(undefined);
function withSessionScope<T>(task: () => Promise<T>): Promise<T> {
  const operation = sessionTasks.then(task);
  sessionTasks = operation.catch(() => {});
  return operation;
}
function newCacheScope() {
  return Date.now().toString(36) + '-' + Math.random().toString(36).slice(2) + Math.random().toString(36).slice(2);
}
async function homeSessionScope() {
  return withSessionScope(async () => {
    try {
      const store = await secureStore();
      if (!(await store.getItemAsync(SESSION_KEY))) return null;
      const existing = await store.getItemAsync(CACHE_SCOPE_KEY);
      if (existing) return existing;
      const scope = newCacheScope();
      await store.setItemAsync(CACHE_SCOPE_KEY, scope);
      return scope;
    } catch { return null; }
  });
}
const accountHome = createAccountHomeCache(AsyncStorage, homeSessionScope);
export async function readHomeAccountSnapshot() {
  const scope = await homeSessionScope();
  const snapshot = scope ? await accountHome.read() : undefined;
  return { signedIn: !!scope, snapshot };
}

async function secureStore() {
  try {
    // Include the module in Metro's main bundle, but evaluate it only here so
    // an older development client can still browse without the native module.
    const store: typeof import('expo-secure-store') = require('expo-secure-store');
    if (await store.isAvailableAsync()) return store;
  } catch {
    // Old development clients can still browse without the new native module.
  }
  throw new Error('Secure storage is unavailable. Update the native Navigator app to sign in to Stremio.');
}

const client = createStreamClient({
  async read() {
    const store = await secureStore();
    return store.getItemAsync(SESSION_KEY).catch(() => { throw new Error('Could not read the Stremio session on this device.'); });
  },
  async write(key) {
    await withSessionScope(async () => {
      const store = await secureStore();
      // Rotate before writing new credentials. An interrupted sign-in can
      // never make an older account's disk snapshot visible to the new one.
      await store.deleteItemAsync(CACHE_SCOPE_KEY);
      await store.setItemAsync(SESSION_KEY, key, { keychainAccessible: store.WHEN_UNLOCKED_THIS_DEVICE_ONLY })
        .catch(() => { throw new Error('Could not save the Stremio session securely. Try again.'); });
    });
    await accountHome.clear();
  },
  async clear() {
    await withSessionScope(async () => {
      const store = await secureStore();
      await store.deleteItemAsync(CACHE_SCOPE_KEY);
      await store.deleteItemAsync(SESSION_KEY).catch(() => { throw new Error('Could not sign out on this device. Try again.'); });
    });
    await accountHome.clear();
  },
}, nativeFetch);

export const stremioStreams = {
  ...client,
  async loadContinueWatching(signal?: AbortSignal) {
    const scope = await homeSessionScope();
    const data = await client.loadContinueWatching(signal);
    if (!signal?.aborted) void accountHome.store(scope, 'resume', data);
    return data;
  },
  async loadHomeCatalogs(signal?: AbortSignal) {
    const scope = await homeSessionScope();
    const settings = getMetadataSettingsSnapshot();
    const raw = await client.loadHomeCatalogs(signal, true);
    const data = await resolveAddonCatalogs(raw, settings.preferAddonMetadata, settings.provider === 'tmdb' ? settings.tmdbToken : undefined, signal);
    if (!signal?.aborted && getMetadataSettingsSnapshot().titleRevision === settings.titleRevision) void accountHome.store(scope, 'addons', data.slice(0, 24), settings.titleRevision);
    return data;
  },
};
