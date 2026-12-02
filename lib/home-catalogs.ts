import type { MediaItem } from "@/types/stremio";

export const INITIAL_CATALOG_COUNT = 4;
export const CATALOG_BATCH_SIZE = 2;

/** Stremio lists a catalog on the board only when it needs no extra input.
 * A required search, genre, or id list cannot be answered without that input. */
export function listsOnHome(catalog: { extra?: { isRequired?: boolean }[] }): boolean {
  return !catalog.extra?.some(extra => extra.isRequired);
}

export interface HomeCatalogEntry {
  key: string;
  sectionName: string;
  catalogType: string;
  catalogId: string;
  addonTransportUrl: string;
}

export interface HomeCatalogSection {
  key: string;
  sectionName: string;
  mediaItems: MediaItem[];
}

export type HomeCatalogResult = { status: "ready"; section: HomeCatalogSection | null } | { status: "error" };
export interface InitialHomeCatalog {
  key: string;
  sectionName: string;
  result: Promise<HomeCatalogResult>;
  retry?: { catalog: HomeCatalogEntry } | { feed: string };
}
