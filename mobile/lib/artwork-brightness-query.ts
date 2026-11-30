import { queryOptions } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { fetch as nativeFetch } from 'expo/fetch';
import { artworkBrightness } from './artwork-status-bar';
import { artworkSampleSource, episodeArtworkSampleUrl } from './artwork-quality';
import { decodeEpisodeGlassInIdle } from './episode-glass';

/** Reuse the same low-resolution sample for prefetched and mounted artwork. */
export function artworkBrightnessQueryOptions(uri: string | undefined) {
  return queryOptions({
    queryKey: ['artwork-status-brightness', uri] as const,
    enabled: !!uri,
    queryFn: async () => {
      if (!uri) return null;
      try {
        // Reuse the original disk asset where possible, but never share its
        // render cache key with the tiny analysis decode.
        const cached = await Image.getCachePathAsync(uri).catch(() => null);
        const options = { maxWidth: 64, maxHeight: 64 };
        const image = await Image.loadAsync(artworkSampleSource(uri, cached), options)
          .catch(error => cached ? Image.loadAsync(artworkSampleSource(uri), options) : Promise.reject(error));
        try { return artworkBrightness(await Image.generateBlurhashAsync(image, [1, 3])); }
        finally { image.release(); }
      } catch {
        return null;
      }
    },
    staleTime: Infinity,
    gcTime: 10 * 60_000,
    retry: false,
  });
}

/** Compose the actual JPEG pixels at the card's measured aspect ratio.
 * A small derivative supplies the blurred portion; the native image still
 * supplies the full-resolution sharp portion. Never synthesize a color field. */
export function episodeArtworkSampleQueryOptions(uri: string | undefined, imageEnd: number) {
  return queryOptions({
    queryKey: ['episode-artwork-glass-v6', uri, imageEnd] as const,
    enabled: !!uri,
    queryFn: async ({ signal }) => {
      if (!uri) return null;
      const urls = [...new Set([episodeArtworkSampleUrl(uri, 300), episodeArtworkSampleUrl(uri, 185)].filter((value): value is string => !!value))];
      for (const sampleUrl of urls) {
        try {
          const response = await nativeFetch(sampleUrl, { signal });
          if (response.ok && Number(response.headers.get('content-length') ?? 0) <= 256 * 1024) {
            const bytes = new Uint8Array(await response.arrayBuffer());
            const glass = await decodeEpisodeGlassInIdle(bytes, imageEnd, signal);
            if (glass) return glass;
          }
        } catch { /* Try the next bounded variant. */ }
        if (signal.aborted) return null;
      }
      return null;
    },
    staleTime: query => query.state.data === null ? 30_000 : Infinity,
    gcTime: 5 * 60_000,
    retry: false,
  });
}
