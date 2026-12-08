"use server";

import { releaseYear } from "@/lib/media/release-year";
import { outboundFetch } from "@/lib/server/outbound-fetch";
import { readCatalog } from "@/lib/server/catalog-cache";
import { streamAddonIdentities } from "@/lib/server/stream-addon-identity";
import { listsOnHome } from "@/lib/home-catalogs";

import { cinemetaTitleArtwork, publicArtworkUrl, providerArtworkUrl } from "@/lib/artwork";
import { resolveMediaArtwork, resolveArtworkList } from "@/lib/server/media-artwork";
import { getMetadataProvider, getPreferAddonMetadata, type MetadataProvider } from "@/lib/server/metadata-provider";
import { getTMDBArtwork, getTMDBTextlessBackdrop } from "@/lib/tmdb-artwork";

import type {
  StremioAddon,
  StremioMetaPreview,
  StremioMeta,
  StremioStream,
  MediaItem,
  StremioCatalogResponse,
  StremioMetaResponse,
  StremioStreamResponse,
} from "@/types/stremio";
import { getAuthData } from "@/lib/server/auth";
import { readLibrary, writeLibrary } from "@/lib/server/sync/store";
import { SyncRequestError } from "@/lib/server/sync/types";
import { libraryItemModified } from "@/lib/server/sync/merge";
import { getInstalledAddons } from "./auth";
import { completeMediaDescription } from "@/lib/media-description";
import { mergePlaybackDetails } from "@/lib/media/playback-details";
import { markVideoWatched, orderedEpisodeIds, watchedVideoIds } from "@/lib/stremio-watched";
import { episodeCoordinates, FINISHED_RATIO, followingEpisode, playbackFinished } from "@/lib/playback-completion";
import { fetchEpisodes } from "./tv-shows";
import { resolveTMDBPlaybackId } from "@/lib/tmdb-discovery";
import { parseSeriesRouteId } from "@/lib/series-route";
import { cookies } from "next/headers";
import { parseJellyfinStream } from "@/lib/media/jellyfin-playback";
import { JELLYFIN_COOKIE, readJellyfinSession } from "@/lib/server/jellyfin/session";
import { reportJellyfinPlayback } from "@/lib/server/jellyfin/playstate";

const ADDON_RESOURCE_TIMEOUT_MS = 3_500;

// ─── Helpers ─────────────────────────────────────────────────────

function addonSupportsResource(
  addon: StremioAddon,
  resource: string,
  type?: string
): boolean {
  return addon.manifest.resources.some((r) => {
    if (typeof r === "string") return r === resource;
    if (r.name !== resource) return false;
    if (!type) return true;
    // Some addon manifests omit `types` for generic stream resources.
    if (!r.types || r.types.length === 0) return true;
    return r.types.includes(type);
  });
}

function addonSupportsCatalog(addon: StremioAddon): boolean {
  return (
    addon.manifest.catalogs.length > 0 &&
    addonSupportsResource(addon, "catalog")
  );
}

async function fetchAddonResource<T>(
  transportUrl: string,
  path: string,
  init?: Parameters<typeof fetch>[1]
): Promise<T | null> {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), ADDON_RESOURCE_TIMEOUT_MS);

  try {
    await getAuthData();
    // The transport URL may already end with /manifest.json — strip to base
    const base = transportUrl.replace(/\/manifest\.json$/, "");
    const url = `${base}/${path}`;

    const shouldBypassDataCache = path.startsWith("catalog/");

    const response = await outboundFetch(url, {
      ...(init ?? {}),
      signal: init?.signal ? AbortSignal.any([init.signal, controller.signal]) : controller.signal,
      ...(init?.cache || init?.next
        ? {}
        : shouldBypassDataCache
          ? { cache: "no-store" }
          : { next: { revalidate: 300 } }),
    });

    if (!response.ok) return null;
    return await response.json();
  } catch {
    init?.signal?.throwIfAborted();
    return null;
  } finally {
    clearTimeout(timeout);
  }
}

function metaPreviewToMediaItem(
  meta: StremioMetaPreview,
  addonTransportUrl?: string
): MediaItem {
  return {
    id: meta.id,
    type: meta.type as MediaItem["type"],
    name: meta.name,
    poster: publicArtworkUrl(meta.poster),
    background: publicArtworkUrl(meta.background),
    logo: publicArtworkUrl(meta.logo),
    description: meta.description,
    releaseInfo: meta.releaseInfo,
    imdbRating: meta.imdbRating,
    genres: normalizeStringList(meta.genres),
    links: meta.links,
    addonTransportUrl,
  };
}

function normalizeStringList(value: unknown): string[] | undefined {
  if (Array.isArray(value)) {
    const items = value
      .map((item) => (typeof item === "string" ? item.trim() : ""))
      .filter(Boolean);
    return items.length > 0 ? items : undefined;
  }

  if (typeof value === "string") {
    const items = value
      .split(/,\s*/)
      .map((item) => item.trim())
      .filter(Boolean);
    return items.length > 0 ? items : undefined;
  }

  return undefined;
}

function fullMetaToMediaItem(
  meta: StremioMeta,
  addonTransportUrl?: string
): MediaItem {
  return {
    ...metaPreviewToMediaItem(meta, addonTransportUrl),
    cast: normalizeStringList(meta.cast),
    director: normalizeStringList(meta.director),
    writer: normalizeStringList(meta.writer),
    runtime: meta.runtime,
    year: releaseYear(meta.year, meta.releaseInfo),
    videos: meta.videos?.map((video) => ({
      ...video,
      thumbnail: publicArtworkUrl(video.thumbnail),
    })),
    trailers: meta.trailers,
    behaviorHints: meta.behaviorHints,
  };
}

function hasText(value: unknown): value is string {
  return typeof value === "string" && value.trim().length > 0;
}

function isUsableMediaDetails(item: MediaItem): boolean {
  if (!hasText(item.name)) return false;

  return Boolean(
    hasText(item.poster) ||
      hasText(item.background) ||
      hasText(item.logo) ||
      hasText(item.description) ||
      hasText(item.releaseInfo) ||
      hasText(item.runtime) ||
      typeof item.year === "number" ||
      (Array.isArray(item.genres) && item.genres.length > 0) ||
      (Array.isArray(item.cast) && item.cast.length > 0) ||
      (Array.isArray(item.director) && item.director.length > 0)
  );
}

// ─── Catalog / Browse ────────────────────────────────────────────

export async function fetchCatalogItems(
  type: string = "movie",
  catalogId: string = "top",
  addonTransportUrl?: string,
  signal?: AbortSignal,
  maxItems = 20,
  throwOnError = false,
): Promise<MediaItem[]> {
  try {
    signal?.throwIfAborted();
    if (addonTransportUrl) {
      return await readCatalog(
        addonTransportUrl, type, catalogId,
        meta => metaPreviewToMediaItem(meta, addonTransportUrl), signal, maxItems,
      );
    }

    const addons = await getInstalledAddons();

    const targets = addons.filter((a) => addonSupportsCatalog(a));

    const results: MediaItem[] = [];

    for (const addon of targets) {
      // Find a matching catalog entry
      const catalog = addon.manifest.catalogs.find(
        (c) => c.type === type && (c.id === catalogId || catalogId === "top")
      );

      if (!catalog) continue;

      const items = await readCatalog(
        addon.transportUrl, type, catalog.id,
        meta => metaPreviewToMediaItem(meta, addon.transportUrl), signal, maxItems,
      ).catch(() => { signal?.throwIfAborted(); return [] as MediaItem[]; });
      results.push(...items);
    }

    return results;
  } catch (error) {
    signal?.throwIfAborted();
    if (throwOnError) throw error;
    console.error("Failed to fetch catalog items:", error);
    return [];
  }
}

export async function fetchMovies(limit: number = 20): Promise<MediaItem[]> {
  const items = await fetchCatalogItems("movie", "top", undefined, undefined, limit);
  return items.slice(0, limit);
}

export async function fetchTVShows(limit: number = 20): Promise<MediaItem[]> {
  const items = await fetchCatalogItems("series", "top", undefined, undefined, limit);
  return items.slice(0, limit);
}

// ─── Metadata ────────────────────────────────────────────────────

export async function fetchMediaDetails(mediaItemId: string, type: string = "movie", signal?: AbortSignal, options?: { playback?: boolean }): Promise<MediaItem | null> {
  // Use the same cache key for encoded route params and API query parameters.
  try { mediaItemId = decodeURIComponent(mediaItemId); } catch { /* Preserve invalid IDs for the existing validation. */ }
  const { metadataIdentity } = await import("@/lib/server/metadata-identity");
  const { serverMetadataCache, opaqueMetadataIdentity } = await import("@/lib/server/metadata-cache");
  const { titleEnvelope } = await import("@/lib/media/metadata");
  const { scope, revision, provider, tmdbConfigured, preferAddonMetadata } = await metadataIdentity();
  const preferredProvider = provider === "auto" || provider === "tmdb" ? (tmdbConfigured ? "tmdb" : "cinemeta") : provider;
  return serverMetadataCache.read(opaqueMetadataIdentity([scope, revision, "title", mediaItemId, type, Boolean(options?.playback)]), async sharedSignal => {
    let item = await fetchMediaDetailsUncached(mediaItemId, type, sharedSignal, preferredProvider, options, preferAddonMetadata);
    // Age ratings are optional. Do not add a provider lookup to playback startup.
    if (item && !options?.playback && (type === "movie" || type === "series") && item.type === type) {
      // Optional score and age-rating enrichment run together. Neither may
      // delay playback startup or replace the chosen title metadata.
      const base = item;
      const [ratings, contentRating] = await Promise.all([
        import("@/lib/server/title-review-scores").then(module => module.enrichTitleReviewScores(base, sharedSignal)).catch(() => base),
        tmdbConfigured && !base.contentRating && base.ratingSource !== "TMDB" && /^tt\d+$/.test(base.id)
          ? import("@/lib/tmdb-discovery").then(module => module.getTMDBContentRating(base.tmdbId ? `tmdb:${base.tmdbId}` : base.id, type, sharedSignal)).catch(() => undefined)
          : undefined,
      ]);
      item = contentRating ? { ...ratings, contentRating } : ratings;
    }
    if (item) titleEnvelope(item, Date.now());
    return item;
  }, signal);
}

async function fetchMediaDetailsUncached(
  mediaItemId: string,
  type: string,
  signal: AbortSignal,
  provider: MetadataProvider,
  options?: { playback?: boolean },
  preferAddonMetadata = false,
): Promise<MediaItem | null> {
  try {
    const builtInDetails = async (id = mediaItemId) => {
      if ((type !== "movie" && type !== "series") || !/^tt\d+$/.test(id)) return null;
      if (options?.playback) await getAuthData();
      const { cinemetaMetadata } = await import("@/lib/cinemeta");
      const meta = await cinemetaMetadata(type, id, signal);
      if (!meta) return null;
      const tmdbId = typeof meta.moviedb_id === "number" || (typeof meta.moviedb_id === "string" && /^\d+$/.test(meta.moviedb_id))
        ? Number(meta.moviedb_id) : undefined;
      return { ...fullMetaToMediaItem(meta), imdbId: id,
        tmdbId: tmdbId && Number.isSafeInteger(tmdbId) && tmdbId > 0 ? tmdbId : undefined };
    };
    if (/^tmdb:[1-9]\d*$/.test(mediaItemId) && (type === "movie" || type === "series")) {
      if (options?.playback) await getAuthData();
      const { tmdbMediaItem, resolveTMDBPlaybackId } = await import("@/lib/tmdb-discovery");
      if (preferAddonMetadata || provider === "cinemeta" || (options?.playback && provider !== "tmdb")) {
        try {
          const resolved = await resolveTMDBPlaybackId(mediaItemId, type, signal);
          if (resolved !== mediaItemId) {
            const details = preferAddonMetadata || (options?.playback && provider !== "cinemeta")
              ? await fetchMediaDetails(resolved, type, signal, options)
              : await builtInDetails(resolved);
            if (details) return provider === "cinemeta" || preferAddonMetadata ? { ...details, tmdbId: Number(mediaItemId.slice(5)), imdbId: resolved } : details;
          }
        } catch { signal?.throwIfAborted(); }
      }
      return await tmdbMediaItem(mediaItemId, type, signal);
    }
    if (!preferAddonMetadata && /^tt\d+$/.test(mediaItemId) && (type === "movie" || type === "series")) {
      if (provider === "cinemeta") {
        const details = await builtInDetails().catch(() => { signal.throwIfAborted(); return null; });
        if (details) return details;
      } else if (provider === "tmdb") {
        if (options?.playback) await getAuthData();
        const { tmdbMediaItem } = await import("@/lib/tmdb-discovery");
        const details = await tmdbMediaItem(mediaItemId, type, signal).catch(() => { signal.throwIfAborted(); return null; });
        if (details) return options?.playback ? { ...details, id: mediaItemId } : details;
        const fallback = await builtInDetails().catch(() => { signal.throwIfAborted(); return null; });
        if (fallback) return fallback;
      }
    }
    const preferredFallback = async () => {
      if (provider === "tmdb" && (type === "movie" || type === "series")) {
        const { tmdbMediaItem } = await import("@/lib/tmdb-discovery");
        const details = await tmdbMediaItem(mediaItemId, type, signal).catch(() => { signal.throwIfAborted(); return null; });
        if (details) return options?.playback ? { ...details, id: mediaItemId } : details;
      }
      return builtInDetails();
    };
    const addons = await getInstalledAddons();

    // Try addons that support meta for this type  
    const metaAddons = addons.filter((a) =>
      addonSupportsResource(a, "meta", type)
    );

    const metaRequests = metaAddons.map(async (addon) => {
      const data = await fetchAddonResource<StremioMetaResponse>(
        addon.transportUrl,
        `meta/${type}/${mediaItemId}.json`,
        { signal }
      );

      if (!data?.meta) {
        throw new Error("Addon did not return metadata.");
      }

      return resolveMediaArtwork(fullMetaToMediaItem(data.meta, addon.transportUrl), true,
        async (id, mediaType, kind) => (provider === "cinemeta" ? cinemetaTitleArtwork(id, kind) : undefined)
          ?? await getTMDBArtwork(id, mediaType, kind) ?? cinemetaTitleArtwork(id, kind));
    });

    if (options?.playback) {
      let merged: MediaItem | null = null;
      const arrivals = metaRequests.map(async pending => {
        const item = await pending;
        merged = merged ? mergePlaybackDetails(item, merged) : mergePlaybackDetails(item);
        return merged;
      });
      // Return as soon as the player's core fields are complete, or all bounded
      // provider requests settle. Synopsis repair must never delay the player.
      const complete = Promise.any(arrivals.map(async pending => {
        const item = await pending;
        if (!item.name || !item.year || !item.runtime || !item.imdbRating || !item.cast?.length) throw new Error("Partial player metadata");
        return item;
      })).catch(() => null);
      const settled = Promise.allSettled(arrivals).then(() => merged);
      const result = await Promise.race([complete.then(async item => item || await settled), settled]);
      if (result || (type !== "movie" && type !== "series")) return result;
      const builtIn = await preferredFallback().catch(() => { signal?.throwIfAborted(); return null; });
      if (builtIn) return builtIn;
      const { tmdbMediaItem } = await import("@/lib/tmdb-discovery");
      return await tmdbMediaItem(mediaItemId, type, signal);
    }

    const withCompleteDescription = (item: MediaItem) =>
      completeMediaDescription(
        item,
        metaRequests,
        /^tt\d+$/.test(mediaItemId) && (type === "movie" || type === "series")
          ? async () => {
              // Cinemeta v3 can return a truncated synopsis. Its live endpoint
              // can supply a complete description for the same IMDb id.
              const data = await fetchAddonResource<StremioMetaResponse>(
                "https://cinemeta-live.strem.io",
                `meta/${type}/${mediaItemId}.json`,
                { signal },
              );
              return data?.meta?.id === mediaItemId
                ? data.meta.description
                : undefined;
            }
          : undefined,
      );

    if (type !== "movie") {
      const item = await Promise.any(metaRequests).catch(() => null);
      return item ? await withCompleteDescription(item) : await preferredFallback();
    }

    const usableMetaResult = await Promise.any(
      metaRequests.map(async (request) => {
        const item = await request;
        if (!isUsableMediaDetails(item)) {
          throw new Error("Addon returned incomplete metadata.");
        }

        return item;
      })
    ).catch(() => null);

    if (usableMetaResult) return await withCompleteDescription(usableMetaResult);

    const settledMetaResults = await Promise.allSettled(metaRequests);
    const fallbackMeta = settledMetaResults.find(
      (result): result is PromiseFulfilledResult<MediaItem> =>
        result.status === "fulfilled" && hasText(result.value.name)
    );

    return fallbackMeta ? await withCompleteDescription(fallbackMeta.value) : await preferredFallback();
  } catch (error) {
    signal?.throwIfAborted();
    console.error("Failed to fetch media details:", error);
    return null;
  }
}

// ─── Streams ─────────────────────────────────────────────────────

export async function fetchStreams(
  mediaItemId: string,
  type: string = "movie"
): Promise<StremioStream[]> {
  try {
    const targets = await getStreamAddonTargets(type);
    const results = await Promise.all(
      targets.map((target) =>
        fetchStreamsFromAddon(mediaItemId, type, target.transportUrl, target.name)
      )
    );
    return results.flat();
  } catch (error) {
    console.error("Failed to fetch streams:", error);
    return [];
  }
}

export interface StreamAddonTarget {
  id: string;
  name: string;
  transportUrl: string;
}

export async function getStreamAddonTargets(
  type: string = "movie"
): Promise<StreamAddonTarget[]> {
  try {
    const addons = await getInstalledAddons();

    return streamAddonIdentities(addons)
      .filter(({ addon }) => addonSupportsResource(addon, "stream", type))
      .map(({ id, addon }) => ({
        id,
        name: addon.manifest.name || "Unknown addon",
        transportUrl: addon.transportUrl,
      }));
  } catch (error) {
    console.error("Failed to fetch stream addon targets:", error);
    return [];
  }
}

export async function fetchStreamsFromAddon(
  mediaItemId: string,
  type: string = "movie",
  addonTransportUrl: string,
  addonName?: string,
  signal?: AbortSignal
): Promise<StremioStream[]> {
  try {
    const streamRequestHeaders = {
      Referer: "https://web.stremio.com/",
      "User-Agent":
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36",
      Accept: "application/json, text/plain, */*",
    };

    const data = await fetchAddonResource<StremioStreamResponse>(
      addonTransportUrl,
      `stream/${type}/${mediaItemId}.json`,
      { headers: streamRequestHeaders, cache: "no-store", signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(30_000)]) : AbortSignal.timeout(30_000) }
    );

    if (!data?.streams?.length) {
      return [];
    }

    return data.streams.map((stream) => ({
      ...stream,
      name: stream.name || addonName || "Unknown source",
    }));
  } catch (error) {
    signal?.throwIfAborted();
    console.error("Failed to fetch streams from addon:", error);
    return [];
  }
}

// ─── Similar / Related ──────────────────────────────────────────

export async function fetchSimilarItems(
  itemId: string,
  type: string = "movie",
  limit: number = 12
): Promise<MediaItem[]> {
  if (type !== "movie" && type !== "series") return [];
  const { hasTMDBDiscovery } = await import("@/lib/discovery");
  if (await hasTMDBDiscovery()) {
    const { getTMDBRecommendations } = await import("@/lib/tmdb-discovery");
    const recommendations = await getTMDBRecommendations(itemId, type).catch(() => []);
    if (recommendations.length) return recommendations.slice(0, limit);
  }
  // Cinemeta does not expose a recommendations feed.
  const { cinemetaCatalog } = await import("@/lib/cinemeta");
  const items = await cinemetaCatalog(type).catch(() =>
    fetchCatalogItems(type, "top", undefined, undefined, limit + 1));
  return items.filter((item) => item.id !== itemId).slice(0, limit);
}

// ─── Library Items (Catalogs per addon) ─────────────────────────

export async function fetchLibraryItems(
  addonTransportUrl: string,
  limit: number = 50
): Promise<{ items: MediaItem[]; totalRecordCount: number; incomplete?: boolean }> {
  try {
    const addons = await getInstalledAddons();
    const addon = addons.find((a) => a.transportUrl === addonTransportUrl);

    if (!addon) return { items: [], totalRecordCount: 0 };

    // Keep provider order while fetching independent catalogs concurrently.
    const catalogs = addon.manifest.catalogs.filter(listsOnHome);
    const results: MediaItem[][] = new Array(catalogs.length);
    let next = 0;
    let incomplete = false;
    await Promise.all(Array.from({ length: Math.min(4, catalogs.length) }, async () => {
      while (next < catalogs.length) {
        const index = next++;
        const catalog = catalogs[index];
        const data = await fetchAddonResource<StremioCatalogResponse>(
          addon.transportUrl, `catalog/${catalog.type}/${catalog.id}.json`,
        );
        if (!data) incomplete = true;
        results[index] = (data?.metas ?? []).map(meta => metaPreviewToMediaItem(meta, addon.transportUrl));
      }
    }));
    const allItems = results.flat();
    const { normalizeAddonTitles } = await import("@/lib/server/addon-metadata");

    return {
      items: await normalizeAddonTitles(allItems.slice(0, limit)),
      totalRecordCount: allItems.length,
      incomplete,
    };
  } catch (error) {
    console.error("Failed to fetch library items:", error);
    return { items: [], totalRecordCount: 0 };
  }
}

// ─── Genres ──────────────────────────────────────────────────────

export async function fetchGenres(): Promise<{
  Items: { Name: string; Id: string }[];
}> {
  // Stremio doesn't have a direct genres endpoint.
  // We derive genres from catalog extra options if available.
  try {
    const addons = await getInstalledAddons();
    const genreSet = new Set<string>();

    for (const addon of addons) {
      for (const catalog of addon.manifest.catalogs) {
        const genreExtra = catalog.extra?.find((e) => e.name === "genre");
        if (genreExtra?.options) {
          genreExtra.options.forEach((g) => genreSet.add(g));
        }
      }
    }

    return {
      Items: Array.from(genreSet).map((name) => ({ Name: name, Id: name })),
    };
  } catch (error) {
    console.error("Failed to fetch genres:", error);
    return { Items: [] };
  }
}

export async function fetchGenre(
  genreName: string
): Promise<{ Name: string; Id: string } | null> {
  const genres = await fetchGenres();
  const target = genreName.trim().toLowerCase();
  return (
    genres.Items.find((genre) => genre.Name.toLowerCase() === target) || null
  );
}

// ─── Playback Reporting ──────────────────────────────────────────
// Playback state is synced via datastorePut/libraryItem updates.

// Stremio's rule: watching 70% of the runtime counts, wherever it happened.
const WATCHED_THRESHOLD_COEF = 0.7;

type PlaybackMediaType = "movie" | "series";
type PlaybackReportKind = "start" | "progress" | "stopped";
export type PlaybackReportResult = boolean | { retryAfterMs: number };

function playbackRequestFailure(error: unknown): PlaybackReportResult {
  const delay = error instanceof SyncRequestError ? error.retryAfterMs : undefined;
  return delay ? { retryAfterMs: delay } : false;
}

export interface PlaybackReportInput {
  libraryItemId: string;
  videoId?: string;
  mediaType: PlaybackMediaType;
  mediaName: string;
  poster?: string;
  currentTimeSeconds: number;
  durationSeconds?: number;
  ended?: boolean;
  /** Where the credits start, when skip data knows it. Reaching it finishes the video. */
  creditsStartSeconds?: number;
  sessionId?: string;
  watchedTimeSeconds?: number;
  /** The Jellyfin stream address without its token, when the stream came from Jellyfin. */
  jellyfinSource?: string;
  paused?: boolean;
}

type LibraryItemState = {
  lastWatched: string | null;
  timeWatched: number;
  timeOffset: number;
  overallTimeWatched: number;
  timesWatched: number;
  flaggedWatched: number;
  duration: number;
  video_id: string | null;
  watched: string | null;
  watchedEpisodes?: (number | boolean)[];
  watchedVideoIds?: string[];
  noNotif: boolean;
  navigatorSessionId?: string;
  navigatorWatchedTime?: number;
};

type LibraryItemPayload = {
  _id: string;
  name: string;
  type: string;
  poster?: string | null;
  posterShape?: string;
  removed: boolean;
  temp: boolean;
  _ctime?: string;
  _mtime: string;
  state: LibraryItemState;
  behaviorHints?: Record<string, unknown>;
};

function toMilliseconds(seconds: number | undefined): number {
  if (typeof seconds !== "number" || !Number.isFinite(seconds)) return 0;
  return Math.max(0, Math.floor(seconds * 1000));
}

function toPositiveInt(value: unknown): number {
  const parsed = Number(value);
  if (!Number.isFinite(parsed)) return 0;
  return Math.max(0, Math.floor(parsed));
}

function firstString(...values: unknown[]): string | undefined {
  return values.find((value) => typeof value === "string" && value.length > 0) as
    | string
    | undefined;
}

async function upsertPlaybackState(
  kind: PlaybackReportKind,
  input: PlaybackReportInput
): Promise<PlaybackReportResult> {
  try {
    // The cloud key is the title ID, never an episode ID. Manual stream
    // selection and automatic selection must write the same record.
    let titleId = input.mediaType === "series" ? parseSeriesRouteId(input.libraryItemId).seriesId : input.libraryItemId;
    if (/^tmdb:[1-9]\d*$/.test(titleId)) titleId = await resolveTMDBPlaybackId(titleId, input.mediaType);
    input = { ...input, libraryItemId: titleId, videoId: input.videoId?.startsWith(`${input.libraryItemId}:`)
      ? titleId + input.videoId.slice(input.libraryItemId.length) : input.videoId };
    const nowIso = new Date().toISOString();
    const currentTimeMs = toMilliseconds(input.currentTimeSeconds);
    const durationMs = toMilliseconds(input.durationSeconds);

    let existingItem: any;
    try {
      existingItem = (await readLibrary([input.libraryItemId])).find(item => (item?._id ?? item?.id) === input.libraryItemId) ?? null;
    } catch (error) {
      console.error("Failed to fetch existing playback item:", error);
      return playbackRequestFailure(error);
    }

    const baseState: LibraryItemState = {
      ...existingItem?.state,
      lastWatched: firstString(existingItem?.state?.lastWatched) || nowIso,
      timeWatched: toPositiveInt(existingItem?.state?.timeWatched),
      timeOffset: toPositiveInt(existingItem?.state?.timeOffset),
      overallTimeWatched: toPositiveInt(existingItem?.state?.overallTimeWatched),
      timesWatched: toPositiveInt(existingItem?.state?.timesWatched),
      flaggedWatched: toPositiveInt(existingItem?.state?.flaggedWatched),
      duration: Math.max(
        toPositiveInt(existingItem?.state?.duration),
        durationMs
      ),
      video_id:
        firstString(existingItem?.state?.video_id, input.videoId) || null,
      watched: firstString(existingItem?.state?.watched) || null,
      ...(Array.isArray(existingItem?.state?.watchedEpisodes) ? { watchedEpisodes: existingItem.state.watchedEpisodes } : {}),
      ...(Array.isArray(existingItem?.state?.watchedVideoIds) ? { watchedVideoIds: existingItem.state.watchedVideoIds } : {}),
      noNotif: Boolean(existingItem?.state?.noNotif),
    };

    const previousWatchedVideo = input.mediaType === "series" && input.videoId && baseState.video_id
      && input.videoId !== baseState.video_id && baseState.flaggedWatched > 0 ? baseState.video_id : null;
    // When switching videos (episode context), reset per-video tracking.
    if (input.videoId && baseState.video_id && input.videoId !== baseState.video_id) {
      baseState.timeWatched = 0;
      baseState.timeOffset = 0;
      baseState.duration = durationMs;
      baseState.flaggedWatched = 0;
      baseState.video_id = input.videoId;
    } else if (input.videoId && !baseState.video_id) {
      baseState.video_id = input.videoId;
    }

    const previousOffset = baseState.timeOffset;
    // A new playback session can intentionally restart the same video at zero.
    const nextOffset = currentTimeMs;
    const reportedWatched = toMilliseconds(input.watchedTimeSeconds);
    const previousSessionTime = baseState.navigatorSessionId === input.sessionId
      ? toPositiveInt(baseState.navigatorWatchedTime) : 0;
    // New clients sample actual playback locally. Cumulative session counters
    // make retries idempotent even when a successful response was lost.
    const watchedDelta = input.sessionId && input.watchedTimeSeconds !== undefined
      ? Math.max(0, reportedWatched - previousSessionTime)
      : Math.min(Math.max(0, nextOffset - previousOffset), Math.max(0,
        Date.now() - (Date.parse(existingItem?._mtime || "") || Date.now())));
    if (input.sessionId) {
      baseState.navigatorSessionId = input.sessionId;
      baseState.navigatorWatchedTime = Math.max(previousSessionTime, reportedWatched);
    }

    baseState.lastWatched = nowIso;
    baseState.timeOffset = nextOffset;
    if (durationMs > 0) baseState.duration = durationMs;

    // Keep watched durations monotonic on progress updates.
    if (kind !== "start") {
      baseState.timeWatched = baseState.timeWatched + watchedDelta;
      baseState.overallTimeWatched = baseState.overallTimeWatched + watchedDelta;
    }

    // Stopping at the credits or past 90% finishes the video, even after skipping
    // ahead or watching over several sessions. Only a stop counts, so scrubbing to
    // the end and back does not. Stremio's watch-time rule still applies.
    const finished = Boolean(input.ended) || kind === "stopped" && playbackFinished(currentTimeMs, baseState.duration,
      input.creditsStartSeconds === undefined ? undefined : toMilliseconds(input.creditsStartSeconds));
    const wasFlaggedWatched = baseState.flaggedWatched > 0;
    if (
      baseState.flaggedWatched === 0 &&
      baseState.duration > 0 &&
      (finished || baseState.timeWatched > baseState.duration * WATCHED_THRESHOLD_COEF)
    ) {
      baseState.flaggedWatched = 1;
      baseState.timesWatched = baseState.timesWatched + 1;
    }

    // Episode metadata is read at most once per report, and only when needed.
    let seriesEpisodes: Promise<Awaited<ReturnType<typeof fetchEpisodes>>> | undefined;
    const loadSeriesEpisodes = () => seriesEpisodes ??= (async () => [
      ...await fetchEpisodes(input.libraryItemId, undefined, undefined, false),
      ...(/^tmdb:/.test(input.libraryItemId) ? await fetchEpisodes(input.libraryItemId, 0, undefined, false) : []),
    ])();

    // Keep per-episode history after the active video changes. Metadata order
    // matches Stremio's season/episode order, including season-zero specials.
    if (input.mediaType === "series" && input.videoId && (previousWatchedVideo
      || (baseState.flaggedWatched > 0 && (!wasFlaggedWatched || !baseState.watched)))) {
      const ids = orderedEpisodeIds(await loadSeriesEpisodes());
      // Carry episodes another service marked, such as the Nuvio app, into Stremio's encoding.
      for (const id of baseState.watchedVideoIds ?? []) if (ids.includes(id)) baseState.watched = markVideoWatched(baseState.watched, ids, id, baseState.watchedEpisodes);
      if (previousWatchedVideo) baseState.watched = markVideoWatched(baseState.watched, ids, previousWatchedVideo, baseState.watchedEpisodes);
      if (baseState.flaggedWatched > 0) baseState.watched = markVideoWatched(baseState.watched, ids, input.videoId, baseState.watchedEpisodes);
      // Row-based backends read explicit episode IDs, not the bitfield.
      const listed = new Set([...watchedVideoIds(baseState.watched, ids, baseState.watchedEpisodes), ...(baseState.watchedVideoIds ?? [])]);
      baseState.watchedVideoIds = [...listed];
    }

    // A finished video leaves Continue Watching instead of resuming at the credits.
    if (finished) baseState.timeOffset = 0;
    // Like Stremio's player, a finished episode hands Continue Watching to the next
    // released episode, at its start. Stremio keeps an item there while its offset is
    // above zero, so 1ms marks "start here" without a real resume position.
    const finishedEpisode = input.mediaType === "series" && finished ? episodeCoordinates(input.videoId) : null;
    if (finishedEpisode) {
      const next = followingEpisode(await loadSeriesEpisodes().catch(() => []), finishedEpisode);
      if (next) {
        baseState.video_id = `${input.libraryItemId}:${next.season}:${next.episode}`;
        baseState.timeOffset = 1;
        baseState.timeWatched = 0;
        baseState.flaggedWatched = 0;
      }
    }

    const poster = firstString(existingItem?.poster, input.poster);
    // Stremio sync needs a public image URL, not our app-relative redirect.
    let libraryPoster = publicArtworkUrl(poster);
    if (!libraryPoster) {
      const fallback = cinemetaTitleArtwork(input.libraryItemId, "poster");
      libraryPoster = ((await getMetadataProvider() === "cinemeta" && fallback) ||
        await getTMDBArtwork(input.libraryItemId, input.mediaType, "poster")) ?? fallback;
    }

    const payload: LibraryItemPayload = {
      ...existingItem,
      _id: input.libraryItemId,
      name: existingItem?.name || input.mediaName,
      type: existingItem?.type || input.mediaType,
      poster: libraryPoster || null,
      posterShape: firstString(existingItem?.posterShape) || "poster",
      removed: Boolean(existingItem?.removed ?? true),
      temp: Boolean(existingItem?.temp ?? true),
      _ctime: firstString(existingItem?._ctime) || nowIso,
      _mtime: nowIso,
      state: baseState,
      behaviorHints:
        existingItem?.behaviorHints && typeof existingItem.behaviorHints === "object"
          ? existingItem.behaviorHints
          : {},
    };

    try {
      await writeLibrary([payload]);
      return true;
    } catch (error) {
      console.error("Failed to update playback state:", error);
      return playbackRequestFailure(error);
    }
  } catch (error) {
    console.error("Failed to report playback state:", error);
    return false;
  }
}

/** Jellyfin is an extra destination for a Jellyfin stream. Its failures never hold back or retry Stremio and
 * Nuvio sync. Jellyfin clients report progress every few seconds, so the next report replaces a missed one. */
async function reportToJellyfin(kind: PlaybackReportKind, input: PlaybackReportInput): Promise<void> {
  if (typeof input?.jellyfinSource !== "string") return;
  try {
    const session = await readJellyfinSession((await cookies()).get(JELLYFIN_COOKIE)?.value);
    const target = session && parseJellyfinStream(input.jellyfinSource, session.server);
    if (!session || !target) return;
    const position = toMilliseconds(input.currentTimeSeconds);
    const credits = input.creditsStartSeconds === undefined ? undefined : toMilliseconds(input.creditsStartSeconds);
    await reportJellyfinPlayback(session, kind, {
      ...target,
      positionSeconds: position / 1000,
      playSessionId: typeof input.sessionId === "string" && /^[\w-]{1,128}$/.test(input.sessionId) ? input.sessionId : undefined,
      paused: input.paused === true,
      finished: kind === "stopped" && (input.ended === true || playbackFinished(position, toMilliseconds(input.durationSeconds), credits)),
    }, AbortSignal.timeout(8_000));
  } catch {
    // An offline server is expected. Keep its address and token out of shared logs.
  }
}

async function reportPlayback(kind: PlaybackReportKind, input: PlaybackReportInput): Promise<PlaybackReportResult> {
  const [result] = await Promise.all([upsertPlaybackState(kind, input), reportToJellyfin(kind, input)]);
  return result;
}

export async function reportPlaybackStart(
  input: PlaybackReportInput
): Promise<PlaybackReportResult> {
  return reportPlayback("start", input);
}

export async function reportPlaybackProgress(
  input: PlaybackReportInput
): Promise<PlaybackReportResult> {
  return reportPlayback("progress", input);
}

export async function reportPlaybackStopped(
  input: PlaybackReportInput
): Promise<PlaybackReportResult> {
  return reportPlayback("stopped", input);
}

export interface PlaybackProgressState {
  resumePositionTicks?: number;
  progressPercent?: number;
  totalDuration?: number;
  videoId?: string;
  completed?: boolean;
}

export interface PlaybackProgressIdentity {
  type: "movie" | "series";
  imdbId?: string;
  tmdbId?: number;
}

export async function fetchPlaybackProgress(
  libraryItemId: string,
  videoId?: string,
  identity?: PlaybackProgressIdentity,
): Promise<PlaybackProgressState | null> {
  try {
    const ids = [libraryItemId];
    if (identity && /^tmdb:[1-9]\d*$/.test(libraryItemId)) {
      const imdbId = identity.imdbId && /^tt\d+$/.test(identity.imdbId) ? identity.imdbId
        : await resolveTMDBPlaybackId(libraryItemId, identity.type, AbortSignal.timeout(3_500)).catch(() => libraryItemId);
      if (imdbId !== libraryItemId) ids.unshift(imdbId);
    } else if (identity?.tmdbId && Number.isSafeInteger(identity.tmdbId) && identity.tmdbId > 0 && /^tt\d+$/.test(libraryItemId)) {
      ids.push(`tmdb:${identity.tmdbId}`);
    }
    const records = await readLibrary(ids);
    // Compare both records before checking the episode, so a stale alias
    // cannot restore progress that the newer record cleared or replaced.
    let item;
    for (const id of ids) {
      const candidate: any = records.find(row => (row?._id ?? row?.id) === id);
      if (candidate && (!item || libraryItemModified(candidate) > libraryItemModified(item))) item = candidate;
    }
    if (!item?.state) return null;

    const normalizeVideoId = (value?: string) => {
      if (!value || ids.length === 1) return value;
      const prefix = ids.find(id => value === id || value.startsWith(`${id}:`));
      return prefix ? libraryItemId + value.slice(prefix.length) : value;
    };
    const stateVideoId = normalizeVideoId(firstString(item.state.video_id));
    // Episode detail pages should only show progress for their selected episode.
    if (videoId && stateVideoId && stateVideoId !== normalizeVideoId(videoId)) {
      return { videoId: stateVideoId };
    }

    const rawOffset = Number(item?.state?.timeOffset ?? 0);
    const rawDuration = Number(item?.state?.duration ?? 0);
    const offset = Number.isFinite(rawOffset) ? rawOffset : 0;
    const duration = Number.isFinite(rawDuration) ? rawDuration : 0;

    // Under a second is the start marker of a next episode, not a resume position.
    const offsetInSeconds = offset >= 1000 ? offset / 1000 : 0;
    const durationInSeconds = duration / 1000;

    return {
      videoId: stateVideoId ? videoId ?? stateVideoId : undefined,
      // A position past 90% counts as finished even when another app left it there unmarked.
      completed: (Number(item.state.flaggedWatched) > 0 && offset === 0)
        || (duration > 0 && offset >= duration * FINISHED_RATIO) || undefined,
      resumePositionTicks: offsetInSeconds > 0 ? offsetInSeconds : undefined,
      totalDuration: durationInSeconds > 0 ? durationInSeconds : undefined,
      progressPercent:
        duration > 0 && offsetInSeconds > 0
          ? Math.max(0, Math.min(100, Math.round((offset / duration) * 100)))
          : undefined,
    };
  } catch (error) {
    console.error("Failed to fetch playback progress:", error);
    return null;
  }
}

function normalizeYear(value: unknown): number | undefined {
  const parsed = Number(value);
  const currentYear = new Date().getFullYear() + 1;
  return Number.isInteger(parsed) && parsed >= 1888 && parsed <= currentYear
    ? parsed : undefined;
}

/** Optional movie caption only. Never block the resume row on full details,
 * episode lists, or synopsis repair. The caller streams this behind Suspense. */
export async function fetchResumeMovieYear(mediaItemId: string): Promise<number | null> {
  try {
    const cinemetaYear = async () => {
      const { cinemetaMetadata } = await import("@/lib/cinemeta");
      const meta = await cinemetaMetadata("movie", mediaItemId);
      return releaseYear(meta?.year, meta?.releaseInfo) ?? null;
    };
    const provider = await getMetadataProvider();
    if (provider !== "cinemeta" && (provider === "tmdb" || /^tmdb:[1-9]\d*$/.test(mediaItemId))) {
      const { getTMDBTitle } = await import("@/lib/tmdb-discovery");
      const year = await getTMDBTitle(mediaItemId, "movie").then(item => item.year).catch(() => undefined);
      if (year) return year;
    }
    if (provider === "cinemeta") {
      const year = await cinemetaYear().catch(() => null);
      if (year) return year;
    }
    const addons = await getInstalledAddons();
    const year = await Promise.any(addons
      .filter((addon) => addonSupportsResource(addon, "meta", "movie"))
      .map(async (addon) => {
        const data = await fetchAddonResource<StremioMetaResponse>(
          addon.transportUrl, `meta/movie/${encodeURIComponent(mediaItemId)}.json`,
        );
        const year = normalizeYear(data?.meta?.year)
          ?? normalizeYear(data?.meta?.releaseInfo?.match(/^\d{4}/)?.[0]);
        if (year === undefined) throw new Error("No movie year");
        return year;
      })).catch(() => null);
    return year ?? (provider === "cinemeta" ? null : await cinemetaYear());
  } catch {
    return null;
  }
}

// ─── Resume Items ────────────────────────────────────────────────
// Stremio's continue watching is managed client-side or via libraryItems API.

/** Prefer textless card artwork without delaying the library row or replacing
 * the ordinary backdrop used by playback and details. */
export async function fetchResumeTextlessBackdrops(titles: { id: string; type: "movie" | "series" }[]): Promise<Record<string, string>> {
  await getAuthData();
  const unique = new Map<string, { id: string; type: "movie" | "series" }>();
  if (!Array.isArray(titles)) return {};
  for (const title of titles.slice(0, 24)) {
    if (!title || typeof title.id !== "string" || !/^(tt\d+|tmdb:[1-9]\d*)$/.test(title.id)
      || (title.type !== "movie" && title.type !== "series")) continue;
    unique.set(`${title.type}:${title.id}`, title);
  }
  const entries = [...unique];
  const resolved: Record<string, string> = {};
  let next = 0;
  await Promise.all(Array.from({ length: Math.min(6, entries.length) }, async () => {
    while (next < entries.length) {
      const [key, title] = entries[next++];
      const image = publicArtworkUrl(await getTMDBTextlessBackdrop(title.id, title.type).catch(() => undefined));
      if (image) resolved[key] = image;
    }
  }));
  return resolved;
}

/** Nuvio stores progress without titles. Look up only the shown cards that
 * lack one, so card labels and accessible names never read "Untitled". */
async function withResumeTitles(items: MediaItem[]): Promise<MediaItem[]> {
  const missing = items.filter(item => !item.name?.trim());
  if (!missing.length) return items;
  const titles = new Map<string, string>();
  let next = 0;
  await Promise.all(Array.from({ length: Math.min(6, missing.length) }, async () => {
    while (next < missing.length) {
      const item = missing[next++];
      const id = item.seriesId || item.id;
      const type = item.type === "series" ? "series" : "movie";
      if (!/^(tt\d+|tmdb:[1-9]\d*)$/.test(id)) continue;
      // Cinemeta is cheap but redirects some titles, which it refuses. TMDB covers those and tmdb: IDs.
      const cinemeta = id.startsWith("tt")
        ? await import("@/lib/cinemeta").then(({ cinemetaMetadata }) => cinemetaMetadata(type, id)).catch(() => null) : null;
      const name = cinemeta?.name
        ?? (await import("@/lib/tmdb-discovery").then(({ getTMDBTitle }) => getTMDBTitle(id, type)).catch(() => null))?.name;
      if (name?.trim()) titles.set(`${type}:${id}`, name.trim());
    }
  }));
  return items.map(item => {
    const name = item.name?.trim() ? undefined : titles.get(`${item.type === "series" ? "series" : "movie"}:${item.seriesId || item.id}`);
    return name ? { ...item, name, ...(item.type === "series" ? { showName: name } : {}) } : item;
  });
}

export async function fetchResumeItems(): Promise<MediaItem[]> {
  try {
    const rawLibraryItems: any[] = await readLibrary(null);
    // Only resolve possible cross-provider duplicates. A name match selects
    // candidates for an external-ID check; it never establishes identity.
    const titleKey = (item: any) => `${item.type}:${String(item.name || "").trim().toLowerCase()}`;
    const imdbCandidates = new Set(rawLibraryItems.filter(item => /^tt\d+(?::\d+:\d+)?$/.test(item?._id ?? item?.id ?? "")).map(titleKey));
    const aliases = new Map<string, Promise<string>>();
    const normalized = await Promise.all(rawLibraryItems.map(async item => {
      const rawId = firstString(item?._id, item?.id);
      if (!rawId) return null;
      let id = item.type === "series" ? parseSeriesRouteId(rawId).seriesId : rawId;
      if (/^tmdb:[1-9]\d*$/.test(id) && imdbCandidates.has(titleKey(item)) && (item.type === "series" || item.type === "movie")) {
        const key = `${item.type}:${id}`;
        if (!aliases.has(key)) aliases.set(key, resolveTMDBPlaybackId(id, item.type).catch(() => id));
        id = await aliases.get(key)!;
      }
      const originalTitleId = item.type === "series" ? parseSeriesRouteId(rawId).seriesId : rawId;
      const videoId = item?.state?.video_id;
      return { ...item, id, _id: id, state: { ...item.state,
        ...(typeof videoId === "string" && videoId.startsWith(`${originalTitleId}:`)
          ? { video_id: id + videoId.slice(originalTitleId.length) } : {}),
      } };
    }));
    // Latest record wins, including removals and cleared resume positions.
    // Never match by title text: different releases can have the same name.
    const latest = new Map<string, any>();
    for (const item of normalized) {
      if (!item) continue;
      const key = `${item.type}:${item.id}`;
      if (!latest.has(key) || libraryItemModified(item) > libraryItemModified(latest.get(key))) latest.set(key, item);
    }
    const libraryItems = [...latest.values()];
    const toNumberOrUndefined = (value: unknown): number | undefined => {
      const parsed = Number(value);
      return Number.isFinite(parsed) ? parsed : undefined;
    };
    const toResumeSeconds = (offsetValue: unknown): number | undefined => {
      const offset = toNumberOrUndefined(offsetValue);
      if (offset === undefined || offset <= 0) return undefined;

      // Stremio's library contract uses milliseconds at every duration.
      return offset / 1000;
    };
    // Matches Stremio core's continue-watching rules:
    // type !== "other", (!removed || temp), and state.timeOffset > 0.
    const resumeItems = libraryItems
      .filter((item: any) => {
        const type = item?.type;
        const removed = Boolean(item?.removed);
        const temp = Boolean(item?.temp);
        const timeOffset = Number(
          item?.state?.timeOffset ?? 0
        );

        return type !== "other" && (!removed || temp) && timeOffset > 0;
      })
      .sort((a: any, b: any) => {
        const aLastWatched = new Date(
          a?.state?.lastWatched ?? a?._mtime ?? 0
        ).getTime();
        const bLastWatched = new Date(
          b?.state?.lastWatched ?? b?._mtime ?? 0
        ).getTime();
        return bLastWatched - aLastWatched;
      })
      .map((item: any): MediaItem => ({
        id: item.id ?? item._id,
        type:
          item.type === "movie" || item.type === "series"
            ? item.type
            : "movie",
        name: item.name,
        poster: item.poster,
        background: item.background,
        year: normalizeYear(item?.year),
        releaseInfo:
          typeof item?.releaseInfo === "string" ? item.releaseInfo : undefined,
        // Under a second is the "start here" marker of a next episode, not a position.
        // Its duration still belongs to the finished episode, so show no progress.
        ...(Number(item?.state?.timeOffset) < 1000 ? {} : {
        resumePositionTicks: toResumeSeconds(
          item?.state?.timeOffset
        ),
        resumeDurationSeconds: toResumeSeconds(item?.state?.duration),
        progressPercent:
          Number(item?.state?.duration ?? 0) > 0
            ? Math.max(
                0,
                Math.min(
                  100,
                  Math.round(
                    (Number(
                      item?.state?.timeOffset ?? 0
                    ) /
                      Number(item?.state?.duration)) *
                      100
                  )
                )
              )
            : undefined,
        }),
      }))
      .slice(0, 24)
      .map((item: MediaItem) => {
        const raw = libraryItems.find(
          (candidate: any) => (candidate.id ?? candidate._id) === item.id
        );
        const rawState = raw?.state ?? {};
        const videoId = raw?.state?.video_id ?? raw?.state?.videoId;
        const episodeMatch =
          typeof videoId === "string" ? videoId.match(/:(\d+):(\d+)$/) : null;
        const seasonNumber = episodeMatch ? Number(episodeMatch[1]) : undefined;
        const episodeNumber = episodeMatch ? Number(episodeMatch[2]) : undefined;
        const seasonEpisodeLabel = episodeMatch
          ? `S${seasonNumber} • E${episodeNumber}`
          : null;

        return {
          ...item,
          mediaSourceId: typeof videoId === "string" ? videoId : undefined,
          seriesId: item.type === "series" ? item.id : undefined,
          showName: item.type === "series" ? item.name : undefined,
          // Carry an episode name already present in library state without
          // fetching metadata for every home/catalog card.
          episodeTitle: item.type === "series" ? firstString(rawState?.episodeTitle, rawState?.episode_title) : undefined,
          seasonNumber,
          episodeNumber,
          streamUrl: firstString(
            rawState?.stream?.url,
            rawState?.stream?.externalUrl,
            rawState?.streamUrl,
            rawState?.stream_url,
            rawState?.url
          ),
          subtitleFilename: firstString(
            rawState?.stream?.behaviorHints?.filename,
            rawState?.behaviorHints?.filename
          ),
          subtitleVideoSize: toNumberOrUndefined(
            rawState?.stream?.behaviorHints?.videoSize ??
              rawState?.behaviorHints?.videoSize
          ),
          progressLabel: seasonEpisodeLabel || undefined,
          releaseInfo: seasonEpisodeLabel || item.releaseInfo || undefined,
        };
      });

    const [provider, preferAddonMetadata, namedItems] = await Promise.all([
      getMetadataProvider(), getPreferAddonMetadata(), withResumeTitles(resumeItems),
    ]);
    const providerImage = (url?: string) => url && providerArtworkUrl(url) ? url : undefined;
    const displayItems = preferAddonMetadata ? namedItems : namedItems.map(item =>
      /^(tt\d+|tmdb:[1-9]\d*)$/.test(item.seriesId || item.id)
        ? { ...item, poster: providerImage(item.poster), background: providerImage(item.background), logo: providerImage(item.logo) }
        : item);
    return resolveArtworkList(displayItems, true, async (id, type, kind) => {
      const fallback = cinemetaTitleArtwork(id, kind);
      if (provider === "cinemeta" && fallback) return fallback;
      return await getTMDBArtwork(id, type, kind) ?? fallback;
    });
  } catch (error) {
    console.error("Failed to fetch resume items:", error);
    throw new Error("Could not refresh Continue Watching");
  }
}

// ─── Library Scan (No-op for Stremio) ────────────────────────────

export async function scanLibrary(): Promise<void> {
  // No server-side library scan in Stremio
}
