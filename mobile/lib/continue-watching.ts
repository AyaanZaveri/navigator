import { artworkCandidates } from './artwork-quality';
import { artworkUrl, validMediaId, type MediaItem } from './home-catalog';
import { validEpisode, type StreamTarget } from './stream-selection';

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

function resumeArtworkSources(item: ResumeItem, detail?: MediaItem) {
  const branded = artworkCandidates([detail?.brandedBackdrop], 'episode');
  const ordinary = artworkCandidates([detail?.background, item.background, detail?.poster, item.poster], 'episode');
  return { branded, candidates: [...new Set([...branded, ...ordinary])] };
}

export function resumeArtworkCandidates(item: ResumeItem, detail?: MediaItem) {
  return resumeArtworkSources(item, detail).candidates;
}

/** Prefer title-bearing show/movie art. A failed English backdrop falls
 * back to the normal backdrop and independent wordmark, never an episode still. */
export function resumeArtwork(item: ResumeItem, detail?: MediaItem, failed: readonly string[] = []) {
  const { branded, candidates } = resumeArtworkSources(item, detail);
  const source = candidates.find(uri => !failed.includes(uri));
  return {
    source,
    branded: !!source && branded.includes(source),
    logo: detail?.logo ?? item.logo ?? `https://images.metahub.space/logo/medium/${item.id}/img`,
  };
}
