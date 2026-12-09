import { useEffect, useSyncExternalStore } from 'react';

/** Where title details and artwork come from. Jellyfin is offered in the
 * store build while the device is signed in to a Jellyfin server. */
export type MetadataProvider = 'cinemeta' | 'tmdb' | 'jellyfin';
/** Search, Home discovery and suggestions use one of the public sources. */
export type DiscoveryProvider = 'cinemeta' | 'tmdb';

type MetadataPreferences = {
  /** The public source. It also supplies titles while Jellyfin is unavailable. */
  provider: DiscoveryProvider;
  /** Unset until the person picks a source while Jellyfin is offered. Jellyfin
   * is then the default. False means they picked a public source instead. */
  jellyfinMetadata?: boolean;
  preferAddonMetadata: boolean;
  tmdbToken?: string;
  mdbListKey?: string;
};

type MetadataSettings = Omit<MetadataPreferences, 'provider'> & {
  status: 'loading' | 'ready' | 'unavailable';
  /** The source the title pages use now. */
  provider: MetadataProvider;
  discoveryProvider: DiscoveryProvider;
  /** True while Jellyfin can supply metadata on this device. */
  jellyfinAvailable: boolean;
  titleRevision: number;
  tmdbRevision: number;
  ratingsRevision: number;
};

type StoredSettings = MetadataPreferences & { titleRevision?: number; tmdbRevision?: number; ratingsRevision?: number; titleSignature?: string };

const STORAGE_KEY = 'navigator.metadata.settings';
const listeners = new Set<() => void>();
let settings: MetadataSettings = {
  status: 'loading', provider: 'cinemeta', discoveryProvider: 'cinemeta', jellyfinAvailable: false, preferAddonMetadata: false,
  titleRevision: 0, tmdbRevision: 0, ratingsRevision: 0,
};
let jellyfinAvailable = false;
let pendingRead: Promise<void> | undefined;
let saving = false;
let writes = Promise.resolve();

export function effectiveMetadataProvider(preferences: Pick<MetadataPreferences, 'provider' | 'jellyfinMetadata'>, jellyfin: boolean): MetadataProvider {
  return jellyfin && preferences.jellyfinMetadata !== false ? 'jellyfin' : preferences.provider;
}

/** Everything that changes the title data. A change starts a new title
 * revision, so cached titles from the old source are not shown. */
export function titleSignature(preferences: MetadataPreferences, jellyfin: boolean) {
  const provider = effectiveMetadataProvider(preferences, jellyfin);
  const tmdbInUse = provider === 'tmdb' || preferences.provider === 'tmdb';
  return JSON.stringify([provider, preferences.provider, preferences.preferAddonMetadata, tmdbInUse ? preferences.tmdbToken ?? null : null]);
}

function preferencesOf(value: MetadataSettings): MetadataPreferences {
  const { discoveryProvider: provider, jellyfinMetadata, preferAddonMetadata, tmdbToken, mdbListKey } = value;
  return { provider, jellyfinMetadata, preferAddonMetadata, tmdbToken, mdbListKey };
}

/** The next snapshot. Revisions count up when their inputs change. */
function nextSettings(preferences: MetadataPreferences, jellyfin: boolean, previous: MetadataSettings, persisted?: Partial<StoredSettings>): MetadataSettings {
  const before = previous.status === 'loading' ? undefined : preferencesOf(previous);
  const signature = titleSignature(preferences, jellyfin);
  const revision = (value: unknown) => Number.isSafeInteger(value) && (value as number) >= 0 ? value as number : undefined;
  // A stored record keeps the signature it was saved with. A record from an
  // older version has none: it was saved without Jellyfin.
  const storedSignature = persisted && (persisted.titleSignature ?? titleSignature(preferences, false));
  const titleRevision = persisted
    ? (revision(persisted.titleRevision) ?? 0) + Number(storedSignature !== signature)
    : previous.titleRevision + Number(!!before && titleSignature(before, previous.jellyfinAvailable) !== signature);
  return {
    ...preferences,
    status: 'ready',
    provider: effectiveMetadataProvider(preferences, jellyfin),
    discoveryProvider: preferences.provider,
    jellyfinAvailable: jellyfin,
    titleRevision,
    // Collections can use TMDB even while Cinemeta supplies the title metadata.
    tmdbRevision: persisted ? revision(persisted.tmdbRevision) ?? 0 : previous.tmdbRevision + Number(preferences.tmdbToken !== previous.tmdbToken),
    ratingsRevision: persisted ? revision(persisted.ratingsRevision) ?? 0 : previous.ratingsRevision + Number(preferences.mdbListKey !== previous.mdbListKey),
  };
}

function stored(value: MetadataSettings): StoredSettings {
  return { ...preferencesOf(value), titleRevision: value.titleRevision, tmdbRevision: value.tmdbRevision, ratingsRevision: value.ratingsRevision,
    titleSignature: titleSignature(preferencesOf(value), value.jellyfinAvailable) };
}

function publish(next: MetadataSettings) {
  settings = next;
  for (const listener of listeners) listener();
}

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}

export function getMetadataSettingsSnapshot() {
  return settings;
}

/** The TMDB token for search, Home discovery and suggestions, when TMDB is
 * the chosen public source. */
export function discoveryTmdbToken(value: Pick<MetadataSettings, 'discoveryProvider' | 'tmdbToken'>) {
  return value.discoveryProvider === 'tmdb' ? value.tmdbToken : undefined;
}

async function secureStore() {
  // Match the Stremio session's lazy import so older clients can still browse.
  const store: typeof import('expo-secure-store') = require('expo-secure-store');
  if (!(await store.isAvailableAsync())) throw new Error('Secure storage is unavailable.');
  return store;
}

async function write(value: StoredSettings) {
  const store = await secureStore();
  await store.setItemAsync(STORAGE_KEY, JSON.stringify(value), { keychainAccessible: store.WHEN_UNLOCKED_THIS_DEVICE_ONLY });
}

/** Saves the current snapshot after a change the person did not make here,
 * such as a Jellyfin sign-in. The next launch then keeps the same revision. */
function persistSnapshot() {
  writes = writes.catch(() => {}).then(() => settings.status === 'ready' ? write(stored(settings)) : undefined).catch(() => {});
  return writes;
}

/** Older settings records do not contain the opt-in. Only an explicit
 * boolean true enables add-on metadata. */
export function metadataPreferencesFromStored(saved: Partial<StoredSettings> | null): MetadataPreferences {
  const tmdbToken = typeof saved?.tmdbToken === 'string' ? saved.tmdbToken.trim() || undefined : undefined;
  const mdbListKey = typeof saved?.mdbListKey === 'string' ? saved.mdbListKey.trim() || undefined : undefined;
  return {
    tmdbToken, mdbListKey, preferAddonMetadata: saved?.preferAddonMetadata === true,
    provider: saved?.provider === 'tmdb' && tmdbToken ? 'tmdb' : 'cinemeta',
    ...(typeof saved?.jellyfinMetadata === 'boolean' ? { jellyfinMetadata: saved.jellyfinMetadata } : {}),
  };
}

/** Whether the store build is signed in to Jellyfin. Loaded on demand, so
 * this module stays free of native imports. */
async function readJellyfinAvailable() {
  try {
    const session: typeof import('./jellyfin-session') = require('./jellyfin-session');
    return await session.jellyfinMetadataAvailable();
  } catch {
    return false;
  }
}

/** The Jellyfin session calls this when it is read, and on sign-in and
 * sign-out. The title source can change with it. */
export function setJellyfinMetadataAvailable(available: boolean) {
  if (jellyfinAvailable === available) return;
  jellyfinAvailable = available;
  if (settings.status !== 'ready') return;
  const next = nextSettings(preferencesOf(settings), available, settings);
  const changed = next.titleRevision !== settings.titleRevision;
  publish(next);
  if (changed) void persistSnapshot();
}

export function readMetadataSettings() {
  pendingRead ??= (async () => {
    try {
      const store = await secureStore();
      // Wait for the Jellyfin session too: the first title query must use the
      // source it will keep.
      const [raw, available] = await Promise.all([store.getItemAsync(STORAGE_KEY), readJellyfinAvailable()]);
      jellyfinAvailable = available;
      const saved: Partial<StoredSettings> | null = raw ? JSON.parse(raw) : null;
      const next = nextSettings(metadataPreferencesFromStored(saved), jellyfinAvailable, settings, saved ?? {});
      publish(next);
      if (saved && next.titleRevision !== saved.titleRevision) void persistSnapshot();
    } catch {
      publish({ ...settings, status: 'unavailable' });
    }
  })().finally(() => { pendingRead = undefined; });
  return pendingRead;
}

/** `provider` is the source the person picked. Picking Jellyfin keeps the
 * public source for search and suggestions. */
export async function saveMetadataSettings(changes: Partial<Omit<MetadataPreferences, 'provider'> & { provider: MetadataProvider }>) {
  if (settings.status !== 'ready' || saving) throw new Error('Metadata settings are busy. Try again.');
  const { provider: picked, ...rest } = changes;
  const merged = { ...preferencesOf(settings), ...rest };
  if (picked === 'jellyfin') merged.jellyfinMetadata = true;
  else if (picked) {
    merged.provider = picked;
    if (jellyfinAvailable) merged.jellyfinMetadata = false;
  }
  if (!merged.tmdbToken) merged.provider = 'cinemeta';
  const next = nextSettings(merged, jellyfinAvailable, settings);
  saving = true;
  try {
    await (writes = writes.catch(() => {}).then(() => write(stored(next))));
  } catch {
    throw new Error('Could not save metadata settings securely. Try again.');
  } finally {
    saving = false;
  }
  publish(next);
}

export function useMetadataSettings() {
  const snapshot = useSyncExternalStore(subscribe, getMetadataSettingsSnapshot, getMetadataSettingsSnapshot);
  useEffect(() => { if (snapshot.status === 'loading') void readMetadataSettings(); }, [snapshot.status]);
  return snapshot;
}
