import { useEffect, useSyncExternalStore } from 'react';

type MetadataPreferences = {
  provider: 'cinemeta' | 'tmdb';
  preferAddonMetadata: boolean;
  tmdbToken?: string;
  mdbListKey?: string;
};

type MetadataSettings = MetadataPreferences & {
  status: 'loading' | 'ready' | 'unavailable';
  titleRevision: number;
  tmdbRevision: number;
  ratingsRevision: number;
};

const STORAGE_KEY = 'navigator.metadata.settings';
const listeners = new Set<() => void>();
let settings: MetadataSettings = { status: 'loading', provider: 'cinemeta', preferAddonMetadata: false, titleRevision: 0, tmdbRevision: 0, ratingsRevision: 0 };
let pendingRead: Promise<void> | undefined;
let saving = false;

function publish(next: MetadataSettings) {
  settings = next;
  for (const listener of listeners) listener();
}

function publishPreferences(preferences: MetadataPreferences, persisted?: { titleRevision?: number; tmdbRevision?: number; ratingsRevision?: number }) {
  const { provider, tmdbToken, mdbListKey, preferAddonMetadata } = preferences;
  publish({
    ...preferences,
    status: 'ready',
    titleRevision: persisted?.titleRevision ?? settings.titleRevision + Number(provider !== settings.provider || preferAddonMetadata !== settings.preferAddonMetadata || (provider === 'tmdb' && tmdbToken !== settings.tmdbToken)),
    // Collections can use TMDB even while Cinemeta supplies the title metadata.
    tmdbRevision: persisted?.tmdbRevision ?? settings.tmdbRevision + Number(tmdbToken !== settings.tmdbToken),
    ratingsRevision: persisted?.ratingsRevision ?? settings.ratingsRevision + Number(mdbListKey !== settings.mdbListKey),
  });
}

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}

export function getMetadataSettingsSnapshot() {
  return settings;
}

async function secureStore() {
  // Match the Stremio session's lazy import so older clients can still browse.
  const store: typeof import('expo-secure-store') = require('expo-secure-store');
  if (!(await store.isAvailableAsync())) throw new Error('Secure storage is unavailable.');
  return store;
}

/** Older settings records do not contain the opt-in. Only an explicit
 * boolean true enables add-on metadata. */
export function metadataPreferencesFromStored(saved: Partial<MetadataSettings> | null): MetadataPreferences {
  const tmdbToken = typeof saved?.tmdbToken === 'string' ? saved.tmdbToken.trim() || undefined : undefined;
  const mdbListKey = typeof saved?.mdbListKey === 'string' ? saved.mdbListKey.trim() || undefined : undefined;
  return {
    tmdbToken, mdbListKey, preferAddonMetadata: saved?.preferAddonMetadata === true,
    provider: saved?.provider === 'tmdb' && tmdbToken ? 'tmdb' : 'cinemeta',
  };
}

export function readMetadataSettings() {
  pendingRead ??= (async () => {
    try {
      const store = await secureStore();
      const raw = await store.getItemAsync(STORAGE_KEY);
      const saved: Partial<MetadataSettings> | null = raw ? JSON.parse(raw) : null;
      publishPreferences(metadataPreferencesFromStored(saved), {
        titleRevision: Number.isSafeInteger(saved?.titleRevision) && saved!.titleRevision! >= 0 ? saved!.titleRevision : undefined,
        tmdbRevision: Number.isSafeInteger(saved?.tmdbRevision) && saved!.tmdbRevision! >= 0 ? saved!.tmdbRevision : undefined,
        ratingsRevision: Number.isSafeInteger(saved?.ratingsRevision) && saved!.ratingsRevision! >= 0 ? saved!.ratingsRevision : undefined,
      });
    } catch {
      publish({ ...settings, status: 'unavailable' });
    }
  })().finally(() => { pendingRead = undefined; });
  return pendingRead;
}

export async function saveMetadataSettings(changes: Partial<MetadataPreferences>) {
  if (settings.status !== 'ready' || saving) throw new Error('Metadata settings are busy. Try again.');
  const { tmdbToken, mdbListKey, preferAddonMetadata, provider: requested } = { ...settings, ...changes };
  const provider = tmdbToken ? requested : 'cinemeta';
  saving = true;
  try {
    const store = await secureStore();
    await store.setItemAsync(STORAGE_KEY, JSON.stringify({ provider, tmdbToken, mdbListKey, preferAddonMetadata,
      titleRevision: settings.titleRevision + Number(provider !== settings.provider || preferAddonMetadata !== settings.preferAddonMetadata || (provider === 'tmdb' && tmdbToken !== settings.tmdbToken)),
      tmdbRevision: settings.tmdbRevision + Number(tmdbToken !== settings.tmdbToken),
      ratingsRevision: settings.ratingsRevision + Number(mdbListKey !== settings.mdbListKey),
    }), {
      keychainAccessible: store.WHEN_UNLOCKED_THIS_DEVICE_ONLY,
    });
  } catch {
    throw new Error('Could not save metadata settings securely. Try again.');
  } finally {
    saving = false;
  }
  publishPreferences({ provider, tmdbToken, mdbListKey, preferAddonMetadata });
}

export function useMetadataSettings() {
  const snapshot = useSyncExternalStore(subscribe, getMetadataSettingsSnapshot, getMetadataSettingsSnapshot);
  useEffect(() => { if (snapshot.status === 'loading') void readMetadataSettings(); }, [snapshot.status]);
  return snapshot;
}
