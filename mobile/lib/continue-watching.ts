import { artworkCandidates } from './artwork-quality';
import { episodeCardLayout } from './episode-card';
import { providerArtworkUrl, validMediaId, type MediaItem } from './home-catalog';
import { validEpisode, type SavedResume, type StreamTarget } from './stream-selection';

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
    // Under a second marks the start of a next episode. Its duration belongs to the finished one.
    const started = position >= 1;
    return [{ id, type, name: row.name, target, position: started ? position : 0, duration: started && Number.isFinite(duration) && duration > 0 ? duration : 0, caption,
      background: providerArtworkUrl(row.background) ?? `https://images.metahub.space/background/medium/${id}/img`, poster: providerArtworkUrl(row.poster), logo: providerArtworkUrl(row.logo) }];
  }).slice(0, 24);
}
/** This title's saved position, as the web Play button reads it: a movie,
 * or a regular episode (season 1 or later) of a show. A next-episode marker
 * at 0 seconds is not progress. */
export function titleResume(rows: readonly ResumeItem[] | undefined, type: 'movie' | 'series', id: string): SavedResume | undefined {
  const row = rows?.find(entry => entry.type === type && entry.id === id && entry.target.id === id);
  if (!row || !Number.isFinite(row.position) || row.position <= 0) return undefined;
  if (row.target.type === 'series' && row.target.season < 1) return undefined;
  return { target: row.target, position: row.position };
}

export const continueWatchingKey = ['home-continue-watching'] as const;
export const CONTINUE_WATCHING_STALE_MS = 60_000;

function resumeArtworkSources(item: ResumeItem, detail?: MediaItem) {
  const textless = artworkCandidates([item.textlessBackdrop, detail?.textlessBackdrop], 'episode');
  const ordinary = artworkCandidates([detail?.background, item.background, detail?.poster, item.poster], 'episode');
  return { textless, candidates: [...new Set([...textless, ...ordinary])] };
}

export function resumeArtworkCandidates(item: ResumeItem, detail?: MediaItem) {
  return resumeArtworkSources(item, detail).candidates;
}

/** Match the web card: prefer a textless backdrop and draw the title logo
 * over it. A failed textless backdrop falls back to the normal backdrop. */
export type ResumeArtwork = { source?: string; textless: boolean };

export function resumeArtwork(item: ResumeItem, detail?: MediaItem, failed: readonly string[] = []): ResumeArtwork {
  const { textless, candidates } = resumeArtworkSources(item, detail);
  const source = candidates.find(uri => !failed.includes(uri));
  return {
    source,
    textless: !!source && textless.includes(source),
  };
}

/** Once a card has displayed a backdrop, metadata refreshes should not
 * replace it with another ordinary image or downgrade textless artwork.
 * Upgrade an ordinary backdrop only when a textless candidate exists. */
export function preferredResumeArtwork(requested: ResumeArtwork, presented: ResumeArtwork | undefined, failed: readonly string[]): ResumeArtwork {
  if (!presented?.source || failed.includes(presented.source)) return requested;
  return presented.textless || !requested.textless ? presented : requested;
}
