import { requireOptionalNativeModule } from 'expo';
import { Image } from 'expo-image';
import { Platform } from 'react-native';
import { warmArtworkSource } from './artwork-prefetch';
import { nativeArtworkCacheKey, type NativeArtworkSpec } from './native-artwork-spec';

export type NativeArtworkResult = { uri: string; width: number; height: number; renderMs: number; cacheHit: boolean };
type ArtworkModule = {
  render(sourcePath: string, specJSON: string, cacheKey: string, bypassCache: boolean): Promise<NativeArtworkResult>;
};

function artworkModule() {
  if (Platform.OS !== 'ios' && Platform.OS !== 'android') return null;
  // Expo inline modules are registered under their generated class names.
  return requireOptionalNativeModule<ArtworkModule>(Platform.OS === 'android' ? 'NavigatorArtworkModule' : 'NavigatorArtwork');
}

export function nativeArtworkAvailable() {
  return !!artworkModule();
}

// Native work is serialized on the module's render queue. Keep only one
// request in that queue from JS so virtualized cards can cancel before dispatch.
let nativeTail = Promise.resolve();
function queuedRender<T>(run: () => Promise<T>, signal?: AbortSignal): Promise<T> {
  const operation = nativeTail.then(() => {
    if (signal?.aborted) throw new Error('Native artwork request cancelled');
    return run();
  });
  nativeTail = operation.then(() => undefined, () => undefined);
  return operation;
}

export async function renderNativeArtwork(uri: string, spec: NativeArtworkSpec, bypassCache = false, signal?: AbortSignal): Promise<NativeArtworkResult> {
  const module = artworkModule();
  if (!module) throw new Error('Native artwork renderer is not installed');
  let path: string | null = uri.startsWith('file://') || uri.startsWith('/') ? uri : await Image.getCachePathAsync(uri);
  if (!path) {
    // Use Expo Image's existing disk cache, including in-flight downloads.
    // Do not fetch the same artwork again through JavaScript.
    const warmed = await warmArtworkSource(uri);
    if (warmed) path = await Image.getCachePathAsync(uri);
  }
  if (!path) throw new Error('Artwork is not available in the native image cache');
  if (signal?.aborted) throw new Error('Native artwork request cancelled');
  const result = await queuedRender(() => module.render(path!, JSON.stringify(spec), nativeArtworkCacheKey(uri, spec), bypassCache), signal);
  if (!result.uri?.startsWith('file://') || result.width !== spec.width || result.height !== spec.height || !Number.isFinite(result.renderMs)) {
    throw new Error('Native artwork returned an invalid raster');
  }
  return result;
}
