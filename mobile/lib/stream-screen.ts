import { resizeBackdrop, type MediaEpisode, type MediaItem, type MediaType } from './home-catalog';
import type { StreamChoice, StreamSnapshot, StreamTarget } from './stream-selection';
import { artworkToolbarMetrics } from './collapsible-header';
import { wordmarkOpticalAspect, type WordmarkBounds } from './detail-presentation';
export { collapsibleHeaderProgress as streamHeaderProgress } from './collapsible-header';

export type StreamIdentity = {
  title: string;
  type?: MediaType;
  movieLogo?: string;
  titleLogo?: string;
  episodeTitle?: string;
  artwork?: string;
  fallbackArtwork?: string;
  description?: string;
  metadata?: { item: MediaItem; episode?: MediaEpisode; isEpisode: boolean; rottenTomatoes?: number | null };
};

/** Resolve the requested episode, not the currently visible detail route. */
export function streamScreenIdentity(item: MediaItem | undefined, target: StreamTarget | undefined, seasonEpisodes: readonly MediaEpisode[], rottenTomatoes?: number | null): StreamIdentity {
  const matches = (row: MediaEpisode) => target?.type === 'series' && row.season === target.season && row.number === target.episode;
  const episode = seasonEpisodes.find(matches) ?? item?.episodes?.find(matches);
  const fallbackArtwork = resizeBackdrop(item?.background, 1280) ?? item?.poster;
  const type = target?.type ?? item?.type;
  const description = episode?.description?.trim() || item?.description?.trim();
  return {
    title: item?.name ?? 'Streams',
    type,
    ...(type === 'movie' && item?.logo ? { movieLogo: item.logo } : {}),
    ...(item?.logo ? { titleLogo: item.logo } : {}),
    ...(description ? { description } : {}),
    ...(item ? { metadata: {
      item,
      ...(episode ? { episode } : {}),
      isEpisode: target?.type === 'series',
      ...(rottenTomatoes !== undefined ? { rottenTomatoes } : {}),
    } } : {}),
    episodeTitle: episode?.name,
    artwork: episode?.thumbnail ?? fallbackArtwork,
    fallbackArtwork: episode?.thumbnail && episode.thumbnail !== fallbackArtwork ? fallbackArtwork : undefined,
  };
}

export function streamScreenLayout(width: number, insets: { left: number; right: number; top: number }, artwork: boolean, height = 844, fontScale = 1) {
  const safeWidth = Math.max(1, width - insets.left - insets.right);
  const gutter = safeWidth >= 720 ? 32 : 16;
  const contentWidth = Math.min(760, Math.max(1, safeWidth - gutter * 2));
  const { toolbarPaddingTop, toolbarPaddingBottom, toolbarHeight } = artworkToolbarMetrics(insets.top, fontScale);
  return {
    gutter, contentWidth, toolbarHeight, toolbarPaddingTop, toolbarPaddingBottom,
    paddingLeft: insets.left + (safeWidth - contentWidth) / 2,
    paddingRight: insets.right + (safeWidth - contentWidth) / 2,
    artworkHeight: artwork ? Math.max(toolbarHeight + (height < 500 ? 80 : 120), Math.min(320, width * .62, height * .45)) : toolbarHeight + 96,
  };
}

/** Fit the movie wordmark within the shorter stream artwork header. */
export function streamMovieWordmarkLayout(contentWidth: number, roomy: boolean, windowHeight: number, aspect?: number, bounds?: WordmarkBounds) {
  const opticalAspect = wordmarkOpticalAspect(aspect, bounds);
  const wide = (opticalAspect ?? 0) >= 3;
  const maxWidth = Math.max(1, Math.min(contentWidth * (wide ? .92 : .88), roomy ? (wide ? 400 : 360) : (wide ? 380 : 300)));
  const maxHeight = windowHeight < 500 ? 64 : roomy ? (wide ? 112 : 100) : (wide ? 96 : 84);
  if (!opticalAspect) return { width: maxWidth, height: maxHeight };
  const height = Math.min(maxHeight, maxWidth / opticalAspect);
  return { width: height * opticalAspect, height };
}

/** Give the two actions enough room for their scaled labels. The clear
 * button has a stable width independent of the selected stream count. */
export function streamFilterActionLayout(contentWidth: number, fontScale: number) {
  const scale = Math.max(1, fontScale);
  return {
    inline: fontScale <= 1.2 && contentWidth >= 340 * scale,
    clearWidth: Math.ceil(88 * scale),
  };
}

/** Keep provider and within-provider order independent of active filtering. */
export function groupStreamResults(streams: readonly StreamChoice[]) {
  const groups = new Map<string, { key: string; title: string; data: StreamChoice[] }>();
  for (const stream of streams) {
    let section = groups.get(stream.addonId);
    if (!section) {
      section = { key: stream.addonId, title: stream.addonName, data: [] };
      groups.set(stream.addonId, section);
    }
    section.data.push(stream);
  }
  return [...groups.values()];
}

export function streamResultKeys(streams: readonly StreamChoice[]) {
  const counts = new Map<number, number>();
  return new Map(streams.map(stream => {
    const index = counts.get(stream.addonIndex) ?? 0;
    counts.set(stream.addonIndex, index + 1);
    return [stream, `${stream.addonIndex}:${index}`];
  }));
}

/** Only expose add-ons that returned at least one visible stream or notice.
 * Counts describe available rows before quality filters, and do not depend
 * on the currently selected provider. Keep installed provider order. */
export function streamAddonTabs(snapshot: Pick<StreamSnapshot, 'addons' | 'streams'>) {
  const counts = new Map<string, number>();
  for (const stream of snapshot.streams) counts.set(stream.addonId, (counts.get(stream.addonId) ?? 0) + 1);
  return snapshot.addons.flatMap(addon => {
    const count = counts.get(addon.id) ?? 0;
    return count > 0 ? [{ ...addon, count }] : [];
  });
}
