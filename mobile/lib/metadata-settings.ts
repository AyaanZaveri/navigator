import { useEffect, useSyncExternalStore } from 'react';

type MetadataPreferences = {
  provider: 'cinemeta' | 'tmdb';
  tmdbToken?: string;
  mdbListKey?: string;
};

type MetadataSettings = MetadataPreferences & {
  status: 'loading' | 'ready' | 'unavailable';
  titleRevision: number;
  ratingsRevision: number;
};

const STORAGE_KEY = 'navigator.metadata.settings';
const listeners = new Set<() => void>();
let settings: MetadataSettings = { status: 'loading', provider: 'cinemeta', titleRevision: 0, ratingsRevision: 0 };
let pendingRead: Promise<void> | undefined;
let saving = false;

function publish(next: MetadataSettings) {
  settings = next;
  for (const listener of listeners) listener();
}

function publishPreferences(preferences: MetadataPreferences) {
  const { provider, tmdbToken, mdbListKey } = preferences;
  publish({
    ...preferences,
    status: 'ready',
    titleRevision: settings.titleRevision + Number(provider !== settings.provider || (provider === 'tmdb' && tmdbToken !== settings.tmdbToken)),
    ratingsRevision: settings.ratingsRevision + Number(mdbListKey !== settings.mdbListKey),
  });
}

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}

function getSnapshot() {
  return settings;
}

async function secureStore() {
  // Match the Stremio session's lazy import so older clients can still browse.
  const store: typeof import('expo-secure-store') = require('expo-secure-store');
  if (!(await store.isAvailableAsync())) throw new Error('Secure storage is unavailable.');
  return store;
}

export function readMetadataSettings() {
  pendingRead ??= (async () => {
    try {
      const store = await secureStore();
      const raw = await store.getItemAsync(STORAGE_KEY);
      const saved: Partial<MetadataPreferences> | null = raw ? JSON.parse(raw) : null;
      const tmdbToken = typeof saved?.tmdbToken === 'string' ? saved.tmdbToken.trim() || undefined : undefined;
      const mdbListKey = typeof saved?.mdbListKey === 'string' ? saved.mdbListKey.trim() || undefined : undefined;
      publishPreferences({
        tmdbToken, mdbListKey,
        provider: saved?.provider === 'tmdb' && tmdbToken ? 'tmdb' : 'cinemeta',
      });
    } catch {
      publish({ ...settings, status: 'unavailable' });
    }
  })().finally(() => { pendingRead = undefined; });
  return pendingRead;
}

export async function saveMetadataSettings(changes: Partial<MetadataPreferences>) {
  if (settings.status !== 'ready' || saving) throw new Error('Metadata settings are busy. Try again.');
  const { tmdbToken, mdbListKey, provider: requested } = { ...settings, ...changes };
  const provider = tmdbToken ? requested : 'cinemeta';
  saving = true;
  try {
    const store = await secureStore();
    await store.setItemAsync(STORAGE_KEY, JSON.stringify({ provider, tmdbToken, mdbListKey }), {
      keychainAccessible: store.WHEN_UNLOCKED_THIS_DEVICE_ONLY,
    });
  } catch {
    throw new Error('Could not save metadata settings securely. Try again.');
  } finally {
    saving = false;
  }
  publishPreferences({ provider, tmdbToken, mdbListKey });
}

export function useMetadataSettings() {
  const snapshot = useSyncExternalStore(subscribe, getSnapshot, getSnapshot);
  useEffect(() => { if (snapshot.status === 'loading') void readMetadataSettings(); }, [snapshot.status]);
  return snapshot;
}
