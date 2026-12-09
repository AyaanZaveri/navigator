// The signed-in Jellyfin server on this device: the session in secure
// storage, the library index on disk, and the calls the app makes with them.
import AsyncStorage from '@react-native-async-storage/async-storage';
import Constants from 'expo-constants';
import { fetch as nativeFetch } from 'expo/fetch';
import type { ResumeItem } from './continue-watching';
import { setJellyfinArtworkServer, type MediaItem, type MediaType } from './home-catalog';
import { isStoreBuild } from './distribution';
import { setJellyfinMetadataAvailable } from './metadata-settings';
import { createJellyfinClient, jellyfinReportsFor, type JellyfinLibraryIndex, type JellyfinSession } from './jellyfin-api';
import { jellyfinFeatured, jellyfinHomeSections, type JellyfinHome } from './jellyfin-home';
import { streamTargetId } from './stream-api';
import type { StreamSnapshot, StreamTarget } from './stream-selection';

const SESSION_KEY = 'navigator.jellyfin.session';
const DEVICE_KEY = 'navigator.jellyfin.device';
const INDEX_KEY = 'navigator.jellyfin.index';
/** Older indexes still answer at once. They refresh in the background after this. */
const INDEX_FRESH_MS = 5 * 60_000;

const client = createJellyfinClient(
  (url, init) => nativeFetch(url, init as Parameters<typeof nativeFetch>[1]),
  Constants.expoConfig?.version ?? '1.0.0',
);

async function secureStore() {
  try {
    const store: typeof import('expo-secure-store') = require('expo-secure-store');
    if (await store.isAvailableAsync()) return store;
  } catch {
    // An old development client can still browse without the native module.
  }
  throw new Error('Secure storage is unavailable. Update the native Navigator app to sign in.');
}

const isSession = (value: unknown): value is JellyfinSession => {
  const session = value as Partial<JellyfinSession> | null;
  return !!session && ['server', 'token', 'userId', 'userName', 'serverId', 'serverName', 'deviceId']
    .every(key => typeof session[key as keyof JellyfinSession] === 'string');
};

let cachedSession: JellyfinSession | null | undefined;
let sessionTask: Promise<JellyfinSession | null> | undefined;

/** Keeps the artwork check and the metadata source in step with the session. */
function applySession(session: JellyfinSession | null) {
  cachedSession = session;
  setJellyfinArtworkServer(session?.server);
  setJellyfinMetadataAvailable(isStoreBuild && !!session);
}

export async function readJellyfinSession(): Promise<JellyfinSession | null> {
  if (cachedSession !== undefined) return cachedSession;
  sessionTask ??= (async () => {
    try {
      const raw = await (await secureStore()).getItemAsync(SESSION_KEY);
      const parsed: unknown = raw ? JSON.parse(raw) : null;
      applySession(isSession(parsed) ? parsed : null);
    } catch {
      applySession(null);
    }
    return cachedSession!;
  })().finally(() => { sessionTask = undefined; });
  return sessionTask;
}

/** One random ID per installation. Jellyfin lists it as this device. */
async function deviceId() {
  const store = await secureStore();
  const existing = await store.getItemAsync(DEVICE_KEY).catch(() => null);
  if (existing) return existing;
  const id = `navigator-${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}${Math.random().toString(36).slice(2)}`;
  await store.setItemAsync(DEVICE_KEY, id);
  return id;
}

let memoryIndex: { key: string; index: JellyfinLibraryIndex } | undefined;
let indexTask: { key: string; task: Promise<JellyfinLibraryIndex> } | undefined;
const indexKey = (session: JellyfinSession) => `${session.serverId}|${session.userId}`;

function refreshIndex(session: JellyfinSession) {
  const key = indexKey(session);
  if (indexTask?.key === key) return indexTask.task;
  const task = client.loadLibraryIndex(session).then(index => {
    if (cachedSession && indexKey(cachedSession) === key) {
      memoryIndex = { key, index };
      void AsyncStorage.setItem(INDEX_KEY, JSON.stringify({ key, index })).catch(() => {});
    }
    return index;
  }).finally(() => { if (indexTask?.task === task) indexTask = undefined; });
  indexTask = { key, task };
  return task;
}

/** The library index: from memory or disk at once, refreshed when it is old. */
export async function jellyfinLibraryIndex(session: JellyfinSession): Promise<JellyfinLibraryIndex> {
  const key = indexKey(session);
  if (memoryIndex?.key !== key) {
    try {
      const stored = JSON.parse(await AsyncStorage.getItem(INDEX_KEY) ?? 'null') as typeof memoryIndex | null;
      if (stored?.key === key && stored.index?.movie && stored.index.series) memoryIndex = stored;
    } catch { /* A damaged index is rebuilt below. */ }
  }
  const known = memoryIndex?.key === key ? memoryIndex.index : undefined;
  if (!known) return refreshIndex(session);
  if (Date.now() - known.updatedAt > INDEX_FRESH_MS) void refreshIndex(session).catch(() => {});
  return known;
}

/** Whether the signed-in library has a movie or show, from the index alone. */
export function jellyfinHasTitle(index: JellyfinLibraryIndex | undefined, item: Pick<MediaItem, 'id' | 'type'>) {
  return !!index?.[item.type][item.id];
}

/** `unknown` covers a signed-out device and a failed check. Play stays
 * available then, so a network error never hides a title the server has. */
export type JellyfinAvailability = 'available' | 'missing' | 'unknown';

/** The answer from the index already in memory, without waiting. */
export function knownJellyfinAvailability(item: Pick<MediaItem, 'id' | 'type'>): JellyfinAvailability | undefined {
  if (!cachedSession || memoryIndex?.key !== indexKey(cachedSession)) return undefined;
  return jellyfinHasTitle(memoryIndex.index, item) ? 'available' : 'missing';
}

/** Whether the signed-in library has a title. A title outside the index is
 * looked up once, in case it was added after the index last refreshed. */
export async function loadJellyfinAvailability(item: Pick<MediaItem, 'id' | 'type'>, signal?: AbortSignal): Promise<JellyfinAvailability> {
  const session = await readJellyfinSession();
  if (!session) return 'unknown';
  try {
    const index = await jellyfinLibraryIndex(session);
    return await client.findItemId(session, index, item.type, item.id, signal) ? 'available' : 'missing';
  } catch (error) {
    if (signal?.aborted) throw error;
    return 'unknown';
  }
}

/** Whether Jellyfin can supply title metadata: a store build signed in to a server. */
export async function jellyfinMetadataAvailable() {
  return isStoreBuild && !!(await readJellyfinSession());
}

/** A title from the signed-in library, or null when the library does not
 * have it or the device is signed out. */
export async function loadJellyfinTitle(type: MediaType, id: string, signal?: AbortSignal): Promise<MediaItem | null> {
  const session = await readJellyfinSession();
  if (!session) return null;
  return client.loadTitle(session, await jellyfinLibraryIndex(session), type, id, signal);
}

/** Home for the signed-in library, or null on a signed-out device. With
 * `serverArtwork`, the cards use the server's own images. */
export async function loadJellyfinHome(signal?: AbortSignal, serverArtwork = false): Promise<JellyfinHome | null> {
  const session = await readJellyfinSession();
  if (!session) return null;
  const [movies, shows, index] = await Promise.all([
    client.loadRecentlyAdded(session, 'movie', signal, 24, serverArtwork),
    client.loadRecentlyAdded(session, 'series', signal, 24, serverArtwork),
    jellyfinLibraryIndex(session),
  ]);
  return { featured: jellyfinFeatured(movies, shows), sections: jellyfinHomeSections(movies, shows), index };
}

// Remembers which Jellyfin item each title or episode played, so progress
// reports reach the same item without another lookup.
const playedItems = new Map<string, { itemId: string; mediaSourceId?: string; started: boolean }>();

export const jellyfinSource = {
  kind: 'jellyfin' as const,

  async hasSession() {
    return !!(await readJellyfinSession());
  },

  async signIn(address: string, username: string, password: string, signal?: AbortSignal) {
    const session = await client.signIn(address, username, password, await deviceId(), signal);
    if (!session) throw new Error('Jellyfin did not accept this username and password.');
    if (signal?.aborted) return;
    await (await secureStore()).setItemAsync(SESSION_KEY, JSON.stringify(session))
      .catch(() => { throw new Error('Could not save the sign-in securely. Try again.'); });
    memoryIndex = undefined;
    playedItems.clear();
    await AsyncStorage.removeItem(INDEX_KEY).catch(() => {});
    // Load the index before the title source switches to this server.
    cachedSession = session;
    void refreshIndex(session).catch(() => {});
    applySession(session);
  },

  async signOut() {
    const session = await readJellyfinSession();
    // End the server session when possible. Signing out on this device must work offline.
    if (session) await client.signOut(session).catch(() => {});
    await (await secureStore()).deleteItemAsync(SESSION_KEY)
      .catch(() => { throw new Error('Could not sign out on this device. Try again.'); });
    applySession(null);
    memoryIndex = undefined;
    playedItems.clear();
    await AsyncStorage.removeItem(INDEX_KEY).catch(() => {});
  },

  async loadStreamSnapshot(target: StreamTarget, signal?: AbortSignal, onUpdate?: (snapshot: StreamSnapshot) => void): Promise<StreamSnapshot> {
    const session = await readJellyfinSession();
    if (!session) {
      const snapshot: StreamSnapshot = { streams: [], addons: [], pending: 0, total: 0, complete: true, signedIn: false };
      onUpdate?.(snapshot);
      return snapshot;
    }
    try {
      const snapshot = await client.loadStreamSnapshot(session, await jellyfinLibraryIndex(session), target, signal);
      const first = snapshot.streams[0]?.jellyfin;
      if (first) playedItems.set(streamTargetId(target), { itemId: first.itemId, started: false });
      onUpdate?.(snapshot);
      return snapshot;
    } catch (error) {
      if (signal?.aborted) throw error;
      const snapshot: StreamSnapshot = {
        streams: [], addons: [{ id: 'jellyfin', name: session.serverName }], pending: 0, total: 1, complete: true, signedIn: true,
        error: error instanceof Error ? error.message : 'Could not load this title from Jellyfin.',
      };
      onUpdate?.(snapshot);
      return snapshot;
    }
  },

  /** Continue Watching from the server, drawn with the same public artwork as other cards. */
  async loadContinueWatching(signal?: AbortSignal): Promise<ResumeItem[]> {
    const session = await readJellyfinSession();
    if (!session) return [];
    const entries = await client.loadResume(session, await jellyfinLibraryIndex(session), signal);
    return entries.map(({ itemId, ...entry }) => {
      playedItems.set(streamTargetId(entry.target), { itemId, started: false });
      return { ...entry, background: `https://images.metahub.space/background/medium/${entry.id}/img` };
    });
  },

  async saveResumePosition(item: MediaItem, target: StreamTarget, position: number, duration: number, ended: boolean, closed = false) {
    if (!Number.isFinite(position) || position <= 0 || !Number.isFinite(duration) || duration <= 0 || item.id !== target.id) return;
    const session = await readJellyfinSession();
    const played = playedItems.get(streamTargetId(target));
    if (!session || !played) return;
    const state = { itemId: played.itemId, mediaSourceId: played.mediaSourceId ?? played.itemId, position: Math.min(position, duration) };
    const reports = jellyfinReportsFor(played.started, ended, closed);
    played.started = !(ended || closed);
    for (const event of reports) await client.reportPlayback(session, event, state);
  },

  async clearResumePosition(item: { id: string; type: 'movie' | 'series'; target: StreamTarget }) {
    const session = await readJellyfinSession();
    const played = item.target.id === item.id ? playedItems.get(streamTargetId(item.target)) : undefined;
    if (!session || !played) return false;
    await client.clearResume(session, played.itemId);
    return true;
  },
};
