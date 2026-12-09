import { artworkUrl, cinemetaPoster, jellyfinArtworkUrl, validMediaId, type MediaItem, type MetadataSource } from './home-catalog';

export type ArtworkUsage = 'full' | 'episode' | 'poster' | 'portrait';

/** Select a provider-supported resolution for the final display, never a
 * smaller variant than the incoming image. Metadata retains its source URL. */
export function displayArtworkUrl(value: string | undefined, usage: ArtworkUsage, pixelWidth = 500): string | undefined {
  const uri = artworkUrl(value);
  if (!uri) return undefined;
  const posterSize = pixelWidth > 780 ? 'original' : pixelWidth > 500 ? 'w780' : 'w500';
  const wanted = usage === 'full' || usage === 'portrait' ? 'original' : usage === 'episode' ? 'w1280' : posterSize;
  const upgrade = (current: string) => {
    if (current === 'original' || wanted === 'original') return 'original';
    return Number(current.slice(1)) >= Number(wanted.slice(1)) ? current : wanted;
  };
  if (/^https:\/\/image\.tmdb\.org\/t\/p\//i.test(uri)) {
    return uri.replace(/\/t\/p\/(w\d+|original)\//, (_, size: string) => `/t/p/${upgrade(size)}/`);
  }
  if (/^https:\/\/episodes\.metahub\.space\//i.test(uri)) {
    return uri.replace(/\/(w\d+|original)(\.[a-z]+)$/i, (_, size: string, extension: string) => `/${upgrade(size)}${extension}`);
  }
  if (jellyfinArtworkUrl(uri)) {
    // Jellyfin scales on the server. A missing width means the original.
    const current = /&maxWidth=(\d+)/.exec(uri)?.[1];
    const size = upgrade(current ? `w${current}` : 'original');
    return withJellyfinWidth(uri, size === 'original' ? undefined : Number(size.slice(1)));
  }
  if (!/^https:\/\/images\.metahub\.space\//i.test(uri)) return uri;
  return uri.replace(/\/(poster|background|logo)\/(small|medium|large|original)\//, (match, kind: string, current: string) => {
    if (kind === 'logo') return match;
    const sizes = ['small', 'medium', 'large', 'original'];
    // Metahub medium backdrops are already large; poster tiers are smaller.
    const desired = wanted === 'original' ? 'original' : kind === 'background' ? 'medium' : wanted === 'w500' ? 'medium' : 'large';
    const size = sizes[Math.max(sizes.indexOf(current), sizes.indexOf(desired))];
    return `/${kind}/${size}/`;
  });
}

/** A Jellyfin image URL at one width, or at full size without one. */
export function withJellyfinWidth(uri: string, width?: number) {
  const base = uri.replace(/&maxWidth=\d+/, '').replace(/&quality=\d+/, '');
  return width ? `${base}&maxWidth=${width}&quality=90` : base;
}

/** Try the enhanced URL first, then the original provider URL before moving
 * to the next image. This also preserves provider failure recovery. */
export function artworkCandidates(values: readonly (string | undefined)[], usage: ArtworkUsage, pixelWidth?: number): string[] {
  const sources = new Set<string>();
  for (const value of values) {
    const preferred = displayArtworkUrl(value, usage, pixelWidth);
    const original = artworkUrl(value);
    if (preferred) sources.add(preferred);
    if (usage === 'full') {
      const intermediate = displayArtworkUrl(value, 'episode');
      if (intermediate) sources.add(intermediate);
    }
    if (original) sources.add(original);
  }
  return [...sources];
}

/** Android Home is a multi-slide, multi-plane surface. Prefer the previous
 * bounded backdrop resolution instead of decoding original art for every
 * retained slide. Detail screens still use the full-resolution policy. */
export function carouselArtworkCandidates(value: string | undefined, android: boolean): string[] {
  if (!android) return artworkCandidates([value], 'full');
  const original = artworkUrl(value);
  if (!original) return [];
  const bounded = jellyfinArtworkUrl(original) ? withJellyfinWidth(original, 1280) : original
    .replace(/(image\.tmdb\.org\/t\/p\/)(?:w\d+|original)\//i, '$1w1280/')
    .replace(/(images\.metahub\.space\/background\/)(?:small|large|original)\//i, '$1medium/');
  return [...new Set([bounded, original])];
}

/** Hero feeds can contain a valid URL whose CDN no longer returns pixels.
 * Keep bounded provider variants first, then the same title's alternate
 * public backdrop, and finally a poster rather than an empty hero. */
export function heroArtworkCandidates(item: Pick<MediaItem, 'id' | 'background' | 'poster'> | undefined, android: boolean): string[] {
  if (!item) return [];
  const alternate = validMediaId(item.id) ? `https://images.metahub.space/background/medium/${item.id}/img` : undefined;
  const boundedTMDB = artworkUrl(item.background)?.replace(/(image\.tmdb\.org\/t\/p\/)(?:w\d+|original)\//i, '$1w780/');
  return [...new Set([
    ...carouselArtworkCandidates(item.background, android),
    ...(android && boundedTMDB && /^https:\/\/image\.tmdb\.org\//i.test(boundedTMDB) ? [boundedTMDB] : []),
    ...carouselArtworkCandidates(alternate, android),
    ...artworkCandidates([item.poster, cinemetaPoster(item.id)], 'poster', 780),
  ])];
}

/** Use the independent public IMDb logo when the preferred provider fails. */
export function heroLogoFallback(id: string): string | undefined {
  return validMediaId(id) ? `https://images.metahub.space/logo/medium/${id}/img` : undefined;
}

/** The metadata source that serves an image URL. */
export function artworkSource(value: string | undefined): MetadataSource | undefined {
  const uri = artworkUrl(value);
  if (!uri) return undefined;
  if (/^https:\/\/image\.tmdb\.org\//i.test(uri)) return 'tmdb';
  if (/^https:\/\/(?:images|episodes)\.metahub\.space\//i.test(uri)) return 'cinemeta';
  if (jellyfinArtworkUrl(uri)) return 'jellyfin';
  return 'addon';
}

/** Before a title's metadata arrives, its page draws cached art only from the
 * sources that metadata can bring. By default that is every source except
 * Cinemeta: catalog cards carry generated Cinemeta art, which a provider's
 * art would replace. */
export const PROVIDER_ART_SOURCES: readonly MetadataSource[] = ['tmdb', 'jellyfin', 'addon'];

/** Until the metadata settles, choose no logo from another source, so the
 * detail page shows one wordmark only. */
export function detailLogoSources(logo: string | undefined, id: string, metadataSettled: boolean, sources: readonly MetadataSource[] = PROVIDER_ART_SOURCES): { uri?: string; fallback?: string } {
  if (!metadataSettled && (!logo || !sources.includes(artworkSource(logo)!))) return {};
  return { uri: logo, fallback: heroLogoFallback(id) };
}

/** The same rule for the backdrop. The page waits for the metadata instead
 * of fading one source's backdrop over another's. */
export function detailBackdropCandidates(item: Pick<MediaItem, 'background' | 'poster'> | undefined, id: string, metadataSettled: boolean, sources: readonly MetadataSource[] = PROVIDER_ART_SOURCES): string[] {
  const background = artworkUrl(item?.background);
  if (!metadataSettled && (!background || !sources.includes(artworkSource(background)!))) return [];
  const canonical = validMediaId(id) ? `https://images.metahub.space/background/medium/${id}/img` : undefined;
  return artworkCandidates([item?.background, canonical, item?.poster], 'full');
}

export function artworkSourcesExhausted(candidates: readonly string[], failed: readonly string[]): boolean {
  return candidates.length > 0 && candidates.every(uri => failed.includes(uri));
}

/** Retry only exhausted titles. Never replace a usable fallback just because
 * the preferred URL's retry interval elapsed. */
export function retryExhaustedArtwork(candidates: readonly string[], failed: readonly string[]): string[] {
  if (!artworkSourcesExhausted(candidates, failed)) return [...failed];
  return failed.filter(uri => !candidates.includes(uri));
}

/** Keep derivative image samples out of the original artwork cache namespace. */
export function artworkSampleSource(uri: string, cachedPath?: string | null) {
  return { uri: cachedPath ? (cachedPath.startsWith('file://') ? cachedPath : `file://${cachedPath}`) : uri, cacheKey: `artwork-sample-64:${uri}` };
}

/** Small, same-frame JPEG variant for color-accurate episode sampling. The
 * full-resolution display image and its disk cache key are not changed. */
export function episodeArtworkSampleUrl(value: string | undefined, sampleWidth: 92 | 185 | 300 = 185) {
  const uri = artworkUrl(value);
  if (!uri || !/\.jpe?g$/i.test(uri)) return undefined;
  if (/^https:\/\/episodes\.metahub\.space\//i.test(uri)) {
    return uri.replace(/\/(w\d+|original)(\.jpe?g)$/i, (_, _size, extension: string) => `/w${sampleWidth}${extension}`);
  }
  if (/^https:\/\/image\.tmdb\.org\/t\/p\//i.test(uri)) {
    return uri.replace(/\/t\/p\/(w\d+|original)\//, `/t/p/w${sampleWidth}/`);
  }
  return undefined;
}
