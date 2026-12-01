import { formatReleaseDate, normalizeRating, ratingLabel, type MediaEpisode } from './home-catalog';
import { displayArtworkUrl } from './artwork-quality';
import type { TMDBEpisodeFacts } from './metadata-api';
import type { MetadataFact } from './metadata-facts';
import type { EpisodeCoordinates } from './stream-selection';

/** Keep a useful preview of the next episode on phones and fit more cards on
 * tablets. Reserve the copy area for title, synopsis and available facts. */
export function episodeCardLayout(availableWidth: number, fontScale: number) {
  const roomy = availableWidth >= 720;
  const preferred = roomy
    ? Math.min(272, Math.max(216, Math.round(availableWidth * 0.20)))
    : Math.min(264, Math.max(216, Math.round(availableWidth * 0.64)));
  const width = Math.max(1, Math.min(preferred, availableWidth - 32));
  const artworkHeight = Math.max(1, Math.round(width * 0.46));
  const imageHeight = Math.max(1, Math.round(width * 9 / 16));
  const scale = Math.max(1, fontScale);
  const titleLines = scale > 1.2 ? 2 : 1;
  const metadataLines = scale > 1.2 ? 2 : 1;
  const copyHeight = Math.ceil((15 + titleLines * 20 + 3 * 18 + metadataLines * 18) * scale) + 26;
  return { width, artworkHeight, imageHeight, copyHeight, titleLines };
}


/** Locate by coordinates rather than assuming episode numbers are contiguous. */
export function episodeFocusIndex(episodes: readonly MediaEpisode[], target?: EpisodeCoordinates) {
  return target ? episodes.findIndex(row => row.season === target.season && row.number === target.number) : -1;
}

/** Retain the requested episode while browsing its season, including a
 * resume target whose metadata has not arrived yet. */
export function episodeForSeason(episodes: readonly MediaEpisode[], season: number, selected?: EpisodeCoordinates): EpisodeCoordinates | undefined {
  return selected?.season === season ? selected : episodes.find(row => row.season === season);
}

/** All stills in the selected season, in rail order, plus a shared fallback. */
export function episodeArtworkUrls(episodes: readonly MediaEpisode[], fallback?: string): string[] {
  if (!episodes.length) return [];
  const backdrop = displayArtworkUrl(fallback, 'episode');
  const sources = new Set<string>();
  for (const episode of episodes) {
    const source = displayArtworkUrl(episode.thumbnail, 'episode') ?? backdrop;
    if (source) sources.add(source);
  }
  if (backdrop) sources.add(backdrop);
  return [...sources];
}

export function episodeMetadataParts(episode: MediaEpisode): MetadataFact[] {
  const parts: MetadataFact[] = [];
  if (episode.runtime?.trim()) parts.push(episode.runtime.trim());
  const imdb = ratingLabel(episode);
  const rating = normalizeRating(episode.rating);
  if (imdb) parts.push({ text: imdb, icon: 'imdb', accessibilityLabel: `IMDb ${imdb} out of 10` });
  else if (rating) parts.push({ text: rating, icon: 'star', accessibilityLabel: `${episode.ratingSource ?? 'Episode'} rating ${rating} out of 10` });
  const date = formatReleaseDate(episode.released);
  if (date) parts.push(date);
  return parts;
}

export function mergeEpisodeFacts(episodes: MediaEpisode[], facts?: TMDBEpisodeFacts): MediaEpisode[] {
  if (!facts) return episodes;
  return episodes.map(episode => {
    const detail = facts[episode.number];
    if (!detail) return episode;
    return { ...episode, runtime: detail.runtime ?? episode.runtime,
      ...(detail.rating ? { rating: detail.rating, ratingSource: 'TMDB' as const } : {}) };
  });
}
