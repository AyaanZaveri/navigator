import { parseResumeItems } from './continue-watching';
import { validEpisode, type StreamChoice, type StreamSnapshot, type StreamTarget } from './stream-selection';
import { cinemetaPoster, parseCatalog, parseMedia, validMediaId, type MediaItem, type MediaType, type HomeSection } from './home-catalog';
export type { StreamChoice, StreamSnapshot, StreamTarget } from './stream-selection';

const STREMIO_API = 'https://api.strem.io/api';
const STREMIO_LINK = 'https://link.stremio.com';
const LINK_CODE = /^[a-zA-Z0-9_-]{4,128}$/;
const LINK_LIFETIME_MS = 300_000;
const ADDON_CONCURRENCY = 6;
/** Matches FINISHED_RATIO in the web app's lib/playback-completion.ts. */
const FINISHED_RATIO = 0.9;
type StreamFetch = (url: string, init: RequestInit) => Promise<Pick<Response, 'ok' | 'status' | 'json'>>;

export type StreamSessionStore = {
  read(): Promise<string | null>;
  write(key: string): Promise<void>;
  clear(): Promise<void>;
};
export function streamTargetId(target: StreamTarget) {
  if (!validMediaId(target.id)) throw new Error('Invalid title.');
  if (target.type !== 'series') return target.id;
  if (!validEpisode(target.season, target.episode)) {
    throw new Error('Select a series episode first.');
  }
  return `${target.id}:${target.season}:${target.episode}`;
}
function abortError() { return new DOMException('Request cancelled.', 'AbortError'); }
function record(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {};
}
const text = (value: unknown) => typeof value === 'string' && value.trim() ? value : undefined;
export const emptyStreamSnapshot = (knownSignedIn = false): StreamSnapshot => ({ streams: [], addons: [], pending: 0, total: 0, complete: false, signedIn: knownSignedIn ? true : null });

async function json(fetcher: StreamFetch, url: string, init: RequestInit, parent: AbortSignal | undefined, timeoutMs: number, source: string) {
  const controller = new AbortController();
  const abort = () => controller.abort();
  if (parent?.aborted) controller.abort();
  else parent?.addEventListener('abort', abort, { once: true });
  const timer = setTimeout(abort, timeoutMs);
  try {
    if (parent?.aborted) throw abortError();
    const response = await fetcher(url, { ...init, credentials: 'omit', signal: controller.signal, headers: { Accept: 'application/json', ...init.headers } });
    const body = record(await response.json().catch(() => null));
    if (controller.signal.aborted) throw abortError();
    return { response, body };
  } catch {
    if (parent?.aborted) throw abortError();
    if (controller.signal.aborted) throw new Error('Request timed out. Try again.');
    throw new Error(`Could not connect to ${source}. Check your connection and try again.`);
  } finally {
    clearTimeout(timer);
    parent?.removeEventListener('abort', abort);
  }
}

function supportsStream(manifest: Record<string, unknown>, type: StreamTarget['type'], id: string) {
  return Array.isArray(manifest.resources) && manifest.resources.some(resource => {
    const descriptor = record(resource);
    if (resource !== 'stream' && descriptor.name !== 'stream') return false;
    const types = descriptor.types ?? manifest.types;
    const prefixes = descriptor.idPrefixes ?? manifest.idPrefixes;
    return (!Array.isArray(types) || types.includes(type)) &&
      (!Array.isArray(prefixes) || prefixes.some(prefix => typeof prefix === 'string' && id.startsWith(prefix)));
  });
}

function streamAddonUrl(transport: string, type: StreamTarget['type'], id: string) {
  try {
    const url = new URL(transport.replace(/^stremio:\/\//i, 'https://'));
    if (!['https:', 'http:'].includes(url.protocol) || url.username || url.password || !url.pathname.endsWith('/manifest.json')) return null;
    url.pathname = url.pathname.replace(/\/manifest\.json$/, `/stream/${type}/${encodeURIComponent(id)}.json`);
    url.hash = '';
    return url.toString();
  } catch { return null; }
}

function headers(value: unknown) {
  return Object.fromEntries(Object.entries(record(value)).filter((entry): entry is [string, string] => typeof entry[1] === 'string'));
}

function parseStream(value: unknown, addon: StreamSnapshot['addons'][number], index: number): StreamChoice | null {
  const raw = record(value);
  if (!Object.keys(raw).length) return null;
  const hints = record(raw.behaviorHints);
  const proxy = record(hints.proxyHeaders);
  const stream: StreamChoice = {
    addonId: addon.id, addonName: addon.name, addonLogo: addon.logo, addonIndex: index,
    url: text(raw.url), externalUrl: text(raw.externalUrl), ytId: text(raw.ytId), infoHash: text(raw.infoHash),
    fileIdx: typeof raw.fileIdx === 'number' && Number.isSafeInteger(raw.fileIdx) && raw.fileIdx >= 0 ? raw.fileIdx : undefined,
    name: text(raw.name), title: text(raw.title), description: text(raw.description),
    behaviorHints: {
      filename: text(hints.filename), videoHash: text(hints.videoHash),
      videoSize: typeof hints.videoSize === 'number' && Number.isFinite(hints.videoSize) && hints.videoSize >= 0 ? hints.videoSize : undefined,
      notWebReady: hints.notWebReady === true,
      proxyHeaders: { request: headers(proxy.request), response: headers(proxy.response) },
    },
    subtitles: Array.isArray(raw.subtitles) ? raw.subtitles.flatMap(value => {
      const sub = record(value);
      const id = text(sub.id), url = text(sub.url), lang = text(sub.lang);
      return id && url && lang ? [{ id, url, lang, label: text(sub.label) }] : [];
    }) : undefined,
  };
  // Provider notices are useful context even without a playable URL.
  return stream.url || stream.externalUrl || stream.infoHash || stream.ytId || stream.name || stream.title || stream.description ? stream : null;
}

export function createStreamClient(session: StreamSessionStore, fetcher: StreamFetch = (...args) => fetch(...args)) {
  let writes = Promise.resolve();
  // An expired response from an old session must not erase a newer sign-in.
  function mutateSession(action: () => Promise<void>) {
    const operation = writes.then(action);
    writes = operation.catch(() => {});
    return operation;
  }

  function stremioRequest(method: 'login' | 'addonCollectionGet' | 'getUser' | 'datastoreGet' | 'datastorePut', body: Record<string, unknown>, signal?: AbortSignal) {
    return json(fetcher, `${STREMIO_API}/${method}`, {
      method: 'POST', redirect: 'error', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
    }, signal, 12_000, 'Stremio');
  }

  function linkRequest(path: string, timeoutMs: number, signal?: AbortSignal) {
    return json(fetcher, `${STREMIO_LINK}/api/${path}`, {
      redirect: 'error', cache: 'no-store', headers: { 'Cache-Control': 'no-store' },
    }, signal, timeoutMs, 'Stremio');
  }

  function saveSession(authKey: string, signal?: AbortSignal) {
    return mutateSession(async () => {
      if (signal?.aborted) throw abortError();
      await session.write(authKey);
    });
  }

  async function startLink(signal?: AbortSignal) {
    const { response, body } = await linkRequest('create?type=Create', 10_000, signal);
    const code = text(record(body.result).code);
    if (!response.ok || !code || !LINK_CODE.test(code)) {
      throw new Error('Could not open Stremio sign-in. Try again.');
    }
    return { code, url: `${STREMIO_LINK}/${encodeURIComponent(code)}`, expiresAt: Date.now() + LINK_LIFETIME_MS };
  }

  async function finishLink(code: string, signal?: AbortSignal): Promise<'pending' | 'signed-in' | 'expired'> {
    if (signal?.aborted) throw abortError();
    if (!LINK_CODE.test(code)) return 'expired';
    let authKey: string;
    try {
      const { response, body } = await linkRequest(`read?type=Read&code=${encodeURIComponent(code)}`, 8_000, signal);
      const error = record(body.error);
      if (response.status === 410 || /\bexpired\b/i.test(text(error.message) ?? '')) return 'expired';
      const receivedKey = text(record(body.result).authKey);
      if (!response.ok || body.error || !receivedKey || receivedKey.length > 1024) return 'pending';
      const account = await stremioRequest('getUser', { type: 'GetUser', authKey: receivedKey }, signal);
      if (!account.response.ok || account.body.error || !Object.keys(record(account.body.result)).length) return 'pending';
      authKey = receivedKey;
    } catch {
      if (signal?.aborted) throw abortError();
      return 'pending';
    }
    await saveSession(authKey, signal);
    return 'signed-in';
  }

  async function signIn(email: string, password: string, signal?: AbortSignal) {
    const { response, body } = await stremioRequest('login', { type: 'Login', email, password, facebook: false }, signal);
    const authKey = text(record(body.result).authKey);
    if (response.status === 429) throw new Error('Too many sign-in attempts. Wait before trying again.');
    if (response.status === 401 || (response.ok && body.error)) throw new Error('Stremio could not sign you in. Check your email and password.');
    if (!response.ok || !authKey) throw new Error('Could not sign in to Stremio. Try again.');
    await saveSession(authKey, signal);
  }

  async function signOut(signal?: AbortSignal) {
    await mutateSession(async () => {
      if (signal?.aborted) throw abortError();
      await session.clear();
    });
  }

  // Settings only needs local session presence, never the saved session key.
  async function hasSession(signal?: AbortSignal): Promise<boolean> {
    if (signal?.aborted) throw abortError();
    await writes;
    if (signal?.aborted) throw abortError();
    const signedIn = Boolean(await session.read());
    if (signal?.aborted) throw abortError();
    return signedIn;
  }

  async function saveResumePosition(item: MediaItem, target: StreamTarget, position: number, duration: number, ended: boolean) {
    if (!Number.isFinite(position) || position <= 0 || !Number.isFinite(duration) || duration <= 0 || item.id !== target.id) return;
    const videoId = streamTargetId(target);
    await mutateSession(async () => {
      const authKey = await session.read();
      if (!authKey) return;
      const { response, body } = await stremioRequest('datastoreGet', { authKey, collection: 'libraryItem', ids: [item.id], all: false });
      if (!response.ok || body.error || !Array.isArray(body.result)) throw new Error('Could not read playback progress.');
      const existing = body.result.map(record).find(row => (row._id ?? row.id) === item.id && row.type === item.type) ?? {};
      const state = record(existing.state);
      const sameVideo = !state.video_id || state.video_id === videoId;
      // Like the web player, 90% of the runtime finishes the video, so stopping at the credits marks it watched.
      const finished = ended || position >= duration * FINISHED_RATIO;
      const wasWatched = sameVideo && Number(state.flaggedWatched) > 0;
      const now = new Date().toISOString();
      const changes = [{
        ...existing, _id: item.id, name: existing.name ?? item.name, type: item.type,
        poster: existing.poster ?? item.poster ?? cinemetaPoster(item.id), posterShape: existing.posterShape ?? 'poster',
        removed: existing.removed ?? true, temp: existing.removed === true ? true : existing.temp ?? true, _ctime: existing._ctime ?? now, _mtime: now,
        state: { ...state, video_id: videoId, lastWatched: now, duration: Math.round(duration * 1000),
          timeOffset: finished ? 0 : Math.round(Math.min(position, duration) * 1000),
          timeWatched: sameVideo ? state.timeWatched ?? 0 : 0,
          flaggedWatched: finished || wasWatched ? 1 : 0,
          overallTimeWatched: state.overallTimeWatched ?? 0,
          timesWatched: (Number(state.timesWatched) || 0) + (finished && !wasWatched ? 1 : 0), noNotif: state.noNotif ?? false },
      }];
      const saved = await stremioRequest('datastorePut', { authKey, collection: 'libraryItem', changes });
      if (!saved.response.ok || saved.body.error) throw new Error('Could not save playback progress.');
    });
  }

  /** Clear only the resume position. Keep watched history and library
   * membership. A stale card must not clear a different episode started elsewhere. */
  async function clearResumePosition(item: { id: string; type: 'movie' | 'series'; target: StreamTarget }) {
    if (item.target.id !== item.id) return false;
    const videoId = item.target.type === 'series' ? streamTargetId(item.target) : undefined;
    let cleared = false;
    await mutateSession(async () => {
      const authKey = await session.read();
      if (!authKey) return;
      const { response, body } = await stremioRequest('datastoreGet', { authKey, collection: 'libraryItem', ids: [item.id], all: false });
      if (!response.ok || body.error || !Array.isArray(body.result)) throw new Error('Could not read Continue Watching.');
      const existing = body.result.map(record).find(row => (row._id ?? row.id) === item.id && row.type === item.type);
      const state = record(existing?.state);
      if (!existing || !Object.keys(state).length) return;
      if (videoId && state.video_id && state.video_id !== videoId) return;
      const saved = await stremioRequest('datastorePut', { authKey, collection: 'libraryItem',
        changes: [{ ...existing, _mtime: new Date().toISOString(), state: { ...state, timeOffset: 0 } }] });
      if (!saved.response.ok || saved.body.error) throw new Error('Could not update Continue Watching.');
      cleared = true;
    });
    return cleared;
  }

  async function loadContinueWatching(signal?: AbortSignal) {
    await writes;
    const authKey = await session.read();
    if (!authKey) return [];
    const { response, body } = await stremioRequest('datastoreGet', { authKey, collection: 'libraryItem', ids: [], all: true }, signal);
    if (signal?.aborted) throw abortError();
    if (await session.read() !== authKey || response.status === 401 || record(body.error).code === 1) return [];
    if (!response.ok || body.error || !Array.isArray(body.result)) throw new Error('Could not load Continue Watching.');
    return parseResumeItems(body.result);
  }

  async function loadHomeCatalogs(signal?: AbortSignal, preserveMissingArtwork = false): Promise<HomeSection[]> {
    await writes;
    const authKey = await session.read();
    if (!authKey) return [];
    const { response, body } = await stremioRequest('addonCollectionGet', { type: 'AddonCollectionGet', authKey, update: false }, signal);
    if (response.status === 401 || record(body.error).code === 1) return [];
    const installed = record(body.result).addons;
    if (!response.ok || !Array.isArray(installed)) throw new Error('Could not load your add-ons.');
    const seen = new Set<string>();
    const label = (value: string) => value.split(/[-_ ]+/).filter(Boolean).map(part => part.charAt(0).toUpperCase() + part.slice(1)).join(' ');
    const entries = installed.flatMap(value => {
      const addon = record(value);
      const catalogs = record(addon.manifest).catalogs;
      const transport = text(addon.transportUrl);
      if (!transport || !Array.isArray(catalogs)) return [];
      return catalogs.flatMap(raw => {
        const catalog = record(raw);
        const type = catalog.type === 'movie' ? 'movie' as const : catalog.type === 'series' ? 'series' as const : undefined;
        const id = text(catalog.id);
        if (!id || (type !== 'movie' && type !== 'series')) return [];
        if (Array.isArray(catalog.extra) && catalog.extra.some(extra => record(extra).isRequired === true)) return [];
        try {
          const url = new URL(transport.replace(/^stremio:\/\//i, 'https://'));
          if (url.protocol !== 'https:' || url.username || url.password || !url.pathname.endsWith('/manifest.json')) return [];
          url.pathname = url.pathname.replace(/\/manifest\.json$/, `/catalog/${type}/${encodeURIComponent(id)}.json`);
          url.hash = '';
          const endpoint = url.toString();
          if (seen.has(endpoint)) return [];
          seen.add(endpoint);
          const name = label(text(catalog.name) ?? id);
          const typeLabel = label(type);
          return [{ endpoint, type, key: `addon-catalog-${seen.size}`, sectionName: name.toLowerCase() === typeLabel.toLowerCase() ? typeLabel : `${name} • ${typeLabel}` }];
        } catch { return []; }
      });
    });
    const sections: (HomeSection | undefined)[] = Array(entries.length);
    let next = 0;
    await Promise.all(Array.from({ length: Math.min(ADDON_CONCURRENCY, entries.length) }, async () => {
      while (!signal?.aborted && next < entries.length) {
        const index = next++;
        const entry = entries[index];
        try {
          const { response, body } = await json(fetcher, entry.endpoint, { redirect: 'error' }, signal, 8000, 'the add-on');
          if (!response.ok) continue;
          const mediaItems = parseCatalog(body.metas, entry.type).slice(0, 12).map(item => preserveMissingArtwork ? item : ({ ...item, poster: item.poster ?? cinemetaPoster(item.id) }));
          if (mediaItems.length) sections[index] = { key: entry.key, sectionName: entry.sectionName, mediaItems };
        } catch { /* One unavailable catalog must not hide other catalogs. */ }
      }
    }));
    if (signal?.aborted) throw abortError();
    return sections.filter((section): section is HomeSection => !!section);
  }

  async function loadAddonTitle(type: MediaType, id: string, signal?: AbortSignal): Promise<MediaItem | null> {
    if (!validMediaId(id)) return null;
    await writes;
    const authKey = await session.read();
    if (!authKey) return null;
    const { response, body } = await stremioRequest('addonCollectionGet', { type: 'AddonCollectionGet', authKey, update: false }, signal);
    const addons = record(body.result).addons;
    if (!response.ok || !Array.isArray(addons)) return null;
    const endpoints = [...new Set(addons.flatMap(value => {
      const addon = record(value);
      const manifest = record(addon.manifest);
      const transport = text(addon.transportUrl);
      if (!transport || !Array.isArray(manifest.resources)) return [];
      const supported = manifest.resources.some(resource => {
        const descriptor = record(resource);
        if (resource !== 'meta' && descriptor.name !== 'meta') return false;
        const types = descriptor.types ?? manifest.types;
        const prefixes = descriptor.idPrefixes ?? manifest.idPrefixes;
        return (!Array.isArray(types) || types.includes(type)) &&
          (!Array.isArray(prefixes) || prefixes.some(prefix => typeof prefix === 'string' && id.startsWith(prefix)));
      });
      if (!supported) return [];
      try {
        const url = new URL(transport.replace(/^stremio:\/\//i, 'https://'));
        if (url.protocol !== 'https:' || url.username || url.password || !url.pathname.endsWith('/manifest.json')) return [];
        // The selected public provider already supplies Cinemeta metadata.
        // Its installed copy must not win against an opted-in custom add-on.
        if (manifest.id === 'com.linvo.cinemeta' || /^(?:v3-cinemeta|cinemeta-live|cinemeta)\.strem\.io$/.test(url.hostname)) return [];
        url.pathname = url.pathname.replace(/\/manifest\.json$/, `/meta/${type}/${id}.json`);
        url.hash = '';
        return [url.toString()];
      } catch { return []; }
    }))].slice(0, ADDON_CONCURRENCY);

    const controller = new AbortController();
    const abort = () => controller.abort();
    if (signal?.aborted) abort();
    else signal?.addEventListener('abort', abort, { once: true });
    try {
      const item = await Promise.any(endpoints.map(async endpoint => {
        const { response, body } = await json(fetcher, endpoint, { redirect: 'error' }, controller.signal, 4000, 'the add-on');
        const parsed = response.ok ? parseMedia(body.meta, type) : null;
        if (!parsed || parsed.id !== id) throw new Error('Title unavailable');
        return parsed;
      })).catch(() => null);
      if (signal?.aborted) throw abortError();
      return await session.read() === authKey ? item : null;
    } finally {
      controller.abort();
      signal?.removeEventListener('abort', abort);
    }
  }

  async function loadStreamSnapshot(target: StreamTarget, signal?: AbortSignal, onSnapshot?: (snapshot: StreamSnapshot) => void): Promise<StreamSnapshot> {
    const base = emptyStreamSnapshot();
    const signedOut = { ...base, complete: true, signedIn: false };
    let snapshot = base;
    const emit = (value: StreamSnapshot) => {
      if (signal?.aborted) throw abortError();
      snapshot = value;
      onSnapshot?.(value);
      return value;
    };
    try {
      const id = streamTargetId(target);
      if (signal?.aborted) throw abortError();
      await writes;
      const authKey = await session.read();
      if (!authKey) return emit(signedOut);
      emit({ ...base, signedIn: true });
      const { response, body } = await stremioRequest('addonCollectionGet', { type: 'AddonCollectionGet', authKey, update: false }, signal);
      if (response.status === 401 || record(body.error).code === 1) {
        await mutateSession(async () => {
          if (signal?.aborted) throw abortError();
          if (await session.read() === authKey) await session.clear();
        });
        return emit(signedOut);
      }
      const installed = record(body.result).addons;
      if (!response.ok || !Array.isArray(installed)) throw new Error('Could not load your add-ons from Stremio. Try again.');
      const seen = new Set<string>();
      const applicable = installed.flatMap(value => {
        const addon = record(value);
        const manifest = record(addon.manifest);
        const transport = text(addon.transportUrl);
        if (!transport || !supportsStream(manifest, target.type, id)) return [];
        const url = streamAddonUrl(transport, target.type, id);
        if (!url || seen.has(url)) return [];
        seen.add(url);
        // An installed URL can contain provider configuration or credentials.
        // Keep it outside the snapshot, display text, and row identifiers.
        return [{ url, addon: { id: `addon-${seen.size}`, name: text(manifest.name) || 'Add-on', logo: text(manifest.logo) } }];
      });
      const addons = applicable.map(item => item.addon);
      emit({ ...snapshot, addons, total: addons.length, pending: addons.length, complete: addons.length === 0 });

      const results: StreamChoice[][] = addons.map(() => []);
      let nextIndex = 0;
      async function worker() {
        while (!signal?.aborted && nextIndex < applicable.length) {
          const index = nextIndex++;
          const { url, addon } = applicable[index];
          let error: string | undefined;
          try {
            const { response: result, body: payload } = await json(fetcher, url, {}, signal, 30_000, 'the add-on');
            if (!result.ok || !Array.isArray(payload.streams)) throw new Error('Invalid add-on response.');
            results[index] = payload.streams.flatMap(raw => {
              const stream = parseStream(raw, addon, index);
              return stream ? [stream] : [];
            });
          } catch {
            if (signal?.aborted) return;
            error = addons.length === 1 ? 'The add-on could not load streams.' : 'Some add-ons could not load streams.';
          }
          const pending = snapshot.pending - 1;
          emit({ ...snapshot, streams: results.flat(), pending, complete: pending === 0, error: snapshot.error ?? error });
        }
      }
      await Promise.all(Array.from({ length: Math.min(ADDON_CONCURRENCY, addons.length) }, worker));
      if (signal?.aborted) throw abortError();
      return snapshot;
    } catch (error) {
      if (signal?.aborted) throw abortError();
      return emit({ ...snapshot, pending: 0, complete: true, error: error instanceof Error ? error.message : 'Could not load streams.' });
    }
  }

  return { startLink, finishLink, signIn, signOut, hasSession, loadStreamSnapshot, loadHomeCatalogs, loadAddonTitle, loadContinueWatching, saveResumePosition, clearResumePosition };
}
