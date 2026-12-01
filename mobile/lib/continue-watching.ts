import { artworkCandidates } from './artwork-quality';
import { episodeCardLayout } from './episode-card';
import { artworkUrl, validMediaId, type MediaItem } from './home-catalog';
import { validEpisode, type StreamTarget } from './stream-selection';

/** Give wide iPad windows larger artwork and a glimpse of the next card.
 * Compact windows and other platforms keep their existing card geometry. */
export function resumeCardLayout(availableWidth: number, fontScale: number, isPad: boolean) {
  const gutter = availableWidth >= 1024 ? 32 : availableWidth >= 720 ? 24 : 16;
  const gap = 12;
  const width = isPad && availableWidth >= 720
    ? Math.min(360, Math.floor((availableWidth - gutter - 2 * gap) / 2.4))
    : episodeCardLayout(availableWidth, fontScale).width;
  return { width, gutter, gap };
}

export type ResumeItem = MediaItem & { target: StreamTarget; position: number; duration: number; caption?: string };
const record = (value: unknown) => value && typeof value === 'object' ? value as Record<string, unknown> : {};
const timestamp = (value: unknown) => typeof value === 'string' ? Date.parse(value) || 0 : 0;

export function parseResumeItems(values: unknown): ResumeItem[] {
  if (!Array.isArray(values)) return [];
  const latest = new Map<string, Record<string, unknown>>();
  for (const value of values) {
    const row = record(value);
    const id = String(row._id ?? row.id ?? '').split(':')[0];
    if (!validMediaId(id) || (row.type !== 'movie' && row.type !== 'series')) continue;
    const key = row.type + ':' + id;
    if (!latest.has(key) || timestamp(row._mtime) > timestamp(latest.get(key)?._mtime)) latest.set(key, row);
  }
  return [...latest.values()].sort((a, b) =>
    (timestamp(record(b.state).lastWatched) || timestamp(b._mtime)) - (timestamp(record(a.state).lastWatched) || timestamp(a._mtime))
  ).flatMap((row): ResumeItem[] => {
    const id = String(row._id ?? row.id).split(':')[0];
    const state = record(row.state);
    const position = Number(state.timeOffset) / 1000;
    const duration = Number(state.duration) / 1000;
    if ((row.removed && !row.temp) || !Number.isFinite(position) || position <= 0 || typeof row.name !== 'string' || !row.name.trim()) return [];
    const type = row.type as 'movie' | 'series';
    let target: StreamTarget = { id, type: 'movie' };
    let caption: string | undefined;
    if (type === 'series') {
      const [videoId, s, e, ...rest] = String(state.video_id ?? state.videoId ?? '').split(':');
      const season = Number(s), episode = Number(e);
      if (videoId !== id || !s || !e || rest.length || !validEpisode(season, episode)) return [];
      target = { id, type, season, episode };
      caption = `S${season} • E${episode}`;
    }
    return [{ id, type, name: row.name, target, position, duration: Number.isFinite(duration) && duration > 0 ? duration : 0, caption,
      background: artworkUrl(row.background) ?? `https://images.metahub.space/background/medium/${id}/img`, poster: artworkUrl(row.poster), logo: artworkUrl(row.logo) }];
  }).slice(0, 24);
}
export const continueWatchingKey = ['home-continue-watching'] as const;
export const CONTINUE_WATCHING_STALE_MS = 60_000;

// Ignore CDN size variants when identifying a known title-bearing asset.
function artworkIdentity(uri: string) {
  return uri.replace(/\/t\/p\/(?:w\d+|original)\//i, '/t/p/')
    .replace(/\/(poster|background)\/(?:small|medium|large|original)\//i, '/$1/');
}

export function isResumeBackdropAllowed(uri: string, item: ResumeItem, detail?: MediaItem) {
  const titleBearing = [item.brandedBackdrop, detail?.brandedBackdrop, item.poster, detail?.poster]
    .flatMap(value => value ? [artworkIdentity(value)] : []);
  return !titleBearing.includes(artworkIdentity(uri));
}

function resumeArtworkSources(item: ResumeItem, detail?: MediaItem) {
  const textless = artworkCandidates([detail?.textlessBackdrop, item.textlessBackdrop], 'episode');
  const ordinary = artworkCandidates([detail?.background, item.background], 'episode');
  return { textless, candidates: [...new Set([...textless, ...ordinary])].filter(uri => isResumeBackdropAllowed(uri, item, detail)) };
}

export function resumeArtworkCandidates(item: ResumeItem, detail?: MediaItem) {
  return resumeArtworkSources(item, detail).candidates;
}

/** Keep the title separate from the backdrop. Never add known title-bearing
 * artwork or a poster under the logo, even if there is no ordinary backdrop. */
export type ResumeArtwork = { source?: string; textless: boolean };

export function resumeArtwork(item: ResumeItem, detail?: MediaItem, failed: readonly string[] = []): ResumeArtwork {
  const { textless, candidates } = resumeArtworkSources(item, detail);
  const source = candidates.find(uri => !failed.includes(uri));
  return { source, textless: !!source && textless.includes(source) };
}

/** Retain displayed art through refreshes. Upgrade to a confirmed textless
 * backdrop only after it can display, and never downgrade to ordinary art. */
export function preferredResumeArtwork(requested: ResumeArtwork, presented: ResumeArtwork | undefined, failed: readonly string[]): ResumeArtwork {
  if (!presented?.source || failed.includes(presented.source)) return requested;
  return presented.textless || !requested.textless ? presented : requested;
}
