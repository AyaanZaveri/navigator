import { queryOptions } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { artworkBrightness, episodeArtworkSample } from './artwork-status-bar';
import { artworkSampleSource, episodeArtworkSampleUrl } from './artwork-quality';
import { sampleEpisodeJpeg } from './episode-artwork-diffusion';
import { runArtworkIdle } from './artwork-idle-queue';
import { Platform } from 'react-native';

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

/** Read actual pixels from a small variant of the still. The native sample
 * is a fallback for an unavailable JPEG or a different artwork format. */
export function episodeArtworkSampleQueryOptions(uri: string | undefined) {
  return queryOptions({
    queryKey: ['episode-artwork-material-v4', uri] as const,
    enabled: !!uri,
    queryFn: async ({ signal }) => {
      if (!uri) return null;
      const sampleUrl = episodeArtworkSampleUrl(uri, Platform.OS === 'android' ? 92 : 185);
      if (sampleUrl) {
        try {
          const response = await fetch(sampleUrl, { signal });
          if (response.ok && Number(response.headers.get('content-length') ?? 0) <= 256 * 1024) {
            const bytes = new Uint8Array(await response.arrayBuffer());
            const sample = Platform.OS === 'android' ? await runArtworkIdle(() => sampleEpisodeJpeg(bytes), signal) : sampleEpisodeJpeg(bytes);
            if (sample) return sample;
          }
        } catch { /* Reuse the cached display image if this variant is unavailable. */ }
        if (signal.aborted) return null;
      }
      try {
        const cached = await Image.getCachePathAsync(uri).catch(() => null);
        const options = { maxWidth: 64, maxHeight: 64 };
        const image = await Image.loadAsync(artworkSampleSource(uri, cached), options)
          .catch(error => cached ? Image.loadAsync(artworkSampleSource(uri), options) : Promise.reject(error));
        let hash: string | null;
        try {
          if (signal.aborted) return null;
          hash = await Image.generateBlurhashAsync(image, [8, 5]);
        }
        finally { image.release(); }
        return Platform.OS === 'android' ? await runArtworkIdle(() => episodeArtworkSample(hash), signal) ?? null : episodeArtworkSample(hash);
      } catch {
        return null;
      }
    },
    staleTime: Infinity,
    gcTime: 10 * 60_000,
    retry: false,
  });
}
