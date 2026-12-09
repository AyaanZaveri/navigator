// Home for a signed-in Jellyfin user: the library first, and discovery only
// where it points at titles the library has.
import { HOME_HERO_ITEM_LIMIT, type HomeSection, type MediaItem } from './home-catalog';
import type { JellyfinLibraryIndex } from './jellyfin-api';

export type JellyfinHome = {
  featured: MediaItem[];
  sections: HomeSection[];
  index: JellyfinLibraryIndex;
};

/** The newest movies and shows take turns in the hero, newest first. */
export function jellyfinFeatured(movies: MediaItem[], shows: MediaItem[], limit = HOME_HERO_ITEM_LIMIT): MediaItem[] {
  const featured: MediaItem[] = [];
  for (let i = 0; featured.length < limit && (i < movies.length || i < shows.length); i++) {
    for (const item of [movies[i], shows[i]]) if (item && featured.length < limit) featured.push(item);
  }
  return featured;
}

export function jellyfinHomeSections(movies: MediaItem[], shows: MediaItem[]): HomeSection[] {
  return [
    { key: 'jellyfin:recent-movies', sectionName: 'Recently added movies', mediaItems: movies },
    { key: 'jellyfin:recent-shows', sectionName: 'Recently added shows', mediaItems: shows },
  ].filter(section => section.mediaItems.length > 0);
}

/** Discovery rows keep only titles in the library. A row with only one or two
 * left reads as broken, so it is left out. Titles already in a library row
 * are not repeated. */
export function libraryDiscoverySections(sections: HomeSection[], index: JellyfinLibraryIndex, shown: HomeSection[] = [], minimum = 3): HomeSection[] {
  const seen = new Set(shown.flatMap(section => section.mediaItems.map(item => `${item.type}:${item.id}`)));
  return sections.flatMap(section => {
    const mediaItems = section.mediaItems.filter(item => !!index[item.type][item.id] && !seen.has(`${item.type}:${item.id}`));
    return mediaItems.length >= minimum ? [{ ...section, key: `library:${section.key}`, mediaItems }] : [];
  });
}
