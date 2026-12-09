import { cinemetaPoster, mediaKey, providerArtworkUrl, type HomeSection, type MediaItem } from './home-catalog';
import { mergeTitleDetails } from './detail-presentation';
import { loadCinemetaTitle } from './home-api';
import { loadTMDBCatalogTitle } from './metadata-api';

/** IMDb items can still be displayed with public artwork if the metadata
 * provider is temporarily unavailable. Never retain decorated add-on art
 * over the selected provider when the preference is off. */
export function canonicalAddonPreview(item: MediaItem, canonical?: MediaItem): MediaItem {
  return {
    ...(canonical ?? item), id: item.id, type: item.type,
    addonMetadata: false,
    metadataSource: canonical?.metadataSource ?? 'cinemeta',
    poster: providerArtworkUrl(canonical?.poster) ?? cinemetaPoster(item.id),
    background: providerArtworkUrl(canonical?.background) ?? `https://images.metahub.space/background/medium/${item.id}/img`,
    logo: providerArtworkUrl(canonical?.logo) ?? `https://images.metahub.space/logo/medium/${item.id}/img`,
    textlessBackdrop: providerArtworkUrl(canonical?.textlessBackdrop),
  };
}

export async function resolveAddonCatalogs(sections: HomeSection[], preferAddonMetadata: boolean, tmdbToken?: string, parent?: AbortSignal): Promise<HomeSection[]> {
  const controller = new AbortController();
  const abort = () => controller.abort();
  if (parent?.aborted) abort();
  else parent?.addEventListener('abort', abort, { once: true });
  // Bound the whole enrichment phase, not just individual requests. A large
  // collection or offline provider must not delay the Home screen indefinitely.
  const timeout = setTimeout(abort, 4500);
  const unique = [...new Map(sections.flatMap(section => section.mediaItems)
    .filter(item => !preferAddonMetadata || !item.poster).map(item => [mediaKey(item), item])).values()];
  const byId = new Map<string, MediaItem>();
  let next = 0;
  try {
    await Promise.all(Array.from({ length: Math.min(6, unique.length) }, async () => {
      while (next < unique.length && !controller.signal.aborted) {
        const item = unique[next++];
        let canonical: MediaItem | undefined;
        try {
          if (tmdbToken) canonical = await loadTMDBCatalogTitle(item.type, item.id, tmdbToken, controller.signal).catch(() => undefined);
          if (!canonical && !controller.signal.aborted) canonical = await loadCinemetaTitle(item.type, item.id, controller.signal);
        } catch { /* Public artwork fallback remains available. */ }
        if (canonical) byId.set(mediaKey(item), { ...canonical, episodes: undefined, seasons: undefined });
      }
    }));
    if (parent?.aborted) throw new Error('Catalog request cancelled.');
    return sections.map(section => ({ ...section, mediaItems: section.mediaItems.map(item => {
      const canonical = byId.get(mediaKey(item));
      if (!preferAddonMetadata) return canonicalAddonPreview(item, canonical);
      return { ...(mergeTitleDetails(canonical, item) ?? item), addonMetadata: true, metadataSource: 'addon' as const,
        poster: item.poster ?? canonical?.poster ?? cinemetaPoster(item.id) };
    }) }));
  } finally {
    clearTimeout(timeout);
    parent?.removeEventListener('abort', abort);
  }
}
