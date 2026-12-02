import { mediaKey, type HomeSection, type MediaItem, type MediaType } from './home-catalog';

export type SearchFilter = 'all' | MediaType;
export type SearchPhase = 'idle' | 'loading' | 'error' | 'results' | 'empty' | 'filtered-empty';

/** Three columns on typical phones, wider cards for narrow screens and larger text. */
export function searchGridLayout(width: number, fontScale = 1) {
  const gutter = width >= 1024 ? 32 : width >= 640 ? 24 : 16;
  const available = Math.max(1, width - 2 * gutter);
  const columnGap = width >= 640 ? 16 : 12;
  const textAdjustment = Math.max(1, Math.min(fontScale, 1.5));
  const minimum = (width >= 1024 ? 144 : width >= 640 ? 136 : 100) * textAdjustment;
  const columns = Math.max(1, Math.min(width < 640 ? 3 : Infinity, Math.floor((available + columnGap) / (minimum + columnGap))));
  return { gutter, columns, cardWidth: (available - (columns - 1) * columnGap) / columns, columnGap };
}

/** Keep the field stable when filters appear, even in a resized tablet window. */
export function searchToolbarLayout(availableWidth: number, fontScale = 1) {
  const width = Math.max(1, availableWidth);
  const gap = 20;
  const horizontal = width >= 720 && fontScale <= 1.3;
  const filterWidth = horizontal ? 320 : Math.min(width, width >= 600 ? 360 * Math.max(1, fontScale) : 560);
  const fieldWidth = Math.min(560, horizontal ? width - filterWidth - gap : width);
  return { horizontal, gap, fieldWidth, filterWidth };
}

/** Prefer the actual trending movie feed, otherwise use Cinemeta's popular movies.
 * Keep discovery separate from the current search and bound the number of posters. */
export function searchDiscoverySection(trending: HomeSection | undefined, catalogs: HomeSection[] = []): HomeSection | undefined {
  for (const section of [trending, catalogs.find(row => row.key === 'cinemeta-movie')]) {
    if (!section) continue;
    const seen = new Set<string>();
    const mediaItems = section.mediaItems.filter(item => {
      const key = mediaKey(item);
      if (item.type !== 'movie' || seen.has(key)) return false;
      seen.add(key);
      return true;
    }).slice(0, 12);
    if (mediaItems.length) return { ...section, mediaItems };
  }
  return undefined;
}

/** Prefer an exact title match, then retain the provider order without another network request. */
export function searchPresentation(items: MediaItem[], filter: SearchFilter, term = '') {
  const counts = { all: items.length, movie: 0, series: 0 };
  for (const item of items) counts[item.type]++;
  const visible = filter === 'all' ? items : items.filter(item => item.type === filter);
  const normalizedTerm = normalizeTitle(term);
  if (!normalizedTerm) return { counts, items: visible };
  const exact = visible.filter(item => normalizeTitle(item.name) === normalizedTerm);
  if (!exact.length) return { counts, items: visible };
  const remaining = visible.filter(item => normalizeTitle(item.name) !== normalizedTerm);
  return { counts, items: [...exact, ...remaining] };
}

function normalizeTitle(value: string) {
  return value.trim().normalize('NFKC').toLowerCase();
}

export function searchPhase(value: string, term: string, pending: boolean, error: boolean, total: number, visible: number): SearchPhase {
  const trimmed = value.trim();
  if (!trimmed) return 'idle';
  if (trimmed !== term) return 'loading';
  if (visible) return 'results';
  if (pending) return 'loading';
  if (error && total === 0) return 'error';
  return total ? 'filtered-empty' : 'empty';
}
